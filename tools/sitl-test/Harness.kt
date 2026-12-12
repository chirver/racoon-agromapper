import com.racoonair.mapper.*
import java.net.Socket
import kotlin.concurrent.thread

fun main(args: Array<String>) {
    val plane = args.getOrNull(0)?.startsWith("plane") == true
    val landEarly = args.getOrNull(0) == "plane-land" || args.getOrNull(0) == "vtol-land"
    var landSent = false
    val rtlTest = args.getOrNull(0) == "copter-rtl"
    var step = 0; var tStep = 0L
    val udp = args.getOrNull(1) == "udp"   // PX4 SITL: UDP 14550 ← 18570
    val sock = if (udp) null else Socket("127.0.0.1", 5760)
    val out = sock?.getOutputStream()
    val ds = if (udp) java.net.DatagramSocket(14550) else null
    var peer: java.net.SocketAddress? = null
    val t0 = System.currentTimeMillis()
    fun ts() = "%6.1f".format((System.currentTimeMillis() - t0) / 1000.0)
    val link = ArduLink(object : android.content.Context() {}, object : DroneLink.Listener {
        override fun onTelemetry(t: DroneLink.Telemetry) {}
        override fun onLog(msg: String) { println("${ts()} LOG  $msg") }
    })
    val feed = link.attachStream { b ->
        if (ds != null) { peer?.let { ds.send(java.net.DatagramPacket(b, b.size, it)) } }
        else synchronized(out!!) { out.write(b); out.flush() } }
    if (ds != null) thread(isDaemon = true) { val buf = ByteArray(4096)
        while (true) { val pk = java.net.DatagramPacket(buf, buf.size); ds.receive(pk); peer = pk.socketAddress; feed(buf.copyOf(pk.length)) } }
    else thread(isDaemon = true) { val buf = ByteArray(4096); val ins = sock!!.getInputStream()
        while (true) { val n = ins.read(buf); if (n < 0) break; feed(buf.copyOf(n)) } }
    val t = link.telemetry
    fun waitFor(what: String, sec: Int, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + sec * 1000
        while (!cond()) { if (System.currentTimeMillis() > end) { println("${ts()} TIMEOUT esperando $what · comp=${link.telemetry.components} home=${link.telemetry.homeLat}"); System.exit(2) }; Thread.sleep(200) }
        println("${ts()} OK   $what")
    }
    waitFor("conexión", 30) { link.isConnected }
    waitFor("GPS+EKF+PreArm", 120) { t.components["EKF"] != false && t.components["PreArm"] == true && t.homeLat != 500.0 }
    val home = LatLon(t.homeLat, t.homeLon)
    println("${ts()} MODELO droneModel=${t.droneModel} ${t.productName}")
    // Parcela de ~120 × 90 m al norte-este de la casa.
    val dLat = 1.0 / 111_320; val dLon = 1.0 / (111_320 * Math.cos(Math.toRadians(home.lat)))
    fun p(e: Double, n: Double) = LatLon(home.lat + n * dLat, home.lon + e * dLon)
    val big = args.getOrNull(0)?.startsWith("vtol") == true && args.getOrNull(0) != "vtol-small"
    val poly = if (big) listOf(p(100.0, 100.0), p(400.0, 100.0), p(400.0, 300.0), p(100.0, 300.0)) else listOf(p(40.0, 40.0), p(160.0, 40.0), p(160.0, 130.0), p(40.0, 130.0))
    val vtol = args.getOrNull(0)?.startsWith("vtol") == true
    val txt = if (vtol) {
        FixedWing.base = FixedWing.SWAN
        FixedWing.base = FixedWing.SWAN
        GridPlanner.plan(poly, home, GridParams(altitude = 70.0, speed = 17.0, camera = Camera.SEQUOIA_AP, fixedWing = FixedWing(droneCamera = true))).toMavlink()
    } else if (!plane) {
        GridPlanner.plan(poly, home, GridParams(altitude = 40.0, speed = 8.0, camera = Camera.SEQUOIA_AP)).toMavlink()
    } else {
        FixedWing.base = FixedWing.PLANE.copy(cruise = 20.0, turnRadius = 60.0, runIn = 90.0, minSpeed = 18.0)
        val fw = FixedWing(landing = p(0.0, -20.0), finalHeading = 180.0)
        GridPlanner.plan(poly, home, GridParams(altitude = 60.0, speed = 14.0, camera = Camera.SEQUOIA_AP, fixedWing = fw)).toMavlink()
    }
    println(txt.lines().take(8).joinToString("\n")); println("…"); println(txt.lines().takeLast(4).joinToString("\n"))
    (GridPlanner.plan(poly, home, GridParams(altitude = 70.0, speed = 17.0, camera = Camera.SEQUOIA_AP, fixedWing = FixedWing(droneCamera = true))) as? PlanResult)?.let {
        println("BLOQUEOS: " + it.blockers()); println("AVISOS: " + it.warnings()); println("PERFIL: " + FixedWing.profile) }
    val plan = FlightPlan.parse(txt)
    var up: Boolean? = null
    link.uploadPlan(plan) { up = it }
    waitFor("subida", 60) { up != null }
    if (up != true) System.exit(3)
    Thread.sleep(1000)
    link.startMission()
    var last = -2; var maxAlt = 0.0; var lastPrint = 0L
    val end = System.currentTimeMillis() + 15 * 60_000
    var wasAir = false
    while (System.currentTimeMillis() < end) {
        if (t.missionItem != last) { last = t.missionItem; println("${ts()} ITEM $last") }
        if (!t.altitude.isNaN()) maxAlt = maxOf(maxAlt, t.altitude)
        if (t.flyingStateRaw == 3) wasAir = true
        if (rtlTest) when {
            step == 0 && t.missionItem >= 10 -> { step = 1; tStep = System.currentTimeMillis(); println("${ts()} TEST PAUSA"); link.pauseMission() }
            step == 1 && System.currentTimeMillis() - tStep > 6000 -> { step = 2; println("${ts()} TEST pausa: plan=${t.planState} v=%.1f · REANUDAR".format(t.speed)); link.resumeMission() }
            step == 2 && t.missionItem >= 16 -> { step = 3; println("${ts()} TEST CASA"); link.returnHome() }
            step == 3 && System.currentTimeMillis() - tStep > 0 && t.navigateHome == "en curso" -> { step = 4; println("${ts()} TEST navigateHome=en curso") }
        }
        if (landEarly && !landSent && t.missionItem >= 8) { landSent = true; println("${ts()} TEST pulsando ATERRIZAR"); link.land() }
        if (System.currentTimeMillis() - lastPrint > 10_000) { lastPrint = System.currentTimeMillis()
            println("${ts()} TEL  ${t.flyingState} plan=${t.planState} alt=%.1f v=%.1f bat=${t.battery} sats=${t.satellites} link=${t.linkQuality}".format(t.altitude, t.speed)) }
        if (wasAir && t.flyingStateRaw == 0) { println("${ts()} FIN  aterrizado y desarmado · altura máx %.1f m".format(maxAlt)); System.exit(0) }
        Thread.sleep(200)
    }
    println("TIMEOUT de vuelo"); System.exit(4)
}
