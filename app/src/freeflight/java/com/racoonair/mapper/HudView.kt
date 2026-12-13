package com.racoonair.mapper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * HUD transparente sobre el vídeo: horizonte artificial (alabeo/cabeceo), rumbo, altura, velocidades,
 * distancia a casa. Solo dibuja lo que se sabe; un dato que falta sale como «—».
 */
class HudView(ctx: Context) : View(ctx) {
    var roll = Double.NaN; var pitch = Double.NaN; var heading = Double.NaN
    var alt = Double.NaN; var gs = Double.NaN; var air = Double.NaN; var vs = Double.NaN; var home = Double.NaN
    /** true = la Disco (muestra velocidad del aire). */
    var fixedWing = false

    private val dp = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 2.5f * dp; style = Paint.Style.STROKE }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt(); strokeWidth = 5f * dp; style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 16f * dp; setShadowLayer(3f * dp, 0f, 0f, Color.BLACK) }
    private val big = Paint(text).apply { textSize = 22f * dp; isFakeBoldText = true }
    private val box = Paint().apply { color = 0x66000000 }
    private val sky = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x3329B6F6 }
    private val ground = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33795548 }
    private val warn = Paint(text).apply { color = 0xFFFFC107.toInt() }

    fun update() = postInvalidate()

    private fun f(v: Double, dec: Int = 0) = if (v.isNaN()) "—" else String.format(java.util.Locale.ROOT, "%.${dec}f", v)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2; val cy = h / 2
        val r = Math.min(w, h) * 0.22f
        // Horizonte artificial: círculo con cielo/tierra girado por el alabeo y desplazado por el cabeceo.
        if (!roll.isNaN() && !pitch.isNaN()) {
            c.save()
            val clip = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
            c.clipPath(clip)
            c.rotate((-roll).toFloat(), cx, cy)
            val off = (pitch.coerceIn(-45.0, 45.0) / 45.0 * r).toFloat()
            c.drawRect(cx - 2 * r, cy - 2 * r + off, cx + 2 * r, cy + off, sky)
            c.drawRect(cx - 2 * r, cy + off, cx + 2 * r, cy + 2 * r + off, ground)
            c.drawLine(cx - 2 * r, cy + off, cx + 2 * r, cy + off, shadow)
            c.drawLine(cx - 2 * r, cy + off, cx + 2 * r, cy + off, line)
            // marcas de cabeceo cada 10°
            for (p in intArrayOf(-20, -10, 10, 20)) {
                val y = cy + off - (p / 45f) * r
                c.drawLine(cx - r * 0.2f, y, cx + r * 0.2f, y, line)
            }
            c.restore()
            c.drawCircle(cx, cy, r, line)
            // avión fijo
            c.drawLine(cx - r * 0.55f, cy, cx - r * 0.15f, cy, shadow); c.drawLine(cx + r * 0.15f, cy, cx + r * 0.55f, cy, shadow)
            c.drawLine(cx - r * 0.55f, cy, cx - r * 0.15f, cy, line); c.drawLine(cx + r * 0.15f, cy, cx + r * 0.55f, cy, line)
            c.drawCircle(cx, cy, 3 * dp, line)
            // escala de alabeo
            val arc = RectF(cx - r - 10 * dp, cy - r - 10 * dp, cx + r + 10 * dp, cy + r + 10 * dp)
            c.drawArc(arc, 210f, 120f, false, line)
            val rl = roll.coerceIn(-60.0, 60.0)
            c.save(); c.rotate(rl.toFloat(), cx, cy)
            c.drawLine(cx, cy - r - 18 * dp, cx, cy - r - 4 * dp, Paint(line).apply { color = 0xFFFFC107.toInt() })
            c.restore()
            val rollTxt = "${if (roll < 0) "◀" else "▶"} ${f(Math.abs(roll))}°"
            c.drawText(rollTxt, cx - text.measureText(rollTxt) / 2, cy + r + 26 * dp, text)
        } else {
            val s = tr("sin actitud del dron")
            c.drawText(s, cx - text.measureText(s) / 2, cy, warn)
        }
        // Rumbo arriba
        val hd = if (heading.isNaN()) "—" else "${f(heading)}° ${card(heading)}"
        c.drawText(hd, cx - big.measureText(hd) / 2, 30 * dp, big)
        // Izquierda: velocidades. Derecha: altura.
        val lx = 12 * dp; var ly = cy - 40 * dp
        c.drawRect(lx - 6 * dp, ly - 26 * dp, lx + 150 * dp, ly + (if (fixedWing) 62 else 34) * dp, box)
        c.drawText(trf("Suelo %1\$s km/h", f(gs * 3.6)), lx, ly, big); ly += 28 * dp
        if (fixedWing) { c.drawText(trf("Aire %1\$s km/h", f(air * 3.6)), lx, ly, big); ly += 28 * dp }
        val rx = w - 160 * dp; var ry = cy - 40 * dp
        c.drawRect(rx - 6 * dp, ry - 26 * dp, w - 6 * dp, ry + 62 * dp, box)
        c.drawText(trf("Alt %1\$s m", f(alt, 1)), rx, ry, big); ry += 28 * dp
        c.drawText(trf("V/S %1\$s m/s", f(vs, 1)), rx, ry, text); ry += 24 * dp
        c.drawText(trf("Casa %1\$s m", f(home)), rx, ry, text)
    }

    private fun card(d: Double): String = arrayOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")[(((d + 22.5) % 360) / 45).toInt().coerceIn(0, 7)]
}
