package com.racoonair.mapper

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build

/** Fuente de vídeo de [StreamView]: RTSP/UDP o el USB del mando Skydroid. */
interface VideoSource {
    fun start()
    fun stop()
}

/**
 * Vídeo del mando Skydroid T10/T12 (receptor R10/R12) por su USB, sin la app de Skydroid.
 *
 * El mando aparece como puerto serie USB (CDC-ACM, STM32 0483:5740). Protocolo (SDK de Skydroid, T10T12USBSerialPortComm):
 *  - la app pregunta cada vez con FF 02 00 55 00 A5 (A5 = canal de vídeo);
 *  - el mando contesta con un bloque de 512 bytes: FF, longitud (2 bytes, ≤ 508), tipo, datos.
 *    Tipo A5 = trozo del vídeo H.264 tal cual (Annex-B); A3 datos, A7 GPS, A1 depuración.
 * Los trozos se juntan, se separan por códigos de inicio y salen fotogramas completos hacia el decodificador.
 */
class T12Video(private val ctx: Context, private val sink: RtspClient.Sink) : VideoSource {
    @Volatile private var running = false
    private var thread: Thread? = null
    private val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
    @Volatile private var permAsked = 0L

    override fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "t12video").apply { isDaemon = true; start() }
    }

    override fun stop() { running = false; thread?.interrupt(); thread = null }

    /** Puertos serie que admite el SDK de Skydroid para el T10/T12: CDC-ACM (STM32 0483:5740) o Silicon Labs CP210x (10C4:EA60). */
    private fun isCp210x(d: UsbDevice) = d.vendorId == 0x10C4 && d.productId in setOf(0xEA60, 0xEA70, 0xEA71)
    private fun findDevice(): UsbDevice? {
        val all = um.deviceList.values
        return all.firstOrNull { it.vendorId == 0x0483 && it.productId == 0x5740 }
            ?: all.firstOrNull { isCp210x(it) }
            ?: all.firstOrNull { d -> (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_CDC_DATA } &&
                d.vendorId !in setOf(0x1209, 0x26AC, 0x2DAE, 0x3162) }
    }
    private fun usbList() = um.deviceList.values.joinToString { "%04X:%04X%s".format(it.vendorId, it.productId, it.productName?.let { n -> " $n" } ?: "") }.ifEmpty { "ninguno" }

    private fun loop() {
        var lastMsg = ""
        fun say(m: String) { if (m != lastMsg) { lastMsg = m; sink.onStatus(m) } }
        while (running) {
            try {
                val dev = findDevice()
                if (dev == null) {
                    val l = usbList()
                    say(trf("Vídeo T12: no veo el mando por USB (dispositivos USB: %1\$s). Conéctalo por su puerto de datos.", l))
                    Crumbs.write("T12: USB visto: $l"); Thread.sleep(2000); continue
                }
                if (!um.hasPermission(dev)) { askPermission(dev); say(tr("Vídeo T12: acepta el permiso USB en la pantalla…")); Thread.sleep(1500); continue }
                say(trf("Vídeo T12: conectando con %1\$s…", dev.productName ?: "%04X:%04X".format(dev.vendorId, dev.productId)))
                runDevice(dev)
            } catch (_: InterruptedException) { return }
            catch (t: Throwable) {
                if (running) say(trf("Vídeo T12: %1\$s — reintento en 3 s", t.message ?: t.javaClass.simpleName))
                try { Thread.sleep(3000) } catch (_: InterruptedException) { return }
            }
        }
    }

    private fun askPermission(dev: UsbDevice) {
        if (System.currentTimeMillis() - permAsked < 8000) return
        permAsked = System.currentTimeMillis()
        val action = ctx.packageName + ".T12_USB"
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        try {
            val r = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { try { ctx.unregisterReceiver(this) } catch (_: Throwable) {} } }
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, IntentFilter(action), 4 /* RECEIVER_NOT_EXPORTED */) else ctx.registerReceiver(r, IntentFilter(action))
            um.requestPermission(dev, PendingIntent.getBroadcast(ctx, 7, Intent(action).setPackage(ctx.packageName), flags))
        } catch (t: Throwable) { Crumbs.write("T12 permiso: ${t.message}") }
    }

    private fun runDevice(dev: UsbDevice) {
        var ctrl: UsbInterface? = null; var data: UsbInterface? = null
        for (i in 0 until dev.interfaceCount) {
            val f = dev.getInterface(i)
            if (f.interfaceClass == UsbConstants.USB_CLASS_COMM && ctrl == null) ctrl = f
            if (f.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA && data == null) data = f
        }
        val d = data ?: (0 until dev.interfaceCount).map { dev.getInterface(it) }.firstOrNull { f -> (0 until f.endpointCount).count { f.getEndpoint(it).type == UsbConstants.USB_ENDPOINT_XFER_BULK } >= 2 }
            ?: throw IllegalStateException(tr("el mando no ofrece puerto de datos"))
        var epIn: UsbEndpoint? = null; var epOut: UsbEndpoint? = null
        for (i in 0 until d.endpointCount) {
            val e = d.getEndpoint(i)
            if (e.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (e.direction == UsbConstants.USB_DIR_IN) epIn = e else epOut = e
        }
        val inE = epIn ?: throw IllegalStateException("sin entrada"); val outE = epOut ?: throw IllegalStateException("sin salida")
        val conn: UsbDeviceConnection = um.openDevice(dev) ?: throw IllegalStateException(tr("no se pudo abrir el USB"))
        try {
            ctrl?.let { conn.claimInterface(it, true) }
            if (!conn.claimInterface(d, true)) throw IllegalStateException(tr("el USB lo tiene otra app (cierra la de Skydroid)"))
            // CDC: 4 000 000 baudios 8N1 (lo que pone el SDK) y DTR/RTS.
            val ifc = ctrl?.id ?: d.id
            val baud = 4_000_000
            if (isCp210x(dev)) {
                // CP210x: activar, velocidad, 8N1, DTR/RTS (peticiones de fabricante, como el SDK).
                conn.controlTransfer(0x41, 0x00, 0x0001, d.id, null, 0, 1000)
                val b = byteArrayOf((baud and 0xFF).toByte(), (baud shr 8 and 0xFF).toByte(), (baud shr 16 and 0xFF).toByte(), (baud shr 24 and 0xFF).toByte())
                conn.controlTransfer(0x41, 0x1E, 0, d.id, b, 4, 1000)
                conn.controlTransfer(0x41, 0x03, 0x0800, d.id, null, 0, 1000)
                conn.controlTransfer(0x41, 0x07, 0x0303, d.id, null, 0, 1000)
            } else run {
            val lc = byteArrayOf((baud and 0xFF).toByte(), (baud shr 8 and 0xFF).toByte(), (baud shr 16 and 0xFF).toByte(), (baud shr 24 and 0xFF).toByte(), 0, 0, 8)
            conn.controlTransfer(0x21, 0x20, 0, ifc, lc, lc.size, 1000)
            conn.controlTransfer(0x21, 0x22, 0x03, ifc, null, 0, 1000)
            }
            val asm = AnnexB(sink)
            val poll = byteArrayOf(0xFF.toByte(), 0x02, 0x00, 0x55, 0x00, 0xA5.toByte())
            val buf = ByteArray(512); val tmp = ByteArray(512)
            var lastData = System.currentTimeMillis(); var got = false
            sink.onStatus(tr("Vídeo T12: esperando imagen del R12…"))
            while (running) {
                if (conn.bulkTransfer(outE, poll, poll.size, 1000) < 0) throw IllegalStateException(tr("el mando no acepta datos"))
                var n = conn.bulkTransfer(inE, buf, 512, 40)
                if (n in 1..511 || (n == 512 && buf[0] != 0xFF.toByte())) {
                    // Bloque partido en dos lecturas: se completa como hace el SDK.
                    val m = conn.bulkTransfer(inE, tmp, 512 - n.coerceAtLeast(0), 40)
                    if (n > 0 && m > 0 && n + m == 512) { System.arraycopy(tmp, 0, buf, n, m); n = 512 } else n = -1
                }
                if (n == 512 && buf[0] == 0xFF.toByte()) {
                    val len = minOf(((buf[1].toInt() and 0xFF) shl 8) or (buf[2].toInt() and 0xFF), 508)
                    if (buf[3] == 0xA5.toByte() && len > 0) {
                        asm.feed(buf, 4, len); lastData = System.currentTimeMillis()
                        if (!got) { got = true; Crumbs.write("T12: llega vídeo") }
                    }
                } else if (n < 0) Thread.sleep(5)
                if (System.currentTimeMillis() - lastData > 5000) {
                    sink.onStatus(tr("Vídeo T12: el mando no manda imagen (¿cámara conectada al R12 y enlazado?)")); lastData = System.currentTimeMillis()
                }
            }
        } finally {
            try { conn.close() } catch (_: Throwable) {}
        }
    }
}

