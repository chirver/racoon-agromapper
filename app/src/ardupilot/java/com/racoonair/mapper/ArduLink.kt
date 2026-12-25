package com.racoonair.mapper

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.ProbeTable
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import com.racoonair.mapper.mav.MavMsg
import com.racoonair.mapper.mav.MavParser
import com.racoonair.mapper.mav.MavWriter
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Enlace con ArduPilot (ArduCopter / ArduPlane) por MAVLink sobre una radio de telemetría USB (SiK, RFD900…)
 * o el USB directo de la controladora. Traduce los planes de la app (formato Parrot QGC WPL 120) a una misión
 * MAVLink y la sube con el protocolo de misiones; también acepta planes de Mission Planner/QGC (QGC WPL 110).
 */
class ArduLink(private val ctx: Context, @Volatile override var listener: DroneLink.Listener) : Link {

    override val telemetry = DroneLink.Telemetry()
    override val platform = Platform.ARDUPILOT
    override var modeName = "ArduPilot"; private set
    @Volatile override var isConnected = false; private set
    @Volatile override var connecting = false; private set
    @Volatile override var uploading = false; private set
    @Volatile override var missionItemEvents = 0; private set

    override var videoSink: VideoSink? = null
    override val supportsGoggles: Boolean get() = false

    // ---------------------------------------------------------------- vídeo por red y térmica analógica
    // Como QGroundControl: RTSP (p. ej. la app «USB Camera» con el receptor analógico de 5,8 GHz, o cámaras
    // SIYI/Skydroid por red) o RTP/H.264 por UDP 5600. Una térmica analógica (FLIR Vue) se analiza por contraste.
    private val vprefs by lazy { ctx.getSharedPreferences("video", Context.MODE_PRIVATE) }
    /** Ajustes del planificador (despegue con ruedas, toma manual del ala fija). */
    private val aprefs by lazy { ctx.getSharedPreferences("ajustes", Context.MODE_PRIVATE) }
    private val wheels get() = isPlane && !isVtol && aprefs.getBoolean("fw_PLANE_wheels", false)
    private val manualLand get() = isPlane && !isVtol && aprefs.getBoolean("fw_PLANE_manualland", false)
    private var stream: StreamView? = null
    private var videoOn = false
    @Volatile private var mountPitch = Double.NaN
    @Volatile private var mountAt = 0L
    @Volatile private var attPitch = 0.0

    override val supportsVideo = true

    override fun createStreamView(ctx: Context): android.view.View {
        releaseStreamView()
        applyThermalPrefs()
        val v = StreamView(ctx, { vprefs.getString("url", DEFAULT_URL) ?: DEFAULT_URL },
            { val t = telemetry; if (t.lat == 500.0) null else Triple(t.lat, t.lon, t.altitude) },
            { videoSettings(ctx) }, { log(it) })
        stream = v
        if (videoOn) v.start()
        return v
    }
    override fun releaseStreamView() { stream?.stop(); stream = null }
    override fun setVideoEnabled(on: Boolean) { videoOn = on; if (on) stream?.start() else stream?.stop() }
    override fun streamAlive(): Boolean = stream?.alive() == true

    override val hasThermal: Boolean get() = vprefs.getBoolean("thermal", false)
    override val thermalView: Boolean get() = hasThermal
    override val thermalColored: Boolean get() = true
    override fun setThermalView(on: Boolean) {}
    override fun applyThermalPrefs() {
        Session.thermal = Session.thermal.copy(mode = ThermalPaletteMode.CONTRAST,
            whiteHot = vprefs.getBoolean("white_hot", true), lumaDelta = vprefs.getInt("delta", 60),
            alert = vprefs.getBoolean("alert", true))
    }
    override fun captureFrame(cb: (android.graphics.Bitmap?) -> Unit): Boolean {
        val s = stream ?: return false
        main.post { cb(s.capture()) }
        return true
    }
    /** Inclinación de la cámara respecto al horizonte: la del gimbal si ArduPilot la comunica; si no, la de montaje
     *  más el cabeceo del avión (cámara fija). */
    override fun gimbalPitch(): Double? =
        if (!mountPitch.isNaN() && System.currentTimeMillis() - mountAt < 3000) mountPitch
        else vprefs.getFloat("tilt", -90f).toDouble() + if (vprefs.getBoolean("fixed", true)) attPitch else 0.0
    override fun thermalFov(): Pair<Double, Double> = vprefs.getFloat("hfov", 44f).toDouble() to vprefs.getFloat("vfov", 33f).toDouble()
    override fun thermalSettings(ctx: Context): Boolean { videoSettings(ctx); return true }

