package com.racoonair.mapper

import java.util.Locale

/** Escribe ítems QGC WPL 120 (frame 3: altura relativa a la casa). */
class WplWriter {
    private val sb = StringBuilder("QGC WPL 120\n")
    private var i = 0
    fun item(cmd: Int, p1: Double = 0.0, p2: Double = 0.0, p3: Double = 0.0, p4: Double = 0.0,
             lat: Double = 0.0, lon: Double = 0.0, alt: Double = 0.0) {
        sb.append(String.format(Locale.ROOT, "%d\t0\t3\t%d\t%f\t%f\t%f\t%f\t%f\t%f\t%f\t1\n", i++, cmd, p1, p2, p3, p4, lat, lon, alt))
    }
    override fun toString() = sb.toString()
}

/**
 * Principio y final de las misiones VTOL de ArduPlane (HEQ Swan K1 y otros QuadPlane):
 * - NAV_VTOL_TAKEOFF en la casa hasta la altura de transición; ArduPlane pasa a avión camino del siguiente punto.
 * - Al acabar: NAV_LOITER_TO_ALT sobre la toma (baja en espiral en modo avión hasta la altura de transición,
 *   como pide el manual de HEQ: «círculos sobre H para perder altura») y NAV_VTOL_LAND (transición y bajada vertical).
 */
object VtolMission {
    fun takeoff(w: WplWriter, home: LatLon) =
        w.item(FlightPlan.CMD_VTOL_TAKEOFF, lat = home.lat, lon = home.lon, alt = FixedWing.profile.vtolAlt)

    fun landing(w: WplWriter, ld: LatLon) {
        // p1 = 1: no sale del círculo hasta ir encarado al siguiente punto (la toma, en su centro).
        w.item(FlightPlan.CMD_LOITER_TO_ALT, p1 = 0.0, lat = ld.lat, lon = ld.lon, alt = FixedWing.profile.vtolAlt)
        w.item(FlightPlan.CMD_VTOL_LAND, lat = ld.lat, lon = ld.lon, alt = 0.0)
    }
}
