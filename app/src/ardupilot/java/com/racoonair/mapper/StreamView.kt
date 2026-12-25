package com.racoonair.mapper

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.nio.ByteBuffer

/**
 * Vídeo por red para la app de ArduPilot (RTSP / UDP, como QGroundControl), decodificado por hardware en una
 * TextureView: se puede copiar el fotograma (análisis térmico) y grabar el H.264 tal cual llega a un MP4.
 * Botones: 📷 foto con posición, ⏺ grabar, ⚙ fuente de vídeo y cámara.
 */
class StreamView(ctx: Context, private val url: () -> String, private val pos: () -> Triple<Double, Double, Double>?,
                 private val onSettings: () -> Unit, private val log: (String) -> Unit,
                 /** Rellena el HUD con la telemetría (null = sin HUD). */
                 private val hudFill: ((HudView) -> Unit)? = null) : FrameLayout(ctx), RtspClient.Sink {

    private val main = Handler(Looper.getMainLooper())
    private val tex = TextureView(ctx)
    private val status = TextView(ctx).apply { setTextColor(0xFFE0E0E0.toInt()); textSize = 13f; gravity = Gravity.CENTER; setShadowLayer(3f, 0f, 0f, Color.BLACK) }
    private val recBtn: Button
    private var surface: Surface? = null
    private var codec: MediaCodec? = null
    private var sps: ByteArray? = null; private var pps: ByteArray? = null
    private var client: VideoSource? = null
    @Volatile var lastFrameAt = 0L; private set
    private var vw = 0; private var vh = 0
    private val lock = Any()
    private val dp = resources.displayMetrics.density
    val hud = HudView(ctx)

    // Grabación (H.264 tal cual, sin recomprimir)
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var recFile: File? = null
    private var recT0 = -1L
    private var waitKey = true

    init {
        setBackgroundColor(Color.BLACK)
        addView(tex, LayoutParams(-1, -1))
        addView(status, LayoutParams(-1, -1))
        status.text = tr("Vídeo: sin conectar")
        tex.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { surface = Surface(st); synchronized(lock) { openCodec() } }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) { fit() }
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { synchronized(lock) { closeCodec() }; surface?.release(); surface = null; return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        fun b(t: String, f: () -> Unit) = Button(ctx).apply {
            text = t; textSize = 18f; setTextColor(Color.WHITE); isAllCaps = false
            background = GradientDrawable().apply { setColor(0xAA263238.toInt()); cornerRadius = 8 * dp }
            setOnClickListener { f() }
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val lp = LinearLayout.LayoutParams((48 * dp).toInt(), (44 * dp).toInt()).apply { setMargins(0, (4 * dp).toInt(), 0, 0) }
        col.addView(b("📷") { snapshot() }, lp)
        recBtn = b("⏺") { if (muxer == null) startRec() else stopRec() }
        col.addView(recBtn, lp)
        col.addView(b("⚙") { onSettings() }, lp)
        addView(hud, LayoutParams(-1, -1))
        hud.visibility = GONE
        addView(col, LayoutParams(-2, -2, Gravity.END or Gravity.TOP).apply { rightMargin = (6 * dp).toInt(); topMargin = (6 * dp).toInt() })
    }

    // ------------------------------------------------------------------ HUD (como en Racoon FreeFlight)
    private val hudTick = object : Runnable {
        override fun run() {
            val f = hudFill
            if (f != null && hudOn) {
                hud.visibility = VISIBLE
                hud.videoRect.set(videoRect())
                hud.recTime = if (muxer != null && recStart > 0) mmss(System.currentTimeMillis() - recStart) else ""
                try { f(hud) } catch (_: Throwable) {}
                hud.update()
            } else hud.visibility = GONE
            main.postDelayed(this, 250)
        }
    }
    @Volatile var hudOn = true
    private var recStart = 0L
    private fun mmss(ms: Long) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)
    /** Zona de la vista que ocupa la imagen (la casa se dibuja en ella). */
    private fun videoRect(): android.graphics.RectF {
        if (vw <= 0 || vh <= 0 || width == 0) return android.graphics.RectF(0f, 0f, width.toFloat(), height.toFloat())
        val k = Math.min(width.toFloat() / vw, height.toFloat() / vh)
        val w = vw * k; val h = vh * k
        return android.graphics.RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); main.removeCallbacks(hudTick); main.post(hudTick) }
    override fun onDetachedFromWindow() { main.removeCallbacks(hudTick); super.onDetachedFromWindow() }

    /** Red por la que se llega a [host]: la que tenga una dirección en su misma subred. */
    private fun bindTo(so: java.net.Socket, host: String) {
        try {
            val target = java.net.InetAddress.getByName(host) as? java.net.Inet4Address ?: return
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            for (n in cm.allNetworks) {
                val lp = cm.getLinkProperties(n) ?: continue
                for (la in lp.linkAddresses) {
                    val a = la.address as? java.net.Inet4Address ?: continue
                    val pl = la.prefixLength.coerceIn(1, 32)
                    val mask = -1 shl (32 - pl)
                    fun i(x: java.net.Inet4Address) = java.nio.ByteBuffer.wrap(x.address).int
                    if ((i(a) and mask) == (i(target) and mask)) { n.bindSocket(so); return }
                }
            }
        } catch (_: Throwable) {}
    }

    fun start() {
        if (client != null) return
        val u = url()
        client = (if (u.startsWith("t12", true)) T12Video(context, this) else RtspClient(u, this, ::bindTo)).also { it.start() }
    }

    fun stop() {
        client?.stop(); client = null
        stopRec()
        main.post { status.visibility = VISIBLE; status.text = tr("Vídeo: parado") }
    }

    fun restart() { stop(); start() }

    fun alive() = System.currentTimeMillis() - lastFrameAt < 2000

    /** Copia del fotograma que se ve (para el análisis térmico). Hilo principal. */
    fun capture(): Bitmap? = if (!alive() || vw <= 0) null else try { tex.getBitmap(vw.coerceAtMost(960), (vh * vw.coerceAtMost(960) / vw.toFloat()).toInt()) } catch (_: Throwable) { null }

    // ------------------------------------------------------------------ RtspClient.Sink

    private var fails = 0
    override fun onStatus(msg: String) {
        main.post { status.visibility = VISIBLE; status.text = msg }
        val retry = msg.contains("—") || msg.contains("conectando")
        if (!retry) { fails = 0; Crumbs.write(msg) } else if (fails++ % 40 == 0) Crumbs.write(msg)
    }

    override fun onConfig(sps: ByteArray, pps: ByteArray) {
        synchronized(lock) {
            if (this.sps?.contentEquals(sps) == true && this.pps?.contentEquals(pps) == true && codec != null) return
            this.sps = sps; this.pps = pps
            closeCodec(); openCodec()
        }
    }

    override fun onFrame(au: ByteArray, len: Int, key: Boolean, ts90k: Long) {
        synchronized(lock) {
            val c = codec ?: return
            try {
                val i = c.dequeueInputBuffer(20_000)
                if (i >= 0) {
                    val ib = c.getInputBuffer(i)!!; ib.clear()
                    if (len <= ib.capacity()) { ib.put(au, 0, len); c.queueInputBuffer(i, 0, len, ts90k * 1000 / 90, 0) }
                    else c.queueInputBuffer(i, 0, 0, 0, 0)
                }
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val o = c.dequeueOutputBuffer(info, 0)
                    if (o >= 0) { c.releaseOutputBuffer(o, true); markFrame() }
                    else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = c.outputFormat
                        vw = f.getInteger(MediaFormat.KEY_WIDTH); vh = f.getInteger(MediaFormat.KEY_HEIGHT)
                        if (f.containsKey("crop-right")) { vw = f.getInteger("crop-right") - f.getInteger("crop-left") + 1; vh = f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1 }
                        main.post { fit() }
                    } else break
                }
            } catch (t: Throwable) { Crumbs.write("vídeo dec: ${t.javaClass.simpleName} ${t.message}"); closeCodec(); openCodec() }
        }
        writeRec(au, len, key, ts90k)
    }

    private fun markFrame() {
        val first = !alive()
        lastFrameAt = System.currentTimeMillis()
        if (first) main.post { status.visibility = GONE }
    }

    private fun openCodec() {
        val s = surface ?: return; val sp = sps ?: return; val pp = pps ?: return
        try {
            val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720)
            f.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + sp))
            f.setByteBuffer("csd-1", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + pp))
            val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            c.configure(f, s, null, 0); c.start(); codec = c
        } catch (t: Throwable) { onStatus(trf("Vídeo: no se pudo abrir el decodificador (%1\$s)", t.message)) }
    }

    private fun closeCodec() {
        try { codec?.stop() } catch (_: Throwable) {}
        try { codec?.release() } catch (_: Throwable) {}
        codec = null
    }

    /** Encaja el vídeo en la vista sin deformarlo. */
    private fun fit() {
        if (vw <= 0 || vh <= 0 || tex.width == 0) return
        val sx = tex.width.toFloat(); val sy = tex.height.toFloat()
        val k = Math.min(sx / vw, sy / vh)
        val m = Matrix(); m.setScale(vw * k / sx, vh * k / sy, sx / 2, sy / 2)
        tex.setTransform(m)
    }

    // ------------------------------------------------------------------ foto y grabación

    private fun stamp() = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ROOT).format(java.util.Date())

    private fun snapshot() {
        val bmp = try { if (vw > 0) tex.getBitmap(vw, vh) else null } catch (_: Throwable) { null }
        if (bmp == null) { log(tr("Foto: no hay vídeo.")); return }
        Thread {
            try {
                val f = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "racoon_${stamp()}.jpg")
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                pos()?.let { (lat, lon, alt) -> geotag(f, lat, lon, alt) }
                publish(f, "image/jpeg", Environment.DIRECTORY_PICTURES)
                main.post { log(trf("📷 Foto guardada en la Galería (%1\$s)", f.name)) }
            } catch (t: Throwable) { main.post { log(trf("Foto: %1\$s", t.message)) } }
        }.start()
    }

    private fun geotag(f: File, lat: Double, lon: Double, alt: Double) {
        if (lat == 500.0) return
        val e = android.media.ExifInterface(f.absolutePath)
        fun dms(v: Double): String { val a = Math.abs(v); val d = a.toInt(); val m = ((a - d) * 60).toInt(); val s = ((a - d - m / 60.0) * 3600 * 1000).toLong(); return "$d/1,$m/1,$s/1000" }
        e.setAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE, dms(lat)); e.setAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE_REF, if (lat >= 0) "N" else "S")
        e.setAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE, dms(lon)); e.setAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE_REF, if (lon >= 0) "E" else "W")
        if (!alt.isNaN()) { e.setAttribute(android.media.ExifInterface.TAG_GPS_ALTITUDE, "${(Math.abs(alt) * 10).toLong()}/10"); e.setAttribute(android.media.ExifInterface.TAG_GPS_ALTITUDE_REF, if (alt >= 0) "0" else "1") }
        e.saveAttributes()
    }

    /** Copia a la Galería (DCIM/Racoon) para verla y compartirla como cualquier foto o vídeo. */
    private fun publish(f: File, mime: String, kind: String) {
        if (Build.VERSION.SDK_INT < 29) return
        val video = mime.startsWith("video")
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, f.name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/Racoon"); put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val coll = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = context.contentResolver.insert(coll, cv) ?: return
        context.contentResolver.openOutputStream(uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }
        context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    }

    private fun startRec() {
        val sp = sps; val pp = pps
        if (sp == null || pp == null || vw <= 0) { log(tr("Grabar: aún no hay vídeo.")); return }
        synchronized(this) {
            try {
                val f = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "racoon_${stamp()}.mp4")
                val m = MediaMuxer(f.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, vw, vh)
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + sp))
                fmt.setByteBuffer("csd-1", ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1) + pp))
                track = m.addTrack(fmt); m.start()
                muxer = m; recFile = f; recT0 = -1; waitKey = true; recStart = System.currentTimeMillis()
                main.post { recBtn.text = "⏹"; (recBtn.background as? GradientDrawable)?.setColor(0xCCE53935.toInt()) }
                log(tr("⏺ Grabando vídeo…"))
            } catch (t: Throwable) { log(trf("Grabar: %1\$s", t.message)) }
        }
    }

    private fun writeRec(au: ByteArray, len: Int, key: Boolean, ts90k: Long) {
        synchronized(this) {
            val m = muxer ?: return
            if (waitKey && !key) return
            waitKey = false
            if (recT0 < 0) recT0 = ts90k
            var d = ts90k - recT0; if (d < 0) d += 1L shl 32
            val info = MediaCodec.BufferInfo().apply { set(0, len, d * 1000 / 90, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) }
            try { m.writeSampleData(track, ByteBuffer.wrap(au, 0, len), info) } catch (t: Throwable) { Crumbs.write("rec: ${t.message}") }
        }
    }

    private fun stopRec() {
        val f: File?
        synchronized(this) {
            val m = muxer ?: return
            muxer = null; f = recFile; recFile = null
            try { m.stop() } catch (_: Throwable) {}
            try { m.release() } catch (_: Throwable) {}
        }
        main.post { recBtn.text = "⏺"; (recBtn.background as? GradientDrawable)?.setColor(0xAA263238.toInt()) }
        if (f != null) Thread {
            try { publish(f, "video/mp4", Environment.DIRECTORY_MOVIES); main.post { log(trf("⏹ Vídeo guardado en la Galería (%1\$s)", f.name)) } }
            catch (t: Throwable) { main.post { log(trf("Grabar: %1\$s", t.message)) } }
        }.start()
    }
}
