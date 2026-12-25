package com.racoonair.mapper

import kotlin.math.roundToInt

/**
 * Convierte un plan de la app (formato Parrot «QGC WPL 120») en una misión de ArduPilot (MISSION_ITEM_INT).
 * Los planes de Mission Planner / QGroundControl («QGC WPL 110», con la casa en el ítem 0) pasan tal cual.
 */
object ArduMission {

    /** Ítem MAVLink: x/y en grados·1e7 si el frame lleva posición; z en metros. */
    data class Item(val frame: Int, val command: Int, val p1: Double, val p2: Double, val p3: Double, val p4: Double,
                    val x: Int, val y: Int, val z: Float)

    /** [landSeq]: ítem donde empieza la secuencia de aterrizaje del ala fija (−1 si no hay). */
    class Result(val items: List<Item>, val seqToItem: List<Int>, val takeoffAlt: Double, val notes: List<String>, val landSeq: Int = -1)

    // MAV_CMD
    private const val NAV_WAYPOINT = 16
    private const val NAV_RTL = 20
    private const val NAV_LAND = 21
    private const val NAV_LOITER_UNLIM = 17
    private const val NAV_TAKEOFF = 22
    private const val NAV_LOITER_TO_ALT = 31
    private const val NAV_VTOL_TAKEOFF = 84
    private const val NAV_VTOL_LAND = 85
    private const val DO_LAND_START = 189
    private const val DO_CHANGE_SPEED = 178
    private const val DO_SET_ROI = 201
    private const val DO_MOUNT_CONTROL = 205
    private const val DO_SET_CAM_TRIGG_DIST = 206
    private const val CONDITION_DELAY = 112
    /**
     * ArduPlane: p2 de NAV_WAYPOINT = radio de aceptación (m; ArduCopter usa p1 como espera y lo ignora). Sin él empieza a girar hasta WP_RADIUS (90 m por
     * defecto) antes del final de cada pasada y la recorta; con 5 m la vuela entera (la entrada recta ya da margen).
     */
    private const val PLANE_ACCEPT = 5.0

    // MAV_FRAME
    private const val F_GLOBAL = 0
    private const val F_MISSION = 2
    private const val F_REL = 3
    private const val F_REL_INT = 6
    private const val F_GLOBAL_INT = 5

    /** Órdenes con posición (lat/lon en x/y). */
    private val LOCATION_CMDS = setOf(16, 17, 18, 19, 20, 21, 22, 31, 82, 84, 85, 189, 195, 201)

    private fun intFrame(f: Int) = when (f) { 0 -> 5; 3 -> 6; 10 -> 11; else -> f }

    private fun loc(frame: Int, cmd: Int, p1: Double, p2: Double, p3: Double, p4: Double, lat: Double, lon: Double, alt: Double) =
        Item(frame, cmd, p1, p2, p3, p4, (lat * 1e7).roundToInt(), (lon * 1e7).roundToInt(), alt.toFloat())

    private fun nonLoc(cmd: Int, p1: Double = 0.0, p2: Double = 0.0, p3: Double = 0.0, p4: Double = 0.0, z: Double = 0.0) =
        Item(F_MISSION, cmd, p1, p2, p3, p4, 0, 0, z.toFloat())

    /**
     * PX4 (el HEQ Swan K1 lleva PX4): la misión no lleva la casa en el ítem 0 (PX4 lo volaría como un punto más), y
     * los despegues sin posición se sitúan: NAV_TAKEOFF en la casa y NAV_VTOL_TAKEOFF hacia el primer punto, que es
     * hacia donde PX4 hace la transición (con lat/lon 0 lo rechaza: «Distance between waypoints too far»).
     */
    fun forPx4(r: Result, home: LatLon): Result {
        val items = r.items.drop(1).toMutableList()
        val map = r.seqToItem.drop(1)
        for ((i, it) in items.withIndex()) {
            if (it.command !in LOCATION_CMDS || it.x != 0 || it.y != 0) continue
            when (it.command) {
                NAV_VTOL_TAKEOFF -> {
                    val next = items.drop(i + 1).firstOrNull { n -> n.command in LOCATION_CMDS && (n.x != 0 || n.y != 0) }
                    val tgt = next?.let { n -> LatLon(n.x / 1e7, n.y / 1e7) } ?: home
                    items[i] = it.copy(x = (tgt.lat * 1e7).roundToInt(), y = (tgt.lon * 1e7).roundToInt())
                }
                NAV_RTL -> {}
                else -> items[i] = it.copy(x = (home.lat * 1e7).roundToInt(), y = (home.lon * 1e7).roundToInt())
            }
        }
        return Result(items, map, r.takeoffAlt, r.notes, if (r.landSeq > 0) r.landSeq - 1 else -1)
    }