/**
 * Junta un chorro H.264 Annex-B en fotogramas: SPS/PPS van a [RtspClient.Sink.onConfig]; cada fotograma
 * (los NAL desde un corte con first_mb_in_slice = 0 hasta el siguiente) sale entero por onFrame con 00 00 00 01.
 */
class AnnexB(private val sink: RtspClient.Sink) {
    private var buf = ByteArray(1 shl 20); private var n = 0
    private var sps: ByteArray? = null; private var pps: ByteArray? = null; private var sent = false
    private var au = ByteArray(1 shl 20); private var auLen = 0; private var auKey = false; private var auVcl = false
    private val t0 = System.nanoTime()

    fun feed(src: ByteArray, off: Int, len: Int) {
        if (n + len > buf.size) { if (len > buf.size / 2) { n = 0; return }; n = 0 } // basura sin códigos de inicio: se tira
        System.arraycopy(src, off, buf, n, len); n += len
        // NAL completos: entre dos códigos de inicio.
        var s = startAt(0) ?: return
        while (true) {
            val nx = startAt(s + 3) ?: break
            var end = nx; if (end > s && buf[end - 1] == 0.toByte()) end-- // 00 00 00 01: el 00 de delante es del siguiente
            nal(s + 3, end)
            s = nx
        }
        // Lo que queda (NAL a medias) al principio del búfer.
        System.arraycopy(buf, s, buf, 0, n - s); n -= s
    }

