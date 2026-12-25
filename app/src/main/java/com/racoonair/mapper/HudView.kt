package com.racoonair.mapper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * HUD transparente sobre el vídeo:
 *  - franja inferior con altura, distancia a casa, velocidades, rumbo y tiempo de vuelo;
 *  - indicador de actitud pequeño (abajo a la izquierda);
 *  - punto de CASA dibujado en el vídeo donde cae en la imagen, o una flecha en el borde
 *    que apunta hacia él cuando queda fuera de la vista.
 */
class HudView(ctx: Context) : View(ctx) {
    var roll = Double.NaN; var pitch = Double.NaN; var heading = Double.NaN
    var alt = Double.NaN; var gs = Double.NaN; var air = Double.NaN; var vs = Double.NaN; var home = Double.NaN
    var fixedWing = false
    var flightTime = ""; var recTime = ""
    // Punto de casa en el vídeo
    var droneLat = 500.0; var droneLon = 500.0; var homeLat = 500.0; var homeLon = 500.0
    var camTilt = 0.0; var camPan = 0.0
    /** Modo de estabilización del vídeo: 0 alabeo+cabeceo, 1 solo cabeceo, 2 solo alabeo, 3 ninguno. */
    var stabMode = 0
    /** Campo de visión horizontal del vídeo (grados). */
    var hfov = 80.0
    /** Zona que ocupa la imagen de vídeo dentro de esta vista. */
    val videoRect = RectF()
    /** Alto reservado abajo para la barra de botones. */
    var bottomInset = 0f

    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 2f * dp; style = Paint.Style.STROKE }
    private val accent = Paint(line).apply { color = 0xFFFFC107.toInt() }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB0BEC5.toInt(); textSize = 11f * dp }
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 20f * dp; isFakeBoldText = true }
    private val strip = Paint().apply { color = 0x99000000.toInt() }
    private val sky = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC1E88E5.toInt() }
    private val ground = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC8D6E63.toInt() }
    private val homeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FF6F00.toInt() }
    private val homeText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15f * dp; isFakeBoldText = true; textAlign = Paint.Align.CENTER }
    private val distText = Paint(homeText).apply { textSize = 13f * dp; setShadowLayer(3f * dp, 0f, 0f, Color.BLACK) }
    private val rec = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE53935.toInt() }

    fun update() = postInvalidate()

    private fun f(v: Double, dec: Int = 0) = if (v.isNaN()) "—" else String.format(java.util.Locale.ROOT, "%.${dec}f", v)

    // Datos extra del panel tipo cabina
    var battery = -1; var sats = -1; var rssi = 0; var linkQ = -1; var flown = Double.NaN
    /** Señal del mando en % (−1 = no la hay). */
    var rssiPct = -1
    /** false = sobre el mapa: sin punto de casa en la imagen. */
    var showHome = true
    /** Historias recientes (1 muestra/s) para las gráficas del panel. */
    val altHist = ArrayList<Double>(); val spdHist = ArrayList<Double>()
    /** Alto del panel inferior (lo usa la pantalla para colocar el minimapa). */
    val panelH get() = 132 * dp

    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 1.5f * dp }
    private val tickTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 10f * dp; textAlign = Paint.Align.CENTER }
    private val bigTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 26f * dp; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val unitTxt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFCFD8DC.toInt(); textSize = 12f * dp; textAlign = Paint.Align.CENTER }
    private val needle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF7043.toInt(); strokeWidth = 3f * dp; strokeCap = Paint.Cap.ROUND }
    private val dial = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2f * dp }
    private val lbl = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFCFD8DC.toInt(); textSize = 12f * dp }
    private val v18 = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 19f * dp; isFakeBoldText = true }
    private val spark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xDDFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.5f * dp }
    private val plane = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2.5f * dp; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val panelBg = Paint()

    override fun onDraw(c: Canvas) {
        drawHome(c)
        val w = width.toFloat()
        val bottom = height - bottomInset
        val top = bottom - panelH
        // Fondo: degradado a negro hacia abajo
        panelBg.shader = android.graphics.LinearGradient(0f, top - 20 * dp, 0f, bottom, 0x00000000, 0xCC000000.toInt(), android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(0f, top - 20 * dp, w, bottom, panelBg)
        val r = panelH * 0.44f
        val gy = bottom - r - 8 * dp
        // Reloj de velocidad (izquierda) y de altura (derecha)
        gauge(c, 10 * dp + r, gy, r, gs * 3.6, 0.0, 120.0, 20.0, "km/h", tr("Velocidad"))
        gauge(c, w - 10 * dp - r, gy, r, alt, 0.0, 150.0, 25.0, "m", tr("Altura"))
        // Centro: alabeo · brújula · cabeceo
        val cx = w / 2
        val cr = panelH * 0.42f
        compass(c, cx, gy + 4 * dp, cr)
        val sr = cr * 0.55f
        val leftAtt = cx - cr - sr - 14 * dp; val rightAtt = cx + cr + sr + 14 * dp
        rollInd(c, leftAtt, gy + 10 * dp, sr)
        pitchInd(c, rightAtt, gy + 10 * dp, sr)
        // Bloques de texto
        val lx = 10 * dp + 2 * r + 16 * dp
        val lw = leftAtt - sr - 12 * dp - lx
        val rx = rightAtt + sr + 12 * dp
        val rw = (w - 10 * dp - 2 * r - 16 * dp) - rx
        val homeTxt = if (home.isNaN()) "—" else if (home >= 1000) "${f(home / 1000, 2)} km" else "${f(home)} m"
        val flownTxt = if (flown.isNaN()) "—" else if (flown >= 1000) "${f(flown / 1000, 2)} km" else "${f(flown)} m"
        val sig = if (rssi < 0) "$rssi dBm" else if (rssiPct >= 0) "$rssiPct %" else if (linkQ > 0) "$linkQ/5" else "—"
        textBlock(c, lx, top + 8 * dp, lw, listOf(
            (if (fixedWing) tr("Aire") to "${f(air * 3.6)} km/h" else tr("V/S") to (if (vs.isNaN()) "—" else (if (vs >= 0) "+" else "") + f(vs, 1) + " m/s")),
            tr("Señal") to sig, tr("Casa") to homeTxt, tr("Recorrido") to flownTxt))
        textBlock(c, rx, top + 8 * dp, rw, listOf(
            tr("Batería") to (if (battery >= 0) "$battery %" else "—"), tr("Satélites") to (if (sats >= 0) "$sats" else "—"),
            tr("Vuelo") to flightTime.ifEmpty { "—" }, if (fixedWing) tr("V/S") to (if (vs.isNaN()) "—" else (if (vs >= 0) "+" else "") + f(vs, 1) + " m/s") else tr("Rumbo") to (if (heading.isNaN()) "—" else "${f(heading)}°")))
        // Gráficas encima de los bloques: velocidad (izq.) y altura (dcha.)
        sparkline(c, spdHist, lx, top - 26 * dp, lw, 30 * dp)
        sparkline(c, altHist, rx, top - 26 * dp, rw, 30 * dp)
        if (recTime.isNotEmpty()) {
            val rx2 = videoRect.left + 20 * dp; val ry = videoRect.top + 80 * dp
            c.drawCircle(rx2, ry, 7 * dp, rec)
            c.drawText("REC $recTime", rx2 + 14 * dp, ry + 6 * dp, Paint(value).apply { textSize = 16f * dp; setShadowLayer(3f * dp, 0f, 0f, Color.BLACK) })
        }
    }

    /** Reloj redondo de 270° con aguja y valor en el centro. */
    private fun gauge(c: Canvas, cx: Float, cy: Float, r: Float, v: Double, min: Double, max: Double, step: Double, unit: String, name: String) {
        c.drawCircle(cx, cy, r, dial); c.drawCircle(cx, cy, r, ring)
        val a0 = 135.0; val sweep = 270.0
        var t = min
        while (t <= max + 1e-6) {
            val a = Math.toRadians(a0 + (t - min) / (max - min) * sweep)
            val ca = Math.cos(a).toFloat(); val sa = Math.sin(a).toFloat()
            c.drawLine(cx + ca * r * 0.86f, cy + sa * r * 0.86f, cx + ca * r * 0.98f, cy + sa * r * 0.98f, tick)
            c.drawText(t.toInt().toString(), cx + ca * r * 0.68f, cy + sa * r * 0.68f + 4 * dp, tickTxt)
            // marcas intermedias
            val am = Math.toRadians(a0 + (t + step / 2 - min) / (max - min) * sweep)
            if (t + step / 2 <= max) c.drawLine(cx + Math.cos(am).toFloat() * r * 0.91f, cy + Math.sin(am).toFloat() * r * 0.91f,
                cx + Math.cos(am).toFloat() * r * 0.98f, cy + Math.sin(am).toFloat() * r * 0.98f, tick)
            t += step
        }
        if (!v.isNaN()) {
            val a = Math.toRadians(a0 + (v.coerceIn(min, max) - min) / (max - min) * sweep)
            c.drawLine(cx, cy, cx + Math.cos(a).toFloat() * r * 0.82f, cy + Math.sin(a).toFloat() * r * 0.82f, needle)
        }
        c.drawCircle(cx, cy, 4 * dp, needle)
        c.drawText(if (v.isNaN()) "—" else f(v, if (Math.abs(v) < 10) 1 else 0), cx, cy + r * 0.42f, bigTxt)
        c.drawText(unit, cx, cy + r * 0.62f, unitTxt)
        c.drawText(name, cx, cy + r * 0.84f, unitTxt)
    }

    /** Brújula: la rosa gira, el avión queda fijo arriba. */
    private fun compass(c: Canvas, cx: Float, cy: Float, r: Float) {
        c.drawCircle(cx, cy, r, dial); c.drawCircle(cx, cy, r, ring)
        val hd = if (heading.isNaN()) 0.0 else heading
        c.save(); c.rotate((-hd).toFloat(), cx, cy)
        for (d in 0 until 360 step 15) {
            val long = d % 45 == 0
            c.save(); c.rotate(d.toFloat(), cx, cy)
            c.drawLine(cx, cy - r * 0.97f, cx, cy - r * (if (long) 0.84f else 0.9f), tick)
            if (d % 90 == 0) c.drawText(arrayOf("N", "E", "S", "O")[d / 90], cx, cy - r * 0.66f, Paint(tickTxt).apply { textSize = 13f * dp; isFakeBoldText = true; color = if (d == 0) 0xFFFF7043.toInt() else Color.WHITE })
            else if (d % 30 == 0) c.drawText((d / 10).toString(), cx, cy - r * 0.68f, tickTxt)
            c.restore()
        }
        c.restore()
        c.drawText(if (heading.isNaN()) "—" else "${f(heading)}°", cx, cy + 6 * dp, Paint(bigTxt).apply { textSize = 20f * dp })
        // avión (vista en planta) en la parte de abajo y marca de rumbo arriba
        val p = Path().apply { moveTo(cx, cy - r - 2 * dp); lineTo(cx - 7 * dp, cy - r - 12 * dp); lineTo(cx + 7 * dp, cy - r - 12 * dp); close() }
        c.drawPath(p, Paint(needle).apply { style = Paint.Style.FILL })
        val py = cy + r * 0.55f
        val wing = Path().apply { moveTo(cx, py - 9 * dp); lineTo(cx + 16 * dp, py + 5 * dp); lineTo(cx + 5 * dp, py + 3 * dp); lineTo(cx, py + 7 * dp); lineTo(cx - 5 * dp, py + 3 * dp); lineTo(cx - 16 * dp, py + 5 * dp); close() }
        c.drawPath(wing, plane)
    }

    /** Alabeo: el ala vista desde atrás, girada con el dron. */
    private fun rollInd(c: Canvas, cx: Float, cy: Float, r: Float) {
        c.drawCircle(cx, cy, r, dial); c.drawCircle(cx, cy, r, ring)
        c.drawLine(cx - r, cy, cx - r * 0.8f, cy, tick); c.drawLine(cx + r * 0.8f, cy, cx + r, cy, tick)
        val rl = if (roll.isNaN()) 0.0 else roll
        c.save(); c.rotate(rl.toFloat(), cx, cy)
        val wp = Path().apply { moveTo(cx - r * 0.75f, cy + 2 * dp); lineTo(cx - 4 * dp, cy - 2 * dp); lineTo(cx + 4 * dp, cy - 2 * dp); lineTo(cx + r * 0.75f, cy + 2 * dp) }
        c.drawPath(wp, plane); c.drawLine(cx, cy - 2 * dp, cx, cy - r * 0.35f, plane)
        c.restore()
        c.drawText(if (roll.isNaN()) "—" else "${f(Math.abs(roll))}°${if (roll < -1) " ◀" else if (roll > 1) " ▶" else ""}", cx, cy - r - 6 * dp, Paint(v18).apply { textAlign = Paint.Align.CENTER; textSize = 15f * dp })
    }

    /** Cabeceo: el avión visto de lado, girado con el morro. */
    private fun pitchInd(c: Canvas, cx: Float, cy: Float, r: Float) {
        c.drawCircle(cx, cy, r, dial); c.drawCircle(cx, cy, r, ring)
        c.drawLine(cx - r, cy, cx - r * 0.8f, cy, tick); c.drawLine(cx + r * 0.8f, cy, cx + r, cy, tick)
        val pt = if (pitch.isNaN()) 0.0 else pitch
        c.save(); c.rotate((-pt).toFloat(), cx, cy)
        val body = Path().apply {
            moveTo(cx + r * 0.7f, cy); lineTo(cx - r * 0.55f, cy - 3 * dp); lineTo(cx - r * 0.7f, cy - r * 0.3f)
            lineTo(cx - r * 0.75f, cy + 2 * dp); lineTo(cx + r * 0.7f, cy + 2 * dp); close() }
        c.drawPath(body, plane)
        c.restore()
        c.drawText(if (pitch.isNaN()) "—" else "${f(pitch)}°", cx, cy - r - 6 * dp, Paint(v18).apply { textAlign = Paint.Align.CENTER; textSize = 15f * dp })
    }

    private fun textBlock(c: Canvas, x: Float, y: Float, w: Float, items: List<Pair<String, String>>) {
        if (w < 60 * dp) return
        val colW = w / 2
        for ((i, it) in items.withIndex()) {
            val cx = x + (i % 2) * colW; val cy = y + (i / 2) * 52 * dp
            c.drawText(it.first, cx, cy + 14 * dp, lbl)
            c.drawText(it.second, cx, cy + 38 * dp, v18)
        }
    }

    private fun sparkline(c: Canvas, data: List<Double>, x: Float, y: Float, w: Float, h: Float) {
        val pts = data.filter { !it.isNaN() }
        if (pts.size < 2 || w < 40 * dp) return
        val mn = pts.minOrNull()!!; val mx = Math.max(pts.maxOrNull()!!, mn + 1.0)
        val path = Path()
        for ((i, v) in pts.withIndex()) {
            val px = x + w * i / (pts.size - 1); val py = (y + h - (v - mn) / (mx - mn) * h).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        c.drawPath(path, spark)
    }

    /**
     * Proyecta la casa en la imagen. Cámara: rumbo del dron + pan, cabeceo = tilt; si el vídeo no está
     * estabilizado en un eje, se suma la actitud del dron en ese eje. Lente rectilínea con [hfov].
     */
    private fun drawHome(c: Canvas) {
        if (!showHome || droneLat == 500.0 || homeLat == 500.0 || heading.isNaN() || videoRect.width() <= 0f) return
        val d = FlightPlan.haversine(droneLat, droneLon, homeLat, homeLon)
        if (d < 8.0 && (alt.isNaN() || alt < 5.0)) return // en casa
        val brg = GridPlanner.bearing(LatLon(droneLat, droneLon), LatLon(homeLat, homeLon))
        val camYaw = heading + camPan
        var camPitch = camTilt
        var camRoll = 0.0
        if ((stabMode == 2 || stabMode == 3) && !pitch.isNaN()) camPitch += pitch
        if ((stabMode == 1 || stabMode == 3) && !roll.isNaN()) camRoll = roll
        val az = Math.toRadians(((brg - camYaw + 540.0) % 360.0) - 180.0)
        val elAbs = Math.atan2(-(if (alt.isNaN()) 0.0 else alt), d)
        // Vector hacia casa en ejes horizontales (adelante, derecha, arriba) y giro por el cabeceo de la cámara.
        val fwd0 = Math.cos(elAbs) * Math.cos(az); val right = Math.cos(elAbs) * Math.sin(az); val up0 = Math.sin(elAbs)
        val cp = Math.toRadians(camPitch)
        val fwd = fwd0 * Math.cos(cp) + up0 * Math.sin(cp)
        val up = -fwd0 * Math.sin(cp) + up0 * Math.cos(cp)
        val vw = videoRect.width(); val vh = videoRect.height()
        val tx = Math.tan(Math.toRadians(hfov / 2)); val ty = tx * vh / vw
        val cx = videoRect.centerX(); val cy = videoRect.centerY()
        // Coordenadas de imagen (sin alabeo) y giro por el alabeo de la cámara si el vídeo no lo compensa.
        var sx: Double; var sy: Double
        val inFront = fwd > 0.05
        if (inFront) { sx = right / fwd / tx; sy = -up / fwd / ty } else { sx = right; sy = -up; if (Math.abs(sx) < 1e-3 && Math.abs(sy) < 1e-3) sy = 1.0 }
        if (camRoll != 0.0) {
            val rr = Math.toRadians(-camRoll)
            val nx = sx * Math.cos(rr) - sy * Math.sin(rr); val ny = sx * Math.sin(rr) + sy * Math.cos(rr); sx = nx; sy = ny
        }
        val dTxt = if (d >= 1000) "${f(d / 1000, 2)} km" else "${f(d)} m"
        val margin = 0.92
        if (inFront && Math.abs(sx) <= margin && Math.abs(sy) <= margin) {
            val px = (cx + sx * vw / 2).toFloat(); val py = (cy + sy * vh / 2).toFloat()
            val r = 15 * dp
            // Marcador: casita naranja con «H» y la distancia debajo
            val path = Path().apply {
                moveTo(px, py - r * 1.25f); lineTo(px + r, py - r * 0.2f); lineTo(px + r * 0.75f, py - r * 0.2f)
                lineTo(px + r * 0.75f, py + r * 0.8f); lineTo(px - r * 0.75f, py + r * 0.8f); lineTo(px - r * 0.75f, py - r * 0.2f)
                lineTo(px - r, py - r * 0.2f); close()
            }
            c.drawPath(path, homeFill); c.drawPath(path, line)
            c.drawText("H", px, py + r * 0.55f, homeText)
            c.drawText(dTxt, px, py + r * 0.8f + 16 * dp, distText)
        } else {
            // Fuera de la vista: flecha en el borde del vídeo apuntando hacia casa
            val ang = Math.atan2(sy, sx)
            val ex = vw / 2 - 40 * dp; val ey = vh / 2 - 40 * dp
            val k = Math.min(ex / Math.max(1e-6, Math.abs(Math.cos(ang))), ey / Math.max(1e-6, Math.abs(Math.sin(ang))))
            val ax = (cx + Math.cos(ang) * k).toFloat(); val ay = (cy + Math.sin(ang) * k).toFloat()
            c.save(); c.rotate(Math.toDegrees(ang).toFloat(), ax, ay)
            val s = 22 * dp
            val arrow = Path().apply { moveTo(ax + s, ay); lineTo(ax - s * 0.6f, ay - s * 0.7f); lineTo(ax - s * 0.25f, ay); lineTo(ax - s * 0.6f, ay + s * 0.7f); close() }
            c.drawPath(arrow, homeFill); c.drawPath(arrow, line)
            c.restore()
            val lx = (ax - Math.cos(ang) * 38 * dp).toFloat(); val ly = (ay - Math.sin(ang) * 38 * dp).toFloat()
            c.drawText("H · $dTxt", lx, ly + 5 * dp, distText)
        }
    }

    private fun card(d: Double): String = arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")[(((d + 22.5) % 360) / 45).toInt().coerceIn(0, 7)]
}