    /**
     * [landStart]: insertar DO_LAND_START (ArduPlane solo arma con él si RTL_AUTOLAND ≠ 0).
     */
    fun convert(plan: FlightPlan, droneHome: LatLon?, isPlane: Boolean, landStart: Boolean = true, isVtol: Boolean = false, manualLand: Boolean = false): Result {
        val src = plan.items
        val native = src.firstOrNull()?.let { it.index == 0 && it.frame == F_GLOBAL && it.command == NAV_WAYPOINT } == true &&
            src.none { it.command >= 50000 || it.command == 2000 || it.command == 2001 }
        return if (native) passThrough(plan, droneHome) else if (isVtol || plan.isVtol) fromVtol(plan, droneHome) else fromParrot(plan, droneHome, isPlane, landStart, manualLand)
    }

    /** Plan de Mission Planner/QGC: misma lista, con la casa (ítem 0) puesta donde está el dron. */
    private fun passThrough(plan: FlightPlan, droneHome: LatLon?): Result {
        val out = ArrayList<Item>(); val map = ArrayList<Int>()
        for ((k, it) in plan.items.withIndex()) {
            val f = intFrame(it.frame)
            val item = if (k == 0 && droneHome != null) loc(F_GLOBAL_INT, NAV_WAYPOINT, 0.0, 0.0, 0.0, 0.0, droneHome.lat, droneHome.lon, 0.0)
                else if (it.command in LOCATION_CMDS || it.frame != F_MISSION) loc(f, it.command, it.p1, it.p2, it.p3, it.p4, it.lat, it.lon, it.alt)
                else Item(f, it.command, it.p1, it.p2, it.p3, it.p4, it.lat.roundToInt(), it.lon.roundToInt(), it.alt.toFloat())
            out.add(item); map.add(it.index)
        }
        val to = plan.items.firstOrNull { it.command == NAV_TAKEOFF }?.alt ?: plan.items.filter { it.command == NAV_WAYPOINT }.drop(1).firstOrNull()?.alt ?: 10.0
        return Result(out, map, to, listOf("Plan de Mission Planner/QGC: se sube tal cual (${out.size} ítems)."))
    }

    /**
     * Planes VTOL de la app: NAV_VTOL_TAKEOFF → puntos en avión → NAV_LOITER_TO_ALT sobre la toma → NAV_VTOL_LAND.
     * Los de ala fija o multirrotor que lleguen aquí se adaptan: despegue y toma verticales.
     */
    private fun fromVtol(plan: FlightPlan, droneHome: LatLon?): Result {
        val src = plan.items
        val notes = ArrayList<String>()
        val out = ArrayList<Item>(); val map = ArrayList<Int>()
        fun add(i: Item, from: Int) { out.add(i); map.add(from) }
        val homeP = droneHome ?: plan.homePoint?.let { LatLon(it.lat, it.lon) } ?: plan.waypoints.firstOrNull()?.let { LatLon(it.lat, it.lon) }
            ?: throw IllegalArgumentException("Plan sin posiciones")
        add(loc(F_GLOBAL_INT, NAV_WAYPOINT, 0.0, 0.0, 0.0, 0.0, homeP.lat, homeP.lon, 0.0), -1)
        val first = src.firstOrNull()?.index ?: 0
        val to = src.firstOrNull { it.command == NAV_VTOL_TAKEOFF || it.command == NAV_TAKEOFF }
        val toAlt = (to?.alt ?: 30.0).coerceIn(10.0, 60.0)
        add(loc(F_REL_INT, NAV_VTOL_TAKEOFF, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, toAlt), to?.index ?: first)
        if (to == null || to.command == NAV_TAKEOFF) notes.add("VTOL: despegue vertical a %.0f m.".format(toAlt))
        var landSeq = -1; var skipped = 0
        for (it in src) {
            when (it.command) {
                NAV_VTOL_TAKEOFF, NAV_TAKEOFF -> {}
                NAV_WAYPOINT -> add(loc(F_REL_INT, NAV_WAYPOINT, 0.0, PLANE_ACCEPT, 0.0, 0.0, it.lat, it.lon, it.alt), it.index)
                NAV_LOITER_TO_ALT -> { if (landSeq < 0) landSeq = out.size
                    add(loc(F_REL_INT, NAV_LOITER_TO_ALT, it.p1, it.p2, 0.0, it.p4, it.lat, it.lon, it.alt), it.index) }
                NAV_VTOL_LAND, NAV_LAND -> { if (landSeq < 0) landSeq = out.size
                    add(loc(F_REL_INT, NAV_VTOL_LAND, 0.0, 0.0, 0.0, 0.0, it.lat, it.lon, 0.0), it.index) }
                NAV_RTL -> add(loc(F_REL_INT, NAV_RTL, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0), it.index)
                DO_CHANGE_SPEED -> if (it.p2 > 0) add(nonLoc(DO_CHANGE_SPEED, 0.0, it.p2, -1.0), it.index)
                FlightPlan.CMD_IMAGE_START -> {
                    val d = if (it.p1 in 0.5..500.0) it.p1 else (plan.sequoiaTriggerMeters ?: 0.0)
                    if (d > 0) add(nonLoc(DO_SET_CAM_TRIGG_DIST, d, 0.0, 1.0), it.index)
                }
                FlightPlan.CMD_IMAGE_STOP -> add(nonLoc(DO_SET_CAM_TRIGG_DIST, 0.0), it.index)
                else -> skipped++
            }
        }
        if (skipped > 0) notes.add("Omitidas $skipped órdenes que no aplican a un VTOL.")
        if (src.none { it.command == NAV_VTOL_LAND || it.command == NAV_LAND || it.command == NAV_RTL }) {
            add(loc(F_REL_INT, NAV_RTL, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0), src.last().index)
            notes.add("El plan no aterrizaba: añadido RTL (con Q_RTL_MODE vuelve y aterriza en vertical).")
        }
        return Result(out, map, toAlt, notes, landSeq)
    }

