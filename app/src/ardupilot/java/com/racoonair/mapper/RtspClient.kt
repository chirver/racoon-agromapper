package com.racoonair.mapper

import android.util.Base64
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest

/**
 * Vídeo H.264 por red, como lo recibe QGroundControl:
 *  - «rtsp://…»: cliente RTSP con el RTP intercalado en la misma conexión TCP (funciona también en 127.0.0.1,
 *    p. ej. el servidor RTSP de la app «USB Camera» con el receptor analógico de 5,8 GHz, o cámaras SIYI/Skydroid).
 *  - «udp://:5600»: RTP/H.264 por UDP (puerto por defecto de QGC: OpenIPC, wfb-ng, Herelink…).
 * Entrega unidades de acceso Annex-B (con 00 00 00 01) y avisa de SPS/PPS.
 */
class RtspClient(private val url: String, private val sink: Sink,
                 /** Ata el socket a la red por la que se llega a la cámara (enlace sin internet, p. ej. 192.168.144.x de Skydroid). */
                 private val bind: (Socket, String) -> Unit = { _, _ -> }) : VideoSource {

    interface Sink {
        fun onConfig(sps: ByteArray, pps: ByteArray)
        /** Fotograma completo en Annex-B. [ts90k]: marca de tiempo RTP (90 kHz). */
        fun onFrame(au: ByteArray, len: Int, key: Boolean, ts90k: Long)
        fun onStatus(msg: String)
    }

    @Volatile private var running = false
    private var thread: Thread? = null
    private var socket: Socket? = null
    private var udp: DatagramSocket? = null

    override fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "rtsp").apply { isDaemon = true; start() }
    }

    override fun stop() {
        running = false
        try { socket?.close() } catch (_: Throwable) {}
        try { udp?.close() } catch (_: Throwable) {}
        thread?.interrupt()
        thread = null
    }

    private fun loop() {
        while (running) {
            try {
                if (url.startsWith("udp", true)) runUdp() else runRtsp()
            } catch (t: Throwable) {
                if (running) sink.onStatus(trf("Vídeo: %1\$s — reintento en 3 s", t.message ?: t.javaClass.simpleName))
            }
            try { socket?.close() } catch (_: Throwable) {}
            try { udp?.close() } catch (_: Throwable) {}
            if (running) try { Thread.sleep(3000) } catch (_: InterruptedException) {}
        }
    }

    // ------------------------------------------------------------------ UDP (RTP directo)

    private fun runUdp() {
        val port = Regex(":(\\d+)").find(url.substringAfter("udp://"))?.groupValues?.get(1)?.toInt() ?: 5600
        val s = DatagramSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(port)); soTimeout = 5000; receiveBufferSize = 1 shl 20 }
        udp = s
        sink.onStatus(trf("Vídeo: escuchando RTP/H.264 en UDP %1\$s", port))
        val buf = ByteArray(65536)
        val p = DatagramPacket(buf, buf.size)
        val dep = Depacketizer()
        while (running) {
            try { s.receive(p) } catch (_: java.net.SocketTimeoutException) { sink.onStatus(tr("Vídeo: no llega nada por UDP")); continue }
            dep.rtp(buf, 0, p.length)
        }
    }

    // ------------------------------------------------------------------ RTSP

    private var cseq = 0
    private var session: String? = null
    private var authHeader: ((String, String) -> String)? = null
    private lateinit var out: OutputStream
    private lateinit var inp: InputStream

    private class Resp(val code: Int, val headers: Map<String, String>, val body: String)

    private fun runRtsp() {
        val u = URI(url)
        val host = u.host ?: throw IllegalArgumentException(tr("URL sin servidor"))
        val port = if (u.port > 0) u.port else 554
        val user = u.userInfo?.substringBefore(':'); val pass = u.userInfo?.substringAfter(':', "")
        val base = "rtsp://$host:$port${u.rawPath ?: "/"}" + (u.rawQuery?.let { "?$it" } ?: "")
        sink.onStatus(trf("Vídeo: conectando a %1\$s:%2\$s…", host, port))
        val so = Socket(); bind(so, host); so.connect(InetSocketAddress(host, port), 5000); so.soTimeout = 10000; so.tcpNoDelay = true
        socket = so; out = so.getOutputStream(); inp = BufferedInputStream(so.getInputStream(), 1 shl 16)
        cseq = 0; session = null; authHeader = null

        var r = request("OPTIONS", base)
        if (r.code == 401 && user != null) { setupAuth(r, user, pass ?: ""); r = request("OPTIONS", base) }
        r = request("DESCRIBE", base, mapOf("Accept" to "application/sdp"))
        if (r.code == 401 && user != null && authHeader == null) { setupAuth(r, user, pass ?: ""); r = request("DESCRIBE", base, mapOf("Accept" to "application/sdp")) }
        if (r.code != 200) throw IllegalStateException(trf("DESCRIBE respondió %1\$s", r.code))
        val contentBase = r.headers["content-base"] ?: r.headers["content-location"] ?: (base.trimEnd('/') + "/")
        val sdp = r.body
        // Pista de vídeo: control y parámetros
        val lines = sdp.lines().map { it.trim() }
        var inVideo = false; var control: String? = null; var codec = ""; var sprop: String? = null
        for (l in lines) {
            if (l.startsWith("m=")) inVideo = l.startsWith("m=video")
            else if (inVideo && l.startsWith("a=control:")) control = l.substringAfter("a=control:")
            else if (inVideo && l.startsWith("a=rtpmap:")) codec = l.substringAfter(' ').substringBefore('/').uppercase()
            else if (inVideo && l.startsWith("a=fmtp:")) Regex("sprop-parameter-sets=([^;\\s]+)").find(l)?.let { sprop = it.groupValues[1] }
        }
        if (codec.isNotEmpty() && codec != "H264") throw IllegalStateException(trf("el vídeo es %1\$s; de momento solo H.264", codec))
        sprop?.split(',')?.mapNotNull { try { Base64.decode(it, Base64.DEFAULT) } catch (_: Throwable) { null } }?.let { ps ->
            val sps = ps.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1F) == 7 }
            val pps = ps.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x1F) == 8 }
            if (sps != null && pps != null) sink.onConfig(sps, pps)
        }
        val track = when {
            control == null || control == "*" -> contentBase
            control!!.startsWith("rtsp://", true) -> control!!
            else -> contentBase.trimEnd('/') + "/" + control
        }
        r = request("SETUP", track, mapOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1"))
        if (r.code != 200) throw IllegalStateException(trf("SETUP respondió %1\$s", r.code))
        session = r.headers["session"]?.substringBefore(';')?.trim()
        val timeout = Regex("timeout=(\\d+)").find(r.headers["session"] ?: "")?.groupValues?.get(1)?.toLongOrNull() ?: 60
        r = request("PLAY", contentBase, mapOf("Range" to "npt=0.000-"))
        if (r.code != 200) throw IllegalStateException(trf("PLAY respondió %1\$s", r.code))
        sink.onStatus(tr("Vídeo: recibiendo"))
        so.soTimeout = 8000
        val dep = Depacketizer()
        var lastKeep = System.currentTimeMillis()
        val keepMs = (timeout * 1000 / 2).coerceIn(5000, 30000)
        while (running) {
            val b = inp.read()
            if (b < 0) throw IllegalStateException(tr("el servidor cerró la conexión"))
            if (b == '$'.code) {
                val ch = readN(1)[0].toInt() and 0xFF
                val hdr = readN(2); val len = ((hdr[0].toInt() and 0xFF) shl 8) or (hdr[1].toInt() and 0xFF)
                val pkt = readN(len)
                if (ch == 0) dep.rtp(pkt, 0, len)
            } else {
                // Respuesta RTSP intercalada (a nuestro keep-alive): leer cabeceras y cuerpo, y seguir.
                val sb = StringBuilder().append(b.toChar())
                skipResponse(sb)
            }
            val now = System.currentTimeMillis()
            if (now - lastKeep > keepMs) { lastKeep = now; send("GET_PARAMETER", contentBase, emptyMap()) }
        }
        try { send("TEARDOWN", contentBase, emptyMap()) } catch (_: Throwable) {}
    }

    private fun readN(n: Int): ByteArray {
        val b = ByteArray(n); var o = 0
        while (o < n) { val k = inp.read(b, o, n - o); if (k < 0) throw IllegalStateException(tr("conexión cortada")); o += k }
        return b
    }

    private fun readLine(): String {
        val sb = ByteArrayOutputStream()
        while (true) { val c = inp.read(); if (c < 0) throw IllegalStateException(tr("conexión cortada")); if (c == '\n'.code) break; if (c != '\r'.code) sb.write(c) }
        return sb.toString("UTF-8")
    }

    private fun skipResponse(first: StringBuilder) {
        first.append(readLine())
        var len = 0
        while (true) { val l = readLine(); if (l.isEmpty()) break; if (l.startsWith("Content-Length", true)) len = l.substringAfter(':').trim().toIntOrNull() ?: 0 }
        if (len > 0) readN(len)
    }

    private fun send(method: String, uri: String, extra: Map<String, String>) {
        val sb = StringBuilder("$method $uri RTSP/1.0\r\nCSeq: ${++cseq}\r\nUser-Agent: RacoonAgroMapper\r\n")
        session?.let { sb.append("Session: $it\r\n") }
        authHeader?.let { sb.append("Authorization: ").append(it(method, uri)).append("\r\n") }
        for ((k, v) in extra) sb.append("$k: $v\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray()); out.flush()
    }

    private fun request(method: String, uri: String, extra: Map<String, String> = emptyMap()): Resp {
        send(method, uri, extra)
        // Saltar posibles datos intercalados antes de la respuesta
        var status: String
        while (true) {
            val c = inp.read(); if (c < 0) throw IllegalStateException(tr("el servidor cerró la conexión"))
            if (c == '$'.code) { readN(1); val h = readN(2); readN(((h[0].toInt() and 0xFF) shl 8) or (h[1].toInt() and 0xFF)); continue }
            status = c.toChar() + readLine(); break
        }
        val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        val headers = HashMap<String, String>()
        while (true) { val l = readLine(); if (l.isEmpty()) break; val i = l.indexOf(':'); if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim() }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = if (len > 0) String(readN(len)) else ""
        return Resp(code, headers, body)
    }

    private fun setupAuth(r: Resp, user: String, pass: String) {
        val wa = r.headers["www-authenticate"] ?: return
        if (wa.startsWith("Basic", true)) {
            val tok = Base64.encodeToString("$user:$pass".toByteArray(), Base64.NO_WRAP)
            authHeader = { _, _ -> "Basic $tok" }
        } else {
            val realm = Regex("realm=\"([^\"]*)\"").find(wa)?.groupValues?.get(1) ?: ""
            val nonce = Regex("nonce=\"([^\"]*)\"").find(wa)?.groupValues?.get(1) ?: ""
            fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
            authHeader = { m, uri ->
                val resp = md5(md5("$user:$realm:$pass") + ":$nonce:" + md5("$m:$uri"))
                "Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", response=\"$resp\""
            }
        }
    }

    // ------------------------------------------------------------------ RTP → H.264 (RFC 6184)

    private inner class Depacketizer {
        private val au = ByteArrayOutputStream(1 shl 18)
        private var curTs = -1L
        private var key = false
        private var fuOk = false
        private var sps: ByteArray? = null; private var pps: ByteArray? = null

        fun rtp(b: ByteArray, off: Int, len: Int) {
            if (len < 12) return
            val v = (b[off].toInt() and 0xC0) shr 6; if (v != 2) return
            val cc = b[off].toInt() and 0x0F
            val ext = (b[off].toInt() and 0x10) != 0
            val padding = (b[off].toInt() and 0x20) != 0
            val marker = (b[off + 1].toInt() and 0x80) != 0
            val ts = ((b[off + 4].toLong() and 0xFF) shl 24) or ((b[off + 5].toLong() and 0xFF) shl 16) or ((b[off + 6].toLong() and 0xFF) shl 8) or (b[off + 7].toLong() and 0xFF)
            var p = off + 12 + cc * 4
            var end = off + len
            if (ext && p + 4 <= end) { val xl = ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF); p += 4 + xl * 4 }
            if (padding) end -= b[end - 1].toInt() and 0xFF
            if (p >= end) return
            if (curTs >= 0 && ts != curTs) flush()
            curTs = ts
            val nalType = b[p].toInt() and 0x1F
            when (nalType) {
                in 1..23 -> nal(b, p, end - p)
                24 -> { // STAP-A
                    var q = p + 1
                    while (q + 2 <= end) {
                        val sz = ((b[q].toInt() and 0xFF) shl 8) or (b[q + 1].toInt() and 0xFF); q += 2
                        if (sz <= 0 || q + sz > end) break
                        nal(b, q, sz); q += sz
                    }
                }
                28 -> { // FU-A
                    if (p + 2 > end) return
                    val fh = b[p + 1].toInt() and 0xFF
                    val start = (fh and 0x80) != 0; val stop = (fh and 0x40) != 0
                    val t = fh and 0x1F
                    if (start) {
                        au.write(START); au.write((b[p].toInt() and 0xE0) or t); fuOk = true
                        if (t == 5) key = true
                    }
                    if (fuOk) au.write(b, p + 2, end - p - 2)
                    if (stop) fuOk = false
                }
            }
            if (marker) flush()
        }

        private fun nal(b: ByteArray, p: Int, n: Int) {
            val t = b[p].toInt() and 0x1F
            if (t == 7) sps = b.copyOfRange(p, p + n)
            if (t == 8) { pps = b.copyOfRange(p, p + n); val s = sps; if (s != null) sink.onConfig(s, pps!!) }
            if (t == 5) key = true
            au.write(START); au.write(b, p, n)
        }

        private fun flush() {
            if (au.size() > 0) sink.onFrame(au.toByteArray(), au.size(), key, curTs)
            au.reset(); key = false; fuOk = false
        }
    }

    companion object { private val START = byteArrayOf(0, 0, 0, 1) }
}