    /** Fuente de vídeo y cámara (URL, térmica, polaridad, sensibilidad, montaje y campo de visión). */
    private fun videoSettings(ctx: Context) {
        val d = ctx.resources.displayMetrics.density
        val box = android.widget.LinearLayout(ctx).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0) }
        fun lbl(t: String) = box.addView(android.widget.TextView(ctx).apply { text = t; textSize = 12f; setPadding(0, (8 * d).toInt(), 0, 0) })
        fun edit(v: String, num: Boolean = false) = android.widget.EditText(ctx).apply {
            setText(v); isSingleLine = true
            if (num) inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            box.addView(this)
        }
        fun chk(t: String, v: Boolean) = android.widget.CheckBox(ctx).apply { text = t; isChecked = v; box.addView(this) }
        lbl(tr("Fuente de vídeo (como en QGroundControl)"))
        val eUrl = edit(vprefs.getString("url", DEFAULT_URL) ?: DEFAULT_URL)
        val presets = android.widget.LinearLayout(ctx)
        fun pre(t: String, u: String) = presets.addView(android.widget.Button(ctx).apply { text = t; textSize = 11f; isAllCaps = false; setOnClickListener { eUrl.setText(u) } },
            android.widget.LinearLayout.LayoutParams(0, -2, 1f))
        pre(tr("USB Camera (esta tablet)"), "rtsp://127.0.0.1:8554/")
        pre(tr("UDP 5600"), "udp://:5600")
        pre("SIYI", "rtsp://192.168.144.25:8554/main.264")
        box.addView(presets)
        val presets2 = android.widget.LinearLayout(ctx)
        fun pre2(t: String, u: String) = presets2.addView(android.widget.Button(ctx).apply { text = t; textSize = 11f; isAllCaps = false; setOnClickListener { eUrl.setText(u) } },
            android.widget.LinearLayout.LayoutParams(0, -2, 1f))
        pre2(tr("Skydroid T10/T12 (USB del mando)"), "t12:usb")
        pre2(tr("Cámara Skydroid IP"), "rtsp://192.168.144.108:554/stream=0")
        box.addView(presets2)
        lbl(tr("En «USB Camera» copia la dirección RTSP que muestra al activar su servidor; si es en esta misma tablet, usa 127.0.0.1."))
        val cTh = chk(tr("Es una cámara térmica (buscar puntos calientes)"), vprefs.getBoolean("thermal", false))
        val cWh = chk(tr("Lo caliente sale BLANCO (desmarcar si es «black hot»)"), vprefs.getBoolean("white_hot", true))
        val cAl = chk(tr("Avisar y marcar en el mapa"), vprefs.getBoolean("alert", true))
        lbl(tr("Sensibilidad: niveles de gris por encima del entorno (30 = muy sensible, 90 = solo lo muy caliente)"))
        val eDelta = edit(vprefs.getInt("delta", 60).toString(), true)
        lbl(tr("Inclinación de la cámara (grados; −90 = mirando abajo, −45 = oblicua hacia delante). Con gimbal en ArduPilot se usa la suya."))
        val eTilt = edit(vprefs.getFloat("tilt", -90f).let { if (it == Math.floor(it.toDouble()).toFloat()) it.toInt().toString() else it.toString() }, true)
        val cFix = chk(tr("Cámara fija al avión (sumar su cabeceo)"), vprefs.getBoolean("fixed", true))
        lbl(tr("Campo de visión de la cámara, horizontal × vertical (grados)"))
        val fovRow = android.widget.LinearLayout(ctx)
        val eH = android.widget.EditText(ctx).apply { setText(vprefs.getFloat("hfov", 44f).toInt().toString()); inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        val eV = android.widget.EditText(ctx).apply { setText(vprefs.getFloat("vfov", 33f).toInt().toString()); inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        fovRow.addView(eH, android.widget.LinearLayout.LayoutParams(0, -2, 1f)); fovRow.addView(android.widget.TextView(ctx).apply { text = " × " })
        fovRow.addView(eV, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
        fovRow.addView(android.widget.Button(ctx).apply { text = tr("Vue 336 · 6,8 mm"); textSize = 11f; isAllCaps = false; setOnClickListener { eH.setText("44"); eV.setText("33") } })
        box.addView(fovRow)
        android.app.AlertDialog.Builder(ctx).setTitle(tr("🎥 Vídeo y cámara"))
            .setView(android.widget.ScrollView(ctx).apply { addView(box) })
            .setNegativeButton(tr("Cancelar"), null)
            .setPositiveButton(tr("Guardar")) { _, _ ->
                fun f(e: android.widget.EditText, def: Float) = e.text.toString().replace(',', '.').toFloatOrNull() ?: def
                val oldUrl = vprefs.getString("url", DEFAULT_URL)
                val url = eUrl.text.toString().trim().ifEmpty { DEFAULT_URL }
                vprefs.edit().putString("url", url).putBoolean("thermal", cTh.isChecked).putBoolean("white_hot", cWh.isChecked)
                    .putBoolean("alert", cAl.isChecked).putInt("delta", f(eDelta, 60f).toInt().coerceIn(10, 200))
                    .putFloat("tilt", f(eTilt, -90f).coerceIn(-90f, 30f)).putBoolean("fixed", cFix.isChecked)
                    .putFloat("hfov", f(eH, 44f).coerceIn(5f, 170f)).putFloat("vfov", f(eV, 33f).coerceIn(5f, 170f)).apply()
                applyThermalPrefs()
                if (url != oldUrl) { stream?.stop(); if (videoOn) stream?.start() }
                log(trf("Vídeo: %1\$s · térmica %2\$s", url, if (cTh.isChecked) tr("sí") else tr("no")))
                listener.onTelemetry(telemetry)
            }.show()
    }

    private val main = Handler(Looper.getMainLooper())
    private val writer = MavWriter()
    private val io = Executors.newSingleThreadExecutor()
    private var port: UsbSerialPort? = null
    private var ioMgr: SerialInputOutputManager? = null
    /** Salida de bytes hacia la controladora (puerto USB, o el de pruebas contra SITL). */
    @Volatile private var tx: ((ByteArray) -> Unit)? = null
    private var baud = 57600

    // Dron objetivo: el primer piloto automático que mande HEARTBEAT.
    @Volatile private var tSys = 0
    @Volatile private var tComp = 1
    @Volatile private var vehicleType = -1   // MAV_TYPE
    /** MAV_AUTOPILOT 12: PX4 (HEQ Swan K1 y otros). Modos, misión e inicio distintos de ArduPilot. */
    @Volatile private var autopilot = -1
    val isPx4 get() = autopilot == 12
    @Volatile private var customMode = -1L
    @Volatile private var armed = false
    @Volatile private var lastHb = 0L
    private var landedState = 0             // EXTENDED_SYS_STATE: 0 ?, 1 en tierra, 2 en el aire, 3 despegando, 4 aterrizando
    private var gpsFixType = 0
    private var ekfFlags = -1
    private var prearmOk: Boolean? = null
    private val prearmMsgs = LinkedHashMap<String, Long>()
    private val params = HashMap<String, Double>()
    private var lastRadio = 0L

    val isPlane get() = vehicleType == 1 || vehicleType in 19..25   // ala fija o VTOL
    /** QuadPlane (despegue y toma verticales): Swan K1 = VTOL_TAILSITTER_QUADROTOR (20). */
    val isVtol get() = vehicleType in 19..25 || (vehicleType == 1 && (params["Q_ENABLE"] ?: 0.0) > 0.0)

    override fun param(name: String): Double? = params[name]
    val isCopter get() = vehicleType in setOf(2, 3, 4, 13, 14, 15)

    // ---------------------------------------------------------------- conexión USB

    override fun connect(choice: ConnectChoice) {
        if (isConnected || connecting) return
        if (choice == ConnectChoice.ARDUPILOT_BT) { btRetries = 0; connectBt(); return }
        try { connectUsb(choice) } catch (t: Throwable) {
            connecting = false; telemetry.connection = "desconectado"; changed()
            log("⛔ USB: ${t.javaClass.simpleName}: ${t.message}. Si es el cable del mando Skydroid, ese USB es el VÍDEO: la telemetría va por Bluetooth (elige «ArduPilot · Bluetooth»).")
        }
    }

    // ---------------------------------------------------------------- Bluetooth (SPP)

    @Volatile private var btSocket: android.bluetooth.BluetoothSocket? = null
    private val SPP = java.util.UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    @android.annotation.SuppressLint("MissingPermission")
    private fun connectBt() {
        val addr = Session.btAddress ?: run { log("Elige antes el dispositivo Bluetooth."); return }
        val bt = android.bluetooth.BluetoothAdapter.getDefaultAdapter() ?: run { log("Este móvil no tiene Bluetooth."); return }
        val dev = try { bt.getRemoteDevice(addr) } catch (t: Throwable) { log("Bluetooth: dirección no válida."); return }
        modeName = "ArduPilot Bluetooth"
        connecting = true; telemetry.connection = "conectando…"; changed()
        val type = try { dev.type } catch (_: Throwable) { 0 }
        log("Bluetooth: conectando con ${dev.name ?: addr} (tipo ${arrayOf("desconocido", "clásico", "BLE", "dual").getOrElse(type) { "$type" }})…")
        // Solo BLE (muchos mandos y módulos modernos): GATT con característica tipo UART.
        if (type == android.bluetooth.BluetoothDevice.DEVICE_TYPE_LE) { connectBle(dev); return }
        Thread {
            var sock: android.bluetooth.BluetoothSocket? = null
            try {
                try { bt.cancelDiscovery() } catch (_: Throwable) {}
                sock = try {
                    dev.createRfcommSocketToServiceRecord(SPP).also { it.connect() }
                } catch (e: java.io.IOException) {
                    // Algunos módulos no anuncian el servicio SPP: canal RFCOMM 1 directamente.
                    try { sock?.close() } catch (_: Throwable) {}
                    val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    (m.invoke(dev, 1) as android.bluetooth.BluetoothSocket).also { it.connect() }
                }
                val s = sock!!
                if (!connecting) { s.close(); return@Thread }
                btSocket = s
                val out = s.outputStream
                tx = { b -> out.write(b); out.flush() }
                val parser = MavParser { m -> main.post { onMessage(m) } }
                main.post {
                    log("Bluetooth conectado. Esperando a la controladora (HEARTBEAT)…")
                    telemetry.connection = "esperando HEARTBEAT"; changed(); startTimers()
                }
                val ins = s.inputStream; val buf = ByteArray(1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    if (n > 0) { rxBytes += n; parser.feed(buf.copyOf(n)) }
                }
                main.post { lostLink("Bluetooth cerrado") }
            } catch (t: Throwable) {
                try { sock?.close() } catch (_: Throwable) {}
                main.post {
                    if (btSocket == null) {
                        log("Bluetooth clásico (SPP) no conecta: ${t.message ?: t.javaClass.simpleName}. Pruebo Bluetooth LE…")
                        if (connecting) connectBle(dev)
                    } else lostLink("Bluetooth: ${t.message}")
                }
            }
        }.start()
    }

    // ---------------------------------------------------------------- Bluetooth LE (GATT tipo UART)

    @Volatile private var gatt: android.bluetooth.BluetoothGatt? = null
    @Volatile private var bleUp = false
    private var bleWrite: android.bluetooth.BluetoothGattCharacteristic? = null
    private val bleQueue = java.util.ArrayDeque<ByteArray>()
    private var bleBusy = false
    @Volatile private var bleMtu = 23
    private val CCCD = java.util.UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    /** Servicios UART conocidos: Nordic NUS, HM-10/JDY (FFE0), FFF0, Microchip/ISSC. */
    private val UART_SERVICES = listOf("6e400001-b5a3-f393-e0a9-e50e24dcca9e", "0000ffe0-0000-1000-8000-00805f9b34fb",
        "0000fff0-0000-1000-8000-00805f9b34fb", "49535343-fe7d-4ae5-8fa9-9fafd205e455")
    private val STD_SERVICES = setOf("00001800", "00001801", "0000180a", "0000180f", "0000180d")

    @android.annotation.SuppressLint("MissingPermission")
    private fun connectBle(dev: android.bluetooth.BluetoothDevice) {
        bleUp = false; bleMtu = 23; synchronized(bleQueue) { bleQueue.clear(); bleBusy = false }
        val cb = object : android.bluetooth.BluetoothGattCallback() {
            override fun onConnectionStateChange(g: android.bluetooth.BluetoothGatt, status: Int, state: Int) {
                if (state == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                    main.post { log("BLE conectado. Buscando el servicio de datos…") }
                    if (!g.requestMtu(247)) g.discoverServices()
                } else if (state == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
                    try { g.close() } catch (_: Throwable) {}
                    main.post {
                        if (bleUp) lostLink("BLE desconectado (estado $status)")
                        else if (connecting) {
                            gatt = null; connecting = false; telemetry.connection = "desconectado"; changed()
                            log("⛔ Bluetooth: no conecta ni por SPP ni por BLE (estado $status). ¿Mando encendido? ¿HEQ View u otra app cerrada del todo? Prueba a apagar y encender el Bluetooth del móvil.")
                        }
                    }
                }
            }
            override fun onMtuChanged(g: android.bluetooth.BluetoothGatt, mtu: Int, status: Int) {
                if (status == android.bluetooth.BluetoothGatt.GATT_SUCCESS) bleMtu = mtu
                g.discoverServices()
            }
            override fun onServicesDiscovered(g: android.bluetooth.BluetoothGatt, status: Int) {
                val NOTIFY = android.bluetooth.BluetoothGattCharacteristic.PROPERTY_NOTIFY or android.bluetooth.BluetoothGattCharacteristic.PROPERTY_INDICATE
                val WRITE = android.bluetooth.BluetoothGattCharacteristic.PROPERTY_WRITE or android.bluetooth.BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
                val svcs = g.services ?: emptyList()
                val listing = svcs.joinToString(" ") { sv -> sv.uuid.toString().take(8) + "[" + sv.characteristics.joinToString(",") { c -> c.uuid.toString().take(8) + ":" + Integer.toHexString(c.properties) } + "]" }
                main.post { log("BLE servicios: $listing") }
                val ordered = svcs.sortedBy { sv -> val i = UART_SERVICES.indexOf(sv.uuid.toString().lowercase()); if (i >= 0) i else 100 }
                    .filter { sv -> sv.uuid.toString().lowercase().take(8) !in STD_SERVICES }
                var rxC: android.bluetooth.BluetoothGattCharacteristic? = null
                var txC: android.bluetooth.BluetoothGattCharacteristic? = null
                for (sv in ordered) {
                    val n = sv.characteristics.firstOrNull { it.properties and NOTIFY != 0 }
                    val w = sv.characteristics.firstOrNull { it.properties and WRITE != 0 }
                    if (n != null && w != null) { rxC = n; txC = w; break }
                }
                if (rxC == null || txC == null) {
                    main.post { log("⛔ BLE: no encuentro un canal de datos (notificar + escribir). Mándame el Diagnóstico con la lista de servicios de arriba."); g.disconnect() }
                    return
                }
                bleWrite = txC
                txC.writeType = if (txC.properties and android.bluetooth.BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
                    android.bluetooth.BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE else android.bluetooth.BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                g.setCharacteristicNotification(rxC, true)
                val d = rxC.getDescriptor(CCCD)
                val ind = rxC.properties and android.bluetooth.BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0
                main.post { log("BLE: datos por ${rxC.uuid.toString().take(8)} → ${txC.uuid.toString().take(8)} (MTU $bleMtu)") }
                if (d != null) {
                    d.value = if (ind) android.bluetooth.BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else android.bluetooth.BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    if (!g.writeDescriptor(d)) bleReady(g)
                } else bleReady(g)
            }
            override fun onDescriptorWrite(g: android.bluetooth.BluetoothGatt, d: android.bluetooth.BluetoothGattDescriptor, status: Int) { bleReady(g) }
            private val parser = MavParser { m -> main.post { onMessage(m) } }
            @Deprecated("API < 33") override fun onCharacteristicChanged(g: android.bluetooth.BluetoothGatt, c: android.bluetooth.BluetoothGattCharacteristic) {
                val v = c.value ?: return
                rxBytes += v.size; parser.feed(v)
            }
            override fun onCharacteristicWrite(g: android.bluetooth.BluetoothGatt, c: android.bluetooth.BluetoothGattCharacteristic, status: Int) {
                synchronized(bleQueue) { bleBusy = false }; blePump()
            }
        }
        main.post {
            gatt = if (Build.VERSION.SDK_INT >= 23) dev.connectGatt(ctx, false, cb, android.bluetooth.BluetoothDevice.TRANSPORT_LE)
                   else dev.connectGatt(ctx, false, cb)
            // Si en 15 s no hay canal, se da por fallido.
            main.postDelayed({
                if (connecting && !bleUp && gatt != null) {
                    log("⛔ BLE: sin respuesta en 15 s.")
                    try { gatt?.disconnect(); gatt?.close() } catch (_: Throwable) {}
                    gatt = null; connecting = false; telemetry.connection = "desconectado"; changed()
                }
            }, 15_000)
        }
    }

    private fun bleReady(g: android.bluetooth.BluetoothGatt) {
        if (bleUp) return
        bleUp = true
        tx = { b -> synchronized(bleQueue) { var i = 0; val n = maxOf(20, bleMtu - 3)
                while (i < b.size) { bleQueue.add(b.copyOfRange(i, minOf(b.size, i + n))); i += n } }; blePump() }
        main.post { log("BLE listo. Esperando a la controladora (HEARTBEAT)…"); telemetry.connection = "esperando HEARTBEAT"; changed(); startTimers() }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun blePump() {
        val g = gatt ?: return; val c = bleWrite ?: return
        val chunk = synchronized(bleQueue) {
            if (bleBusy || bleQueue.isEmpty()) return
            bleBusy = true; bleQueue.poll()
        } ?: return
        c.value = chunk
        if (!g.writeCharacteristic(c)) {
            // Otra operación GATT en curso: reintentar el mismo trozo en un momento (sin perder bytes del MAVLink).
            synchronized(bleQueue) { bleBusy = false; if (bleQueue.size > 400) bleQueue.clear() else bleQueue.addFirst(chunk) }
            main.postDelayed({ blePump() }, 15)
        }
    }

    private fun connectUsb(choice: ConnectChoice) {
        baud = if (choice == ConnectChoice.ARDUPILOT_USB_115200) 115200 else 57600
        modeName = "ArduPilot USB $baud"
        val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val drivers = prober().findAllDrivers(um)
        if (drivers.isEmpty()) { log("No veo ninguna radio de telemetría por USB. Enchúfala (cable OTG) y vuelve a pulsar Conectar. (El USB de los mandos Skydroid es el vídeo: su telemetría va por Bluetooth.)"); return }
        val drv = drivers.first()
        val dev = drv.device
        log("Radio USB: ${dev.productName ?: "?"} (VID %04X PID %04X), %d baudios".format(dev.vendorId, dev.productId, baud))
        connecting = true; telemetry.connection = "conectando…"; changed()
        if (um.hasPermission(dev)) openPort(um, drv.device) else requestPermission(um, dev)
    }

    private fun prober(): UsbSerialProber {
        // Además de los chips conocidos (CP210x, FTDI, CH34x, PL2303), las controladoras con USB directo (CDC).
        val t = UsbSerialProber.getDefaultProbeTable()
        for ((vid, pid) in listOf(0x2DAE to 0x1016, 0x2DAE to 0x1058, 0x2DAE to 0x1011, 0x1209 to 0x5740, 0x1209 to 0x5741, 0x26AC to 0x0011, 0x3162 to 0x004B))
            t.addProduct(vid, pid, CdcAcmSerialDriver::class.java)
        return UsbSerialProber(t as ProbeTable)
    }

    private val ACTION_PERM = "com.racoonair.mapper.USB_PERMISSION"

    private fun requestPermission(um: UsbManager, dev: UsbDevice) {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                try { ctx.unregisterReceiver(this) } catch (_: Throwable) {}
                if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) openPort(um, dev)
                else { connecting = false; telemetry.connection = "desconectado"; log("Permiso USB denegado."); changed() }
            }
        }
        ctx.registerReceiver(rx, IntentFilter(ACTION_PERM))
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        um.requestPermission(dev, PendingIntent.getBroadcast(ctx, 0, Intent(ACTION_PERM).setPackage(ctx.packageName), flags))
        log("Acepta el permiso USB que pide Android.")
    }

    private fun openPort(um: UsbManager, dev: UsbDevice) {
        try {
            val drv = prober().probeDevice(dev) ?: throw IllegalStateException("dispositivo USB no compatible")
            val conn = um.openDevice(dev) ?: throw IllegalStateException("no se pudo abrir el USB")
            val p = drv.ports.first()
            p.open(conn)
            p.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            try { p.dtr = true; p.rts = true } catch (_: Throwable) {}
            port = p
            tx = { b -> p.write(b, 500) }
            val parser = MavParser { m -> main.post { onMessage(m) } }
            ioMgr = SerialInputOutputManager(p, object : SerialInputOutputManager.Listener {
                override fun onNewData(data: ByteArray) { rxBytes += data.size; parser.feed(data) }
                override fun onRunError(e: Exception) { main.post { lostLink("USB: ${e.message}") } }
            }).also { it.start() }
            log("Puerto abierto. Esperando a la controladora (HEARTBEAT)…")
            telemetry.connection = "esperando HEARTBEAT"; changed()
            startTimers()
        } catch (t: Throwable) {
            connecting = false; telemetry.connection = "desconectado"
            log("ERROR abriendo la radio USB: ${t.message}"); changed()
            closePort()
        }
    }

    /**
     * Enlace sin USB (pruebas en el PC contra ArduPilot SITL por TCP): [write] manda bytes a la controladora;
     * devuelve la función a la que hay que pasar los bytes que llegan.
     */
    fun attachStream(write: (ByteArray) -> Unit): (ByteArray) -> Unit {
        modeName = "ArduPilot (flujo)"
        connecting = true; tx = write
        val parser = MavParser { m -> main.post { onMessage(m) } }
        startTimers()
        return { b -> parser.feed(b) }
    }

    override fun disconnect() {
        stopTimers()
        closePort()
        resetTelemetry()
        isConnected = false; connecting = false; uploading = false
        telemetry.connection = "desconectado"; changed()
        log("Desconectado.")
    }

    private fun closePort() {
        tx = null
        try { btSocket?.close() } catch (_: Throwable) {}
        btSocket = null
        bleUp = false
        try { gatt?.disconnect(); gatt?.close() } catch (_: Throwable) {}
        gatt = null
        try { ioMgr?.stop() } catch (_: Throwable) {}
        ioMgr = null
        try { port?.close() } catch (_: Throwable) {}
        port = null
    }

    private var btRetries = 0
    private fun lostLink(why: String) {
        if (tx == null) return
        log("Enlace perdido: $why")
        val wasBt = btSocket != null || gatt != null
        disconnect()
        if (wasBt && Session.btAddress != null && btRetries < 10) {
            btRetries++
            log("Bluetooth: reconectando (intento $btRetries de 10)…")
            main.postDelayed({ if (!isConnected && !connecting) connectBt() }, 2000)
        }
    }

    private fun send(name: String, f: Map<String, Any>) {
        val w = tx ?: return
        val bytes = try { writer.pack(name, f) } catch (t: Throwable) { log("MAVLink: ${t.message}"); return }
        io.execute { try { w(bytes) } catch (_: Throwable) {} }
    }

    // ---------------------------------------------------------------- latidos y streams

    private val tick = object : Runnable {
        override fun run() {
            if (tx == null) return
            // Nuestro HEARTBEAT (estación de tierra): el piloto automático lo usa para el failsafe de GCS.
            send("HEARTBEAT", mapOf("type" to 6, "autopilot" to 8, "base_mode" to 0, "custom_mode" to 0, "system_status" to 4, "mavlink_version" to 3))
            val now = System.currentTimeMillis()
            if (isConnected && now - lastHb > 5000) {
                isConnected = false; telemetry.connected = false; telemetry.droneLinked = false
                telemetry.connection = "sin señal del dron"; log("⚠ Sin HEARTBEAT del dron desde hace 5 s."); changed()
            }
            if (!isConnected && lastHb == 0L && openedAt > 0 && now - openedAt > 10_000 && !warnedNoHb) {
                warnedNoHb = true
                log(if (rxBytes == 0L) "⚠ El enlace está abierto pero no llega NADA. ¿Dron encendido y enlazado con el mando? ¿La salida MAVLink del mando está activada?"
                    else "⚠ Llegan datos ($rxBytes bytes) pero ningún HEARTBEAT MAVLink: velocidad o protocolo distintos (¿el puerto de la controladora está en MAVLink, SERIALx_PROTOCOL = 2?).")
            }
            prearmMsgs.entries.removeAll { now - it.value > 15_000 }
            main.postDelayed(this, 1000)
        }
    }

    @Volatile private var rxBytes = 0L
    @Volatile private var openedAt = 0L
    private var warnedNoHb = false
    private fun startTimers() { rxBytes = 0; openedAt = System.currentTimeMillis(); warnedNoHb = false; main.removeCallbacks(tick); main.post(tick) }
    private fun stopTimers() { main.removeCallbacks(tick); main.removeCallbacks(uploadTimeout) }

    private fun requestStreams() {
        // Igual que Mission Planner: los grupos clásicos de ArduPilot (SRx_*). 4 Hz posición, 2 Hz el resto.
        for ((id, hz) in listOf(1 to 2, 2 to 2, 3 to 2, 6 to 4, 10 to 4, 11 to 2, 12 to 2))
            send("REQUEST_DATA_STREAM", mapOf("target_system" to tSys, "target_component" to tComp, "req_stream_id" to id, "req_message_rate" to hz, "start_stop" to 1))
        for (p in listOf("TKOFF_THR_MINACC", "TKOFF_THR_DELAY", "RTL_ALT", "RTL_ALTITUDE", "WPNAV_SPEED", "FS_GCS_ENABLE", "FS_LONG_ACTN", "BATT_LOW_VOLT", "AIRSPEED_CRUISE", "TRIM_ARSPD_CM", "RTL_AUTOLAND", "ROLL_LIMIT_DEG", "LIM_ROLL_CD", "Q_ENABLE", "Q_RTL_MODE", "Q_ASSIST_SPEED", "AIRSPEED_MIN", "ARSPD_FBW_MIN", "FW_AIRSPD_TRIM", "FW_AIRSPD_MIN", "FW_R_LIM", "FW_LAUN_DETCN_ON"))
            send("PARAM_REQUEST_READ", mapOf("target_system" to tSys, "target_component" to tComp, "param_id" to p, "param_index" to -1))
        // HOME_POSITION (242) bajo petición.
        command(512, 242.0)
    }

    // ---------------------------------------------------------------- mensajes recibidos

    private fun onMessage(m: MavMsg) {
        if (m.name == "RADIO_STATUS") { onRadio(m); return }       // la radio SiK manda con su propio sysid
        if (m.name == "HEARTBEAT") {
            val ap = m.i("autopilot"); val type = m.i("type")
            if (ap == 8 || type == 6 || type == 18 || type == 26 || type == 27) return  // GCS, cámara, gimbal, radio…
            if (tSys == 0) { tSys = m.sysId; tComp = m.compId }
            if (m.sysId != tSys || m.compId != tComp) return
            lastHb = System.currentTimeMillis()
            val first = !isConnected
            vehicleType = type; autopilot = ap
            val newMode = m.l("custom_mode")
            val newArmed = (m.i("base_mode") and 0x80) != 0
            if (newMode != customMode && customMode >= 0) log("Modo: ${modeName(newMode)}")
            if (newArmed != armed && !first) log(if (newArmed) "ARMADO" else "Desarmado")
            if (armed && !newArmed && !first && isPx4 && modeName(newMode) == "AUTO")
                main.postDelayed({ if (!armed && modeName(customMode) == "AUTO") { setMode("LOITER"); log("En tierra: PX4 pasa a Hold para que no quede la misión lista para despegar.") } }, 1500)
            customMode = newMode; armed = newArmed
            // Un QuadPlane que se anuncia como avión (Q_OPTIONS) se reconoce al llegar Q_ENABLE.
            if (!first) telemetry.droneModel = if (isVtol) 6 else if (isPlane) 5 else 4
            if (first) {
                btRetries = 0
                isConnected = true; connecting = false
                telemetry.connected = true; telemetry.droneLinked = true
                telemetry.droneModel = if (isVtol) 6 else if (isPlane) 5 else 4
                telemetry.productName = if (isPx4) (if (isVtol) "PX4 VTOL" else if (isPlane) "PX4 avión" else "PX4 multirrotor")
                    else (if (isVtol) "ArduPlane VTOL" else if (isPlane) "ArduPlane" else if (isCopter) "ArduCopter" else "ArduPilot (tipo $type)")
                telemetry.connection = "conectado"
                log("Conectado: ${telemetry.productName} · sysid $tSys · modo ${modeName(newMode)}")
                requestStreams()
            }
            updateStates(); changed(); return
        }
        if (m.sysId != tSys) return
        val t = telemetry
        when (m.name) {
            "GLOBAL_POSITION_INT" -> {
                val la = m.d("lat") / 1e7; val lo = m.d("lon") / 1e7
                if (!(la == 0.0 && lo == 0.0)) { t.lat = la; t.lon = lo }
                t.altitude = m.d("relative_alt") / 1000.0
                val hdg = m.i("hdg"); if (hdg != 65535) t.yawDeg = hdg / 100.0
            }
            "VFR_HUD" -> { t.speed = m.d("groundspeed"); t.airspeed = m.d("airspeed"); t.climb = m.d("climb"); if (t.yawDeg.isNaN()) t.yawDeg = m.d("heading") }
            "ATTITUDE" -> { val y = Math.toDegrees(m.d("yaw")); t.yawDeg = (y + 360) % 360; attPitch = Math.toDegrees(m.d("pitch"))
                t.pitchDeg = attPitch; t.rollDeg = Math.toDegrees(m.d("roll")) }
            "RC_CHANNELS" -> {
                // RSSI del receptor (0–254; 255 = no lo da): el del mando Skydroid/FrSky. Sin radio SiK, también calidad.
                val r = m.i("rssi")
                t.rssiPct = if (r in 0..254) Math.round(r * 100.0 / 254).toInt() else -1
                if (t.rssiPct >= 0 && System.currentTimeMillis() - lastRadio > 5000)
                    t.linkQuality = when { t.rssiPct >= 80 -> 5; t.rssiPct >= 60 -> 4; t.rssiPct >= 40 -> 3; t.rssiPct >= 20 -> 2; else -> 1 }
            }
            "MOUNT_STATUS" -> { mountPitch = m.d("pointing_a") / 100.0; mountAt = System.currentTimeMillis() }
            "GPS_RAW_INT" -> {
                gpsFixType = m.i("fix_type")
                t.gpsFix = gpsFixType >= 3
                t.satellites = m.i("satellites_visible").let { if (it == 255) -1 else it }
            }
            "SYS_STATUS" -> onSysStatus(m)
            "BATTERY_STATUS" -> m.i("battery_remaining").takeIf { it in 0..100 }?.let { t.battery = it }
            "HOME_POSITION" -> { t.homeLat = m.d("latitude") / 1e7; t.homeLon = m.d("longitude") / 1e7 }
            "EXTENDED_SYS_STATE" -> landedState = m.i("landed_state")
            "EKF_STATUS_REPORT" -> ekfFlags = m.i("flags")
            "STATUSTEXT" -> onStatusText(m)
            // missionItem = último ítem del plan ALCANZADO (como en Parrot). MISSION_CURRENT da el siguiente; PX4
            // repite MISSION_ITEM_REACHED varias veces por segundo: solo se avanza, nunca se retrocede ni se repite.
            "MISSION_CURRENT" -> {
                val seq = m.i("seq")
                val item = seqToItem.getOrNull(seq - 1) ?: -1
                if (item > t.missionItem && planActive()) { t.missionItem = item; missionItemEvents++ }
            }
            "MISSION_ITEM_REACHED" -> {
                val seq = m.i("seq")
                val item = seqToItem.getOrNull(seq) ?: -1
                if (item > t.missionItem) { t.missionItem = item; missionItemEvents++ }
                if (seq == missionCount - 1 && missionCount > 0 && !lastReachedLogged) { lastReachedLogged = true; log("Misión: último punto alcanzado.") }
            }
            "PARAM_VALUE" -> {
                val id = m.s("param_id")
                val pt = m.i("param_type")
                // PX4 manda los enteros con sus bits dentro del float (no convertidos).
                params[id] = if (isPx4 && pt in 1..6) java.lang.Float.floatToRawIntBits(m.d("param_value").toFloat()).toDouble() else m.d("param_value")
            }
            "COMMAND_ACK" -> onCommandAck(m)
            "MISSION_REQUEST_INT", "MISSION_REQUEST" -> onMissionRequest(m.i("seq"))
            "MISSION_ACK" -> onMissionAck(m.i("type"))
            "WIND" -> {}
            else -> return
        }
        updateStates()
        changed()
    }

    private fun onRadio(m: MavMsg) {
        // SiK: rssi/remrssi en unidades de la radio (≈ dBm = rssi/1,9 − 127); margen = rssi − ruido.
        val loc = m.i("rssi"); val rem = m.i("remrssi")
        val margin = minOf(loc - m.i("noise"), rem - m.i("remnoise"))
        telemetry.rssi = (minOf(loc, rem) / 1.9 - 127).toInt()
        telemetry.linkQuality = when { margin >= 30 -> 5; margin >= 20 -> 4; margin >= 12 -> 3; margin >= 6 -> 2; else -> 1 }
        lastRadio = System.currentTimeMillis()
        changed()
    }

    private val SENSOR_BITS = listOf(
        0x01 to "IMU", 0x02 to "IMU", 0x04 to tr("Magnetómetro"), 0x08 to tr("Barómetro"), 0x20 to "GPS", 0x10000 to "AHRS"
    )

    private fun onSysStatus(m: MavMsg) {
        val t = telemetry
        m.i("battery_remaining").takeIf { it in 0..100 }?.let { t.battery = it }
        val present = m.l("onboard_control_sensors_present"); val enabled = m.l("onboard_control_sensors_enabled")
        val health = m.l("onboard_control_sensors_health")
        t.sensors.clear()
        for ((bit, name) in SENSOR_BITS) if (present and bit.toLong() != 0L && enabled and bit.toLong() != 0L) {
            val ok = health and bit.toLong() != 0L
            t.sensors[name] = (t.sensors[name] ?: true) && ok
        }
        // Bit 28: comprobaciones previas al armado (PreArm) superadas.
        val pre = 0x10000000L
        if (present and pre != 0L) prearmOk = health and pre != 0L
        // ArduPilot marca el compás sin calibrar como sensor no sano; el texto PreArm lo concreta.
        t.magnetoCalibrationRequired = prearmMsgs.keys.any { it.contains("Compass not calibrated", true) || it.contains("Compass offsets", true) }
    }

    private fun onStatusText(m: MavMsg) {
        val txt = m.s("text").trim(); val sev = m.i("severity")
        if (txt.isEmpty()) return
        if (txt.startsWith("PreArm", true) || txt.startsWith("Arm:", true) || txt.startsWith("Preflight Fail", true)) {
            if (prearmMsgs.put(txt, System.currentTimeMillis()) == null) log("⚠ $txt")
            return
        }
        if (txt.startsWith("ArduCopter") || txt.startsWith("ArduPlane")) { telemetry.productName = txt.substringBefore(" (").trim() }
        log((if (sev <= 3) "⛔ " else if (sev == 4) "⚠ " else "") + txt)
    }

    /** Traduce el estado de ArduPilot a los campos que entiende la pantalla de vuelo (los de Parrot). */
    private fun updateStates() {
        val t = telemetry
        val air = armed && when (landedState) { 2, 3, 4 -> true; 1 -> false; else -> t.altitude > 2.0 || t.speed > 3.0 }
        t.flyingStateRaw = when {
            !armed -> 0
            landedState == 3 -> 1
            landedState == 4 -> 4
            air -> 3
            else -> 7                     // armado en tierra: «motores arrancando»
        }
        t.flyingState = when (t.flyingStateRaw) { 0 -> "en tierra"; 1 -> "despegando"; 3 -> "volando"; 4 -> "aterrizando"; else -> "armado en tierra" }
        val mode = modeName(customMode)
        t.navigateHome = when {
            mode == "RTL" || mode == "SMART_RTL" || mode == "AUTO_RTL" -> "en curso"
            t.homeLat != 500.0 -> "disponible"
            else -> "no disponible"
        }
        val auto = mode == "AUTO"
        t.planStateRaw = when {
            auto && armed -> 0
            pausedByApp && armed -> 2
            missionUploaded -> 3
            else -> 1
        }
        if (!armed) pausedByApp = false
        t.planPlaying = t.planStateRaw == 0
        t.planState = when (t.planStateRaw) { 0 -> "EJECUTANDO"; 2 -> "PAUSADO"; 3 -> "CARGADO"; else -> "PARADO" }
        // Comprobaciones para la lista previa al vuelo.
        t.components.clear()
        // PX4 no publica el bit de PreArm en SYS_STATUS: listo si en los últimos 15 s no ha dicho «Preflight Fail».
        (prearmOk ?: if (isPx4) prearmMsgs.isEmpty() else null)?.let { t.components["PreArm"] = it }
        if (ekfFlags >= 0) t.components["EKF"] = (ekfFlags and 0x08) != 0 && (ekfFlags and 0x10) != 0 // pos. horizontal rel. y abs.
        t.components["GPS 3D"] = gpsFixType >= 3
        t.planAvailable = missionUploaded
        t.extraAlerts.clear()
        prearmMsgs.keys.take(3).forEach { t.extraAlerts.add("⚠ $it") }
        if (armed && ekfFlags >= 0 && (ekfFlags and 0x10) == 0) t.extraAlerts.add("⛔ EKF sin posición absoluta")
    }

    private fun planActive() = telemetry.planStateRaw == 0 || telemetry.planStateRaw == 2

    // ---------------------------------------------------------------- modos

    private val COPTER_MODES = mapOf(0L to "STABILIZE", 1L to "ACRO", 2L to "ALT_HOLD", 3L to "AUTO", 4L to "GUIDED", 5L to "LOITER",
        6L to "RTL", 7L to "CIRCLE", 9L to "LAND", 11L to "DRIFT", 13L to "SPORT", 14L to "FLIP", 15L to "AUTOTUNE", 16L to "POSHOLD",
        17L to "BRAKE", 18L to "THROW", 19L to "AVOID_ADSB", 20L to "GUIDED_NOGPS", 21L to "SMART_RTL", 22L to "FLOWHOLD", 23L to "FOLLOW",
        24L to "ZIGZAG", 25L to "SYSTEMID", 26L to "AUTOROTATE", 27L to "AUTO_RTL")
    private val PLANE_MODES = mapOf(0L to "MANUAL", 1L to "CIRCLE", 2L to "STABILIZE", 3L to "TRAINING", 4L to "ACRO", 5L to "FBWA",
        6L to "FBWB", 7L to "CRUISE", 8L to "AUTOTUNE", 10L to "AUTO", 11L to "RTL", 12L to "LOITER", 13L to "TAKEOFF", 14L to "AVOID_ADSB",
        15L to "GUIDED", 17L to "QSTABILIZE", 18L to "QHOVER", 19L to "QLOITER", 20L to "QLAND", 21L to "QRTL", 22L to "QAUTOTUNE", 23L to "QACRO",
        16L to "INICIANDO", 24L to "THERMAL", 25L to "LOITER_ALT_QLAND")

    /** PX4: custom_mode = principal << 16 | secundario << 24. Los nombres siguen los de ArduPilot que usa la app. */
    private val PX4_MAIN = mapOf(1 to "MANUAL", 2 to "ALTCTL", 3 to "POSCTL", 5 to "ACRO", 6 to "OFFBOARD", 7 to "STABILIZED", 8 to "RATTITUDE")
    private val PX4_AUTO = mapOf(1 to "READY", 2 to "TAKEOFF", 3 to "LOITER", 4 to "AUTO", 5 to "RTL", 6 to "LAND", 8 to "FOLLOW", 9 to "PRECLAND", 10 to "VTOL_TAKEOFF")
    private fun px4Mode(m: Long): String {
        val main = ((m shr 16) and 0xFF).toInt(); val sub = ((m shr 24) and 0xFF).toInt()
        return if (main == 4) PX4_AUTO[sub] ?: "AUTO.$sub" else PX4_MAIN[main] ?: "modo $main"
    }
    /** Modos de la app → PX4 (principal, secundario). */
    private fun px4Target(name: String): Pair<Int, Int>? = when (name) {
        "AUTO" -> 4 to 4; "LOITER", "BRAKE", "GUIDED" -> 4 to 3; "RTL", "QRTL" -> 4 to 5; "LAND", "QLAND" -> 4 to 6
        else -> null
    }

    fun modeName(m: Long): String = if (m < 0) "—" else if (isPx4) px4Mode(m) else (if (isPlane) PLANE_MODES[m] else COPTER_MODES[m]) ?: "modo $m"
    private fun modeNumber(name: String): Long? = (if (isPlane) PLANE_MODES else COPTER_MODES).entries.firstOrNull { it.value == name }?.key

    private fun setMode(name: String): Boolean {
        if (isPx4) {
            val (main, sub) = px4Target(name) ?: run { log("Modo $name no existe en PX4."); return false }
            command(176, 1.0, main.toDouble(), sub.toDouble(), onAck = { r -> if (r != 0) log("PX4 no acepta el modo $name (${ACK_TXT.getOrElse(r) { "$r" }}).") })
            return true
        }
        val n = modeNumber(name) ?: run { log("Modo $name no existe en este vehículo."); return false }
        // MAV_CMD_DO_SET_MODE (176): base_mode con «custom mode» habilitado.
        command(176, 1.0, n.toDouble())
        return true
    }

    // ---------------------------------------------------------------- órdenes

    private val pendingAcks = HashMap<Int, (Int) -> Unit>()

    private fun command(cmd: Int, p1: Double = 0.0, p2: Double = 0.0, p3: Double = 0.0, p4: Double = 0.0,
                        p5: Double = 0.0, p6: Double = 0.0, p7: Double = 0.0, onAck: ((Int) -> Unit)? = null) {
        if (onAck != null) pendingAcks[cmd] = onAck
        send("COMMAND_LONG", mapOf("target_system" to tSys, "target_component" to tComp, "command" to cmd, "confirmation" to 0,
            "param1" to p1, "param2" to p2, "param3" to p3, "param4" to p4, "param5" to p5, "param6" to p6, "param7" to p7))
    }

    private val ACK_TXT = arrayOf("aceptada", "temporalmente rechazada", "denegada", "no soportada", "fallida", "en curso", "cancelada")

    private fun onCommandAck(m: MavMsg) {
        val cmd = m.i("command"); val r = m.i("result")
        pendingAcks.remove(cmd)?.invoke(r)
        if (r != 0 && r != 5 && cmd != 512) log("La controladora responde a la orden $cmd: ${ACK_TXT.getOrElse(r) { "resultado $r" }}")
    }

    override fun startMission() {
        if (!isConnected) { log("No conectado."); return }
        if (!missionUploaded) { log("Primero sube el plan al dron."); return }
        if (armed && modeName(customMode) != "AUTO") {
            // En el aire (p. ej. tras una pausa): seguir la misión.
            log("Continuando la misión (AUTO)."); pausedByApp = false; setMode("AUTO"); return
        }
        if (isPx4) startPx4() else if (isVtol) startVtol() else if (isPlane) startPlane() else startCopter()
    }

    /**
     * PX4: modo Misión → armar. Armado en Misión y en tierra, PX4 empieza por el despegue de la misión
     * (vertical en un VTOL); si a los 3 s sigue en tierra se le manda MISSION_START.
     */
    private fun startPx4() {
        log(if (isVtol) "Inicio (PX4): Misión → armar → despegue VERTICAL a %.0f m y transición a avión. Aléjate del aparato.".format(takeoffAlt)
            else "Inicio (PX4): Misión → armar → despegue de la misión. Aléjate del aparato.")
        setMode("AUTO")
        main.postDelayed({
            if (modeName(customMode) != "AUTO") {
                log("⛔ PX4 no entra en Misión (modo ${modeName(customMode)}). Revisa los mensajes de arriba: suele ser la comprobación de la misión o el GPS. No se arma.")
                return@postDelayed
            }
            command(400, 1.0, onAck = { r ->
                if (r != 0) { log("⛔ No se pudo armar (${ACK_TXT.getOrElse(r) { "$r" }}). Revisa los mensajes «Preflight Fail»."); return@command }
                log("Armado en Misión.")
                main.postDelayed({
                    if (armed && landedState != 2 && landedState != 3 && telemetry.altitude < 1.5) {
                        log("Sigue en tierra: MISSION_START.")
                        command(300, 0.0, 0.0)
                    }
                }, 3000)
            })
        }, 1500)
    }

    /**
     * VTOL (QuadPlane, Swan K1): AUTO → armar. La misión empieza por NAV_VTOL_TAKEOFF: sube en vertical hasta
     * la altura de transición y pasa a avión camino del primer punto.
     */
    private fun startVtol() {
        log("Inicio: AUTO → armar → despegue VERTICAL a %.0f m y transición a avión. Aléjate del aparato.".format(takeoffAlt))
        setMode("AUTO")
        main.postDelayed({
            if (modeName(customMode) != "AUTO") { log("⛔ No entra en AUTO. No se arma."); return@postDelayed }
            command(400, 1.0, onAck = { r ->
                if (r != 0) log("⛔ No se pudo armar (${ACK_TXT.getOrElse(r) { "$r" }}). Revisa los mensajes PreArm.")
                else log("Armado en AUTO: despegando en vertical.")
            })
        }, 1200)
    }

    /**
     * Multirrotor: como QGroundControl con ArduCopter. GUIDED → armar → despegue (NAV_TAKEOFF) → AUTO.
     * Así no hace falta AUTO_OPTIONS para armar en AUTO y el dron sube antes de empezar la misión.
     */
    private fun startCopter() {
        val alt = takeoffAlt.coerceIn(3.0, 120.0)
        log("Inicio: GUIDED → armar → despegue a %.0f m → AUTO".format(alt))
        setMode("GUIDED")
        main.postDelayed({
            if (modeName(customMode) != "GUIDED") { log("⛔ No entra en GUIDED (¿sin GPS/EKF?). No se arma."); return@postDelayed }
            command(400, 1.0, onAck = { r ->
                if (r != 0) { log("⛔ No se pudo armar (${ACK_TXT.getOrElse(r) { "$r" }}). Revisa los mensajes PreArm."); return@command }
                main.postDelayed({
                    command(22, p7 = alt, onAck = { r2 ->
                        if (r2 != 0) { log("⛔ Despegue rechazado (${ACK_TXT.getOrElse(r2) { "$r2" }})."); return@command }
                        log("Despegando…")
                        waitForAltitude(alt, System.currentTimeMillis())
                    })
                }, 1500)
            })
        }, 1200)
    }

    private fun waitForAltitude(target: Double, t0: Long) {
        if (!armed) { log("⛔ Se ha desarmado durante el despegue."); return }
        val a = telemetry.altitude
        if ((!a.isNaN() && a >= minOf(target * 0.8, target - 1.0)) || System.currentTimeMillis() - t0 > 40_000) {
            log("Altura alcanzada: empieza la misión (AUTO)."); setMode("AUTO"); return
        }
        main.postDelayed({ waitForAltitude(target, t0) }, 500)
    }

    /**
     * Ala fija (lanzamiento a mano): AUTO → armar. El NAV_TAKEOFF de la misión espera al lanzamiento si
     * TKOFF_THR_MINACC > 0; si es 0, el motor arrancaría a fondo en la mano, así que no se arma.
     */
    private fun startPlane() {
        val minAcc = params["TKOFF_THR_MINACC"]
        if (minAcc == null) { log("Leyendo parámetros del avión… vuelve a pulsar INICIAR en unos segundos."); requestStreams(); return }
        val flying = armed && !telemetry.altitude.isNaN() && telemetry.altitude > 15.0
        if (flying) {
            log("Ya en el aire: AUTO. Se salta el despegue y empieza el plan.")
            setMode("AUTO"); return
        }
        if (wheels) {
            if (minAcc > 0.0) log("⚠ Despegue con ruedas y TKOFF_THR_MINACC = ${minAcc.toInt()}: el motor no arrancará hasta notar un empujón. Para pista ponlo a 0 (Mission Planner).")
            log("Inicio con ruedas: AUTO → armar. El avión debe estar EN LA PISTA, de cara al viento y con espacio por delante: el motor arranca al armar.")
            setMode("AUTO")
            main.postDelayed({
                if (modeName(customMode) != "AUTO") { log("⛔ No entra en AUTO. No se arma."); return@postDelayed }
                command(400, 1.0, onAck = { r ->
                    if (r != 0) log("⛔ No se pudo armar (${ACK_TXT.getOrElse(r) { "$r" }}). Revisa los mensajes PreArm.")
                    else log("Armado en AUTO: carrera de despegue.")
                })
            }, 1200)
            return
        }
        if (minAcc <= 0.0) {
            log("⛔ TKOFF_THR_MINACC = 0: al armar en AUTO el motor arrancaría A FONDO en la mano. Pon TKOFF_THR_MINACC = 15 y TKOFF_THR_DELAY = 2 (Mission Planner) para el lanzamiento a mano.")
            return
        }
        log("Inicio: AUTO → armar. LANZA EL AVIÓN de cara al viento: el motor arranca al detectar el lanzamiento.")
        setMode("AUTO")
        main.postDelayed({
            if (modeName(customMode) != "AUTO") { log("⛔ No entra en AUTO. No se arma."); return@postDelayed }
            command(400, 1.0, onAck = { r ->
                if (r != 0) log("⛔ No se pudo armar (${ACK_TXT.getOrElse(r) { "$r" }}). Revisa los mensajes PreArm.")
                else log("Armado en AUTO: esperando el lanzamiento.")
            })
        }, 1200)
    }

    @Volatile private var pausedByApp = false
    @Volatile private var lastReachedLogged = false

    override fun pauseMission() {
        if (!armed) return
        pausedByApp = true
        setMode(if (isPlane) "LOITER" else "BRAKE"); log("Misión en pausa.")
    }

    override fun resumeMission() { pausedByApp = false; setMode("AUTO"); log("Misión reanudada (AUTO).") }

    override fun stopMission() {
        pausedByApp = false
        if (armed) { setMode("LOITER"); log("Misión detenida: el dron queda en LOITER.") }
    }

    override fun returnHome() { pausedByApp = false; setMode("RTL"); log("Vuelta a casa (RTL).") }
    override fun cancelReturnHome() { setMode("LOITER"); log("Vuelta a casa cancelada: LOITER.") }

    override fun land() {
        if (isVtol) {
            if (missionUploaded && landSeq > 0 && isPx4) {
                // PX4 no admite la orden 224: el mensaje MISSION_SET_CURRENT y modo Misión.
                send("MISSION_SET_CURRENT", mapOf("target_system" to tSys, "target_component" to tComp, "seq" to landSeq))
                setMode("AUTO"); log("Aterrizando: espiral sobre la toma y bajada vertical (PX4).")
                return
            }
            if (missionUploaded && landSeq > 0) {
                // Al final de la misión: espiral de bajada sobre la toma y aterrizaje vertical.
                command(224, landSeq.toDouble(), onAck = { r ->
                    if (r != 0) { log("No acepta saltar al aterrizaje: QRTL (vuelve y aterriza en vertical en la casa)."); setMode("QRTL") }
                    else { setMode("AUTO"); log("Aterrizando: espiral sobre la toma y bajada vertical.") }
                })
            } else { setMode("QRTL"); log("Aterrizando: QRTL (vuelve y aterriza en vertical en la casa).") }
            return
        }
        if (isPlane) {
            if (missionUploaded && landSeq > 0) {
                // Salta al punto de alineación de la misión (MAV_CMD_DO_SET_MISSION_CURRENT) y sigue en AUTO.
                command(224, landSeq.toDouble(), onAck = { r ->
                    if (r != 0) { log("No acepta saltar al aterrizaje: RTL."); setMode("RTL") }
                    else { setMode("AUTO"); log("Aterrizando: secuencia de aterrizaje de la misión.") }
                })
            } else {
                // MAV_CMD_DO_LAND_START: la secuencia de aterrizaje que tenga la misión (planes de Mission Planner).
                command(189, onAck = { r -> if (r != 0) { log("Sin secuencia de aterrizaje en la misión: RTL (círculos sobre la casa)."); setMode("RTL") } else log("Aterrizando (secuencia de la misión).") })
            }
        } else { setMode("LAND"); log("Aterrizando (LAND).") }
    }

    override fun emergency() {
        // Desarmado forzado (21196): CORTA MOTORES aunque esté en el aire.
        command(400, 0.0, 21196.0); log("⛔ DESARMADO FORZADO (motores cortados).")
    }

    override fun setReturnHomeOnDisconnect(on: Boolean) {
        if (isPx4) { log("En PX4 esto son los failsafes de radio y de enlace (NAV_RCL_ACT, NAV_DLL_ACT): configúralos en QGroundControl."); return }
        log("En ArduPilot esto es el failsafe de radio/GCS (FS_THR_ENABLE, FS_GCS_ENABLE${if (isPlane) ", FS_LONG_ACTN" else ""}): configúralo en Mission Planner.")
    }

    override fun cameraCalibration() {
        log("Calibraciones de ArduPilot (brújula, acelerómetros): llegarán en la siguiente versión; mientras, con Mission Planner.")
    }

    // ---------------------------------------------------------------- subida de la misión

    private var mission: List<ArduMission.Item> = emptyList()
    private var seqToItem: List<Int> = emptyList()
    private var missionCount = 0
    private var missionUploaded = false
    private var takeoffAlt = 10.0
    private var landSeq = -1
    private var uploadDone: ((Boolean) -> Unit)? = null
    private var lastReq = 0L
    private var uploadStarted = 0L
    private var countSends = 0

    override fun uploadPlan(plan: FlightPlan, done: (Boolean) -> Unit) {
        if (!isConnected) { log("No conectado."); done(false); return }
        if (uploading) { log("Ya hay una subida en curso."); return }
        if (planActive()) { log("Hay una misión en marcha: no se cambia en vuelo."); done(false); return }
        val home = if (telemetry.homeLat != 500.0) LatLon(telemetry.homeLat, telemetry.homeLon)
                   else if (telemetry.lat != 500.0) LatLon(telemetry.lat, telemetry.lon) else null
        val landStart = (params["RTL_AUTOLAND"] ?: 0.0) > 0.0
        var conv = try { ArduMission.convert(plan, home, isPlane, landStart, isVtol, manualLand) } catch (t: Throwable) { log("⛔ ${t.message}"); done(false); return }
        conv.notes.forEach { log(it) }
        val homeLL = home ?: plan.homePoint?.let { LatLon(it.lat, it.lon) } ?: LatLon(telemetry.lat, telemetry.lon)
        if (isPx4) conv = ArduMission.forPx4(conv, homeLL)
        mission = conv.items; seqToItem = conv.seqToItem; landSeq = conv.landSeq; missionCount = mission.size; takeoffAlt = conv.takeoffAlt
        missionUploaded = false; lastReachedLogged = false
        uploading = true; uploadDone = done; uploadStarted = System.currentTimeMillis(); lastReq = uploadStarted; countSends = 1
        log("Subiendo misión: $missionCount ítems (${if (isPx4) "PX4" else if (isPlane) "ArduPlane" else "ArduCopter"})…")
        sendCount()
        main.postDelayed(uploadTimeout, 1500)
    }

    private fun sendCount() = send("MISSION_COUNT", mapOf("target_system" to tSys, "target_component" to tComp, "count" to missionCount, "mission_type" to 0))

    private val uploadTimeout = object : Runnable {
        override fun run() {
            if (!uploading) return
            val now = System.currentTimeMillis()
            if (now - uploadStarted > 45_000) { finishUpload(false, "la subida no terminó en 45 s"); return }
            // Sin peticiones desde hace un rato: repetir el MISSION_COUNT (la radio puede haber perdido paquetes).
            if (now - lastReq > 2500) {
                if (countSends >= 6) { finishUpload(false, "la controladora no pide los ítems"); return }
                countSends++; lastReq = now; sendCount()
            }
            main.postDelayed(this, 500)
        }
    }

    private fun onMissionRequest(seq: Int) {
        if (!uploading) return
        lastReq = System.currentTimeMillis()
        val it = mission.getOrNull(seq) ?: return
        send("MISSION_ITEM_INT", mapOf("target_system" to tSys, "target_component" to tComp, "seq" to seq, "frame" to it.frame,
            "command" to it.command, "current" to 0, "autocontinue" to 1,
            "param1" to it.p1, "param2" to it.p2, "param3" to it.p3, "param4" to it.p4,
            "x" to it.x, "y" to it.y, "z" to it.z, "mission_type" to 0))
    }

    private val MISSION_RESULTS = arrayOf("aceptada", "error", "frame no soportado", "orden no soportada", "sin espacio", "inválida",
        "parámetro 1", "parámetro 2", "parámetro 3", "parámetro 4", "x/lat", "y/lon", "z/alt", "secuencia", "denegada", "operación cancelada")

    private fun onMissionAck(type: Int) {
        if (!uploading) return
        if (type == 0) finishUpload(true, null) else finishUpload(false, "la controladora rechaza la misión: ${MISSION_RESULTS.getOrElse(type) { "código $type" }}")
    }

    private fun finishUpload(ok: Boolean, err: String?) {
        uploading = false
        main.removeCallbacks(uploadTimeout)
        missionUploaded = ok
        log(if (ok) "Plan subido ✓ (${missionCount} ítems)." else "⛔ ERROR subiendo: $err")
        telemetry.missionItem = -1
        updateStates(); changed()
        val d = uploadDone; uploadDone = null; d?.invoke(ok)
    }

    // ---------------------------------------------------------------- utilidades

    private fun resetTelemetry() {
        val t = telemetry
        t.connected = false; t.droneLinked = false; t.battery = -1; t.gpsFix = false; t.satellites = -1
        t.flyingState = "—"; t.flyingStateRaw = -1; t.altitude = Double.NaN; t.lat = 500.0; t.lon = 500.0
        t.speed = Double.NaN; t.yawDeg = Double.NaN; t.linkQuality = -1; t.rssi = 0; t.homeLat = 500.0; t.homeLon = 500.0
        t.planState = "—"; t.planStateRaw = -1; t.planPlaying = false; t.planError = ""; t.missionItem = -1
        t.magnetoCalibrationRequired = null; t.planAvailable = null; t.components.clear(); t.sensors.clear(); t.extraAlerts.clear()
        t.navigateHome = "—"; t.productName = ""; t.droneModel = 0
        tSys = 0; lastHb = 0L; openedAt = 0L; vehicleType = -1; customMode = -1; armed = false; landedState = 0; gpsFixType = 0; ekfFlags = -1; prearmOk = null
        prearmMsgs.clear(); params.clear(); missionUploaded = false; pausedByApp = false
    }

    private fun changed() { if (Looper.myLooper() == Looper.getMainLooper()) listener.onTelemetry(telemetry) else main.post { listener.onTelemetry(telemetry) } }

    private fun log(msg: String) {
        Crumbs.write("ardupilot: $msg")
        if (Looper.myLooper() == Looper.getMainLooper()) listener.onLog(msg) else main.post { listener.onLog(msg) }
    }

    companion object { const val DEFAULT_URL = "rtsp://127.0.0.1:8554/" }
}