    private fun startAt(from: Int): Int? {
        var i = from
        while (i + 2 < n) {
            if (buf[i] == 0.toByte() && buf[i + 1] == 0.toByte() && buf[i + 2] == 1.toByte()) return i
            i++
        }
        return null
    }

    private fun nal(a: Int, b: Int) {
        if (b <= a) return
        val type = buf[a].toInt() and 0x1F
        when (type) {
            7 -> { sps = buf.copyOfRange(a, b); config(); return }
            8 -> { pps = buf.copyOfRange(a, b); config(); return }
            9 -> return // delimitador de unidad: no hace falta
        }
        val vcl = type == 1 || type == 5
        // Nuevo fotograma: corte con first_mb_in_slice = 0 (primer bit tras la cabecera a 1) o NAL no-VCL tras cortes.
        val firstSlice = vcl && b > a + 1 && (buf[a + 1].toInt() and 0x80) != 0
        if ((firstSlice || (!vcl && auVcl)) && auLen > 0 && auVcl) flush()
        val l = b - a
        if (auLen + 4 + l > au.size) au = au.copyOf(maxOf(au.size * 2, auLen + 4 + l))
        au[auLen] = 0; au[auLen + 1] = 0; au[auLen + 2] = 0; au[auLen + 3] = 1
        System.arraycopy(buf, a, au, auLen + 4, l); auLen += 4 + l
        if (type == 5) auKey = true
        if (vcl) auVcl = true
    }

    private fun config() {
        val s = sps ?: return; val p = pps ?: return
        sink.onConfig(s, p); sent = true
    }

    private fun flush() {
        if (sent) sink.onFrame(au, auLen, auKey, (System.nanoTime() - t0) / 1000 * 90 / 1000)
        auLen = 0; auKey = false; auVcl = false
    }
}
