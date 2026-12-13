package com.racoonair.mapper

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.parrot.arsdk.ardatatransfer.ARDATATRANSFER_ERROR_ENUM
import com.parrot.arsdk.ardatatransfer.ARDataTransferManager
import com.parrot.arsdk.ardatatransfer.ARDataTransferMedia
import com.parrot.arsdk.ardatatransfer.ARDataTransferMediasDownloader
import com.parrot.arsdk.ardatatransfer.ARDataTransferMediasDownloaderCompletionListener
import com.parrot.arsdk.ardatatransfer.ARDataTransferMediasDownloaderProgressListener
import com.parrot.arsdk.arutils.ARUTILS_ERROR_ENUM
import com.parrot.arsdk.arutils.ARUtilsManager
import java.io.File
import java.util.concurrent.Executors

/**
 * Fotos y vídeos de la memoria del dron (como la galería de FreeFlight Pro): lista con miniaturas,
 * descarga a la tablet (y a la Galería, carpeta DCIM/Racoon) y borrado. Mismo SDK que FreeFlight:
 * ARDataTransferMediasDownloader sobre dos conexiones FTP (lista y cola) a «internal_000».
 */
class MediaGallery(private val act: Activity, private val link: DroneLink, private val log: (String) -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val dp = act.resources.displayMetrics.density
    private var ftpList: ARUtilsManager? = null
    private var ftpQueue: ARUtilsManager? = null
    private var dtm: ARDataTransferManager? = null
    private var md: ARDataTransferMediasDownloader? = null
    private var queueThread: Thread? = null
    @Volatile private var closed = false

    private class Row(val media: ARDataTransferMedia, val check: CheckBox, val thumb: ImageView, val info: TextView)
    private val rows = ArrayList<Row>()
    private lateinit var list: LinearLayout
    private lateinit var head: TextView

    /** Carpeta local donde quedan las descargas (además de la Galería). */
    val localDir: File get() = File(act.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: act.filesDir, "dron").apply { mkdirs() }

    fun show() {
        if (!link.isConnected) { log(tr("Conecta primero.")); return }
        val body = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding((14 * dp).toInt(), (6 * dp).toInt(), (14 * dp).toInt(), 0) }
        head = TextView(act).apply { setTextColor(Color.WHITE); textSize = 14f; text = tr("Leyendo la memoria del dron…") }
        body.addView(head)
        val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        fun b(t: String, f: () -> Unit) = android.widget.Button(act).apply { text = t; isAllCaps = false; setOnClickListener { f() } }
        bar.addView(b(tr("Marcar todo")) { val all = rows.all { it.check.isChecked }; rows.forEach { it.check.isChecked = !all } })
        bar.addView(b(tr("⬇ Descargar marcados")) { download(rows.filter { it.check.isChecked }) })
        bar.addView(b(tr("🗑 Borrar marcados")) { delete(rows.filter { it.check.isChecked }) })
        body.addView(bar)
        list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        body.addView(ScrollView(act).apply { addView(list) }, LinearLayout.LayoutParams(-1, (act.resources.displayMetrics.heightPixels * 0.62).toInt()))
        AlertDialog.Builder(act, android.R.style.Theme_Material_Dialog).setTitle(tr("Fotos y vídeos del dron"))
            .setView(body).setPositiveButton(tr("Cerrar"), null)
            .setOnDismissListener { close() }.show()
        io.execute { open() }
    }

    private fun ftp(m: ARUtilsManager): ARUTILS_ERROR_ENUM {
        val mode = link.mode
        val port = if (mode == DroneLink.Mode.SKYCONTROLLER2_WIFI) ARUtilsManager.FTP_GENERIC_SKY else ARUtilsManager.FTP_GENERIC
        return if (mode.usb) {
            val mux = UsbMux.mux ?: return ARUTILS_ERROR_ENUM.ARUTILS_ERROR
            val ref = mux.newMuxRef()
            try { m.initWifiFtp(ref, "drone", port, ARUtilsManager.FTP_ANONYMOUS, "") } finally { ref.release() }
        } else m.initWifiFtp(mode.ip, port, ARUtilsManager.FTP_ANONYMOUS, "")
    }

    private fun ui(f: () -> Unit) { if (!closed) main.post { if (!closed) f() } }

    private fun open() {
        try {
            val l = ARUtilsManager(); val q = ARUtilsManager()
            ftpList = l; ftpQueue = q
            val e1 = ftp(l); val e2 = ftp(q)
            if (e1 != ARUTILS_ERROR_ENUM.ARUTILS_OK || e2 != ARUTILS_ERROR_ENUM.ARUTILS_OK) {
                ui { head.text = trf("No se pudo abrir el FTP del dron (%1\$s / %2\$s).", e1, e2) }; return
            }
            val d = ARDataTransferManager(); dtm = d
            val m = d.arDataTransferMediasDownloader; md = m
            m.createMediasDownloader(l, q, "internal_000", localDir.absolutePath)
            val n = m.getAvailableMediasSync(false)
            val medias = (0 until n).mapNotNull { m.getAvailableMediaAtIndex(it) }.sortedByDescending { it.date ?: "" }
            Crumbs.write("medios: $n en el dron")
            ui { fill(medias) }
            // Arranca la cola de descargas (queda esperando trabajos).
            queueThread = Thread(m.downloaderQueueRunnable, "mediaQueue").apply { start() }
            // Miniaturas, una a una
            for (media in medias) {
                if (closed) break
                val bytes = try { m.getMediaThumbnail(media) } catch (_: Throwable) { null } ?: continue
                val bmp = try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) } catch (_: Throwable) { null } ?: continue
                ui { rows.firstOrNull { it.media.name == media.name }?.thumb?.setImageBitmap(bmp) }
            }
        } catch (t: Throwable) {
            Crumbs.write("medios EXC ${t.javaClass.name}: ${t.message}")
            ui { head.text = trf("Error leyendo la memoria: %1\$s", t.message) }
        }
    }

    private fun sizeTxt(bytes: Float) = if (bytes >= 1e6f) "%.1f MB".format(bytes / 1e6f) else "%.0f kB".format(bytes / 1e3f)
    private fun isVideo(name: String) = name.endsWith(".mp4", true) || name.endsWith(".mov", true)
    private fun localFile(media: ARDataTransferMedia) = File(localDir, media.name)

    private fun fill(medias: List<ARDataTransferMedia>) {
        list.removeAllViews(); rows.clear()
        val total = medias.sumOf { it.size.toDouble() }.toFloat()
        head.text = if (medias.isEmpty()) tr("La memoria del dron está vacía.")
            else trf("%1\$s archivos · %2\$s · se guardan en la Galería (DCIM/Racoon)", medias.size, sizeTxt(total))
        for (media in medias) {
            val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt()) }
            val cb = CheckBox(act)
            val iv = ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(0xFF37474F.toInt()) }
            val tv = TextView(act).apply { setTextColor(Color.WHITE); textSize = 13f; setPadding((10 * dp).toInt(), 0, 0, 0) }
            row.addView(cb); row.addView(iv, LinearLayout.LayoutParams((96 * dp).toInt(), (54 * dp).toInt())); row.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
            row.setOnClickListener { cb.isChecked = !cb.isChecked }
            val r = Row(media, cb, iv, tv); rows.add(r); info(r, null)
            list.addView(row)
        }
    }

    private fun info(r: Row, extra: String?) {
        val m = r.media
        val done = localFile(m).exists()
        r.info.text = "${if (isVideo(m.name)) "🎬" else "📷"} ${m.name}\n${(m.date ?: "").replace('T', ' ').take(19)} · ${sizeTxt(m.size)}" +
            (extra?.let { "\n$it" } ?: if (done) tr("\n✓ en la tablet") else "")
    }

    private fun download(sel: List<Row>) {
        val m = md
        if (m == null || sel.isEmpty()) { log(tr("Marca primero lo que quieres bajar.")); return }
        var pending = sel.size
        head.text = trf("Descargando %1\$s archivos… (el vídeo en directo puede ir a tirones)", sel.size)
        val prog = ARDataTransferMediasDownloaderProgressListener { _, media, p ->
            ui { rows.firstOrNull { it.media.name == media?.name }?.let { info(it, trf("⬇ %1\$s %%", p.toInt())) } }
        }
        val comp = ARDataTransferMediasDownloaderCompletionListener { _, media, err ->
            val ok = err == ARDATATRANSFER_ERROR_ENUM.ARDATATRANSFER_OK
            if (ok && media != null) io.execute { toGallery(media) }
            ui {
                pending--
                rows.firstOrNull { it.media.name == media?.name }?.let { info(it, if (ok) tr("✓ descargado") else trf("✗ error %1\$s", err)) }
                if (pending == 0) { head.text = trf("Descargas terminadas. Carpeta: %1\$s", localDir.absolutePath); log(tr("Descargas del dron terminadas.")) }
            }
        }
        io.execute { for (r in sel) try { m.addMediaToQueue(r.media, prog, null, comp, null) } catch (t: Throwable) { Crumbs.write("cola EXC ${t.message}") } }
    }

    /** Copia lo descargado a la Galería (DCIM/Racoon) para verlo y compartirlo como cualquier foto. */
    private fun toGallery(media: ARDataTransferMedia) {
        val f = File(media.filePath ?: return).takeIf { it.exists() } ?: localFile(media).takeIf { it.exists() } ?: return
        if (Build.VERSION.SDK_INT < 29) return
        try {
            val video = isVideo(f.name)
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                put(MediaStore.MediaColumns.MIME_TYPE, when {
                    video -> "video/mp4"; f.name.endsWith(".dng", true) -> "image/x-adobe-dng"; else -> "image/jpeg" })
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/Racoon")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val coll = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val uri = act.contentResolver.insert(coll, cv) ?: return
            act.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
            act.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (t: Throwable) { Crumbs.write("galería EXC ${t.message}") }
    }

    private fun delete(sel: List<Row>) {
        val m = md
        if (m == null || sel.isEmpty()) { log(tr("Marca primero lo que quieres borrar.")); return }
        AlertDialog.Builder(act).setTitle(tr("Borrar del dron"))
            .setMessage(trf("Se borran %1\$s archivos de la memoria del DRON. Lo que ya esté en la tablet no se toca.", sel.size))
            .setPositiveButton(tr("Borrar")) { _, _ ->
                io.execute {
                    var ok = 0
                    for (r in sel) if (try { m.deleteMedia(r.media) } catch (_: Throwable) { null } == ARDATATRANSFER_ERROR_ENUM.ARDATATRANSFER_OK) {
                        ok++; ui { list.removeView(r.check.parent as android.view.View); rows.remove(r) }
                    }
                    ui { head.text = trf("Borrados %1\$s de %2\$s.", ok, sel.size) }
                }
            }.setNegativeButton(tr("Cancelar"), null).show()
    }

    private fun close() {
        closed = true
        val m = md
        try { m?.cancelGetAvailableMedias() } catch (_: Throwable) {}
        try { m?.cancelQueueThread() } catch (_: Throwable) {}
        io.execute {
            try { queueThread?.join(5000) } catch (_: Throwable) {}
            try { m?.dispose() } catch (_: Throwable) {}
            for (f in listOf(ftpList, ftpQueue)) { try { f?.closeWifiFtp() } catch (_: Throwable) {}; try { f?.dispose() } catch (_: Throwable) {} }
            try { dtm?.dispose() } catch (_: Throwable) {}
            md = null; dtm = null; ftpList = null; ftpQueue = null
        }
        io.shutdown()
    }
}
