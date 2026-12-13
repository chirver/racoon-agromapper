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

    override fun onDraw(c: Canvas) {
        drawHome(c)
        val stripH = 52 * dp
        val top = height - bottomInset - stripH
        drawAttitude(c, 12 * dp + 42 * dp, top - 52 * dp, 42 * dp)
        // Franja de datos
        c.drawRect(0f, top, width.toFloat(), top + stripH, strip)
        val cells = ArrayList<Pair<String, String>>()
        cells.add(tr("ALTURA") to "${f(alt, 1)} m")
        cells.add(tr("CASA") to if (home.isNaN()) "—" else if (home >= 1000) "${f(home / 1000, 2)} km" else "${f(home)} m")
        cells.add(tr("SUELO") to "${f(gs * 3.6)} km/h")
        if (fixedWing) cells.add(tr("AIRE") to "${f(air * 3.6)} km/h")
        cells.add(tr("V/S") to (if (vs.isNaN()) "—" else (if (vs >= 0) "+" else "") + f(vs, 1)) + " m/s")
        cells.add(tr("RUMBO") to if (heading.isNaN()) "—" else "${f(heading)}° ${card(heading)}")
        cells.add(tr("VUELO") to flightTime.ifEmpty { "—" })
        val cw = width.toFloat() / cells.size
        for ((i, cell) in cells.withIndex()) {
            val x = i * cw + 10 * dp
            c.drawText(cell.first, x, top + 16 * dp, label)
            c.drawText(cell.second, x, top + 42 * dp, value)
        }
        if (recTime.isNotEmpty()) {
            val rx = videoRect.left + 20 * dp; val ry = videoRect.top + 80 * dp
            c.drawCircle(rx, ry, 7 * dp, rec)
            c.drawText("REC $recTime", rx + 14 * dp, ry + 6 * dp, Paint(value).apply { textSize = 16f * dp; setShadowLayer(3f * dp, 0f, 0f, Color.BLACK) })
        }
    }

    /** Horizonte artificial pequeño (para comprobar alabeo/cabeceo de un vistazo). */
    private fun drawAttitude(c: Canvas, cx: Float, cy: Float, r: Float) {
        if (roll.isNaN() || pitch.isNaN()) return
        c.save()
        c.clipPath(Path().apply { addCircle(cx, cy, r, Path.Direction.CW) })
        c.rotate((-roll).toFloat(), cx, cy)
        val off = (pitch.coerceIn(-45.0, 45.0) / 45.0 * r).toFloat()
        c.drawRect(cx - 2 * r, cy - 2 * r + off, cx + 2 * r, cy + off, sky)
        c.drawRect(cx - 2 * r, cy + off, cx + 2 * r, cy + 2 * r + off, ground)
        c.drawLine(cx - 2 * r, cy + off, cx + 2 * r, cy + off, line)
        c.restore()
        c.drawCircle(cx, cy, r, line)
        c.drawLine(cx - r * 0.6f, cy, cx - r * 0.2f, cy, accent); c.drawLine(cx + r * 0.2f, cy, cx + r * 0.6f, cy, accent)
        val t = "${if (roll < 0) "◀" else "▶"}${f(Math.abs(roll))}°"
        c.drawText(t, cx - label.measureText(t) / 2, cy + r + 13 * dp, Paint(label).apply { color = Color.WHITE })
    }

    /**
     * Proyecta la casa en la imagen. Cámara: rumbo del dron + pan, cabeceo = tilt; si el vídeo no está
     * estabilizado en un eje, se suma la actitud del dron en ese eje. Lente rectilínea con [hfov].
     */
    private fun drawHome(c: Canvas) {
        if (droneLat == 500.0 || homeLat == 500.0 || heading.isNaN() || videoRect.width() <= 0f) return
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