    private fun fromParrot(plan: FlightPlan, droneHome: LatLon?, isPlane: Boolean, landStart: Boolean, manualLand: Boolean = false): Result {
        val src = plan.items
        val notes = ArrayList<String>()
        val out = ArrayList<Item>(); val map = ArrayList<Int>()
        fun add(i: Item, from: Int) { out.add(i); map.add(from) }

        val homeP = droneHome ?: plan.homePoint?.let { LatLon(it.lat, it.lon) } ?: plan.waypoints.firstOrNull()?.let { LatLon(it.lat, it.lon) }
            ?: throw IllegalArgumentException("Plan sin posiciones")
        // Ítem 0: la casa (ArduPilot lo sobrescribe con su casa real).
        add(loc(F_GLOBAL_INT, NAV_WAYPOINT, 0.0, 0.0, 0.0, 0.0, homeP.lat, homeP.lon, 0.0), -1)

        val firstWpAlt = plan.waypoints.firstOrNull()?.alt ?: 30.0
        var takeoffAlt = src.firstOrNull { it.command == NAV_TAKEOFF }?.alt ?: firstWpAlt
        val hasTakeoff = src.any { it.command == NAV_TAKEOFF }
        val firstIndex = src.firstOrNull()?.index ?: 0
        if (!hasTakeoff) {
            if (isPlane) {
                // Lanzamiento a mano: sube a 30 m (o a la altura del plan si es menor) con 12° de cabeceo.
                takeoffAlt = minOf(30.0, firstWpAlt)
                add(loc(F_REL_INT, NAV_TAKEOFF, 12.0, 0.0, 0.0, 0.0, 0.0, 0.0, takeoffAlt), firstIndex)
                notes.add("Ala fija: añadido NAV_TAKEOFF (12°, %.0f m) para el despegue.".format(takeoffAlt))
            } else {
                add(loc(F_REL_INT, NAV_TAKEOFF, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, takeoffAlt), firstIndex)
                notes.add("Añadido despegue vertical a %.0f m.".format(takeoffAlt))
            }
        }

        // Ala fija: la secuencia de aterrizaje empieza en el punto de alineación (el anterior a la aproximación).
        val landIdx = src.indexOfLast { it.command == NAV_LAND }
        var landStartAt = -1
        if (isPlane && landIdx > 0) {
            val approach = (landIdx - 1 downTo 0).firstOrNull { src[it].command == NAV_WAYPOINT }
            val align = approach?.let { a -> (a - 1 downTo 0).firstOrNull { src[it].command == NAV_WAYPOINT } }
            landStartAt = align ?: approach ?: -1
        }
        // Toma manual (avión sin sensor de distancia): sin tramo bajo de aproximación ni NAV_LAND; al acabar queda
        // dando vueltas sobre la toma a una altura segura y el piloto aterriza con la emisora.
        val manual = isPlane && manualLand && landIdx > 0
        val approachIdx = if (manual) (landIdx - 1 downTo 0).firstOrNull { src[it].command == NAV_WAYPOINT } ?: -1 else -1
        val holdAlt = if (manual) maxOf(30.0, src.subList(0, landIdx).filter { it.command == NAV_WAYPOINT }.dropLast(1).lastOrNull()?.alt ?: 30.0) else 0.0

        var skipped = 0
        var landSeq = -1
        for ((k, it) in src.withIndex()) {
            if (manual && k == approachIdx) continue
            if (manual && it.command == NAV_LAND) {
                if (landSeq < 0) landSeq = out.size
                add(loc(F_REL_INT, NAV_LOITER_UNLIM, 0.0, 0.0, 0.0, 0.0, it.lat, it.lon, holdAlt), it.index)
                notes.add("Toma manual: al terminar queda en círculos sobre la toma a %.0f m. Aterriza tú (FBWA/MANUAL).".format(holdAlt))
                continue
            }
            if (k == landStartAt && !manual) {
                landSeq = out.size
                if (landStart) add(loc(F_REL_INT, DO_LAND_START, 0.0, 0.0, 0.0, 0.0, src[landIdx].lat, src[landIdx].lon, 0.0), it.index)
                else notes.add("Sin DO_LAND_START (RTL_AUTOLAND = 0): ATERRIZAR salta a la secuencia de aterrizaje de la misión; un RTL por failsafe solo hace círculos sobre la casa.")
            }
            when (it.command) {
                NAV_TAKEOFF -> add(loc(F_REL_INT, NAV_TAKEOFF, if (isPlane) 12.0 else 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, it.alt), it.index)
                NAV_WAYPOINT ->
                    // p2: radio de aceptación (5 m en avión para no recortar las pasadas); p3 (radio de la aproximación de la Disco) a 0.
                    add(loc(F_REL_INT, NAV_WAYPOINT, 0.0, if (isPlane) PLANE_ACCEPT else 0.0, 0.0, 0.0, it.lat, it.lon, it.alt), it.index)
                NAV_LAND -> add(loc(F_REL_INT, NAV_LAND, 0.0, 0.0, 0.0, 0.0, it.lat, it.lon, if (isPlane) it.alt else 0.0), it.index)
                NAV_RTL -> add(loc(F_REL_INT, NAV_RTL, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0), it.index)
                // Multirrotor: velocidad sobre el suelo (1). Avión: velocidad del aire (0) de las pasadas.
                DO_CHANGE_SPEED -> if (it.p2 > 0) add(nonLoc(DO_CHANGE_SPEED, if (isPlane) 0.0 else 1.0, it.p2, -1.0), it.index)
                FlightPlan.CMD_IMAGE_START -> {
                    // Planes Sequoia: p1 = distancia de disparo (m). ArduPilot dispara la cámara por distancia.
                    val d = if (it.p1 in 0.5..500.0) it.p1 else (plan.sequoiaTriggerMeters ?: 0.0)
                    if (d > 0) add(nonLoc(DO_SET_CAM_TRIGG_DIST, d, 0.0, 1.0), it.index)
                }
                FlightPlan.CMD_IMAGE_STOP -> add(nonLoc(DO_SET_CAM_TRIGG_DIST, 0.0), it.index)
                DO_MOUNT_CONTROL -> add(nonLoc(DO_MOUNT_CONTROL, it.p1, 0.0, 0.0, 0.0, 2.0), it.index)
                DO_SET_ROI -> add(loc(F_REL_INT, DO_SET_ROI, 0.0, 0.0, 0.0, 0.0, it.lat, it.lon, it.alt), it.index)
                CONDITION_DELAY, FlightPlan.CMD_PARROT_VIEW_MODE, FlightPlan.CMD_PARROT_PICTURE_MODE, FlightPlan.CMD_PARROT_PHOTO_SENSORS -> skipped++
                else -> { add(nonLoc(it.command, it.p1, it.p2, it.p3, it.p4, it.alt), it.index); notes.add("Orden ${it.command} enviada tal cual.") }
            }
        }
        if (skipped > 0) notes.add("Omitidas $skipped órdenes propias de Parrot (modo de vista, sensores Sequoia, esperas).")
        if (src.none { it.command == NAV_LAND || it.command == NAV_RTL }) {
            add(loc(F_REL_INT, NAV_RTL, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0), src.last().index)
            notes.add("El plan no aterrizaba: añadido RTL al final.")
        }
        if (src.any { it.command == FlightPlan.CMD_IMAGE_START })
            notes.add("Fotos: DO_SET_CAM_TRIGG_DIST (la controladora dispara por CAM_*/relé/servo; la Sequoia sin cable va por libre).")
        return Result(out, map, takeoffAlt, notes, landSeq)
    }
}
