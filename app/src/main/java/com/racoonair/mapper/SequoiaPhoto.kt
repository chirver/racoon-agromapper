package com.racoonair.mapper

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Lee las fotos originales de la Sequoia (TIFF de 16 bits, una banda por fichero) y calcula un NDVI de orientación.
 * Radiometría: nota de Parrot SEQ-AN-01, I = f²·(p/V − B)/(A·ε·γ + C), con A, B, C y el viñeteo V de los metadatos.
 * Sin dependencias de Android: se prueba en el PC con fotos reales.
 */
object SequoiaPhoto {
    class Meta(
        val width: Int, val height: Int, val dataOffset: Int, val order: ByteOrder,
        val exposure: Double, val fNumber: Double, val iso: Double,
        val lat: Double?, val lon: Double?, val xmp: String
    ) {
        fun attr(k: String): String? = Regex("Camera:$k=\"([^\"]*)\"").find(xmp)?.groupValues?.get(1)
        fun list(k: String): List<Double> = Regex("<Camera:$k>(.*?)</Camera:$k>", RegexOption.DOT_MATCHES_ALL).find(xmp)
            ?.groupValues?.get(1)?.let { Regex("<rdf:li>(.*?)</rdf:li>", RegexOption.DOT_MATCHES_ALL).find(it)?.groupValues?.get(1) ?: it }
            ?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() } ?: emptyList()
        /** Foto del panel de calibración: no es del campo. */
        val isCalibration get() = (attr("CalibrationPicture")?.toIntOrNull() ?: 0) != 0
    }

    /** Metadatos de un TIFF, o de un JPEG aunque solo se tenga su principio. Null si no se entiende. */
    fun meta(b: ByteArray): Meta? = try {
        if (b.size > 4 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()) {
            val i = find(b, "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)); if (i < 0) null else tiff(b, i + 6)
        } else tiff(b, 0)
    } catch (_: Throwable) { null }

    private fun find(b: ByteArray, p: ByteArray): Int {
        for (i in 0..minOf(b.size - p.size, 65536)) { var k = 0; while (k < p.size && b[i + k] == p[k]) k++; if (k == p.size) return i }
        return -1
    }

    private fun tiff(b: ByteArray, base: Int): Meta? {
        val ord = if (b[base] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val bb = ByteBuffer.wrap(b).order(ord)
        if (bb.getShort(base + 2).toInt() != 42) return null
        fun u16(o: Int) = bb.getShort(o).toInt() and 0xFFFF
        fun u32(o: Int) = bb.getInt(o).toLong() and 0xFFFFFFFFL
        class Tag(val type: Int, val cnt: Int, val off: Int) {
            fun n(i: Int = 0): Double? = try { when (type) {
                1, 7 -> (b[off + i].toInt() and 0xFF).toDouble(); 3 -> u16(off + 2 * i).toDouble(); 4, 13 -> u32(off + 4 * i).toDouble()
                5 -> { val d = u32(off + 8 * i + 4); if (d == 0L) null else u32(off + 8 * i).toDouble() / d }
                10 -> { val d = bb.getInt(off + 8 * i + 4); if (d == 0) null else bb.getInt(off + 8 * i).toDouble() / d }
                else -> null } } catch (_: IndexOutOfBoundsException) { null }
            fun s() = try { String(b, off, cnt, Charsets.ISO_8859_1).trimEnd('\u0000') } catch (_: IndexOutOfBoundsException) { "" }
        }
        fun ifd(o: Int): Map<Int, Tag> {
            val m = HashMap<Int, Tag>()
            if (o < 0 || o + 2 > b.size) return m
            for (k in 0 until u16(o)) {
                val e = o + 2 + 12 * k; if (e + 12 > b.size) break
                val type = u16(e + 2); val cnt = u32(e + 4).toInt()
                val sz = when (type) { 1, 2, 6, 7 -> 1; 3, 8 -> 2; 5, 10, 12 -> 8; else -> 4 }
                m[u16(e)] = Tag(type, cnt, if (sz.toLong() * cnt <= 4) e + 8 else base + u32(e + 8).toInt())
            }
            return m
        }
        val i0 = ifd(base + u32(base + 4).toInt())
        val ex = i0[34665]?.n()?.let { ifd(base + it.toInt()) } ?: emptyMap()
        val gps = i0[34853]?.n()?.let { ifd(base + it.toInt()) } ?: emptyMap()
        fun deg(v: Int, r: Int): Double? {
            val t = gps[v] ?: return null; val d = t.n(0) ?: return null
            val x = d + (t.n(1) ?: 0.0) / 60 + (t.n(2) ?: 0.0) / 3600
            return if (gps[r]?.s()?.uppercase()?.firstOrNull() in listOf('S', 'W')) -x else x
        }
        val ok = gps[9]?.s()?.startsWith("V") != true   // «V» = sin posición válida
        val la = if (ok) deg(2, 1) else null; val lo = if (ok) deg(4, 3) else null
        val good = la != null && lo != null && (abs(la) > 1e-6 || abs(lo) > 1e-6) && abs(la) <= 90 && abs(lo) <= 180
        return Meta(i0[256]?.n()?.toInt() ?: 0, i0[257]?.n()?.toInt() ?: 0, base + (i0[273]?.n()?.toInt() ?: 0), ord,
            ex[33434]?.n() ?: 0.0, ex[33437]?.n() ?: 2.2, ex[34855]?.n() ?: 0.0,
            if (good) la else null, if (good) lo else null, i0[700]?.s() ?: "")
    }

    class Img(val w: Int, val h: Int, val v: FloatArray)

    /** Banda reducida [bin]×[bin] y pasada a irradiancia. NaN donde está quemada. */
    fun irradiance(b: ByteArray, m: Meta, bin: Int = 8): Img {
        require(m.width > 0 && m.dataOffset > 0 && m.dataOffset + m.width.toLong() * m.height * 2 <= b.size) { "foto incompleta" }
        val sb = ByteBuffer.wrap(b).order(m.order)
        val w = m.width / bin; val h = m.height / bin; val out = FloatArray(w * h)
        val s = m.list("SensorModel"); val nm = m.list("VignettingPolynomial2DName"); val co = m.list("VignettingPolynomial2D")
        val model = s.size >= 3 && m.exposure > 0 && m.iso > 0
        val vig = co.isNotEmpty() && nm.size == co.size * 2
        val k = if (model) m.fNumber * m.fNumber / (s[0] * m.exposure * m.iso + s[2]) else 1.0
        val black = if (model) s[1] else 0.0
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0L; var burnt = 0
            for (j in 0 until bin) { var o = m.dataOffset + ((y * bin + j) * m.width + x * bin) * 2
                for (i in 0 until bin) { val p = sb.getShort(o).toInt() and 0xFFFF; if (p >= 65500) burnt++; sum += p; o += 2 } }
            var p = sum.toDouble() / (bin * bin)
            if (vig) {
                val nx = (x + .5) / w; val ny = (y + .5) / h; var f = 0.0
                for (c in co.indices) f += co[c] * nx.pow(nm[2 * c].toInt()) * ny.pow(nm[2 * c + 1].toInt())
                if (f > 0.05) p /= f
            }
            out[y * w + x] = if (burnt * 4 > bin * bin) Float.NaN else ((p - black) * k).toFloat()
        }
        return Img(w, h, out)
    }

    /** Desplazamiento (dx, dy) que mejor encaja [b] sobre [a]: las cuatro cámaras no miran exactamente al mismo sitio. */
    fun shift(a: Img, b: Img, r: Int = 5): Pair<Int, Int> {
        fun edges(m: Img) = FloatArray(m.w * m.h).also { o ->
            for (y in 1 until m.h - 1) for (x in 1 until m.w - 1) { val i = y * m.w + x
                val c = m.v[i]; val g = hypot(m.v[i + 1] - m.v[i - 1], m.v[i + m.w] - m.v[i - m.w]) / (abs(c) + 1e-6f); o[i] = if (g.isNaN()) 0f else minOf(g, 2f) } }
        val ea = edges(a); val eb = edges(b); var best = Pair(0, 0); var bs = -1.0
        for (dy in -r..r) for (dx in -r..r) {
            var n = 0; var sa = 0.0; var sb = 0.0; var aa = 0.0; var bb = 0.0; var ab = 0.0
            for (y in r + 1 until a.h - r - 1) for (x in r + 1 until a.w - r - 1) {
                val p = ea[y * a.w + x].toDouble(); val q = eb[(y + dy) * a.w + x + dx].toDouble()
                n++; sa += p; sb += q; aa += p * p; bb += q * q; ab += p * q }
            val den = sqrt((aa - sa * sa / n) * (bb - sb * sb / n)); val c = if (den > 0) (ab - sa * sb / n) / den else 0.0
            if (c > bs) { bs = c; best = Pair(dx, dy) }
        }
        return if (bs > 0.25) best else Pair(0, 0)
    }

    /**
     * El sol manda más rojo (660 nm) que infrarrojo (790 nm): ≈ 1 a 0,75 con cielo despejado. Se compensa con ese valor
     * fijo; el panel y el sensor de sol los aprovecha el procesado bueno.
     */
    private const val SUN_NIR_RED = 0.75f

    /** NDVI de una toma a partir de los ficheros completos de rojo e infrarrojo. */
    fun ndvi(red: ByteArray, nir: ByteArray): Img {
        val mr = meta(red) ?: error("rojo ilegible"); val mn = meta(nir) ?: error("infrarrojo ilegible")
        val r = irradiance(red, mr); val n = irradiance(nir, mn)
        require(r.w == n.w && r.h == n.h) { "bandas de distinto tamaño" }
        val (dx, dy) = shift(n, r)
        val o = FloatArray(n.w * n.h)
        for (y in 0 until n.h) for (x in 0 until n.w) {
            val xx = x + dx; val yy = y + dy
            val rv = if (xx in 0 until r.w && yy in 0 until r.h) r.v[yy * r.w + xx] else Float.NaN
            val nv = n.v[y * n.w + x] / SUN_NIR_RED
            o[y * n.w + x] = if (rv.isNaN() || nv.isNaN() || rv < 0 || nv < 0 || rv + nv <= 0f) Float.NaN else (nv - rv) / (nv + rv)
        }
        return Img(n.w, n.h, o)
    }

    // ------------------------------------------------------------------ tomas, vuelos y posiciones

    /** Una toma: [time] = segundos según el reloj de la Sequoia, sacados del nombre (IMG_aammdd_hhmmss_nnnn_BANDA). */
    class Shot(val time: Long, val dir: String) {
        val bands = HashMap<String, Pair<String, Long>>()
        var lat: Double? = null; var lon: Double? = null
        val complete get() = "RED" in bands && "NIR" in bands
    }
    private val NAME = Regex("^(.*)/IMG_(\\d{2})(\\d{2})(\\d{2})_(\\d{2})(\\d{2})(\\d{2})_(\\d+)_(RGB|GRE|RED|REG|NIR)\\.(?:TIF|JPG)$", RegexOption.IGNORE_CASE)

    /** Segundos desde 1970 de una fecha «de pared», sin zona horaria. */
    fun wall(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long {
        val yy = if (mo <= 2) y - 1 else y; val era = yy / 400; val yoe = yy - era * 400
        val doy = (153 * (mo + (if (mo > 2) -3 else 9)) + 2) / 5 + d - 1
        return ((era * 146097L + yoe * 365 + yoe / 4 - yoe / 100 + doy) - 719468) * 86400 + h * 3600 + mi * 60 + s
    }

    /** Agrupa los ficheros de una carpeta en tomas (las bandas de una misma toma pueden diferir en un segundo). */
    fun shots(files: Map<String, Long>): List<Shot> {
        val m = LinkedHashMap<String, Shot>()
        for ((path, size) in files.toSortedMap()) {
            val g = NAME.find(path)?.groupValues ?: continue
            val t = wall(2000 + g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toInt(), g[7].toInt())
            m.getOrPut(g[1] + "#" + g[8]) { Shot(t, g[1]) }.bands[g[9].uppercase()] = Pair(path, size)
        }
        return m.values.filter { it.complete }.sortedBy { it.time }
    }

    /** Separa por vuelos: más de [gap] segundos sin fotos = otro vuelo. El más reciente, primero. */
    fun flights(all: List<Shot>, gap: Long = 180): List<List<Shot>> {
        val out = ArrayList<ArrayList<Shot>>()
        for (s in all.sortedBy { it.time }) if (out.isEmpty() || s.time - out.last().last().time > gap) out.add(arrayListOf(s)) else out.last().add(s)
        return out.reversed()
    }

    class Sample(val t: Double, val lat: Double, val lon: Double, val alt: Double, val yaw: Double)
    class Fix(val lat: Double, val lon: Double, val alt: Double, val yaw: Double)

    /** CSV del registro de vuelo; [start] = hora de pared del despegue. */
    fun samples(csv: String, start: Long): List<Sample> = csv.lineSequence().mapNotNull { l ->
        val c = l.split(','); val t = c.getOrNull(0)?.toDoubleOrNull(); val la = c.getOrNull(1)?.toDoubleOrNull(); val lo = c.getOrNull(2)?.toDoubleOrNull()
        if (t == null || la == null || lo == null) null
        else Sample(start + t, la, lo, c.getOrNull(3)?.toDoubleOrNull() ?: Double.NaN, c.getOrNull(6)?.toDoubleOrNull() ?: Double.NaN)
    }.toList()

    fun dist(la: Double, lo: Double, la2: Double, lo2: Double) = hypot((la - la2) * 111320, (lo - lo2) * 111320 * cos(Math.toRadians(la)))

    class Located(val fixes: List<Pair<Shot, Fix>>, val how: String)

    /**
     * Coloca las tomas. Altura y rumbo salen siempre del registro del dron. Con GPS en las fotos se empareja por cercanía
     * (no depende de los relojes); sin GPS, por hora, probando hora local y UTC ([tz] = segundos de la zona).
     */
    fun locate(shots: List<Shot>, logs: List<List<Sample>>, tz: Long): Located {
        val withGps = shots.filter { it.lat != null }
        val air = logs.map { l -> l.filter { it.alt > 5 } }.filter { it.isNotEmpty() }
        fun gapTo(l: List<Sample>): Double = shots.firstOrNull()?.let { s -> listOf(0L, tz).minOf { abs(l.first().t - (s.time + it)) } } ?: 0.0
        if (withGps.size * 2 >= shots.size && withGps.isNotEmpty()) {
            val r = air.map { l -> Pair(l, withGps.mapNotNull { s -> l.minByOrNull { dist(s.lat!!, s.lon!!, it.lat, it.lon) }
                ?.takeIf { dist(s.lat!!, s.lon!!, it.lat, it.lon) < 15 }?.let { Pair(s, Fix(s.lat!!, s.lon!!, it.alt, yaw(l, it))) } }) }
                .filter { it.second.size * 2 >= withGps.size }.minByOrNull { gapTo(it.first) }
            if (r != null) return Located(r.second, "GPS")
        }
        var best: List<Pair<Shot, Fix>> = emptyList()
        for (l in air) for (off in listOf(0L, tz)) {
            val f = shots.mapNotNull { s -> val t = (s.time + off).toDouble()
                l.minByOrNull { abs(it.t - t) }?.takeIf { abs(it.t - t) <= 2 }?.let { Pair(s, Fix(it.lat, it.lon, it.alt, yaw(l, it))) } }
            if (f.size > best.size) best = f
        }
        return if (best.size * 2 >= shots.size && best.isNotEmpty()) Located(best, "hora") else Located(emptyList(), "")
    }

    /** Rumbo del dron en esa muestra o, si no hay, el de su recorrido. */
    private fun yaw(l: List<Sample>, s: Sample): Double {
        if (!s.yaw.isNaN()) return s.yaw
        val i = l.indexOf(s); val a = l[maxOf(0, i - 1)]; val b = l[minOf(l.size - 1, i + 1)]
        return Math.toDegrees(Math.atan2((b.lon - a.lon) * cos(Math.toRadians(a.lat)), b.lat - a.lat))
    }

    /** Vista rápida: solo las tomas necesarias para cubrir la zona ([frac] del lado corto de la huella entre centros). */
    fun thin(f: List<Pair<Shot, Fix>>, frac: Double = 0.45): List<Pair<Shot, Fix>> {
        val out = ArrayList<Pair<Shot, Fix>>()
        for (p in f) if (out.none { dist(it.second.lat, it.second.lon, p.second.lat, p.second.lon) < p.second.alt * 0.9013 * frac }) out.add(p)
        return out
    }
}
