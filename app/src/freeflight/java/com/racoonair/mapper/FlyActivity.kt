package com.racoonair.mapper

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.parrot.arsdk.arcommands.ARCOMMANDS_ARDRONE3_PILOTING_CIRCLE_DIRECTION_ENUM
import com.parrot.arsdk.arcommands.ARCOMMANDS_ARDRONE3_PILOTINGSETTINGS_CIRCLINGDIRECTION_VALUE_ENUM
import com.parrot.arsdk.arcommands.ARCOMMANDS_ARDRONE3_PILOTINGSETTINGS_PITCHMODE_VALUE_ENUM
import com.parrot.arsdk.arcommands.ARCOMMANDS_SKYCONTROLLER_COPILOTING_SETPILOTINGSOURCE_SOURCE_ENUM

/**
 * Racoon FreeFlight: vuelo libre para Bluegrass y Disco (ARSDK3), en lugar de FreeFlight Pro.
 * Vídeo con HUD, despegue/círculo/aterrizaje/casa/emergencia, ajustes de vuelo, calibraciones
 * y prueba de mandos del SkyController 2. Con el SkyController los sticks van directos al dron.
 */
class FlyActivity : Activity(), DroneLink.Listener {

    companion object { private var shared: DroneLink? = null }

    private lateinit var link: DroneLink
    private lateinit var video: VideoView
    private lateinit var hud: HudView
    private lateinit var status: TextView
    private lateinit var alertsTv: TextView
    private lateinit var logTv: TextView
    private lateinit var connectBtn: Button
    private lateinit var takeoffBtn: Button
    private lateinit var circleBtn: Button
    private lateinit var landBtn: Button
    private lateinit var homeBtn: Button
    private lateinit var map: MapView
    private lateinit var mapBox: FrameLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var photoBtn: Button
    private lateinit var recBtn: Button
    private var mapFull = false
    private val track = ArrayList<LatLon>()
    private var flightStart = 0L
    private var lastFlightMs = 0L
    private var pilot: LatLon? = null
    private var flown = 0.0
    private var seenPictures = 0
    private val prefs by lazy { getSharedPreferences("fly", MODE_PRIVATE) }
    private val logLines = ArrayList<String>()
    private val main = Handler(Looper.getMainLooper())
    private var linkedOnce = false
    /** Diálogo abierto que se refresca solo (calibraciones, mandos). */
    private var refresher: (() -> Unit)? = null
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        I18n.init(applicationContext)
        setTheme(android.R.style.Theme_Material_NoActionBar_Fullscreen)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Crumbs.init(applicationContext)
        Net.appContext = applicationContext
        UsbMux.onLog = { onLog(it) }
        UsbMux.onOpened = { onLog(tr("Pulsa Conectar otra vez.")) }
        link = shared ?: DroneLink(applicationContext, this).also { shared = it }
        link.listener = this
        FlyState.changed = {
            if (FlyState.pictureEvents != seenPictures) {
                seenPictures = FlyState.pictureEvents
                onLog(if (FlyState.lastPictureEvent == 0) tr("📷 Foto hecha") else tr("📷 La foto ha fallado (¿tarjeta llena?)"))
            }
            refreshHud(); refresher?.invoke()
        }
        setContentView(buildUi())
        // Las claves de ARSDK se rellenan desde las librerías nativas: cargarlas ANTES de leer FlyState.keys.
        if (!DroneLink.loadLibs()) onLog(tr("ERROR: no se pudieron cargar las librerías ARSDK."))
        else {
            link.extraKeys = FlyState.keys
            link.extraHandler = { k, rows -> FlyState.handle(k, rows) }
            onLog(tr("Enciende el SkyController 2 y el dron, conecta el mando por USB y pulsa Conectar."))
        }
        Crumbs.takeLastCrash()?.let { onLog(tr("⚠ La app se cerró por un fallo la última vez. Menú → Registro → Compartir.")); Crumbs.write("crash previo:\n$it") }
        onTelemetry(link.telemetry)
        main.post(ticker)
        startPilotLocation()
    }

    /** Posición del piloto (móvil) para el mapa. */
    private fun startPilotLocation() {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 7); return
        }
        try {
            val lm = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
            val l = android.location.LocationListener { pilot = LatLon(it.latitude, it.longitude) }
            for (prov in listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)) {
                if (lm.isProviderEnabled(prov)) lm.requestLocationUpdates(prov, 2000L, 2f, l)
                lm.getLastKnownLocation(prov)?.let { if (pilot == null) pilot = LatLon(it.latitude, it.longitude) }
            }
        } catch (_: Throwable) {}
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7 && grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) startPilotLocation()
    }

    // ------------------------------------------------------------------ cámara

    private fun gallery() {
        if (link.telemetry.flyingStateRaw in 1..4)
            confirm(tr("Fotos y vídeos"), tr("El dron está en vuelo: descargar ahora carga el enlace y el vídeo puede ir a tirones. ¿Seguir?")) { MediaGallery(this, link) { onLog(it) }.show() }
        else MediaGallery(this, link) { onLog(it) }.show()
    }

    private fun photo() {
        if (!link.isConnected) { onLog(tr("No conectado.")); return }
        if (FlyState.pictureState == 1) { onLog(tr("La cámara está ocupada; espera un momento.")); return }
        link.send(tr("Foto"), link.featD3()?.sendMediaRecordPictureV2())
    }

    private fun toggleVideo() {
        if (!link.isConnected) { onLog(tr("No conectado.")); return }
        val start = FlyState.videoState != 1
        link.send(if (start) tr("Grabar vídeo") else tr("Parar vídeo"), link.featD3()?.sendMediaRecordVideoV2(
            if (start) com.parrot.arsdk.arcommands.ARCOMMANDS_ARDRONE3_MEDIARECORD_VIDEOV2_RECORD_ENUM.ARCOMMANDS_ARDRONE3_MEDIARECORD_VIDEOV2_RECORD_START
            else com.parrot.arsdk.arcommands.ARCOMMANDS_ARDRONE3_MEDIARECORD_VIDEOV2_RECORD_ENUM.ARCOMMANDS_ARDRONE3_MEDIARECORD_VIDEOV2_RECORD_STOP))
    }

    override fun onDestroy() {
        super.onDestroy()
        if (link.videoSink === video) link.videoSink = null
        refresher = null
        main.removeCallbacks(ticker)
        map.release()
        if (isFinishing) { link.setVideoEnabled(false); link.disconnect() }
    }

    // ------------------------------------------------------------------ interfaz

    private fun btn(text: String, color: Int = 0xCC263238.toInt(), click: (View) -> Unit) = Button(this).apply {
        this.text = text; setTextColor(Color.WHITE); textSize = 15f; isAllCaps = false
        background = GradientDrawable().apply { setColor(color); cornerRadius = 10 * dp }
        setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
        setOnClickListener(click)
    }

    private fun lp(w: Int = ViewGroup.LayoutParams.WRAP_CONTENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(w, h).apply { setMargins((4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt()) }

    private fun buildUi(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        video = VideoView(this)
        root.addView(video, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        hud = HudView(this)
        root.addView(hud, FrameLayout.LayoutParams(-1, -1))

        // Mapa: pequeño abajo a la derecha sobre el vídeo; al tocarlo pasa a pantalla completa (y al revés).
        map = MapView(this)
        mapBox = FrameLayout(this).apply {
            background = GradientDrawable().apply { setColor(Color.BLACK); setStroke((2 * dp).toInt(), 0xCCFFFFFF.toInt()); cornerRadius = 8 * dp }
            setPadding((2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt())
            addView(map, FrameLayout.LayoutParams(-1, -1))
        }
        val swap = View(this).apply { setOnClickListener { setMapFull(!mapFull) } }
        mapBox.addView(swap, FrameLayout.LayoutParams((56 * dp).toInt(), (56 * dp).toInt(), Gravity.TOP or Gravity.END))
        swap.background = GradientDrawable().apply { setColor(0x88000000.toInt()); cornerRadius = 8 * dp }
        val swapTxt = TextView(this).apply { text = "⇱"; textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; isClickable = false }
        mapBox.addView(swapTxt, FrameLayout.LayoutParams((56 * dp).toInt(), (56 * dp).toInt(), Gravity.TOP or Gravity.END))
        root.addView(mapBox, FrameLayout.LayoutParams(1, 1))

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(0x88000000.toInt()) }
        connectBtn = btn(tr("Conectar")) { onConnect() }
        top.addView(connectBtn, lp())
        status = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.MONOSPACE }
        top.addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(btn(tr("☰ Menú")) { menu() }, lp())
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        alertsTv = TextView(this).apply { setTextColor(0xFFFFC107.toInt()); textSize = 16f; typeface = Typeface.DEFAULT_BOLD; setShadowLayer(4f, 0f, 0f, Color.BLACK) }
        root.addView(alertsTv, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = (64 * dp).toInt() })

        logTv = TextView(this).apply { setTextColor(0xFFE0E0E0.toInt()); textSize = 12f; setShadowLayer(3f, 0f, 0f, Color.BLACK); maxLines = 3 }
        root.addView(logTv, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { topMargin = (64 * dp).toInt(); leftMargin = (8 * dp).toInt() })

        // Cámara: foto y vídeo, a la derecha
        val camCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        photoBtn = btn("📷", 0xCC263238.toInt()) { photo() }.apply { textSize = 24f }
        recBtn = btn("⏺", 0xCC263238.toInt()) { toggleVideo() }.apply { textSize = 24f }
        camCol.addView(photoBtn, lp()); camCol.addView(recBtn, lp())
        camCol.addView(btn("🖼", 0xCC263238.toInt()) { gallery() }.apply { textSize = 22f }, lp())
        root.addView(camCol, FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = (6 * dp).toInt() })

        bottomBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setBackgroundColor(0xAA000000.toInt()) }
        takeoffBtn = btn(tr("🛫 Despegar"), 0xCC2E7D32.toInt()) { takeoff() }
        circleBtn = btn(tr("⟳ Círculo"), 0xCC1565C0.toInt()) { circle() }
        landBtn = btn(tr("🛬 Aterrizar"), 0xCC6A1B9A.toInt()) { land() }
        homeBtn = btn(tr("🏠 Casa"), 0xCCEF6C00.toInt()) { home() }
        val emerg = btn(tr("⛔ CORTAR (mantener)"), 0xCCB71C1C.toInt()) { Toast.makeText(this, tr("Mantén pulsado para cortar motores"), Toast.LENGTH_SHORT).show() }
        emerg.setOnLongClickListener { link.emergency(); true }
        for (b in listOf(takeoffBtn, circleBtn, landBtn, homeBtn, emerg)) bottomBar.addView(b, lp())
        root.addView(bottomBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutOverlays() }
        return root
    }

    /** Coloca el mapa (pequeño o completo) y pasa al HUD dónde está el vídeo y cuánto ocupa la barra de abajo. */
    private fun layoutOverlays() {
        val root = mapBox.parent as? View ?: return
        val stripH = (hud.panelH + 26 * dp).toInt()
        val bottom = bottomBar.height
        hud.bottomInset = bottom.toFloat()
        hud.videoRect.set(video.left.toFloat(), video.top.toFloat(), video.right.toFloat(), video.bottom.toFloat())
        val lp = mapBox.layoutParams as FrameLayout.LayoutParams
        val want = if (mapFull) FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = bottom + stripH; topMargin = (52 * dp).toInt() }
                   else FrameLayout.LayoutParams((root.width * 0.26).toInt(), (root.height * 0.30).toInt(), Gravity.TOP or Gravity.END).apply {
                       topMargin = (56 * dp).toInt(); rightMargin = (8 * dp).toInt() }
        if (lp.width != want.width || lp.height != want.height || lp.bottomMargin != want.bottomMargin || lp.topMargin != want.topMargin || lp.gravity != want.gravity) {
            mapBox.post { mapBox.layoutParams = want }
        }
        hud.update()
    }

    private fun setMapFull(full: Boolean) {
        mapFull = full
        video.visibility = if (full) View.INVISIBLE else View.VISIBLE
        layoutOverlays()
        centerMap(force = true)
    }

    private fun centerMap(force: Boolean = false) {
        val t = link.telemetry
        val d = if (t.lat != 500.0) LatLon(t.lat, t.lon) else pilot
        if (d != null && (force || map.zoom < 14)) map.setCenter(d, if (map.zoom < 14) 17.0 else null)
        else if (d != null) {
            // Seguir al dron si se sale del cuarto central
            val p = map.toScreen(d)
            if (p[0] < map.width * 0.25f || p[0] > map.width * 0.75f || p[1] < map.height * 0.25f || p[1] > map.height * 0.75f) map.setCenter(d)
        }
    }

    // ------------------------------------------------------------------ conexión

    private fun onConnect() {
        if (link.isConnected || link.connecting) { link.disconnect(); return }
        val modes = arrayOf(DroneLink.Mode.SKYCONTROLLER2_USB, DroneLink.Mode.DISCO_WIFI, DroneLink.Mode.BLUEGRASS_WIFI, DroneLink.Mode.SKYCONTROLLER2_WIFI)
        AlertDialog.Builder(this).setTitle(tr("Conectar con"))
            .setItems(modes.map { it.label }.toTypedArray()) { _, i ->
                getSharedPreferences("fly", MODE_PRIVATE).edit().putInt("mode", i).apply()
                link.connect(modes[i])
            }.show()
    }

    /** Al enlazar el dron: vídeo, «app en pantalla de pilotaje» y lectura de la configuración del mando. */
    private fun onDroneLinked() {
        link.videoSink = video; link.setVideoEnabled(true)
        link.send(tr("App en pantalla de pilotaje"), link.featCommon()?.sendControllerIsPiloting(1.toByte()))
        requestControllerInfo()
    }

    private fun requestControllerInfo() {
        val sc = link.featSky() ?: return
        try {
            sc.sendGamepadInfosGetGamepadControls()
            sc.sendAxisMappingsGetAvailableAxisMappings(); sc.sendAxisMappingsGetCurrentAxisMappings()
            sc.sendAxisFiltersGetCurrentAxisFilters()
        } catch (t: Throwable) { onLog(trf("Mando: %1\$s", t.message)) }
    }

    // ------------------------------------------------------------------ telemetría

    private val isDisco get() = link.telemetry.droneModel == 2

    override fun onTelemetry(t: DroneLink.Telemetry) {
        val linked = t.connected && (t.droneLinked || !link.throughController)
        if (linked && !linkedOnce) { linkedOnce = true; onDroneLinked() }
        if (!t.connected) { linkedOnce = false; FlyState.reset() }
        trackFlightTime(t.flyingStateRaw)
        connectBtn.text = if (t.connected || link.connecting) tr("Desconectar") else tr("Conectar")
        val model = when (t.droneModel) { 2 -> "Disco"; 1 -> "Bluegrass"; else -> t.productName.ifEmpty { "—" } }
        val src = when (FlyState.pilotingSource) { 0 -> tr(" · sticks: mando"); 1 -> tr(" · sticks: APP"); else -> "" }
        status.text = buildString {
            append(" "); append(if (t.connected) model else tr(t.connection))
            if (t.battery >= 0) append(trf(" · 🔋%1\$s%%", t.battery))
            if (t.controllerBattery >= 0) append(trf(" · 🎮%1\$s%%", t.controllerBattery))
            append(trf(" · GPS %1\$s", if (t.satellites >= 0) "${t.satellites}${if (t.gpsFix) "✓" else "✗"}" else "—"))
            if (t.linkQuality > 0) append(trf(" · señal %1\$s/5", t.linkQuality))
            append(" · "); append(t.flyingState); append(src)
        }
        val al = ArrayList(t.alerts())
        if (FlyState.pilotingSource == 1) al.add(0, tr("⛔ Los sticks del mando NO mandan (control en la app) · Menú → Prueba de mandos"))
        if (t.magnetoCalibrationRequired == true) al.add(tr("⚠ Brújula del dron sin calibrar"))
        if (t.pitotState == 3) al.add(tr("⚠ Pitot sin calibrar"))
        alertsTv.text = al.joinToString("\n")
        circleBtn.visibility = if (isDisco) View.VISIBLE else View.GONE
        homeBtn.text = if (t.navigateHome == "en curso") tr("✋ Cancelar casa") else tr("🏠 Casa")
        takeoffBtn.text = if (isDisco && (t.flyingStateRaw == 6 || t.flyingStateRaw == 7)) tr("✋ Cancelar despegue") else tr("🛫 Despegar")
        landBtn.text = if (isDisco && t.flyingStateRaw == 4) tr("↗ Abortar aterrizaje") else tr("🛬 Aterrizar")
        refreshHud()
    }

    private fun refreshHud() {
        val t = link.telemetry
        hud.roll = FlyState.roll; hud.pitch = FlyState.pitch
        hud.heading = if (!FlyState.yaw.isNaN()) FlyState.yaw else t.yawDeg
        hud.alt = t.altitude; hud.gs = t.speed; hud.air = FlyState.airspeed; hud.vs = FlyState.vspeed
        hud.fixedWing = isDisco
        hud.home = if (t.lat != 500.0 && t.homeLat != 500.0) FlightPlan.haversine(t.lat, t.lon, t.homeLat, t.homeLon) else Double.NaN
        hud.droneLat = t.lat; hud.droneLon = t.lon
        if (prefs.getBoolean("ar_home", true)) { hud.homeLat = t.homeLat; hud.homeLon = t.homeLon } else hud.homeLat = 500.0
        hud.camTilt = FlyState.camTilt; hud.camPan = FlyState.camPan
        hud.stabMode = FlyState.flags["stab"] ?: 0
        hud.hfov = prefs.getFloat("hfov", 80f).toDouble()
        hud.battery = t.battery; hud.sats = t.satellites; hud.rssi = t.rssi; hud.linkQ = t.linkQuality; hud.flown = flown
        hud.flightTime = mmss(if (flightStart > 0) System.currentTimeMillis() - flightStart else lastFlightMs)
        hud.recTime = if (FlyState.videoState == 1 && FlyState.videoSince > 0) mmss(System.currentTimeMillis() - FlyState.videoSince) else ""
        recBtn.text = if (FlyState.videoState == 1) "⏹" else "⏺"
        (recBtn.background as? GradientDrawable)?.setColor(if (FlyState.videoState == 1) 0xCCE53935.toInt() else 0xCC263238.toInt())
        hud.update()
        // Mapa
        if (t.lat != 500.0) {
            val d = LatLon(t.lat, t.lon)
            map.drone = d; map.droneYaw = hud.heading.takeIf { !it.isNaN() }
            if (t.flyingStateRaw in 1..4 && (track.isEmpty() || FlightPlan.haversine(track.last().lat, track.last().lon, d.lat, d.lon) > 3.0)) {
                if (track.isNotEmpty()) flown += FlightPlan.haversine(track.last().lat, track.last().lon, d.lat, d.lon)
                track.add(d); if (track.size > 5000) track.removeAt(0); map.track = track.toList()
            }
        }
        map.home = if (t.homeLat != 500.0) LatLon(t.homeLat, t.homeLon) else null
        map.phone = pilot
        centerMap()
    }

    private fun mmss(ms: Long): String = if (ms <= 0) "" else "%d:%02d".format(ms / 60000, (ms / 1000) % 60)

    /** Tiempo de vuelo: desde que despega hasta que vuelve a estar en tierra. */
    private var lastFlying = -1
    private fun trackFlightTime(st: Int) {
        val flying = st in 1..4
        if (flying && flightStart == 0L) { flightStart = System.currentTimeMillis(); track.clear(); flown = 0.0; hud.altHist.clear(); hud.spdHist.clear() }
        if (!flying && st >= 0 && flightStart > 0L) { lastFlightMs = System.currentTimeMillis() - flightStart; flightStart = 0L }
        lastFlying = st
    }

    private val ticker = object : Runnable { override fun run() {
        // Historias de 2 minutos para las gráficas del panel
        val t = link.telemetry
        if (t.connected) {
            hud.altHist.add(t.altitude); hud.spdHist.add(t.speed * 3.6)
            if (hud.altHist.size > 120) hud.altHist.removeAt(0); if (hud.spdHist.size > 120) hud.spdHist.removeAt(0)
        }
        refreshHud(); main.postDelayed(this, 1000) } }

    override fun onLog(msg: String) {
        val line = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date()) + "  " + msg
        logLines.add(line); if (logLines.size > 500) logLines.removeAt(0)
        Crumbs.write("log: $msg")
        logTv.text = logLines.takeLast(4).joinToString("\n")
        refresher?.invoke()
    }

    // ------------------------------------------------------------------ mandos de vuelo

    private fun confirm(title: String, msg: String, ok: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg)
            .setPositiveButton(tr("Sí")) { _, _ -> ok() }.setNegativeButton(tr("No"), null).show()
    }

    private fun takeoff() {
        if (!link.isConnected) { onLog(tr("No conectado.")); return }
        val st = link.telemetry.flyingStateRaw
        if (isDisco && (st == 6 || st == 7)) { // esperando lanzamiento / motor arrancando → cancelar (como FreeFlight)
            link.send(tr("Cancelar despegue"), link.featD3()?.sendPilotingUserTakeOff(0.toByte())); return
        }
        if (isDisco) confirm(tr("Despegar"), tr("La Disco arrancará el motor y esperará a que la lances. Lánzala con fuerza, de cara al viento y con las alas niveladas.")) {
            // FreeFlight Pro: la Disco entra en despegue con UserTakeOff(1), no con TakeOff.
            link.send(tr("Despegue (lanzamiento a mano)"), link.featD3()?.sendPilotingUserTakeOff(1.toByte()))
        } else confirm(tr("Despegar"), tr("El dron despegará y quedará en estacionario a 1 m.")) {
            link.send(tr("Despegar"), link.featD3()?.sendPilotingTakeOff())
        }
    }

    private fun circle() = link.send(tr("Círculo"), link.featD3()?.sendPilotingCircle(ARCOMMANDS_ARDRONE3_PILOTING_CIRCLE_DIRECTION_ENUM.ARCOMMANDS_ARDRONE3_PILOTING_CIRCLE_DIRECTION_DEFAULT))

    private fun land() {
        if (isDisco && link.telemetry.flyingStateRaw == 4) { // aterrizando → abortar: FreeFlight manda TakeOff
            link.send(tr("Abortar aterrizaje"), link.featD3()?.sendPilotingTakeOff()); return
        }
        val msg = if (isDisco) tr("La Disco hará su aproximación y aterrizará cerca del punto de casa. Deja libre la zona.") else tr("El dron aterrizará donde está.")
        confirm(tr("Aterrizar"), msg) { link.land() }
    }

    private fun home() {
        if (link.telemetry.navigateHome == "en curso") link.cancelReturnHome() else link.returnHome()
    }

    // ------------------------------------------------------------------ menú

    private fun menu() {
        val items = arrayOf(tr("Fotos y vídeos del dron"), tr("Ajustes de vuelo"), tr("Calibraciones"), tr("Prueba de mandos"), tr("Registro y diagnóstico"))
        AlertDialog.Builder(this).setItems(items) { _, i ->
            when (i) { 0 -> gallery(); 1 -> settings(); 2 -> calibrations(); 3 -> sticks(); 4 -> logDialog() }
        }.show()
    }

    private fun section(parent: LinearLayout, title: String) = parent.addView(TextView(this).apply {
        text = title; textSize = 17f; typeface = Typeface.DEFAULT_BOLD; setTextColor(0xFF4FC3F7.toInt()); setPadding(0, (14 * dp).toInt(), 0, (4 * dp).toInt())
    })

    private fun note(parent: LinearLayout, s: String) = TextView(this).apply { text = s; textSize = 14f; setTextColor(Color.WHITE) }.also { parent.addView(it) }

    private fun scrollDialog(title: String, body: LinearLayout, onClose: () -> Unit = {}): AlertDialog {
        body.setPadding((18 * dp).toInt(), (6 * dp).toInt(), (18 * dp).toInt(), (6 * dp).toInt())
        return AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog).setTitle(title)
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton(tr("Cerrar"), null)
            .setOnDismissListener { refresher = null; onClose() }
            .show()
    }

    // ---------------------------------------------------------------- ajustes

    private class NumSetting(val key: String, val label: String, val unit: String, val send: (DroneLink, Double) -> Unit)

    private val numSettings = listOf(
        NumSetting("maxAlt", tr("Altura máxima"), "m") { l, v -> l.send(tr("Altura máxima"), l.featD3()?.sendPilotingSettingsMaxAltitude(v.toFloat())) },
        NumSetting("minAlt", tr("Altura mínima"), "m") { l, v -> l.send(tr("Altura mínima"), l.featD3()?.sendPilotingSettingsMinAltitude(v.toFloat())) },
        NumSetting("maxDist", tr("Distancia máxima (geocerca)"), "m") { l, v -> l.send(tr("Distancia máxima"), l.featD3()?.sendPilotingSettingsMaxDistance(v.toFloat())) },
        NumSetting("circAlt", tr("Altura del círculo"), "m") { l, v -> l.send(tr("Altura del círculo"), l.featD3()?.sendPilotingSettingsCirclingAltitude(v.toInt().toShort())) },
        NumSetting("circRad", tr("Radio del círculo"), "m") { l, v -> l.send(tr("Radio del círculo"), l.featD3()?.sendPilotingSettingsCirclingRadius(v.toInt().toShort())) },
        NumSetting("rthAlt", tr("Altura mínima de vuelta a casa"), "m") { l, v -> l.send(tr("Altura de vuelta a casa"), l.featD3()?.sendGPSSettingsReturnHomeMinAltitude(v.toFloat())) },
        NumSetting("rthDelay", tr("Espera antes de volver a casa al perder enlace"), "s") { l, v -> l.send(tr("Espera de vuelta a casa"), l.featD3()?.sendGPSSettingsReturnHomeDelay(v.toInt().toShort())) },
        NumSetting("maxTilt", tr("Inclinación máxima"), "°") { l, v -> l.send(tr("Inclinación máxima"), l.featD3()?.sendPilotingSettingsMaxTilt(v.toFloat())) },
        NumSetting("maxVz", tr("Velocidad vertical máxima"), "m/s") { l, v -> l.send(tr("Velocidad vertical máxima"), l.featD3()?.sendSpeedSettingsMaxVerticalSpeed(v.toFloat())) },
        NumSetting("maxYaw", tr("Velocidad de giro máxima"), "°/s") { l, v -> l.send(tr("Velocidad de giro máxima"), l.featD3()?.sendSpeedSettingsMaxRotationSpeed(v.toFloat())) }
    )

    private fun settings() {
        if (!link.isConnected) { onLog(tr("Conecta primero: los ajustes se leen del dron.")); return }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val shown = numSettings.filter { FlyState.ranges.containsKey(it.key) }
        if (shown.isEmpty() && FlyState.flags.isEmpty()) note(body, tr("El dron aún no ha enviado sus ajustes. Espera unos segundos con el dron enlazado y vuelve a abrir."))
        if (shown.isNotEmpty()) section(body, tr("Límites"))
        for (s in shown) {
            val r = FlyState.ranges[s.key]!!
            val fine = r.max - r.min <= 20.0
            val scale = if (fine) 10.0 else 1.0
            val lbl = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f }
            fun show(v: Double) { lbl.text = "${s.label}: ${if (fine) "%.1f".format(v) else "%.0f".format(v)} ${s.unit}  (${"%.0f".format(r.min)}–${"%.0f".format(r.max)})" }
            show(r.cur)
            val bar = SeekBar(this).apply {
                max = ((r.max - r.min) * scale).toInt().coerceAtLeast(1)
                progress = ((r.cur - r.min) * scale).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar?, p: Int, fromUser: Boolean) { show(r.min + p / scale) }
                    override fun onStartTrackingTouch(b: SeekBar?) {}
                    override fun onStopTrackingTouch(b: SeekBar?) { s.send(link, r.min + (b?.progress ?: 0) / scale) }
                })
            }
            body.addView(lbl); body.addView(bar)
        }
        if (FlyState.flags.isNotEmpty()) section(body, tr("Opciones"))
        FlyState.flags["geofence"]?.let { v -> body.addView(toggle(tr("Geocerca activa (no pasar de la distancia máxima)"), v == 1) { on ->
            link.send(tr("Geocerca"), link.featD3()?.sendPilotingSettingsNoFlyOverMaxDistance((if (on) 1 else 0).toByte())) }) }
        FlyState.flags["rthOnLoss"]?.let { v -> body.addView(toggle(tr("Volver a casa si se pierde el enlace durante un plan"), v == 1) { on ->
            link.setReturnHomeOnDisconnect(on) }) }
        FlyState.flags["circDir"]?.let { v -> body.addView(toggle(tr("Círculo en sentido antihorario (izquierda)"), v == 1) { on ->
            link.send(tr("Sentido del círculo"), link.featD3()?.sendPilotingSettingsCirclingDirection(
                if (on) ARCOMMANDS_ARDRONE3_PILOTINGSETTINGS_CIRCLINGDIRECTION_VALUE_ENUM.ARCOMMANDS_ARDRONE3_PILOTINGSETTINGS_CIRCLINGDIRECTION_VALUE_CCW
                else ARCOMMANDS_ARDRONE3_PILOTINGSETTINGS_CIRCLINGDIRECTION_VALUE_ENUM.ARCOMMANDS_ARDRONE3_PILOTINGSETTINGS_CIRCLINGDIRECTION_VALUE_CW)) }) }
        FlyState.flags["pitchMode"]?.let { v -> body.addView(toggle(tr("Profundidad invertida (stick atrás = morro abajo)"), v == 1) { on ->
            link.send(tr("Modo de profundidad"), link.featD3()?.sendPilotingSettingsPitchMode(
                if (on) ARCOMMANDS_ARDRONE3_PILOTINGSETTINGS_PITCHMODE_VALUE_ENUM.ARCOMMANDS_ARDRONE3_PILOTINGSETTINGS_PITCHMODE_VALUE_INVERTED
                else ARCOMMANDS_ARDRONE3_PILOTINGSETTINGS_PITCHMODE_VALUE_ENUM.ARCOMMANDS_ARDRONE3_PILOTINGSETTINGS_PITCHMODE_VALUE_NORMAL)) }) }
        FlyState.flags["banked"]?.let { v -> body.addView(toggle(tr("Giros coordinados (banked turn)"), v == 1) { on ->
            link.send(tr("Giros coordinados"), link.featD3()?.sendPilotingSettingsBankedTurn((if (on) 1 else 0).toByte())) }) }
        section(body, tr("Cámara"))
        FlyState.ranges["expo"]?.let { r ->
            val lbl = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f }
            fun show(v: Double) { lbl.text = trf("Exposición: %1\$s EV", "%+.1f".format(v)) }
            show(r.cur)
            body.addView(lbl)
            body.addView(SeekBar(this).apply {
                max = ((r.max - r.min) * 10).toInt().coerceAtLeast(1); progress = ((r.cur - r.min) * 10).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar?, p: Int, u: Boolean) { show(r.min + p / 10.0) }
                    override fun onStartTrackingTouch(b: SeekBar?) {}
                    override fun onStopTrackingTouch(b: SeekBar?) { link.send(tr("Exposición"), link.featD3()?.sendPictureSettingsExpositionSelection((r.min + (b?.progress ?: 0) / 10.0).toFloat())) }
                })
            })
        }
        body.addView(choice(tr("Balance de blancos"), listOf(tr("Automático"), tr("Tungsteno"), tr("Día soleado"), tr("Nublado"), tr("Fluorescente")), FlyState.flags["wb"]) { i ->
            link.send(tr("Balance de blancos"), link.featD3()?.sendPictureSettingsAutoWhiteBalanceSelection(
                com.parrot.arsdk.arcommands.ARCOMMANDS_ARDRONE3_PICTURESETTINGS_AUTOWHITEBALANCESELECTION_TYPE_ENUM.getFromValue(i))) })
        body.addView(choice(tr("Formato de foto"), listOf("RAW (DNG)", "JPEG", tr("Captura (snapshot)"), tr("JPEG ojo de pez")), FlyState.flags["picFmt"]) { i ->
            link.send(tr("Formato de foto"), link.featD3()?.sendPictureSettingsPictureFormatSelection(
                com.parrot.arsdk.arcommands.ARCOMMANDS_ARDRONE3_PICTURESETTINGS_PICTUREFORMATSELECTION_TYPE_ENUM.getFromValue(i))) })
        body.addView(choice(tr("Resolución de vídeo"), listOf(tr("Graba 1080p · directo 480p"), tr("Graba 720p · directo 720p")), FlyState.flags["vres"]) { i ->
            link.send(tr("Resolución de vídeo"), link.featD3()?.sendPictureSettingsVideoResolutions(
                com.parrot.arsdk.arcommands.ARCOMMANDS_ARDRONE3_PICTURESETTINGS_VIDEORESOLUTIONS_TYPE_ENUM.getFromValue(i))) })
        body.addView(choice(tr("Fotogramas por segundo"), listOf("24", "25", "30"), FlyState.flags["fps"]) { i ->
            link.send(tr("Fotogramas por segundo"), link.featD3()?.sendPictureSettingsVideoFramerate(
                com.parrot.arsdk.arcommands.ARCOMMANDS_ARDRONE3_PICTURESETTINGS_VIDEOFRAMERATE_FRAMERATE_ENUM.getFromValue(i))) })
        FlyState.flags["autorec"]?.let { v -> body.addView(toggle(tr("Grabar vídeo automáticamente al despegar"), v == 1) { on ->
            link.send(tr("Grabación automática"), link.featD3()?.sendPictureSettingsVideoAutorecordSelection((if (on) 1 else 0).toByte(), 0.toByte())) }) }

        section(body, tr("Punto de casa en el vídeo"))
        body.addView(toggle(tr("Mostrar la casa (o una flecha hacia ella) sobre el vídeo"), prefs.getBoolean("ar_home", true)) { on -> prefs.edit().putBoolean("ar_home", on).apply() })
        val fovTv = TextView(this).apply { setTextColor(Color.WHITE); textSize = 14f }
        fun showFov(v: Int) { fovTv.text = trf("Campo de visión del vídeo: %1\$s° (ajústalo hasta que la H caiga justo sobre casa)", v) }
        val fov0 = prefs.getFloat("hfov", 80f).toInt(); showFov(fov0)
        body.addView(fovTv)
        body.addView(SeekBar(this).apply {
            max = 80; progress = fov0 - 40
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, p: Int, u: Boolean) { showFov(p + 40); prefs.edit().putFloat("hfov", (p + 40).toFloat()).apply() }
                override fun onStartTrackingTouch(b: SeekBar?) {}
                override fun onStopTrackingTouch(b: SeekBar?) {}
            })
        })
        note(body, tr("\nCada cambio se manda al soltar el control; el registro muestra «✓» si el dron lo acepta."))
        scrollDialog(tr("Ajustes de vuelo"), body)
    }

    /** Selector de opción; [current] es el valor que dio el dron (null = no lo ha dicho). */
    private fun choice(label: String, options: List<String>, current: Int?, pick: (Int) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(TextView(this@FlyActivity).apply { text = label; setTextColor(Color.WHITE); textSize = 14f }, LinearLayout.LayoutParams(0, -2, 1f))
        val sp = android.widget.Spinner(this@FlyActivity)
        sp.adapter = android.widget.ArrayAdapter(this@FlyActivity, android.R.layout.simple_spinner_dropdown_item, options)
        if (current != null && current in options.indices) sp.setSelection(current, false)
        var first = true
        sp.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, i: Int, id: Long) { if (first) { first = false; return }; pick(i) }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        addView(sp)
    }

    private fun toggle(label: String, on: Boolean, change: (Boolean) -> Unit) = android.widget.Switch(this).apply {
        text = label; isChecked = on; setTextColor(Color.WHITE); textSize = 14f
        setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
        setOnCheckedChangeListener { _, c -> change(c) }
    }

    // ---------------------------------------------------------------- calibraciones

    private fun calibrations() {
        if (!link.isConnected) { onLog(tr("Conecta primero.")); return }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val t = link.telemetry

        section(body, tr("Brújula del dron"))
        val magTv = note(body, "")
        note(body, tr("Con el dron en el aire libre, lejos de metales y coches. Gira el dron sobre el eje que te pida (X: alabeo, Y: cabeceo, Z: guiñada) hasta que salga ✓ en los tres."))
        body.addView(LinearLayout(this).apply {
            addView(btn(tr("Empezar")) { link.send(tr("Calibrar brújula del dron"), link.featCommon()?.sendCalibrationMagnetoCalibration(1.toByte())) }, lp())
            addView(btn(tr("Cancelar")) { link.send(tr("Cancelar calibración de brújula"), link.featCommon()?.sendCalibrationMagnetoCalibration(0.toByte())) }, lp())
        })

        var pitotTv: TextView? = null
        if (isDisco || t.pitotState >= 0) {
            section(body, tr("Pitot (velocidad del aire, Disco)"))
            pitotTv = note(body, "")
            note(body, tr("Disco en el suelo, a resguardo del viento y sin tocar el tubo del pitot."))
            body.addView(btn(tr("Calibrar pitot")) { link.send(tr("Calibrar pitot"), link.featCommon()?.sendCalibrationPitotCalibration(1.toByte())) }, lp())
        }
        if (!isDisco) {
            section(body, tr("Nivel horizontal (multirrotor)"))
            note(body, tr("Dron en el suelo, sobre una superficie plana y nivelada."))
            body.addView(btn(tr("Nivelar (flat trim)")) { link.send(tr("Nivelar"), link.featD3()?.sendPilotingFlatTrim()) }, lp())
        }

        var scTv: TextView? = null
        if (link.throughController) {
            section(body, tr("Brújula del SkyController 2"))
            scTv = note(body, "")
            note(body, tr("Gira el mando despacio sobre sus tres ejes, lejos de metales, hasta que diga calibrado."))
            body.addView(LinearLayout(this).apply {
                addView(btn(tr("Empezar")) {
                    link.featSky()?.sendCalibrationEnableMagnetoCalibrationQualityUpdates(1.toByte())
                    link.send(tr("Calibrar brújula del mando"), link.featSky()?.sendCalibrationStartCalibration()) }, lp())
                addView(btn(tr("Cancelar")) { link.send(tr("Cancelar calibración del mando"), link.featSky()?.sendCalibrationAbortCalibration()) }, lp())
            })
            section(body, tr("Sticks del SkyController 2"))
            note(body, tr("El protocolo del SkyController 2 no permite calibrar el recorrido de los sticks desde una app; eso solo lo hacía FreeFlight con un procedimiento interno. Lo que sí se puede es restaurar el mapeo y las curvas de los sticks de fábrica (Menú → Prueba de mandos)."))
        }

        fun ok(b: Boolean) = if (b) "✓" else "·"
        refresher = {
            val tt = link.telemetry
            val axis = arrayOf("X", "Y", "Z", tr("ninguno")).getOrElse(FlyState.magAxis) { "—" }
            magTv.text = buildString {
                append(when (tt.magnetoCalibrationRequired) { true -> tr("Estado: REQUIERE CALIBRACIÓN"); false -> tr("Estado: calibrada"); null -> tr("Estado: sin dato") })
                if (FlyState.magStarted) append(trf("\nCalibrando… gira sobre el eje %1\$s", axis))
                append("\nX ${ok(FlyState.magX)}   Y ${ok(FlyState.magY)}   Z ${ok(FlyState.magZ)}")
                if (FlyState.magFailed) append(tr("\n✗ La calibración ha fallado: repítela"))
            }
            pitotTv?.text = tr("Estado: ") + arrayOf(tr("calibrado"), tr("preparado, esperando"), tr("calibrando…"), tr("REQUIERE CALIBRACIÓN")).getOrElse(tt.pitotState) { tr("sin dato") } +
                if (tt.pitotError) tr(" · último intento con error") else ""
            scTv?.text = tr("Estado: ") + arrayOf(tr("sin calibrar"), tr("calibrando X"), tr("calibrando Y"), tr("calibrando Z"), tr("calibrado")).getOrElse(FlyState.scMagState) {
                arrayOf(tr("poco fiable"), tr("evaluando"), tr("calibrado")).getOrElse(FlyState.scMagStatus) { tr("sin dato") } } +
                if (FlyState.scMagQuality[0] >= 0) "  ·  X ${FlyState.scMagQuality[0]} Y ${FlyState.scMagQuality[1]} Z ${FlyState.scMagQuality[2]}" else ""
        }
        refresher?.invoke()
        scrollDialog(tr("Calibraciones"), body)
    }

    // ---------------------------------------------------------------- prueba de mandos

    private fun sticks() {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        section(body, tr("Quién pilota"))
        val srcTv = note(body, "")
        body.addView(btn(tr("Dar el control a los sticks del mando"), 0xCC2E7D32.toInt()) {
            link.send(tr("Control a los sticks"), link.featSky()?.sendCoPilotingSetPilotingSource(
                ARCOMMANDS_SKYCONTROLLER_COPILOTING_SETPILOTINGSOURCE_SOURCE_ENUM.ARCOMMANDS_SKYCONTROLLER_COPILOTING_SETPILOTINGSOURCE_SOURCE_SKYCONTROLLER)) }, lp())

        section(body, tr("Actitud del dron en directo"))
        val attTv = note(body, "")
        note(body, tr("En tierra puedes inclinar el dron con la mano: el alabeo debe seguirte hacia los dos lados. En vuelo, al mover el stick a la izquierda el alabeo tiene que ir a la izquierda (◀)."))

        section(body, tr("Configuración de sticks para este dron (SkyController 2)"))
        val mapTv = note(body, "").apply { typeface = Typeface.MONOSPACE; textSize = 12f }
        body.addView(btn(tr("Restaurar sticks de fábrica para este dron"), 0xCCEF6C00.toInt()) {
            val p = FlyState.activeProduct
            if (p < 0) { onLog(tr("El mando aún no ha dicho qué dron tiene activo.")); return@btn }
            confirm(tr("Restaurar sticks"), trf("Se devuelven a fábrica las funciones, curvas e inversiones de los sticks para %1\$s. Hazlo en tierra.", FlyState.productName(p))) {
                link.send(tr("Sticks de fábrica"), link.featMapper()?.sendResetMapping(p.toShort()))
                link.send(tr("Mapeo de ejes de fábrica"), link.featSky()?.sendAxisMappingsDefaultAxisMapping())
                link.send(tr("Curvas de ejes de fábrica"), link.featSky()?.sendAxisFiltersDefaultAxisFilters())
                main.postDelayed({ requestControllerInfo() }, 1500)
            }
        }, lp())

        section(body, tr("Sticks en directo (solo en tierra)"))
        note(body, tr("Mientras está activo, los sticks NO mueven el dron: sus valores llegan a la app. Al cerrar esta ventana se devuelven al dron."))
        val liveTv = note(body, "").apply { typeface = Typeface.MONOSPACE; textSize = 13f }
        body.addView(btn(tr("Ver sticks en directo")) {
            val st = link.telemetry.flyingStateRaw
            if (st > 0 && st != 5) { onLog(tr("Solo con el dron en tierra.")); return@btn }
            FlyState.axisLive.fill(Int.MIN_VALUE)
            link.send(tr("Leer sticks"), link.featMapper()?.sendGrab(0, 0x1F)); grabbing = true
        }, lp())

        section(body, tr("Prueba en tierra de los elevones (sin hélice girando)"))
        note(body, tr("1. Enciende la Disco y el mando; espera a que enlacen.\n2. Stick derecho a la IZQUIERDA: el elevón izquierdo sube y el derecho baja.\n3. Stick a la DERECHA: al revés.\n4. Stick atrás: los dos suben. Adelante: los dos bajan.\n5. Si uno no se mueve, va a tirones, zumba o tiene juego: servo, varilla o bisagra."))

        if (!link.throughController) note(body, tr("\nAhora estás por WiFi directa: sin SkyController no hay sticks que revisar."))
        requestControllerInfo()
        refresher = {
            srcTv.text = when (FlyState.pilotingSource) {
                0 -> tr("✓ Los sticks del SkyController mandan sobre el dron.")
                1 -> tr("⛔ El control lo tiene la APP: los sticks del mando NO hacen nada. Pulsa el botón de abajo.")
                else -> if (link.throughController) tr("Sin dato todavía del mando.") else tr("Sin SkyController.")
            }
            attTv.text = if (FlyState.roll.isNaN()) tr("Sin datos de actitud (¿dron enlazado?)") else
                trf("Alabeo %1\$s %2\$s°    Cabeceo %3\$s°", if (FlyState.roll < 0) "◀" else "▶", "%.0f".format(Math.abs(FlyState.roll)), "%.0f".format(FlyState.pitch))
            mapTv.text = buildString {
                val p = FlyState.activeProduct
                append(trf("Dron activo en el mando: %1\$s\n", FlyState.productName(p)))
                val maps = FlyState.mapItems.values.filter { it.product == p && it.action in 16..19 }.sortedBy { it.action }
                if (maps.isEmpty()) append(tr("(el mando aún no ha enviado sus funciones)\n"))
                for (mi in maps) {
                    append(FlyState.actionName(mi.action).padEnd(16)).append(" ← ").append(FlyState.sc2Axis(mi.axis))
                    FlyState.expoItems.values.firstOrNull { it.product == p && it.axis == mi.axis }?.let { append(" · ").append(FlyState.expoName(it.expo)) }
                    if (FlyState.invItems.values.any { it.product == p && it.axis == mi.axis && it.inverted }) append(tr(" · ⚠ INVERTIDO"))
                    append("\n")
                }
                if (FlyState.axisMappings.isNotEmpty() || FlyState.axisFilters.isNotEmpty()) {
                    append(tr("\nConfiguración antigua (SkyController 1):\n"))
                    for (id in (FlyState.axisMappings.keys + FlyState.axisFilters.keys).toSortedSet())
                        append("  ${FlyState.axisName(id)}: ${FlyState.axisMappings[id] ?: "—"} · ${FlyState.axisFilters[id] ?: "—"}\n")
                }
            }
            liveTv.text = if (!grabbing) tr("(desactivado)") else (0..4).joinToString("\n") { i ->
                val v = FlyState.axisLive[i]
                FlyState.sc2Axis(i).padEnd(14) + if (v == Int.MIN_VALUE) "  —" else "%4d ".format(v) + bar(v)
            }
        }
        refresher?.invoke()
        scrollDialog(tr("Prueba de mandos"), body) { releaseGrab() }
    }

    private var grabbing = false

    /** Devuelve los sticks al dron (deja de capturarlos). */
    private fun releaseGrab() {
        if (!grabbing) return
        grabbing = false
        link.send(tr("Sticks devueltos al dron"), link.featMapper()?.sendGrab(0, 0))
    }

    /** Barra −100…100 con el centro marcado: «◀◀◀◀|» o «|▶▶▶». */
    private fun bar(v: Int): String {
        val n = (Math.abs(v) / 10).coerceIn(0, 10)
        return if (v < 0) " ".repeat(10 - n) + "◀".repeat(n) + "|" + " ".repeat(10) else " ".repeat(10) + "|" + "▶".repeat(n)
    }

    override fun onPause() { super.onPause(); releaseGrab() }

    // ---------------------------------------------------------------- registro

    private fun logDialog() {
        val txt = buildString {
            append("Racoon FreeFlight ").append(packageManager.getPackageInfo(packageName, 0).versionName)
            append(" · ").append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL)
            append(" · Android ").append(android.os.Build.VERSION.RELEASE).append("\n")
            append(trf("Modo: %1\$s  Estado: %2\$s  Dron: %3\$s\n", link.modeName, link.telemetry.connection, link.telemetry.extension))
            append(trf("Pilotaje: %1\$s · ejes %2\$s · curvas %3\$s\n", FlyState.pilotingSource, FlyState.axisMappings, FlyState.axisFilters))
            append("Mapper: producto ${FlyState.productName(FlyState.activeProduct)}\n")
            for (mi in FlyState.mapItems.values) append("  map p=0x%04x acción %d eje %d\n".format(mi.product, mi.action, mi.axis))
            for (e in FlyState.expoItems.values) append("  expo p=0x%04x eje %d expo %d\n".format(e.product, e.axis, e.expo))
            for (iv in FlyState.invItems.values) append("  inv p=0x%04x eje %d %s\n".format(iv.product, iv.axis, iv.inverted))
            append(tr("\n== Registro ==\n")); append(logLines.joinToString("\n"))
            append(tr("\n\n== Rastro ==\n")); append(Crumbs.tail(200))
        }
        val tv = TextView(this).apply { text = txt; textSize = 11f; typeface = Typeface.MONOSPACE; setTextIsSelectable(true); setPadding(20, 10, 20, 10) }
        AlertDialog.Builder(this).setTitle(tr("Registro y diagnóstico")).setView(ScrollView(this).apply { addView(tv) })
            .setNegativeButton(tr("Cerrar"), null)
            .setPositiveButton(tr("Compartir")) { _, _ ->
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Racoon FreeFlight diagnóstico")
                    .putExtra(Intent.EXTRA_TEXT, txt), tr("Compartir")))
            }.show()
    }
}
