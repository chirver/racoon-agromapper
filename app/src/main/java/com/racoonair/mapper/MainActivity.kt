package com.racoonair.mapper

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity(), DroneLink.Listener {

    private lateinit var link: Link

    private lateinit var modeSpinner: Spinner
    /** Modos de conexión de ESTA app (Parrot o ANAFI). */
    private val choices = ConnectChoice.values().filter { Flavor.supports(it.platform) }
    private lateinit var connectBtn: Button
    private lateinit var connText: TextView
    private lateinit var telemText: TextView
    private lateinit var checksText: TextView
    private lateinit var planText: TextView
    private lateinit var uploadBtn: Button
    private lateinit var startBtn: Button
    private lateinit var pauseBtn: Button
    private lateinit var logText: TextView

    private var plan: FlightPlan?
        get() = Session.plan
        set(v) { Session.plan = v }
    private var planName: String
        get() = Session.planName
        set(v) { Session.planName = v }
    private var planUploaded: Boolean
        get() = Session.planUploaded
        set(v) { Session.planUploaded = v }
    private val logLines get() = Session.logLines

    companion object {
        private const val REQ_OPEN_PLAN = 42
        private const val C_BG = 0xFF101418.toInt()
        private const val C_CARD = 0xFF1B2128.toInt()
        private const val C_TEXT = 0xFFE6EDF3.toInt()
        private const val C_DIM = 0xFF8B98A5.toInt()
        private const val C_GREEN = 0xFF2E9E5B.toInt()
        private const val C_AMBER = 0xFFC98A1B.toInt()
        private const val C_BLUE = 0xFF2F6FB3.toInt()
        private const val C_RED = 0xFFC0392B.toInt()
        private const val C_GREY = 0xFF3A444F.toInt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        I18n.init(applicationContext)
        setTheme(android.R.style.Theme_Material_NoActionBar)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = C_BG
        Crumbs.init(applicationContext)
        Net.appContext = applicationContext
        UsbMux.onLog = { onLog(it) }
        val existing = Session.link
        link = existing ?: Flavor.newLink(Flavor.platforms.first(), applicationContext, this).also { Session.link = it }
        link.listener = this
        loadThermalPrefs()
        if (Session.hotspots.isEmpty()) Session.hotspots.addAll(HotspotStore.load(this))
        setContentView(buildUi())
        if (existing == null && Flavor.ARDUPILOT) {
            onLog(tr("Enchufa la radio de telemetría (o la controladora) por USB, enciende el dron y pulsa Conectar."))
        } else if (existing == null && !Flavor.supports(Platform.BLUEGRASS_SEQUOIA)) {
            onLog(tr("Enciende el SkyController 3 y la ANAFI, conecta el mando por USB y pulsa Conectar."))
        } else if (existing == null) {
            if (!DroneLink.loadLibs()) onLog(tr("ERROR: no se pudieron cargar las librerías ARSDK."))
            else onLog(tr("ARSDK 3.14 cargado. Conecta el móvil a la WiFi del dron y pulsa Conectar."))
        } else onLog(tr("Pantalla recreada; el enlace sigue activo."))
        plan?.let { showPlan(it) }
        flightMap.track = Session.track.toList()
        Crumbs.takeLastCrash()?.let { crash ->
            Session.lastCrash = crash
            onLog(tr("⚠ La app se cerró por un fallo la última vez. Pulsa Diagnóstico → Compartir y envíalo."))
        }
        setViewMode(Session.showVideo && link.supportsVideo)
        onTelemetry(link.telemetry)
        refreshButtons()
    }

    private var shownPlanVersion = -1
    private var logoView: View? = null
    private lateinit var headerView: View
    private lateinit var connCard: View
    private lateinit var telCard: View
    private lateinit var chkCard: View
    private lateinit var planCard: View
    private lateinit var mapCard: LinearLayout
    private lateinit var mapToolsCard: LinearLayout
    private lateinit var missionCard: View
    private lateinit var logCard: View
    private lateinit var scrollRoot: LinearLayout
    private lateinit var mainFrame: LinearLayout

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        arrange(newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
    }

    private fun detach(v: View) { (v.parent as? ViewGroup)?.removeView(v) }

    /**
     * Vertical: todo en una columna con scroll. Apaisado (móvil en el soporte del SkyController):
     * mapa grande a la izquierda y controles a la derecha, con la misión arriba del todo.
     */
    private fun arrange(landscape: Boolean) {
        val cards = listOfNotNull(logoView, headerView, alertBanner, connCard, telCard, chkCard, planCard, mapCard, mapToolsCard, missionCard, logCard)
        cards.forEach { detach(it) }
        detach(scrollRoot)
        mainFrame.removeAllViews()
        fun lp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        if (!landscape) {
            mainFrame.orientation = LinearLayout.VERTICAL
            logoView?.let { it.visibility = View.VISIBLE; scrollRoot.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120)).apply { bottomMargin = dp(10) }) }
            for (v in listOf(headerView, alertBanner, connCard, telCard, chkCard, planCard, mapCard, missionCard, mapToolsCard, logCard)) scrollRoot.addView(v, lp())
            // Vertical: el mapa/vídeo ocupa ~60 % del alto de pantalla (mínimo 330 dp).
            val h = maxOf(dp(330), (resources.displayMetrics.heightPixels * 0.6).toInt())
            mapCard.getChildAt(0).visibility = View.VISIBLE
            mapCard.setPadding(dp(14), dp(10), dp(14), dp(12))
            if (!::fsHolder.isInitialized || viewHolder.parent !== fsHolder) viewHolder.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h).apply { topMargin = dp(6) }
            mainFrame.addView(ScrollView(this).apply { addView(scrollRoot) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            mainFrame.orientation = LinearLayout.HORIZONTAL
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(4), dp(2), dp(4)) }
            // Apaisado: sin título y con márgenes mínimos; mapa/vídeo lo más grande posible.
            mapCard.getChildAt(0).visibility = View.GONE
            mapCard.setPadding(dp(4), dp(4), dp(4), dp(4))
            left.addView(alertBanner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
            left.addView(mapCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            if (!::fsHolder.isInitialized || viewHolder.parent !== fsHolder) viewHolder.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(2) }
            mainFrame.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 2.0f))
            // Sin el logo grande en apaisado: el espacio vertical es oro.
            for (v in listOf(headerView, connCard, missionCard, telCard, mapToolsCard, chkCard, planCard, logCard)) scrollRoot.addView(v, lp())
            mainFrame.addView(ScrollView(this).apply { addView(scrollRoot) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
    }
    private lateinit var alertBanner: TextView
    private var lastCalibResult = -1
    private var calibRequested = false
    private lateinit var rthDiscBtn: Button

    // ---------------------------------------------------------------- vuelta a casa automática por batería
    private lateinit var rthBatBtn: Button
    private val prefs by lazy { getSharedPreferences("ajustes", MODE_PRIVATE) }
    private fun rthBatteryLevel() = prefs.getInt("rth_bateria", 30)

    private fun updateRthBatBtn() {
        val l = rthBatteryLevel()
        rthBatBtn.text = if (l == 0) tr("Vuelta a casa por batería: DESACTIVADA") else trf("Vuelta a casa por batería: %1\$s %%", l)
        rthBatBtn.background = GradientDrawable().apply { setColor(if (l == 0) C_AMBER else C_GREY); cornerRadius = dp(8).toFloat() }
    }

    private fun pickRthBattery() {
        val levels = intArrayOf(0, 20, 25, 30, 35, 40)
        val names = levels.map { if (it == 0) tr("Desactivada") else "$it %" + if (it == 30) tr(" (recomendado)") else "" }.toTypedArray()
        AlertDialog.Builder(this).setTitle(tr("Vuelta a casa automática por batería"))
            .setSingleChoiceItems(names, levels.indexOf(rthBatteryLevel()).coerceAtLeast(0)) { d, i ->
                prefs.edit().putInt("rth_bateria", levels[i]).apply()
                updateRthBatBtn(); onLog(trf("Vuelta a casa por batería: %1\$s", names[i])); d.dismiss()
            }.setNegativeButton(tr("Cerrar"), null).show()
    }

    private fun canShowDialog() = !isFinishing && !isDestroyed
    private var rthDialog: AlertDialog? = null

    /**
     * Vuelta a casa automática por batería. Solo con el dron EN EL AIRE de verdad (estacionario o volando; nunca
     * despegando, aterrizando ni esperando lanzamiento), con telemetría actual del dron, y con la batería ≤ umbral
     * durante 10 s seguidos (filtra bajones sueltos al subir). Se da por hecha solo cuando el dron confirma
     * «vuelta a casa en curso»; si no la acepta, se reintenta cada 5 s con alarma.
     */
    private fun checkAutoRth(t: DroneLink.Telemetry) {
        val level = rthBatteryLevel()
        val now = System.currentTimeMillis()
        when (Session.autoRth) {
            2, 3 -> return
            1 -> {
                if (t.navigateHome == "en curso") {
                    Session.autoRth = 2
                    onLog(tr("Vuelta a casa por batería confirmada por el dron ✓"))
                    showAutoRthDialog(t, level)
                } else if (now - Session.autoRthSentAt >= 5000 && link.isConnected && t.droneLinked) {
                    Session.autoRthTries++
                    Session.autoRthSentAt = now
                    onLog(trf("⛔ El dron no ha aceptado la vuelta a casa (%1\$s); reintento %2\$s", tr(t.navigateHome), Session.autoRthTries))
                    alarm(strong = true)
                    link.returnHome()
                    if (Session.autoRthTries == 3) onLog(tr("⛔ VUELTA A CASA NO ACEPTADA: trae el dron a mano con el SkyController"))
                }
                return
            }
        }
        val inAir = t.flyingStateRaw == 2 || t.flyingStateRaw == 3
        if (level == 0 || !inAir || !link.isConnected || !t.droneLinked || t.battery <= 0 || t.battery > level) {
            Session.belowSince = 0L; return
        }
        if (Session.belowSince == 0L) { Session.belowSince = now; return }
        if (now - Session.belowSince < 10_000) return
        if (t.navigateHome == "en curso") { Session.autoRth = 2; onLog(trf("Batería %1\$s %%: el dron ya vuelve a casa", t.battery)); return }
        Session.autoRth = 1; Session.autoRthSentAt = now; Session.autoRthTries = 0
        onLog(trf("⛔ Batería %1\$s %% (umbral %2\$s %%): VUELTA A CASA AUTOMÁTICA", t.battery, level))
        link.returnHome()
        alarm(strong = true)
    }

    private fun showAutoRthDialog(t: DroneLink.Telemetry, level: Int) {
        if (!canShowDialog()) return
        rthDialog?.dismiss()
        rthDialog = AlertDialog.Builder(this)
            .setTitle(trf("Volviendo a casa · batería %1\$s %%", t.battery))
            .setMessage(trf("La batería ha bajado del %1\$s %%, así que el dron ha abandonado el plan y vuelve a casa.\n\n", level) +
                tr("El progreso queda guardado: tras cambiar la batería podrás REANUDAR la misión donde se quedó.\n\n") +
                tr("Para pilotar a mano: pulsa «Cancelar vuelta» (queda en estacionario) y usa los sticks del SkyController."))
            .setNegativeButton(tr("Cancelar vuelta")) { _, _ ->
                Session.autoRth = 3
                link.cancelReturnHome(); onLog(tr("Vuelta automática cancelada por el piloto (el dron queda en estacionario)"))
            }
            .setPositiveButton("OK", null).show()
    }

    // ---------------------------------------------------------------- mapa | vídeo
    private lateinit var viewHolder: FrameLayout
    private lateinit var videoBox: FrameLayout
    private lateinit var videoView: VideoView
    private lateinit var videoWait: TextView
    private lateinit var osd: TextView
    /** HUD tipo cabina (como Racoon FreeFlight) sobre el vídeo y sobre el mapa. */
    private lateinit var mainHud: HudView
    private lateinit var hudBtn: Button
    private var hudFlightStart = 0L; private var hudLastFlightMs = 0L; private var hudFlown = 0.0
    private var hudLast: LatLon? = null; private var hudHistAt = 0L
    private lateinit var mapTab: Button
    private lateinit var videoTab: Button
    private lateinit var tabsRow: View
    private lateinit var thermalTab: Button
    private lateinit var thermalCfgTab: Button
    private lateinit var thermalOverlay: ThermalOverlay
    private val scanHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var scanBusy = false
    @Volatile private var wasHot = false
    private var lastDiagAt = 0L
    /** Diagnóstico de la lectura térmica en el registro, como mucho cada 15 s. */
    private fun thermalDiag(msg: String) {
        val now = System.currentTimeMillis()
        if (now - lastDiagAt < 15000) return
        lastDiagAt = now; onLog(msg)
    }
    private var lastPlanPlaying = false
    private val scanExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var streamView: View? = null

    private fun setViewMode(video: Boolean) {
        Session.showVideo = video
        tabsRow.visibility = if (link.supportsVideo) View.VISIBLE else View.GONE
        fun tab(b: Button, on: Boolean) { b.background = GradientDrawable().apply { setColor(if (on) C_BLUE else C_GREY); cornerRadius = dp(8).toFloat() } }
        tab(mapTab, !video); tab(videoTab, video)
        flightMap.visibility = if (video) View.GONE else View.VISIBLE
        videoBox.visibility = if (video) View.VISIBLE else View.GONE
        followBtn.isEnabled = !video
        thermalTab.visibility = if (link.hasThermal) View.VISIBLE else View.GONE
        thermalCfgTab.visibility = thermalTab.visibility
        updateThermalOverlay()
        thermalTab.text = if (link.thermalView) tr("🌡 Térmica") else tr("📷 RGB")
        // Enlaces con visor propio (GroundSDK): se pone en lugar del VideoView.
        if (video && streamView == null) link.createStreamView(this)?.let { v ->
            streamView = v
            videoBox.addView(v, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            videoView.visibility = View.GONE
        }
        if (video) { link.videoSink = videoView; link.setVideoEnabled(true) }
        else { link.setVideoEnabled(false); if (link.videoSink === videoView) link.videoSink = null }
        updateOsd(link.telemetry)
        fillHud(link.telemetry)
    }

    private fun updateHudBtn() { if (::hudBtn.isInitialized) hudBtn.text = if (prefs.getBoolean("hud_on", true)) tr("HUD: SÍ") else tr("HUD: NO") }

    /** Rellena el HUD: altura, distancias, velocidades, actitud, batería, señal y, en el vídeo, la casa. */
    private fun fillHud(t: DroneLink.Telemetry) {
        if (!::mainHud.isInitialized) return
        val on = prefs.getBoolean("hud_on", true) && t.connected
        mainHud.visibility = if (on) View.VISIBLE else View.GONE
        if (::osd.isInitialized) osd.visibility = if (on) View.GONE else View.VISIBLE
        if (!on) return
        val h = mainHud
        val video = ::videoBox.isInitialized && videoBox.visibility == View.VISIBLE
        h.showHome = video
        h.roll = t.rollDeg; h.pitch = t.pitchDeg; h.heading = t.yawDeg
        h.alt = t.altitude; h.gs = t.speed; h.air = t.airspeed; h.vs = t.climb
        h.fixedWing = t.droneModel == 2 || t.droneModel == 5 || t.droneModel == 6
        val d = dronePos(t)
        val home = (if (t.homeLat != 500.0) LatLon(t.homeLat, t.homeLon) else null) ?: plan?.homePoint?.let { LatLon(it.lat, it.lon) }
        h.home = if (d != null && home != null) GridPlanner.distance(d, home) else Double.NaN
        h.droneLat = d?.lat ?: 500.0; h.droneLon = d?.lon ?: 500.0
        h.homeLat = home?.lat ?: 500.0; h.homeLon = home?.lon ?: 500.0
        h.camTilt = link.gimbalPitch() ?: 0.0; h.camPan = 0.0; h.stabMode = 0
        h.hfov = if (link.hasThermal) link.thermalFov().first else 80.0
        h.videoRect.set(0f, 0f, viewHolder.width.toFloat(), viewHolder.height.toFloat())
        h.battery = t.battery; h.sats = t.satellites; h.rssi = t.rssi; h.rssiPct = t.rssiPct; h.linkQ = t.linkQuality
        // Tiempo y recorrido de vuelo: en el aire con más de 2 m y moviéndose; termina al posarse.
        val now = System.currentTimeMillis()
        val flying = !t.altitude.isNaN() && t.altitude > 2.0 && (t.speed.isNaN() || t.speed > 0.5 || t.altitude > 5.0)
        if (flying && hudFlightStart == 0L) { hudFlightStart = now; hudFlown = 0.0; hudLast = null; h.altHist.clear(); h.spdHist.clear() }
        if (!flying && hudFlightStart > 0 && (t.altitude.isNaN() || t.altitude < 1.0)) { hudLastFlightMs = now - hudFlightStart; hudFlightStart = 0L }
        if (hudFlightStart > 0 && d != null) { hudLast?.let { hudFlown += GridPlanner.distance(it, d).let { s -> if (s < 200) s else 0.0 } }; hudLast = d }
        h.flown = if (hudFlightStart > 0 || hudLastFlightMs > 0) hudFlown else Double.NaN
        val ms = if (hudFlightStart > 0) now - hudFlightStart else hudLastFlightMs
        h.flightTime = if (ms > 0) "%d:%02d".format(ms / 60000, ms / 1000 % 60) else ""
        if (now - hudHistAt >= 1000 && !t.altitude.isNaN()) {
            hudHistAt = now
            h.altHist.add(t.altitude); h.spdHist.add(if (t.speed.isNaN()) 0.0 else t.speed * 3.6)
            if (h.altHist.size > 120) h.altHist.removeAt(0); if (h.spdHist.size > 120) h.spdHist.removeAt(0)
        }
        h.update()
    }

    /** Datos superpuestos al vídeo: lo imprescindible para volver a mano. */
    private fun updateOsd(t: DroneLink.Telemetry) {
        if (!::osd.isInitialized || videoBox.visibility != View.VISIBLE) return
        val d = dronePos(t)
        // Casa: la que tiene guardada el dron; si no la ha dicho, la del plan o el primer punto del vuelo.
        val home = (if (t.homeLat != 500.0) LatLon(t.homeLat, t.homeLon) else null)
            ?: plan?.homePoint?.let { LatLon(it.lat, it.lon) } ?: Session.track.firstOrNull()
        homeDist = if (d != null && home != null) GridPlanner.distance(d, home) else Double.NaN
        // Flecha a casa respecto al morro del dron (0 = de frente). Sin rumbo del dron, sin flecha.
        homeRel = if (d != null && home != null && !t.yawDeg.isNaN() && homeDist >= 3) ((GridPlanner.bearing(d, home) - t.yawDeg) % 360 + 360) % 360 else Double.NaN
        val dist = if (homeDist.isNaN()) "—" else "%.0f m".format(homeDist)
        val arrow = if (homeRel.isNaN()) "" else " " + ARROWS[(((homeRel + 22.5) % 360) / 45).toInt()]
        osd.text = buildString {
            append(trf("ALT %1\$s  VEL %2\$s  BAT %3\$s", fmt(t.altitude, 0, "m"), fmt(t.speed, 1, "m/s"), if (t.battery < 0) "—" else "${t.battery}%"))
            append("  ·  " + linkText(t))
            append(trf("\nCASA %1\$s  ·  GPS %2\$s  ·  %3\$s", dist + arrow, if (t.gpsFix) "FIX ${t.satellites}" else "SIN FIX", t.flyingState))
            if (fullscreen) {
                // Para aterrizar a mano (Disco FPV): rumbo y, si hay toma planificada, distancia y rumbo hasta ella.
                val hdg = if (t.yawDeg.isNaN()) "—" else "%03.0f°".format((t.yawDeg + 360) % 360)
                append(trf("\nRUMBO %1\$s", hdg))
                val land = Session.fixedWing.landing
                if (t.droneModel == 2 && land != null && d != null)
                    append(trf("  ·  TOMA %1\$s m al %2\$s°", "%.0f".format(GridPlanner.distance(d, land)), "%03.0f".format(GridPlanner.bearing(d, land))))
            }
        }
        refreshFullscreenAlerts()
        feedGoggles()
        val fresh = link.streamAlive() ?: (System.currentTimeMillis() - videoView.lastFrameAt < 2000)
        if (::thermalTab.isInitialized) {
            val vis = if (link.hasThermal) View.VISIBLE else View.GONE
            if (thermalTab.visibility != vis) { thermalTab.visibility = vis; thermalCfgTab.visibility = vis; updateThermalOverlay() }
        }
        videoWait.visibility = if (fresh) View.GONE else View.VISIBLE
        videoWait.text = if (!link.isConnected) tr("Conecta el dron para ver el vídeo") else tr("Esperando vídeo…")
    }
    private var lastAlertsKey = ""
    private var homeDist = Double.NaN
    private var homeRel = Double.NaN
    private val ARROWS = arrayOf("↑", "↗", "→", "↘", "↓", "↙", "←", "↖")

    /** Calidad del enlace: 1–5 si el dron la da (ANAFI), si no el RSSI en dBm (Disco/Bebop). */
    private fun linkText(t: DroneLink.Telemetry): String {
        val bars = if (t.linkQuality in 1..5) "▮".repeat(t.linkQuality) + "▯".repeat(5 - t.linkQuality) else null
        val dbm = if (t.rssi < 0) "${t.rssi} dBm" else null
        return trf("ENLACE %1\$s", listOfNotNull(bars, dbm).joinToString(" ").ifEmpty { "—" })
    }

    /** 1–5 para colorear el enlace en las gafas: la del dron o, a falta de ella, estimada del RSSI. */
    private fun linkLevel(t: DroneLink.Telemetry): Int = when {
        t.linkQuality in 1..5 -> t.linkQuality
        t.rssi < 0 -> when { t.rssi >= -60 -> 5; t.rssi >= -67 -> 4; t.rssi >= -74 -> 3; t.rssi >= -81 -> 2; else -> 1 }
        else -> -1
    }

    private fun toggleRthOnDisconnect() {
        val t = link.telemetry
        if (!link.isConnected) return
        if (t.rthOnDisconnectReadOnly) { onLog(tr("El dron no permite cambiar este ajuste.")); return }
        val turnOn = t.rthOnDisconnect != 1
        AlertDialog.Builder(this)
            .setTitle(tr("Si se pierde el enlace durante el plan"))
            .setMessage(if (turnOn) tr("El dron abandonará el plan y VOLVERÁ A CASA si pierde el enlace con el mando.")
                        else tr("El dron SEGUIRÁ el plan aunque pierda el enlace (y al terminar aterrizará en la casa del plan)."))
            .setNegativeButton(tr("Cancelar"), null)
            .setPositiveButton(tr("Aplicar")) { _, _ -> link.setReturnHomeOnDisconnect(turnOn) }
            .show()
    }

    // ---------------------------------------------------------------- térmica: lectura y puntos calientes

    private fun loadThermalPrefs() {
        val s = prefs.getString("thermal", null) ?: return
        try {
            val o = org.json.JSONObject(s); val d = ThermalPrefs()
            Session.thermal = ThermalPrefs(
                // El modo «búsqueda» (paleta spot) no funciona en el vídeo de la ANAFI: se convierte en absoluta.
                mode = runCatching { ThermalPaletteMode.valueOf(o.optString("mode")) }.getOrDefault(d.mode)
                    .let { if (it == ThermalPaletteMode.SEARCH) ThermalPaletteMode.ABSOLUTE else it },
                min = o.optDouble("min", d.min), max = o.optDouble("max", d.max), threshold = o.optDouble("threshold", d.threshold),
                alert = o.optBoolean("alert", d.alert), alertTemp = o.optDouble("alertTemp", d.alertTemp),
                missionLock = o.optBoolean("missionLock", d.missionLock), missionMin = o.optDouble("missionMin", d.missionMin),
                missionMax = o.optDouble("missionMax", d.missionMax), ffcPerPass = o.optBoolean("ffcPerPass", d.ffcPerPass),
                alertDelta = o.optDouble("alertDelta", d.alertDelta), pauseOnHot = o.optBoolean("pauseOnHot", d.pauseOnHot))
        } catch (_: Exception) {}
    }

    private fun saveThermalPrefs() {
        val t = Session.thermal
        prefs.edit().putString("thermal", org.json.JSONObject().apply {
            put("mode", t.mode.name); put("min", t.min); put("max", t.max); put("threshold", t.threshold)
            put("alert", t.alert); put("alertTemp", t.alertTemp); put("missionLock", t.missionLock)
            put("missionMin", t.missionMin); put("missionMax", t.missionMax); put("ffcPerPass", t.ffcPerPass)
            put("alertDelta", t.alertDelta); put("pauseOnHot", t.pauseOnHot)
        }.toString()).apply()
    }

    private fun thermalActive() = link.hasThermal && link.thermalView && ::videoBox.isInitialized && videoBox.visibility == View.VISIBLE

    private fun updateThermalOverlay() {
        if (Flavor.ARDUPILOT && Session.thermal.mode != ThermalPaletteMode.CONTRAST) link.applyThermalPrefs()   // térmica analógica: siempre por contraste
        if (!::thermalOverlay.isInitialized) return
        val on = thermalActive()
        thermalOverlay.visibility = if (on) View.VISIBLE else View.GONE
        val t = Session.thermal
        val inMission = t.mode != ThermalPaletteMode.CONTRAST && link.telemetry.planPlaying && t.missionLock && plan?.items?.any { it.command == FlightPlan.CMD_IMAGE_START } == true
        thermalOverlay.prefs = if (inMission) t.copy(mode = ThermalPaletteMode.ABSOLUTE, min = t.missionMin, max = t.missionMax) else t
        thermalOverlay.note = if (inMission) trf("Paleta fija de misión %1\$s–%2\$s °C", t.missionMin.toInt(), t.missionMax.toInt()) else ""
        if (!on) thermalOverlay.result = null
    }

    /** Cada ~0,7 s: copia del fotograma, lectura de temperaturas y aviso si hay algo caliente. */
    private val scanTick: Runnable = object : Runnable {
        override fun run() {
            scanHandler.postDelayed(this, 700)
            if (scanBusy || !thermalActive() || !link.thermalColored) return
            if (link.streamAlive() == false) return   // sin imagen no hay nada que analizar
            val pr = thermalOverlay.prefs
            if (pr.mode == ThermalPaletteMode.RELATIVE) return
            scanBusy = link.captureFrame { bmp ->
                if (bmp == null) { scanBusy = false; thermalDiag(tr("Térmica: no se pudo copiar el fotograma del vídeo.")); return@captureFrame }
                scanExec.execute {
                    val r = try { ThermalScan.analyze(bmp, pr) } catch (_: Throwable) { null }
                    // Aviso solo al APARECER algo caliente (no en cada fotograma mientras siga a la vista).
                    val fire = r != null && r.hot && !wasHot
                    wasHot = r?.hot == true
                    val jpg = if (fire) saveHotJpeg(bmp) else null
                    bmp.recycle()
                    runOnUiThread {
                        scanBusy = false
                        if (isDestroyed || r == null || !thermalActive()) return@runOnUiThread
                        thermalOverlay.result = r
                        val pct = if (r.valid > 0) 100.0 * r.hotPixels / r.valid else 0.0
                        thermalDiag(when {
                            r.valid < 200 -> tr("Térmica: el vídeo no tiene los colores de la paleta (¿el dron no la ha aplicado?).")
                            pr.mode == ThermalPaletteMode.CONTRAST -> trf("Térmica (contraste): %1\$s · caliente %2\$s %% de la imagen.", r.colors, "%.1f".format(pct))
                            pr.mode == ThermalPaletteMode.ABSOLUTE && r.maxC == null -> trf("Térmica: colores de la paleta no reconocidos (%1\$s muestras válidas).", r.valid)
                            else -> trf("Térmica: lectura OK · máx %1\$s · caliente %2\$s %% de la imagen.", r.maxC?.let { "%.1f °C".format(it) } ?: "—", "%.1f".format(pct))
                        } + " [" + pr.mode.name + " · " + r.colors + "]")
                        if (fire) onHotspot(r, jpg)
                    }
                }
            }
            if (!scanBusy) thermalDiag(tr("Térmica: el visor de vídeo aún no permite copiar fotogramas."))
        }
    }

    /** Foto de la prueba (lo que se veía), con la hora en el nombre. Se llama desde el hilo de análisis. */
    private fun saveHotJpeg(bmp: android.graphics.Bitmap): String? = try {
        val dir = java.io.File(getExternalFilesDir(null), "puntos_calientes").apply { mkdirs() }
        val f = java.io.File(dir, "caliente_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ROOT).format(java.util.Date()) + ".jpg")
        f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
        f.absolutePath
    } catch (_: Exception) { null }

    private fun onHotspot(r: ThermalScan.Result, file: String?) {
        val t = link.telemetry
        alarm(strong = false)
        val drone = dronePos(t)
        if (drone == null || !t.gpsFix) {
            onLog(tr("🔥 Punto caliente a la vista, pero el dron no tiene GPS: no se puede marcar en el mapa."))
            return
        }
        // Dónde está el punto en el suelo: rayo desde la cámara (inclinación del gimbal + rumbo + altura).
        val ground = link.gimbalPitch()?.let { pitch -> ThermalScan.projectToGround(drone.lat, drone.lon, t.altitude, t.yawDeg, pitch, r.hx, r.hy, link.thermalFov().first, link.thermalFov().second) }
        val pos = ground ?: drone
        // Mismo sitio que uno ya marcado: solo pita, no duplica la marca (5 m si sabemos dónde está, 25 m si no).
        val dedupe = if (ground != null) 5.0 else 25.0
        if (Session.hotspots.any { GridPlanner.distance(LatLon(it.lat, it.lon), pos) < dedupe }) return
        val now = System.currentTimeMillis()
        val h = Hotspot(pos.lat, pos.lon, t.altitude, r.maxC, now, file, ground != null)
        Session.hotspots.add(h)
        val idx = Session.hotspots.size - 1
        HotspotStore.save(this, Session.hotspots)
        flightMap.hotspots = Session.hotspots.map { LatLon(it.lat, it.lon) }
        // Foto a la galería con la posición del punto en el EXIF (fuera del hilo principal).
        if (file != null) scanExec.execute {
            val pub = HotspotStore.geotagAndPublish(applicationContext, file, h, idx + 1)
            if (pub != null) runOnUiThread {
                if (idx < Session.hotspots.size && Session.hotspots[idx].time == h.time) {
                    Session.hotspots[idx] = h.copy(file = pub); HotspotStore.save(this, Session.hotspots)
                }
            }
        }
        val coords = "%.6f".format(java.util.Locale.ROOT, pos.lat) + ", " + "%.6f".format(java.util.Locale.ROOT, pos.lon)
        val temp = r.maxC?.let { "%.1f °C".format(it) + (r.medianC?.let { m -> " (" + trf("entorno %1\$s", "%.0f °C".format(m)) + ")" } ?: "") }
            ?: ">" + "%.0f °C".format(Session.thermal.threshold)
        onLog(if (ground != null) trf("🔥 Punto caliente %1\$s: %2\$s en %3\$s (posición en el suelo, ±%4\$s m).", Session.hotspots.size, temp, coords, "%.0f".format(maxOf(2.0, t.altitude * 0.08)))
              else trf("🔥 Punto caliente %1\$s: %2\$s, %3\$s (alt %4\$s m). Está bajo el dron o por delante, según la cámara.",
                  Session.hotspots.size, temp, coords, if (t.altitude.isNaN()) "—" else "%.0f".format(t.altitude)))
        if (Session.thermal.pauseOnHot && t.planPlaying) inspectHotspot()
    }

    /** Lista de puntos calientes: ver en el mapa, ir con Google Maps, compartir, foto; exportar CSV/KML. */
    private fun hotspotsDialog() {
        val list = Session.hotspots.toList()
        if (list.isEmpty()) { Toast.makeText(this, tr("No hay puntos calientes"), Toast.LENGTH_SHORT).show(); return }
        val items = list.mapIndexed { i, h -> HotspotStore.label(i, h) + "\n" + HotspotStore.coords(h) }.toTypedArray()
        AlertDialog.Builder(this).setTitle(trf("Puntos calientes (%1\$s)", list.size))
            .setItems(items) { _, i -> hotspotActions(i, list[i]) }
            .setNeutralButton(tr("CSV")) { _, _ -> HotspotStore.exportCsv(this, list) }
            .setPositiveButton(tr("KML")) { _, _ -> exportFlightKml() }
            .setNegativeButton(tr("Cerrar"), null).show()
    }

    private fun hotspotActions(i: Int, h: Hotspot) {
        val acts = arrayOf(tr("Ver en el mapa"), tr("Ir con Google Maps"), tr("Compartir coordenadas"), tr("Ver foto"))
        AlertDialog.Builder(this).setTitle(HotspotStore.label(i, h)).setItems(acts) { _, k ->
            when (k) {
                0 -> {
                    setViewMode(false)
                    val d = 0.0004
                    follow = false; updateFollowBtn()
                    flightMap.fit(listOf(LatLon(h.lat - d, h.lon - d), LatLon(h.lat + d, h.lon + d)))
                }
                1 -> HotspotStore.openInMaps(this, i, h)
                2 -> HotspotStore.shareOne(this, i, h)
                else -> HotspotStore.openPhoto(this, h)
            }
        }.show()
    }

    /** Inspección: parar la misión, foto con la cámara del dron (RGB + térmica, con GPS en la foto) y seguir. */
    private var inspecting = false
    private fun inspectHotspot() {
        if (inspecting) return
        inspecting = true
        link.pauseMission()
        onLog(tr("Misión en pausa para fotografiar el punto caliente…"))
        alertBanner.postDelayed({
            if (isDestroyed) { inspecting = false; return@postDelayed }
            val ok = link.takePhoto()
            onLog(if (ok) tr("📸 Foto del punto caliente hecha (va con la posición GPS del dron).") else tr("La cámara ya estaba disparando las fotos del plan: el punto queda en esas fotos."))
            alertBanner.postDelayed({
                inspecting = false
                if (isDestroyed) return@postDelayed
                val tt = link.telemetry
                // Solo reanudar si nadie ha tocado nada: ni vuelta a casa, ni aterrizaje, ni el plan ya en marcha.
                if (!tt.planPlaying && tt.navigateHome != "en curso" && tt.flyingStateRaw in 1..4) { link.resumeMission(); onLog(tr("Misión reanudada.")) }
                else onLog(tr("No reanudo la misión: ha cambiado algo mientras tanto. Sigue tú."))
            }, 3500)
        }, 2500)
    }

    private fun thermalDialog() {
        if (link.thermalSettings(this)) return   // térmica analógica (ArduPilot): ajustes propios
        val t = Session.thermal
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        fun num(lbl: String, v: Double): EditText {
            box.addView(TextView(this).apply { text = lbl; setTextColor(C_DIM); textSize = 12f })
            return EditText(this).apply {
                setText(if (v == Math.floor(v)) v.toInt().toString() else v.toString())
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
                box.addView(this)
            }
        }
        fun chk(lbl: String, v: Boolean) = CheckBox(this).apply { text = lbl; isChecked = v; box.addView(this) }
        box.addView(TextView(this).apply { text = tr("Vídeo térmico"); setTextColor(Color.WHITE); textSize = 15f; setTypeface(null, Typeface.BOLD) })
        val modes = listOf(ThermalPaletteMode.ABSOLUTE to tr("Absoluta: colores = °C fijos (lee temperaturas y avisa)"),
            ThermalPaletteMode.RELATIVE to tr("Relativa: máximo contraste, sin temperaturas ni avisos"))
        val rg = RadioGroup(this)
        modes.forEachIndexed { i, (m, l) -> rg.addView(RadioButton(this).apply { id = 100 + i; text = l; isChecked = t.mode == m }) }
        box.addView(rg)
        // Ajustes rápidos: rellenan los campos de abajo (luego «Aplicar»).
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        box.addView(TextView(this).apply { text = tr("Ajustes rápidos"); setTextColor(C_DIM); textSize = 12f; setPadding(0, dp(6), 0, 0) })
        box.addView(presetRow)
        val eMin = num(tr("Absoluta: mínimo (°C)"), t.min)
        val eMax = num(tr("Absoluta: máximo (°C)"), t.max)
        val cAlert = chk(tr("Avisar y marcar en el mapa los puntos calientes"), t.alert)
        val eAlert = num(tr("Absoluta: avisar a partir de (°C)"), t.alertTemp)
        box.addView(TextView(this).apply { text = tr("Misión (mosaico térmico)"); setTextColor(Color.WHITE); textSize = 15f; setTypeface(null, Typeface.BOLD); setPadding(0, dp(12), 0, 0) })
        val cLock = chk(tr("Paleta fija durante la misión (mismos colores en todas las fotos)"), t.missionLock)
        val eMMin = num(tr("Misión: mínimo (°C)"), t.missionMin)
        val eMMax = num(tr("Misión: máximo (°C)"), t.missionMax)
        val cFfc = chk(tr("Calibrar el sensor en cada giro (no a mitad de pasada)"), t.ffcPerPass)
        box.addView(TextView(this).apply { text = tr("Inspección (placas solares, búsqueda nocturna)"); setTextColor(Color.WHITE); textSize = 15f; setTypeface(null, Typeface.BOLD); setPadding(0, dp(12), 0, 0) })
        val eDelta = num(tr("Avisar si algo está X °C por encima de su entorno (0 = no). Placas: 10–15"), t.alertDelta)
        val cPause = chk(tr("En misión: al ver un punto caliente, parar, hacer foto y seguir"), t.pauseOnHot)
        fun preset(lbl: String, lo: Int, hi: Int, alertAt: Int, delta: Int, pause: Boolean) = presetRow.addView(
            Button(this).apply {
                text = lbl; textSize = 12f; isAllCaps = false
                setOnClickListener {
                    rg.check(100); eMin.setText(lo.toString()); eMax.setText(hi.toString()); eAlert.setText(alertAt.toString())
                    eDelta.setText(delta.toString()); cAlert.isChecked = true; cPause.isChecked = pause
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Persona: la piel da 28–34 °C de cerca, pero desde el aire una cabeza ocupa 1–3 píxeles y se mezcla con el
        // suelo: se ve a 22–27 °C. Aviso a 25 °C o 5 °C por encima del suelo (lo que llegue antes): sirve con ropa y con frío.
        preset(tr("Persona"), 0, 40, 25, 5, false)
        // Placas solares: célula defectuosa 10–20 °C más caliente que sus vecinas; con sol el panel ronda 40–60 °C.
        preset(tr("Placas solares"), 10, 90, 85, 12, true)
        // Rescoldos / incendio: brasas muy por encima del suelo.
        preset(tr("Rescoldos"), 0, 150, 60, 0, false)
        box.addView(TextView(this).apply {
            setTextColor(C_DIM); textSize = 12f; setPadding(0, dp(8), 0, 0)
            text = tr("La lectura en pantalla es aproximada (±2–3 °C): sirve para encontrar personas, animales o rescoldos, no para medir con certificado. Para un mosaico, elige un rango que cubra todo el terreno (p. ej. 0–40 °C en verano a primera hora).")
        })
        AlertDialog.Builder(this).setTitle(tr("Térmica")).setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton(tr("Cancelar"), null)
            .setNeutralButton(tr("Borrar puntos")) { _, _ -> Session.hotspots.clear(); HotspotStore.save(this, Session.hotspots); flightMap.hotspots = emptyList(); onLog(tr("Puntos calientes borrados.")) }
            .setPositiveButton(tr("Aplicar")) { _, _ ->
                fun v(e: EditText, d: Double) = e.text.toString().replace(',', '.').toDoubleOrNull() ?: d
                val lo = v(eMin, t.min).coerceIn(-40.0, 395.0); val hi = v(eMax, t.max).coerceIn(lo + 5, 400.0)
                val mlo = v(eMMin, t.missionMin).coerceIn(-40.0, 395.0); val mhi = v(eMMax, t.missionMax).coerceIn(mlo + 5, 400.0)
                val at = v(eAlert, t.alertTemp)
                if (at < lo || at >= hi) Toast.makeText(this, trf("El aviso (%1\$s °C) debe estar dentro del rango %2\$s–%3\$s °C o nunca saltará.", at.toInt(), lo.toInt(), hi.toInt()), Toast.LENGTH_LONG).show()
                Session.thermal = t.copy(mode = modes.getOrNull(rg.checkedRadioButtonId - 100)?.first ?: t.mode,
                    min = lo, max = hi,
                    alert = cAlert.isChecked, alertTemp = at, missionLock = cLock.isChecked,
                    missionMin = mlo, missionMax = mhi, ffcPerPass = cFfc.isChecked,
                    alertDelta = v(eDelta, t.alertDelta).coerceIn(0.0, 100.0), pauseOnHot = cPause.isChecked)
                saveThermalPrefs()
                link.applyThermalPrefs()
                updateThermalOverlay()
            }.show()
    }

    private fun alarm(strong: Boolean) {
        try {
            val v = getSystemService(VIBRATOR_SERVICE) as android.os.Vibrator
            v.vibrate(android.os.VibrationEffect.createWaveform(
                if (strong) longArrayOf(0, 600, 250, 600, 250, 600) else longArrayOf(0, 350, 200, 350), -1))
        } catch (_: Throwable) {}
        try {
            val tg = android.media.ToneGenerator(android.media.AudioManager.STREAM_ALARM, if (strong) 100 else 70)
            tg.startTone(if (strong) android.media.ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK else android.media.ToneGenerator.TONE_PROP_BEEP2, if (strong) 2000 else 600)
            alertBanner.postDelayed({ tg.release() }, 2500)
        } catch (_: Throwable) {}
    }

    /** Batería y avisos: banner fijo arriba + alarmas al 30 % y al 20 % en vuelo. */
    private fun updateAlerts(t: DroneLink.Telemetry) {
        val airborne = t.flyingStateRaw in 1..4 || t.flyingStateRaw in 7..8
        val alerts = ArrayList(t.alerts())
        val rem = missionRemainingMin(t)
        val bat = FlightRecorder.minutesTo(20, t.battery)
        if (airborne && rem != null && bat != null && bat < rem + 2)
            alerts.add(trf("⚠ La batería puede no llegar al final del plan (≈%1\$s min de batería, ≈%2\$s min de plan)", "%.0f".format(bat), "%.0f".format(rem)))
        if (airborne && t.battery in 0..20) alerts.add(0, trf("⛔ Batería %1\$s %%: vuelve a casa", t.battery))
        else if (airborne && t.battery in 21..30) alerts.add(trf("⚠ Batería %1\$s %%", t.battery))
        if (!link.isConnected && FlightRecorder.recording) alerts.add(0, tr("⛔ ENLACE PERDIDO en vuelo"))
        if (Session.autoRth == 1) alerts.add(0, tr("⛔ VUELTA A CASA POR BATERÍA: el dron aún no la ha aceptado"))
        else if (Session.autoRth == 2 && t.navigateHome == "en curso") alerts.add(0, tr("⛔ VOLVIENDO A CASA por batería"))

        alertBanner.visibility = if (alerts.isEmpty()) View.GONE else View.VISIBLE
        if (alerts.isEmpty()) refreshFullscreenAlerts()
        if (alerts.isNotEmpty()) {
            alertBanner.text = alerts.joinToString("\n")
            val critical = alerts.any { it.startsWith("⛔") }
            alertBanner.background = GradientDrawable().apply { setColor(if (critical) C_RED else C_AMBER); cornerRadius = dp(8).toFloat() }
            val key = alerts.joinToString("|")
            if (key != lastAlertsKey && alerts.any { it !in lastAlertsKey.split("|") } && critical) alarm(strong = true)
            lastAlertsKey = key
        } else lastAlertsKey = ""

        if (!airborne) { if (t.flyingStateRaw == 0) { Session.batteryAlarmLevel = 0; Session.autoRth = 0; Session.belowSince = 0L }; return }
        checkAutoRth(t)
        if (t.battery in 0..20 && Session.batteryAlarmLevel < 2) {
            Session.batteryAlarmLevel = 2; alarm(strong = true)
            if (canShowDialog() && t.navigateHome != "en curso" && (rthBatteryLevel() == 0 || Session.autoRth == 3)) AlertDialog.Builder(this)
                .setTitle(trf("Batería %1\$s %%", t.battery))
                .setMessage(tr("Conviene volver ya. ¿Ordenar VOLVER A CASA?"))
                .setNegativeButton(tr("Seguir"), null)
                .setPositiveButton(tr("VOLVER A CASA")) { _, _ -> link.returnHome() }.show()
        } else if (t.battery in 21..30 && Session.batteryAlarmLevel < 1) {
            Session.batteryAlarmLevel = 1; alarm(strong = false); onLog(trf("Batería al %1\$s %%", t.battery))
        }
    }

    /** Minutos aproximados de plan pendiente (ruta restante + giros). Null sin plan en curso. */
    private fun missionRemainingMin(t: DroneLink.Telemetry): Double? {
        val p = plan ?: return null
        if (t.planStateRaw != 0 && t.planStateRaw != 2) return null
        val wps = p.waypoints
        val done = if (t.missionItem >= 0) wps.count { it.index <= t.missionItem } else 0
        if (done >= wps.size) return 0.0
        var len = 0.0
        var prev = dronePos(t) ?: LatLon(wps[done].lat, wps[done].lon)
        for (i in done until wps.size) { val w = LatLon(wps[i].lat, wps[i].lon); len += GridPlanner.distance(prev, w); prev = w }
        // Velocidad media realista ~7 m/s y ~6 s por waypoint (frenar, pausa, girar, acelerar). Se calibrará con vuelos reales.
        return (len / 7.0 + (wps.size - done) * 6.0) / 60.0
    }

    /** KML con el plan cargado y el rastro del último vuelo. */
    private fun exportFlightKml() {
        val d = KmlExport.Doc(trf("Racoon AgroMapper · %1\$s", planName.ifEmpty { "vuelo" }))
        plan?.let { KmlExport.addPlan(d, it, planName) }
        val f = FlightRecorder.lastFlight(this)
        var name = planName.ifEmpty { "plan" }
        if (f != null) { d.line(trf("Vuelo %1\$s", f.name.removeSuffix(".csv")), KmlExport.trackFromCsv(f), "vuelo"); name = "vuelo ${f.name.removeSuffix(".csv")}" }
        for ((i, h) in Session.hotspots.withIndex())
            d.point(trf("Punto caliente %1\$s · %2\$s · %3\$s", i + 1, h.tempC?.let { "%.1f °C".format(it) } ?: "—",
                java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(h.time))), LatLon(h.lat, h.lon), "caliente")
        if (plan == null && f == null && Session.hotspots.isEmpty()) { Toast.makeText(this, tr("No hay plan ni vuelos que exportar"), Toast.LENGTH_SHORT).show(); return }
        KmlExport.saveAndShare(this, name, d.build())
    }

    private fun shareLastFlight() {
        val f = FlightRecorder.lastFlight(this)
        if (f == null) { Toast.makeText(this, tr("Aún no hay vuelos registrados"), Toast.LENGTH_SHORT).show(); return }
        val text = try { trf("Vuelo %1\$s\n", f.name) + FlightRecorder.summarize(f) + tr("\n\n== CSV ==\n") + f.readText() } catch (e: Exception) { trf("Error: %1\$s", e.message) }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(tr("text/plain"))
            .putExtra(Intent.EXTRA_SUBJECT, trf("Racoon AgroMapper vuelo %1\$s", f.name))
            .putExtra(Intent.EXTRA_TEXT, if (text.length > 400_000) text.take(400_000) else text), tr("Enviar log de vuelo")))
    }
    private lateinit var flightMap: MapView
    private lateinit var flightInfo: TextView
    private lateinit var followBtn: Button
    private var follow = true

    private fun updateFollowBtn() {
        followBtn.text = if (follow) tr("Seguir dron: SÍ") else tr("Seguir dron: NO")
    }

    private fun dronePos(t: DroneLink.Telemetry): LatLon? =
        if (t.lat == 500.0 || t.lon == 500.0 || (t.lat == 0.0 && t.lon == 0.0)) null else LatLon(t.lat, t.lon)

    private fun centerOnDrone() {
        dronePos(link.telemetry)?.let { flightMap.setCenter(it, if (flightMap.zoom < 15) 17.0 else null) }
    }

    private fun fitFlightMap() {
        val pts = ArrayList<LatLon>()
        plan?.waypoints?.forEach { pts.add(LatLon(it.lat, it.lon)) }
        dronePos(link.telemetry)?.let { pts.add(it) }
        if (pts.size >= 2) flightMap.fit(pts) else pts.firstOrNull()?.let { flightMap.setCenter(it, 17.0) }
    }

    /** Pinta el plan en el mapa de vuelo. */
    private fun showPlanOnMap(p: FlightPlan) {
        flightMap.route = p.waypoints.map { LatLon(it.lat, it.lon) }
        flightMap.home = p.homePoint?.let { LatLon(it.lat, it.lon) }
        flightMap.routeDone = 0
        flightMap.post { fitFlightMap() }
    }

    /** Actualiza dron, rastro y progreso en el mapa de vuelo. */
    private fun updateFlightMap(t: DroneLink.Telemetry) {
        val d = dronePos(t)
        flightMap.drone = d
        flightMap.droneYaw = if (t.yawDeg.isNaN()) null else t.yawDeg
        val airborne = t.flyingStateRaw in 1..4 || t.flyingStateRaw == 7 || t.planStateRaw == 0
        if (d != null && airborne) {
            val last = Session.track.lastOrNull()
            if (last == null || GridPlanner.distance(last, d) > 1.5) {
                Session.track.add(d)
                if (Session.track.size > 6000) Session.track.subList(0, 1000).clear()
                flightMap.track = Session.track.toList()
            }
            if (follow) flightMap.setCenter(d)
        }
        val p = plan
        val wps = p?.waypoints ?: emptyList()
        val doneWp = if (t.missionItem >= 0) wps.count { it.index <= t.missionItem } else 0
        flightMap.routeDone = doneWp
        flightInfo.text = buildString {
            append(if (wps.isNotEmpty()) trf("WP %1\$s/%2\$s", doneWp, wps.size) else tr("Sin plan"))
            if (!t.altitude.isNaN()) append("  ·  ${"%.0f".format(t.altitude)} m")
            if (!t.speed.isNaN()) append("  ·  ${"%.1f".format(t.speed)} m/s")
            if (t.battery >= 0) append(trf("  ·  bat %1\$s %%", t.battery))
            FlightRecorder.drainPerMin()?.let { r ->
                append(trf("\nBatería: ≈%1\$s min hasta 20 %% (gasta %2\$s %%/min)", "%.0f".format(FlightRecorder.minutesTo(20, t.battery) ?: 0.0), "%.1f".format(r)))
            }
            missionRemainingMin(t)?.let { append(trf("\nPlan restante ≈ %1\$s min", "%.0f".format(it))) }
            if (FlightRecorder.recording) append(trf("  ·  en el aire %1\$s min", "%.1f".format(FlightRecorder.elapsedS / 60)))
            val home = p?.homePoint
            if (d != null && home != null) append(trf("\nA casa: %1\$s m", "%.0f".format(FlightPlan.haversine(d.lat, d.lon, home.lat, home.lon))))
            if (d == null) append(tr("\nPosición del dron: esperando GPS…"))
        }
    }

    override fun onPause() {
        super.onPause()
        scanHandler.removeCallbacksAndMessages(null)
    }

    override fun onResume() {
        super.onResume()
        scanHandler.removeCallbacksAndMessages(null)
        scanHandler.postDelayed(scanTick, 1000)
        if (::flightMap.isInitialized) flightMap.hotspots = Session.hotspots.map { LatLon(it.lat, it.lon) }
        if (Session.planVersion != shownPlanVersion) {
            shownPlanVersion = Session.planVersion
            plan?.let { showPlan(it); onLog(trf("Plan listo: %1\$s (%2\$s ítems, estimado %3\$s min). Pulsa «Subir al dron».", planName, it.items.size, "%.1f".format(Session.plannerEstimateS / 60))) }
            refreshButtons()
        }
    }

    private fun pickSavedPlan() {
        val files = PlanStore.plans(this)
        if (files.isEmpty()) { Toast.makeText(this, tr("Aún no hay planes guardados: usa «Planificar en el mapa»"), Toast.LENGTH_LONG).show(); return }
        AlertDialog.Builder(this).setTitle(tr("Planes guardados"))
            .setItems(files.map { it.name.removeSuffix(".mavlink") }.toTypedArray()) { _, i ->
                try {
                    val p = FlightPlan.parse(files[i].readText())
                    Session.setPlan(p, files[i].name)
                    shownPlanVersion = Session.planVersion
                    showPlan(p); onLog(trf("Plan cargado: %1\$s", files[i].name))
                    refreshButtons()
                } catch (e: Exception) { onLog(trf("Plan no válido: %1\$s", e.message)) }
            }.show()
    }

    override fun onDestroy() {
        scanHandler.removeCallbacksAndMessages(null)
        scanExec.shutdown()
        flightMap.release() // la vista es de esta pantalla; el rastro vive en Session
        rthDialog?.dismiss(); rthDialog = null
        // Esta pantalla muere: que el enlace no le mande más telemetría (ni abra diálogos sobre ella).
        // Si es una recreación, la nueva pantalla vuelve a ponerse como oyente en onCreate.
        if (link.listener === this) link.listener = object : DroneLink.Listener {
            override fun onTelemetry(t: DroneLink.Telemetry) {}
            override fun onLog(msg: String) { Session.logLines.addFirst(msg) }
        }
        if (link.videoSink === videoView) link.videoSink = null
        if (streamView != null) { link.releaseStreamView(); streamView = null }
        if (isFinishing) link.setVideoEnabled(false)
        // Solo al salir de verdad (atrás); un cambio de configuración no debe cortar el enlace en vuelo.
        if (isFinishing) {
            link.disconnect()
            Session.link = null
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun card(title: String): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(14), dp(10), dp(14), dp(12))
        c.background = GradientDrawable().apply { setColor(C_CARD); cornerRadius = dp(10).toFloat() }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, 0, 0, dp(10))
        c.layoutParams = lp
        c.addView(TextView(this).apply {
            text = title.uppercase(Locale.ROOT); setTextColor(C_DIM); textSize = 11f
            letterSpacing = 0.08f; typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(6))
        })
        return c
    }

    private fun label(size: Float = 14f, mono: Boolean = false) = TextView(this).apply {
        setTextColor(C_TEXT); textSize = size
        if (mono) typeface = Typeface.MONOSPACE
    }

    private fun button(text: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; setTextColor(Color.WHITE); textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply { setColor(color); cornerRadius = dp(8).toFloat() }
        minHeight = dp(52)
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        for ((i, v) in views.withIndex()) {
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            lp.setMargins(if (i == 0) 0 else dp(4), dp(4), if (i == views.size - 1) 0 else dp(4), dp(4))
            r.addView(v, lp)
        }
        return r
    }

    private fun buildUi(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(12), dp(12), dp(12), dp(12))
        root.setBackgroundColor(C_BG)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        val logoId = resources.getIdentifier("logo_racoonair", "drawable", packageName)
        if (logoId != 0) root.addView(android.widget.ImageView(this).apply {
            logoView = this
            setImageResource(logoId); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(10).toFloat() }
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120)).apply { bottomMargin = dp(10) })
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(this).apply {
            text = tr("Racoon AgroMapper"); setTextColor(C_TEXT); textSize = 22f; typeface = Typeface.DEFAULT_BOLD
        })
        titles.addView(TextView(this).apply {
            val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Throwable) { "?" }
            text = tr("for Parrot ") + Flavor.TITLE + trf(" · v%1\$s · app no oficial", ver); setTextColor(C_DIM); textSize = 12f
        })
        titles.addView(TextView(this).apply {
            text = tr("Hecho a cuatro manos con Claude"); setTextColor(0xFFD97757.toInt()); textSize = 11f
            setTypeface(typeface, Typeface.ITALIC)
        })
        header.addView(titles)
        root.addView(header); headerView = header
        alertBanner = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(12), dp(10), dp(12), dp(10)); visibility = View.GONE
        }
        root.addView(alertBanner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })

        // Conexión
        val conn = card(tr("Conexión"))
        modeSpinner = Spinner(this)
        modeSpinner.adapter = object : ArrayAdapter<ConnectChoice>(this, android.R.layout.simple_spinner_item, choices) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply { setTextColor(C_TEXT); textSize = 15f }
        }.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        conn.addView(modeSpinner)
        choices.indexOfFirst { it.platform == link.platform }.takeIf { it >= 0 }?.let { modeSpinner.setSelection(it) }
        connText = label(14f)
        conn.addView(connText)
        connectBtn = button(tr("Conectar"), C_BLUE) { onConnectClicked() }
        conn.addView(row(connectBtn))
        root.addView(conn); connCard = conn

        // Telemetría
        val tel = card(tr("Telemetría"))
        telemText = label(14f, mono = true)
        tel.addView(telemText)
        root.addView(tel); telCard = tel

        // Pre-vuelo
        val chk = card(tr("Comprobaciones del dron para el plan"))
        checksText = label(14f, mono = true)
        chk.addView(checksText)
        root.addView(chk); chkCard = chk

        // Plan
        val pl = card(tr("Plan de vuelo"))
        planText = label(13f, mono = true)
        planText.text = tr("Sin plan cargado.")
        pl.addView(planText)
        uploadBtn = button(tr("Subir al dron"), C_BLUE) { onUploadClicked() }
        pl.addView(row(button(tr("🗺  PLANIFICAR EN EL MAPA"), C_GREEN) {
            startActivity(Intent(this, PlannerActivity::class.java))
        }))
        pl.addView(row(button(tr("Planes guardados"), C_GREY) { pickSavedPlan() }, button(tr("Cargar fichero"), C_GREY) { pickPlan() }))
        pl.addView(row(uploadBtn))
        // La Sequoia solo existe en la app de Bluegrass/Disco; en la de ANAFI la calibración es la de la térmica.
        if (!Flavor.ARDUPILOT) pl.addView(row(button(if (Flavor.FIXED_WING) tr("Calibración de cámara (Sequoia / térmica)") else tr("Calibración de la cámara térmica"), C_GREY) { onCalibrateClicked() }))
        if (Flavor.FIXED_WING) pl.addView(row(button(tr("📷  Enviar el plan a la Sequoia (por WiFi)"), C_GREY) { onSequoiaClicked() }))
        if (Flavor.FIXED_WING && !Flavor.ARDUPILOT) pl.addView(row(button(tr("🌱  Prueba de NDVI en vivo (Sequoia)"), C_GREY) { onLiveNdviTest() }))
        pl.addView(row(button(tr("🌤  Meteo y Kp: ¿se puede volar?"), C_BLUE) { onWeatherClicked() }))
        root.addView(pl); planCard = pl

        // Mapa en vuelo
        val mc = card(tr("Mapa en vuelo"))
        // Datos de vuelo encima del mapa (como el OSD del vídeo): el hueco entero es para el mapa.
        flightInfo = label(12f, mono = true).apply {
            setTextColor(Color.WHITE); setShadowLayer(4f, 1f, 1f, Color.BLACK)
            setPadding(dp(8), dp(4), dp(8), dp(4)); setBackgroundColor(0x77000000)
        }
        // Selector Mapa | Vídeo: comparten el mismo hueco para no saturar la pantalla.
        mapTab = button(tr("🗺 Mapa"), C_BLUE) { setViewMode(video = false) }
        videoTab = button(tr("🎥 Vídeo"), C_GREY) { setViewMode(video = true) }
        thermalTab = button(tr("🌡 Térmica"), C_GREY) {
            link.setThermalView(!link.thermalView)
            thermalTab.text = if (link.thermalView) tr("🌡 Térmica") else tr("📷 RGB")
            updateThermalOverlay()
        }.apply { visibility = View.GONE }
        thermalCfgTab = button("🎚", C_GREY) { thermalDialog() }.apply { visibility = View.GONE }
        val fsTab = button("⛶", C_GREY) { setFullscreen(true) }
        tabsRow = row(mapTab, videoTab, thermalTab, thermalCfgTab, fsTab)
        mc.addView(tabsRow)
        viewHolder = FrameLayout(this)
        flightMap = MapView(this)
        viewHolder.addView(flightMap, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        viewHolder.addView(flightInfo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        videoBox = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE }
        videoView = VideoView(this)
        videoBox.addView(videoView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        videoWait = TextView(this).apply { setTextColor(C_DIM); textSize = 14f; gravity = Gravity.CENTER; text = tr("Esperando vídeo…") }
        videoBox.addView(videoWait, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        osd = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f; typeface = Typeface.MONOSPACE
            setShadowLayer(4f, 1f, 1f, Color.BLACK); setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(0x66000000)
        }
        videoBox.addView(osd, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        thermalOverlay = ThermalOverlay(this).apply { visibility = View.GONE }
        videoBox.addView(thermalOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        viewHolder.addView(videoBox, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        mainHud = HudView(this)
        viewHolder.addView(mainHud, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        mc.addView(viewHolder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(330)).apply { topMargin = dp(6) })
        root.addView(mc); mapCard = mc

        // Opciones del mapa: aparte, para no quitarle sitio (en apaisado van en la columna derecha, bajando).
        val mt = card(tr("Mapa: opciones y registros"))
        followBtn = button(tr("Seguir dron: SÍ"), C_BLUE) { follow = !follow; updateFollowBtn(); if (follow) centerOnDrone() }
        mt.addView(row(followBtn, button(tr("Ver plan"), C_GREY) { follow = false; updateFollowBtn(); fitFlightMap() }))
        mt.addView(row(button(tr("Borrar rastro"), C_GREY) { Session.track.clear(); flightMap.track = emptyList() },
            button(tr("Compartir log"), C_GREY) { shareLastFlight() }))
        mt.addView(row(button(tr("Exportar KML"), C_GREY) { exportFlightKml() }, button(tr("🔥 Puntos calientes"), C_GREY) { hotspotsDialog() }))
        hudBtn = button("", C_GREY) { prefs.edit().putBoolean("hud_on", !prefs.getBoolean("hud_on", true)).apply(); updateHudBtn(); fillHud(link.telemetry) }
        mt.addView(row(hudBtn)); updateHudBtn()
        if (Flavor.FIXED_WING && !Flavor.ARDUPILOT) {
            ndviBtn = button("", C_GREY) { ndviMenu() }
            mt.addView(row(ndviBtn!!))
            flightMap.ndviRotOffset = prefs.getInt("ndvi_rot", 0).toFloat()
            (link as? DroneLink)?.liveDuringPlan = prefs.getBoolean("ndvi_live", true)
            updateNdviBtn()
        }
        root.addView(mt); mapToolsCard = mt

        // Misión
        val ms = card(tr("Misión"))
        startBtn = button(tr("▶  INICIAR MISIÓN"), C_GREEN) { onStartClicked() }
        ms.addView(row(startBtn))
        resumeBtn = button(tr("↻ Reanudar misión"), C_BLUE) { onResumeMissionClicked() }
        ms.addView(row(resumeBtn))
        pauseBtn = button(tr("Pausar"), C_AMBER) { onPauseClicked() }
        ms.addView(row(pauseBtn, button(tr("Parar (estacionario)"), C_AMBER) { if (!justStarted()) link.stopMission() }))
        ms.addView(row(
            button(tr("Volver a casa"), C_BLUE) { link.returnHome() },
            button(tr("Aterrizar"), C_BLUE) { link.land() }
        ))
        rthDiscBtn = button(tr("Si se pierde el enlace: —"), C_GREY) { toggleRthOnDisconnect() }
        ms.addView(row(rthDiscBtn))
        rthBatBtn = button("", C_GREY) { pickRthBattery() }
        updateRthBatBtn()
        ms.addView(row(rthBatBtn))
        val emergency = button(tr("EMERGENCIA · mantener pulsado"), C_RED) {
            Toast.makeText(this, tr("Mantén pulsado para CORTAR MOTORES (el dron cae)"), Toast.LENGTH_SHORT).show()
        }
        emergency.setOnLongClickListener { confirmEmergency(); true }
        ms.addView(row(emergency))
        ms.addView(TextView(this).apply {
            text = tr("Con WiFi directa no hay mandos: el control manual de respaldo es el SkyController. ") +
                tr("Ten FreeFlight Pro o el mando listos para tomar el control.")
            setTextColor(C_DIM); textSize = 12f; setPadding(0, dp(6), 0, 0)
        })
        root.addView(ms); missionCard = ms

        // Registro
        val lg = card(tr("Registro"))
        lg.addView(row(button(tr("Diagnóstico (compartir registro)"), C_GREY) { showDiagnostics() },
            button("🌐 " + (I18n.LANGS[I18n.lang] ?: "Idioma"), C_GREY) { pickLanguage() }))
        lg.addView(row(button(tr("☕ Invítame a un café"), 0xFF5A4632.toInt()) { openUrl("https://www.paypal.me/JMorenoChirveches") },
            button(tr("Código y novedades (GitHub)"), C_GREY) { openUrl("https://github.com/chirver/racoon-agromapper") }))
        logText = label(12f, mono = true)
        logText.movementMethod = ScrollingMovementMethod()
        lg.addView(logText)
        root.addView(lg); logCard = lg

        scrollRoot = root
        mainFrame = LinearLayout(this).apply { setBackgroundColor(C_BG) }
        arrange(resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        // Capa de pantalla completa (vídeo + telemetría + avisos), encima de todo.
        fsHolder = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE }
        fsAlert = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 15f; setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6)); visibility = View.GONE
        }
        val fsBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun fsBtn(t: String, onClick: () -> Unit) = Button(this).apply {
            text = t; textSize = 15f; setTextColor(Color.WHITE); isAllCaps = false
            background = GradientDrawable().apply { setColor(0x88000000.toInt()); cornerRadius = dp(8).toFloat() }
            setPadding(dp(10), 0, dp(10), 0); setOnClickListener { onClick() }
        }
        fsThermal = fsBtn("🌡") { link.setThermalView(!link.thermalView); fsThermal.text = if (link.thermalView) "🌡" else "📷"; thermalTab.text = if (link.thermalView) tr("🌡 Térmica") else tr("📷 RGB"); updateThermalOverlay() }
        fsBtns.addView(fsThermal, LinearLayout.LayoutParams(dp(52), dp(44)).apply { rightMargin = dp(6) })
        if (link.supportsGoggles) fsBtns.addView(fsBtn("👓") { setGoggles(true) }, LinearLayout.LayoutParams(dp(52), dp(44)).apply { rightMargin = dp(6) })
        fsBtns.addView(fsBtn("✕") { setFullscreen(false) }, LinearLayout.LayoutParams(dp(52), dp(44)))
        fsOverlay = FrameLayout(this)
        fsOverlay.addView(fsAlert, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        fsOverlay.addView(fsBtns, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { topMargin = dp(70); rightMargin = dp(8) })
        return FrameLayout(this).apply {
            addView(mainFrame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(fsHolder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    // ---------------------------------------------------------------- pantalla completa (FPV, búsqueda, inspección)

    private lateinit var fsHolder: FrameLayout
    private lateinit var fsOverlay: FrameLayout
    private lateinit var fsAlert: TextView
    private lateinit var fsThermal: Button
    private var fullscreen = false

    /** Vídeo a toda pantalla con la telemetría y los avisos encima. Para aterrizar a mano la Disco (FPV) y para buscar. */
    private fun setFullscreen(on: Boolean) {
        if (on == fullscreen) return
        if (on && !link.supportsVideo) return
        fullscreen = on
        if (on) {
            setViewMode(video = true)
            detach(viewHolder)
            fsHolder.addView(viewHolder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            fsHolder.addView(fsOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            fsHolder.visibility = View.VISIBLE
            fsThermal.visibility = if (link.hasThermal) View.VISIBLE else View.GONE
            fsThermal.text = if (link.thermalView) "🌡" else "📷"
            osd.textSize = 14f
            setSystemBars(hidden = true)
        } else {
            setGoggles(false)
            fsHolder.removeAllViews()
            fsHolder.visibility = View.GONE
            mapCard.addView(viewHolder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(330)).apply { topMargin = dp(6) })
            osd.textSize = 13f
            setSystemBars(hidden = false)
            arrange(resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        }
        refreshFullscreenAlerts()
        updateOsd(link.telemetry)
    }

    // ---------------------------------------------------------------- modo gafas (Cockpitglasses / visores VR)

    private var goggles: View? = null
    private var gogglesGl: GogglesView? = null

    /**
     * Pantalla partida con corrección de lente para meter el móvil en las gafas. Se sale tocando la pantalla
     * (al sacar el móvil de las gafas) o con atrás.
     */
    private fun setGoggles(on: Boolean) {
        if (on == (goggles != null)) return
        if (on && !link.supportsGoggles) return
        if (on) {
            if (!fullscreen) setFullscreen(true)
            val v = GogglesView(this) { surf -> videoView.setExternalSurface(surf) }.also { gogglesGl = it }
            v.setOnClickListener { setGoggles(false) }
            fsHolder.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            goggles = v
            fsOverlay.visibility = View.GONE
            // Brillo al máximo: dentro de las gafas se agradece.
            window.attributes = window.attributes.apply { screenBrightness = 1f }
            onLog(tr("Modo gafas: mete el móvil en las gafas. Para salir, sácalo y toca la pantalla."))
            updateOsd(link.telemetry)
        } else {
            goggles?.let { fsHolder.removeView(it) }
            videoView.setExternalSurface(null)
            goggles = null; gogglesGl = null
            fsOverlay.visibility = View.VISIBLE
            window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
    }

    /** Telemetría y avisos dentro de la imagen de las gafas: dos líneas cortas arriba y la flecha a casa abajo. */
    private fun feedGoggles() {
        if (goggles == null) return
        val t = link.telemetry
        val alert = if (alertBanner.visibility == View.VISIBLE) alertBanner.text.toString() else null
        val color = if (alert?.startsWith("⛔") == true) C_RED else C_AMBER
        val l1 = trf("ALT %1\$s  VEL %2\$s  BAT %3\$s", fmt(t.altitude, 0, "m"), fmt(t.speed, 1, "m/s"), if (t.battery < 0) "—" else "${t.battery}%")
        val hdg = if (t.yawDeg.isNaN()) "—" else "%03.0f°".format((t.yawDeg + 360) % 360)
        val l2 = (if (t.gpsFix) "GPS ${t.satellites}" else tr("SIN GPS")) + "  " + linkText(t) + "  " + trf("RUMBO %1\$s", hdg)
        val homeLabel = if (homeDist.isNaN()) tr("CASA —") else trf("CASA %1\$s", "%.0f m".format(homeDist))
        gogglesGl?.setOverlay("$l1\n$l2", alert, color, homeRel.toFloat(), homeLabel, linkLevel(t))
    }

    private fun setSystemBars(hidden: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let { c ->
                if (hidden) {
                    c.hide(android.view.WindowInsets.Type.systemBars())
                    c.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                } else c.show(android.view.WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (hidden)
                (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
            else View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    /** Los avisos (batería, enlace, vuelta a casa, viento…) se repiten abajo en pantalla completa. */
    private fun refreshFullscreenAlerts() {
        if (!::fsAlert.isInitialized) return
        val show = fullscreen && alertBanner.visibility == View.VISIBLE
        fsAlert.visibility = if (show) View.VISIBLE else View.GONE
        if (show) { fsAlert.text = alertBanner.text; fsAlert.background = alertBanner.background?.constantState?.newDrawable() }
    }

    @Deprecated("Back gesture")
    override fun onBackPressed() {
        if (goggles != null) { setGoggles(false); return }
        if (fullscreen) { setFullscreen(false); return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun setEnabled(b: Button, enabled: Boolean) {
        b.isEnabled = enabled
        b.alpha = if (enabled) 1f else 0.4f
    }

    private lateinit var resumeBtn: Button

    private fun refreshButtons() {
        val ri = if (::resumeBtn.isInitialized) resumeInfo() else null
        if (::resumeBtn.isInitialized) {
            resumeBtn.visibility = if (ri != null) View.VISIBLE else View.GONE
            ri?.let { resumeBtn.text = trf("↻ Reanudar misión desde la pasada %1\$s/%2\$s", it.first + 1, it.second) }
            setEnabled(resumeBtn, ri != null && link.telemetry.planStateRaw != 0 && link.telemetry.planStateRaw != 2)
        }
        val t = link.telemetry
        val connected = link.isConnected
        val busy = connected || link.connecting
        connectBtn.text = if (busy) tr("Desconectar") else tr("Conectar")
        modeSpinner.isEnabled = !busy
        // Plan activo = ejecutando (0) o pausado (2). Mientras tanto no se sube ni se relanza nada.
        val planActive = t.planStateRaw == 0 || t.planStateRaw == 2
        val landed = t.flyingStateRaw == 0
        setEnabled(uploadBtn, connected && plan != null && !planActive && !link.uploading)
        // Disco: se lanza a mano y el plan se inicia ya en el aire (dando círculos). Multirrotor: en tierra.
        val disco = t.droneModel == 2
        val canStart = if (disco) t.flyingStateRaw == 2 || t.flyingStateRaw == 3 else landed
        setEnabled(startBtn, connected && planUploaded && !planActive && canStart)
        startBtn.text = when {
            disco && connected && !canStart -> tr("▶  INICIAR (lanza la Disco primero)")
            connected && !landed && t.flyingStateRaw >= 0 && !disco -> tr("▶  INICIAR (solo en tierra)")
            else -> tr("▶  INICIAR MISIÓN")
        }
        // Pausar/Reanudar se deduce SOLO de lo que informa el dron.
        when (t.planStateRaw) {
            0 -> { pauseBtn.text = tr("Pausar"); setEnabled(pauseBtn, connected) }
            2 -> { pauseBtn.text = tr("Reanudar"); setEnabled(pauseBtn, connected) }
            else -> { pauseBtn.text = tr("Pausar"); setEnabled(pauseBtn, false) }
        }
    }

    // ------------------------------------------------------------------ acciones

    private fun onConnectClicked() {
        if (link.isConnected || link.connecting) link.disconnect()
        else {
            planUploaded = false
            val choice = modeSpinner.selectedItem as ConnectChoice
            // Cambiar de SDK si hace falta: ARSDK3 (Bluegrass/Disco) o GroundSDK (ANAFI).
            if (choice.platform != link.platform) {
                // Cerrar del todo el enlace anterior (y silenciarlo) antes de cambiar de SDK.
                val old = link
                old.listener = object : DroneLink.Listener {
                    override fun onTelemetry(t: DroneLink.Telemetry) {}
                    override fun onLog(msg: String) {}
                }
                old.videoSink = null
                try { old.disconnect() } catch (_: Throwable) {}
                link = Flavor.newLink(choice.platform, applicationContext, this)
                Session.link = link
                onLog(trf("Modo %1\$s", when (choice.platform) { Platform.ANAFI -> "ANAFI (GroundSDK)"; Platform.ARDUPILOT -> "ArduPilot (MAVLink)"; else -> "Bluegrass/Disco (ARSDK)" }))
                setViewMode(Session.showVideo && link.supportsVideo)
            }
            if (choice.platform == Platform.BLUEGRASS_SEQUOIA && !DroneLink.loadLibs()) { onLog(tr("ERROR: no se pudieron cargar las librerías ARSDK.")); return }
            // GroundSDK usa la ubicación del móvil (casa, efemérides): pedir el permiso si falta.
            if (choice.platform == Platform.ANAFI && checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 77)
            if (choice == ConnectChoice.ARDUPILOT_BT && !pickBluetooth()) { refreshButtons(); return }
            onLog(trf("Conectando: %1\$s", choice.label))
            try { link.connect(choice) } catch (t: Throwable) {
                Crumbs.write("connect EXC ${t.javaClass.name}: ${t.message}")
                onLog(trf("ERROR conectando: %1\$s: %2\$s", t.javaClass.simpleName, t.message))
                Toast.makeText(this, trf("ERROR conectando: %1\$s: %2\$s", t.javaClass.simpleName, t.message), Toast.LENGTH_LONG).show()
            }
        }
        refreshButtons()
    }

    /**
     * Telemetría por Bluetooth (mandos Skydroid T10/H12 del Swan K1, módulos HC-05…). Como HEQ View: lista los
     * emparejados y busca los cercanos (el T10 aparece como «T10-xxx»); al elegir uno sin emparejar, Android
     * pide la clave al conectar. Devuelve true solo cuando ya hay uno elegido en esta pulsación.
     */
    private var btChosenNow = false

    @android.annotation.SuppressLint("MissingPermission")
    private fun pickBluetooth(): Boolean {
        if (btChosenNow && Session.btAddress != null) { btChosenNow = false; return true }
        val bt = try { android.bluetooth.BluetoothAdapter.getDefaultAdapter() } catch (_: Throwable) { null }
        if (bt == null) { onLog(tr("Este móvil no tiene Bluetooth.")); return false }
        if (!bt.isEnabled) {
            onLog(tr("Activa el Bluetooth y vuelve a pulsar Conectar."))
            Toast.makeText(this, tr("Activa el Bluetooth y vuelve a pulsar Conectar."), Toast.LENGTH_LONG).show()
            try { startActivity(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)) } catch (_: Throwable) {}
            return false
        }
        // Android 12+: permisos de «Dispositivos cercanos» si el sistema los exige a esta app.
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val need = arrayOf("android.permission.BLUETOOTH_CONNECT", "android.permission.BLUETOOTH_SCAN")
                .filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
            if (need.isNotEmpty()) {
                val probe = try { bt.bondedDevices; true } catch (_: SecurityException) { false }
                if (!probe) {
                    onLog(tr("Bluetooth: acepta el permiso de «Dispositivos cercanos» y vuelve a pulsar Conectar."))
                    requestPermissions(need.toTypedArray(), 79); return false
                }
            }
        }
        // Buscar dispositivos cercanos necesita el permiso de ubicación (Android ≤ 11 y apps como esta).
        val canScan = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!canScan) requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 78)

        val devices = ArrayList<android.bluetooth.BluetoothDevice>()
        val labels = ArrayList<String>()
        fun label(d: android.bluetooth.BluetoothDevice): String {
            val n = try { d.name } catch (_: Throwable) { null } ?: "?"
            val paired = try { d.bondState == android.bluetooth.BluetoothDevice.BOND_BONDED } catch (_: Throwable) { false }
            val last = d.address == prefs.getString("bt_addr", null)
            return (if (last) "★ " else "") + n + "\n" + d.address + (if (paired) tr(" · emparejado") else tr(" · cercano"))
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        fun add(d: android.bluetooth.BluetoothDevice) {
            if (devices.any { it.address == d.address }) return
            // Primero el último usado y los que parecen mandos (T10, H12, Skydroid, HC-0x).
            val n = (try { d.name } catch (_: Throwable) { null } ?: "").uppercase()
            val likely = d.address == prefs.getString("bt_addr", null) || listOf("T10", "T12", "H12", "SKYDROID", "HC-0", "HEQ").any { n.contains(it) }
            val at = if (likely) 0 else devices.size
            devices.add(at, d); labels.add(at, label(d)); adapter.notifyDataSetChanged()
        }
        try { bt.bondedDevices.forEach { add(it) } } catch (t: Throwable) { onLog(trf("Bluetooth: %1\$s", t.message)) }

        val rx = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: Intent) {
                if (i.action == android.bluetooth.BluetoothDevice.ACTION_FOUND) {
                    @Suppress("DEPRECATION")
                    val d = i.getParcelableExtra<android.bluetooth.BluetoothDevice>(android.bluetooth.BluetoothDevice.EXTRA_DEVICE) ?: return
                    if ((try { d.name } catch (_: Throwable) { null }).isNullOrBlank()) return
                    add(d)
                }
            }
        }
        val filter = android.content.IntentFilter(android.bluetooth.BluetoothDevice.ACTION_FOUND)
        var scanning = false
        if (canScan) try { registerReceiver(rx, filter); scanning = bt.startDiscovery() } catch (t: Throwable) { onLog(trf("Bluetooth: %1\$s", t.message)) }
        onLog(if (scanning) tr("Bluetooth: buscando dispositivos cercanos…") else tr("Bluetooth: sin permiso de ubicación solo veo los emparejados. Acéptalo y vuelve a pulsar Conectar para buscar."))

        fun stop() { try { bt.cancelDiscovery() } catch (_: Throwable) {}; try { unregisterReceiver(rx) } catch (_: Throwable) {} }
        AlertDialog.Builder(this).setTitle(tr("¿Por cuál llega la telemetría?"))
            .setAdapter(adapter) { _, w ->
                stop()
                val d = devices[w]
                Session.btAddress = d.address
                prefs.edit().putString("bt_addr", d.address).apply()
                onLog(trf("Bluetooth: elegido %1\$s (%2\$s)", (try { d.name } catch (_: Throwable) { null }) ?: "?", d.address))
                btChosenNow = true
                onConnectClicked()
            }
            .setNeutralButton(tr("Ajustes Bluetooth")) { _, _ -> stop(); try { startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Throwable) {} }
            .setNegativeButton(tr("Cancelar")) { _, _ -> stop() }
            .setOnCancelListener { stop() }
            .show()
        return false
    }

    private fun pickPlan() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        startActivityForResult(i, REQ_OPEN_PLAN)
    }

    @Deprecated("API de framework; suficiente para v0.1")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_OPEN_PLAN || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        loadPlan(uri)
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: "plan"
        }
        return uri.lastPathSegment ?: "plan"
    }

    private fun loadPlan(uri: Uri) {
        try {
            val raw = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: throw IllegalArgumentException(tr("No se pudo leer el fichero"))
            val p = FlightPlan.parse(raw)
            Session.setPlan(p, displayName(uri))
            shownPlanVersion = Session.planVersion
            showPlan(p)
            onLog(trf("Plan cargado: %1\$s (%2\$s ítems)", planName, p.items.size))
        } catch (e: Exception) {
            plan = null
            planText.text = trf("Plan no válido: %1\$s", e.message)
            onLog(trf("Plan no válido: %1\$s", e.message))
        }
        refreshButtons()
    }

    private fun showPlan(p: FlightPlan) {
        showPlanOnMap(p)
        val w = p.warnings()
        planText.text = "$planName\n${p.summary()}" + if (w.isEmpty()) "" else "\n⚠ " + w.joinToString("\n⚠ ")
    }

    // ------------------------------------------------------------------ ArduPilot

    /** ArduCopter no vuela planes de ala fija; ArduPlane no vuela los de multirrotor (despegue y aterrizaje verticales). */
    private fun arduGate(p: FlightPlan, model: Int, then: () -> Unit) {
        val native = p.items.firstOrNull()?.let { it.index == 0 && it.frame == 0 } == true
        if (model == 0) {
            AlertDialog.Builder(this).setTitle(tr("¿Qué dron es?"))
                .setMessage(tr("La controladora aún no se ha identificado. Espera a que llegue su HEARTBEAT y vuelve a intentarlo."))
                .setPositiveButton(tr("Entendido"), null).show(); return
        }
        if (!native && model == 6 && !p.isVtol) {
            AlertDialog.Builder(this).setTitle(tr("⛔ Plan no apto para VTOL"))
                .setMessage(tr("Estás conectado a un VTOL (QuadPlane, como el Swan K1) y este plan no despega ni aterriza en vertical. En el planificador cambia a «⇅ VTOL Swan K1» y genera el plan de nuevo."))
                .setPositiveButton(tr("Entendido"), null).show(); return
        }
        if (!native && (model == 4 || model == 5) && p.isVtol) {
            AlertDialog.Builder(this).setTitle(tr("⛔ Plan de VTOL"))
                .setMessage(if (model == 4) tr("Este plan es para un VTOL (despegue vertical y pasadas en avión) y estás conectado a un multirrotor. En el planificador cambia a «✚ Multirrotor» y genera el plan de nuevo.")
                    else tr("Este plan es para un VTOL (despegue vertical) y estás conectado a un ala fija sin motores de elevación. En el planificador cambia a «✈ Ala fija», fija el aterrizaje (🛬) y genera el plan de nuevo."))
                .setPositiveButton(tr("Entendido"), null).show(); return
        }
        if (!native && model == 4 && p.isFixedWing) {
            AlertDialog.Builder(this).setTitle(tr("⛔ Plan de ala fija"))
                .setMessage(tr("Este plan es de ALA FIJA (lanzamiento y aproximación para aterrizar) y estás conectado a un multirrotor. En el planificador cambia a «✚ Multirrotor» y genera el plan de nuevo."))
                .setPositiveButton(tr("Entendido"), null).show(); return
        }
        if (!native && model == 5 && !p.isFixedWing) {
            AlertDialog.Builder(this).setTitle(tr("⛔ Plan de multirrotor"))
                .setMessage(tr("Este plan despega y aterriza en vertical y estás conectado a un ala fija. En el planificador cambia a «✈ Ala fija», fija el aterrizaje (🛬) y genera el plan de nuevo."))
                .setPositiveButton(tr("Entendido"), null).show(); return
        }
        then()
    }

    // ------------------------------------------------------------------ Disco (ala fija)

    /** La Disco no puede volar planes de multirrotor: bloquea los de este planificador y avisa con los demás. */
    private fun discoGate(p: FlightPlan, then: () -> Unit) {
        val model = link.telemetry.droneModel
        if (Flavor.ARDUPILOT) { arduGate(p, model, then); return }
        if ((model == 1 || model == 3 || !Flavor.FIXED_WING) && p.isFixedWing) {
            AlertDialog.Builder(this).setTitle(tr("⛔ Plan de ala fija"))
                .setMessage(tr("Este plan es para la DISCO (sin despegue, con aproximación y aterrizaje en pista). ") +
                    (if (Flavor.FIXED_WING) tr("La Bluegrass necesita un plan de multirrotor: en el planificador cambia a «✚ Bluegrass».")
                     else tr("La ANAFI necesita un plan de multirrotor: genera el plan de nuevo en el planificador.")))
                .setPositiveButton(tr("Entendido"), null).show()
            return
        }
        if (model == 0 && Flavor.FIXED_WING) {
            AlertDialog.Builder(this).setTitle(tr("¿Qué dron es?"))
                .setMessage(tr("El dron aún no se ha identificado (Bluegrass o Disco). Espera unos segundos a que se enlace y vuelve a intentarlo."))
                .setPositiveButton(tr("Entendido"), null).show(); return
        }
        if (model != 2) { then(); return }
        if (p.looksMultirotor || !p.isFixedWing) {
            AlertDialog.Builder(this).setTitle(tr("⛔ Plan no apto para la Disco"))
                .setMessage(tr("Este plan es de MULTIRROTOR: despega y aterriza en vertical y se para en cada pasada. ") +
                    tr("La Disco es un ala fija: necesita giros amplios y una aproximación de ~200 m para aterrizar (manual Parrot).\n\n") +
                    tr("En el planificador pulsa «✈ Disco», fija el aterrizaje (🛬) y genera el plan de nuevo."))
                .setPositiveButton(tr("Entendido"), null).show()
            return
        }
        val msg = StringBuilder(tr("Antes de subir y volar:\n\n"))
        msg.append(tr("• Lanzamiento a mano DE CARA AL VIENTO; espera a que la Disco esté dando círculos y luego pulsa INICIAR.\n"))
        msg.append(tr("• El pasillo de aproximación (cono azul del planificador) está libre de árboles, cables y gente.\n"))
        if (p.items.none { it.command == FlightPlan.CMD_IMAGE_START })
            msg.append(if (System.currentTimeMillis() - Session.sequoiaArmedAt < 30 * 60_000) tr("• Sequoia preparada ✔\n")
                       else tr("• ⚠ La Sequoia NO está preparada: «Enviar el plan a la Sequoia».\n"))
        val wind = finalWindNote(p)
        // La previsión no manda: avisa, pero el piloto decide con el viento que ve en el campo.
        if (wind.startsWith("⛔")) msg.append("• ⚠ ").append(wind.removePrefix("⛔ "))
            .append(tr(" Es la previsión: si en el campo el viento va de cara a la final, puedes seguir.")).append('\n')
        else msg.append("• ").append(wind).append('\n')
        msg.append(tr("\nSi algo va mal en la final: «Volver a casa» o toma el control con el SkyController."))
        AlertDialog.Builder(this).setTitle(tr("✈ Plan para la Disco"))
            .setMessage(msg.toString())
            .setNegativeButton(tr("Cancelar"), null)
            .setPositiveButton(tr("Continuar")) { _, _ -> then() }.show()
    }

    /** Viento de la previsión respecto a la final del plan (rumbo aproximación → toma). */
    private fun finalWindNote(p: FlightPlan): String {
        val land = p.items.lastOrNull { it.command == FlightPlan.CMD_LAND } ?: return tr("⚠ Plan sin aterrizaje.")
        val li = p.items.indexOf(land)
        val ap = p.items.subList(0, li).lastOrNull { it.command == FlightPlan.CMD_WAYPOINT } ?: return tr("⚠ Plan sin aproximación.")
        val heading = GridPlanner.bearing(LatLon(ap.lat, ap.lon), LatLon(land.lat, land.lon))
        val r = Session.weather
        val stale = r == null || System.currentTimeMillis() - r.fetchedAt > 3600_000L ||
            GridPlanner.distance(LatLon(land.lat, land.lon), LatLon(r.lat, r.lon)) > 5000
        if (r == null || stale) return trf("⚠ Viento ACTUAL sin consultar (botón «Meteo y Kp»): comprueba tú que la final (rumbo %1\$s°) va de cara al viento.", heading.toInt())
        val now = System.currentTimeMillis() / 1000
        val h = r.hours.lastOrNull { it.epochS <= now }?.takeIf { now - it.epochS < 2 * 3600 }
            ?: return tr("⚠ Previsión sin la hora actual: comprueba el viento tú mismo.")
        if (h.dir10.isNaN() || h.wind10.isNaN()) return tr("⚠ Previsión sin dato de viento: comprueba el viento tú mismo.")
        val diff = GridPlanner.angleDiff(heading, h.dir10)
        val head = h.wind10 * Math.cos(Math.toRadians(diff)); val cross = h.wind10 * Math.sin(Math.toRadians(diff))
        return when {
            head < -1.0 -> trf("⛔ VIENTO DE COLA en la final (%1\$s m/s). Rehaz el aterrizaje con «🌬 Según viento».", "%.1f".format(-head))
            cross > 4.0 -> trf("⚠ Viento cruzado de %1\$s m/s en la final (rumbo %2\$s°).", "%.1f".format(cross), heading.toInt())
            else -> trf("Viento en la final: ✔ de cara (%1\$s m/s del %2\$s).", "%.1f".format(h.wind10), Weather.rumbo(h.dir10))
        }
    }

    private fun openUrl(u: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u))) }
        catch (_: Throwable) { Toast.makeText(this, u, Toast.LENGTH_LONG).show() }
    }

    // ------------------------------------------------------------------ idioma

    private fun pickLanguage() {
        val codes = listOf("auto") + I18n.LANGS.keys
        val names = listOf(tr("Automático (idioma del móvil)")) + I18n.LANGS.values
        val cur = codes.indexOf(I18n.chosen(this)).coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle("🌐 Idioma · Language")
            .setSingleChoiceItems(names.toTypedArray(), cur) { d, i ->
                d.dismiss()
                prefs.edit().putString(I18n.PREF, codes[i]).apply()
                if (link.isConnected || link.connecting) {
                    Toast.makeText(this, tr("El idioma cambiará la próxima vez que abras la app."), Toast.LENGTH_LONG).show()
                } else {
                    // Reiniciar la app para que todos los textos (también los ya cargados) salgan en el idioma nuevo.
                    val i2 = packageManager.getLaunchIntentForPackage(packageName)?.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
                    finishAffinity(); if (i2 != null) startActivity(i2)
                    Runtime.getRuntime().exit(0)
                }
            }.setNegativeButton(tr("Cerrar"), null).show()
    }

    // ------------------------------------------------------------------ Sequoia por libre (Disco FPV)

    private var seq: SequoiaCam.Session? = null

    /** Parámetros de disparo sacados del plan: (metros entre fotos, segundos entre fotos, altura). */
    private fun sequoiaParamsFromPlan(): Triple<Double, Double, Double> {
        val p = plan
        val alt = p?.maxAltitude?.takeIf { it > 0 } ?: Session.params.altitude
        val dist = p?.sequoiaTriggerMeters ?: Session.plannerTriggerM.takeIf { it > 0 && p != null }
            ?: SequoiaCam.gpsDistance(alt, Session.params.frontOverlap)
        // Disco: vuela a su crucero (~12,5 m/s), no a la velocidad del plan de multirrotor.
        val speed = if (link.telemetry.droneModel == 2 || airframeNow() == Airframe.DISCO) Airframe.DISCO.cruise!!
                    else Session.params.speed.takeIf { it > 0 } ?: 8.0
        return Triple(Math.max(5.0, dist), Math.max(1.0, dist / speed), alt)
    }

    private fun onSequoiaClicked() {
        if (link.telemetry.droneModel == 1) {
            AlertDialog.Builder(this).setTitle(tr("Bluegrass conectada"))
                .setMessage(tr("En la Bluegrass la Sequoia la gobierna el propio dron con el plan (y le apaga su WiFi). ") +
                    tr("Esto es para la Disco FPV, donde la Sequoia va por libre."))
                .setPositiveButton(tr("Entendido"), null).show(); return
        }
        val (dist, secs, alt) = sequoiaParamsFromPlan()
        val items = arrayOf(
            trf("📍 Por distancia: cada %1\$s m (recomendado)\n   Solo dispara al moverse: empieza sola al despegar", "%.0f".format(dist)),
            trf("⏱ Por tiempo: cada %1\$s s\n   Dispara ya, también en tierra", "%.1f".format(secs)),
            tr("🔎 Ver lo que tiene programado"),
            tr("⏹ Parar la captura (después de aterrizar)"),
            tr("⚙ Nombre de la WiFi / contraseña de la Sequoia"))
        AlertDialog.Builder(this).setTitle(trf("Sequoia · plan a %1\$s m", alt.toInt()) + (if (plan == null) tr(" (sin plan: valores por defecto)") else ""))
            .setItems(items) { _, w ->
                when (w) {
                    0 -> runSequoia(tr("Preparando la Sequoia (por distancia)…")) { it.arm(true, dist) }
                    1 -> runSequoia(tr("Preparando la Sequoia (por tiempo)…")) { it.arm(false, secs) }
                    2 -> runSequoia(tr("Leyendo la Sequoia…")) { it.inspect() }
                    3 -> runSequoia(tr("Parando la Sequoia…")) { it.stop() }
                    4 -> sequoiaWifiSettings()
                }
            }.setNegativeButton(tr("Cerrar"), null).show()
    }

    private fun sequoiaWifiSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val ssid = android.widget.EditText(this).apply { hint = tr("Empieza por… (p. ej. Sequoia)"); setText(prefs.getString("sequoia_ssid", tr("Sequoia"))); setTextColor(C_TEXT) }
        val pass = android.widget.EditText(this).apply { hint = tr("Contraseña (vacío si no tiene)"); setText(prefs.getString("sequoia_pass", "")); setTextColor(C_TEXT) }
        box.addView(label(13f).apply { text = tr("Nombre de la WiFi de la Sequoia (o su principio):") }); box.addView(ssid)
        box.addView(label(13f).apply { text = tr("Contraseña:") }); box.addView(pass)
        AlertDialog.Builder(this).setTitle(tr("WiFi de la Sequoia")).setView(box)
            .setNegativeButton(tr("Cancelar"), null)
            .setPositiveButton(tr("Guardar")) { _, _ ->
                prefs.edit().putString("sequoia_ssid", ssid.text.toString().trim().ifEmpty { tr("Sequoia") })
                    .putString("sequoia_pass", pass.text.toString()).apply()
            }.show()
    }

    private fun runSequoia(title: String, job: (SequoiaCam.Session) -> SequoiaCam.Session.Report) {
        if (seq != null) { Toast.makeText(this, tr("Ya hay una operación con la Sequoia en curso"), Toast.LENGTH_SHORT).show(); return }
        val s = SequoiaCam.Session(applicationContext); seq = s
        val txt = label(14f).apply { text = tr("Buscando la WiFi de la Sequoia…\n(la primera vez Android te pedirá aprobarla)"); setPadding(dp(20), dp(12), dp(20), dp(8)) }
        val dlg = AlertDialog.Builder(this).setTitle(title).setView(txt).setCancelable(false)
            .setNegativeButton(tr("Cancelar")) { _, _ -> s.release(); seq = null }.show()
        fun finish(ok: Boolean, lines: List<String>) = runOnUiThread {
            s.release(); seq = null
            try { dlg.dismiss() } catch (_: Throwable) {}
            if (!canShowDialog()) return@runOnUiThread
            lines.forEach { onLog(trf("Sequoia: %1\$s", it)) }
            AlertDialog.Builder(this).setTitle(if (ok) tr("📷 Sequoia") else tr("📷 Sequoia: problema"))
                .setMessage(lines.joinToString("\n") + if (ok) tr("\n\nLa app ya ha soltado la WiFi de la Sequoia: el SkyController sigue conectado.") else "")
                .setPositiveButton("OK", null).show()
        }
        s.connect(prefs.getString("sequoia_ssid", tr("Sequoia")) ?: tr("Sequoia"), prefs.getString("sequoia_pass", ""),
            ok = { _ ->
                runOnUiThread { txt.text = tr("Conectado a la Sequoia. Configurando…") }
                Thread {
                    val r = try { job(s) } catch (t: Throwable) { SequoiaCam.Session.Report(false, listOf("✘ ${t.message ?: t.javaClass.simpleName}")) }
                    if (r.ok && r.state == "armed") Session.sequoiaArmedAt = System.currentTimeMillis()
                    if (r.ok && r.state == "stopped") Session.sequoiaArmedAt = 0L
                    finish(r.ok, r.lines)
                }.start()
            },
            fail = { why -> finish(false, listOf("✘ $why", trf("Comprueba que la Sequoia está encendida y que su WiFi se llama «%1\$s…» (⚙ para cambiarlo).", prefs.getString("sequoia_ssid", "Sequoia")))) })
    }

    // ------------------------------------------------------------------ meteo + Kp

    private fun airframeNow(): Airframe = when (link.telemetry.droneModel) {
        1 -> Airframe.BLUEGRASS; 2 -> Airframe.DISCO; 3 -> Airframe.ANAFI; 4 -> Airframe.AP_COPTER; 5 -> Airframe.AP_PLANE; 6 -> Airframe.AP_VTOL
        else -> if (Flavor.ARDUPILOT) (when (prefs.getString("airframe", "BLUEGRASS")) { "DISCO" -> Airframe.AP_PLANE; "VTOL" -> Airframe.AP_VTOL; else -> Airframe.AP_COPTER })
        else if (!Flavor.FIXED_WING) Airframe.ANAFI else if (prefs.getString("airframe", "BLUEGRASS") == "DISCO") Airframe.DISCO else Airframe.BLUEGRASS
    }

    /** Dónde mirar el tiempo: dron, casa del plan, primer waypoint o última posición del móvil. */
    private fun weatherPlace(): LatLon? {
        dronePos(link.telemetry)?.let { return it }
        plan?.homePoint?.let { return LatLon(it.lat, it.lon) }
        plan?.waypoints?.firstOrNull()?.let { return LatLon(it.lat, it.lon) }
        try {
            val lm = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
            for (prov in listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER))
                lm.getLastKnownLocation(prov)?.let { return LatLon(it.latitude, it.longitude) }
        } catch (_: SecurityException) {} catch (_: Throwable) {}
        return null
    }

    private fun onWeatherClicked() {
        val place = weatherPlace()
        if (place == null) {
            AlertDialog.Builder(this).setMessage(tr("No sé dónde vas a volar: carga un plan, conecta el dron o activa la ubicación del móvil."))
                .setPositiveButton(tr("Entendido"), null).show(); return
        }
        val cached = Session.weather
        if (cached != null && System.currentTimeMillis() - cached.fetchedAt < 15 * 60_000 &&
            GridPlanner.distance(place, LatLon(cached.lat, cached.lon)) < 3000) { showWeather(cached); return }
        Toast.makeText(this, tr("Consultando Open-Meteo y NOAA…"), Toast.LENGTH_SHORT).show()
        Thread {
            val r = try { Result.success(Weather.fetch(place.lat, place.lon)) } catch (t: Throwable) { Result.failure<Weather.Report>(t) }
            runOnUiThread {
                if (!canShowDialog()) return@runOnUiThread
                r.onSuccess { Session.weather = it; showWeather(it) }
                r.onFailure {
                    Crumbs.write("meteo: ${it.javaClass.simpleName}: ${it.message}")
                    AlertDialog.Builder(this).setTitle(tr("Sin datos de meteo"))
                        .setMessage(trf("No se pudo consultar (%1\$s). Hace falta internet: ", it.message ?: it.javaClass.simpleName) +
                            tr("datos móviles vale aunque estés en la WiFi del dron."))
                        .setPositiveButton(tr("Entendido"), null).show()
                }
            }
        }.start()
    }

    /** Veredicto de la hora actual con el plan y dron actuales (null si no hay informe válido). */
    private fun weatherVerdictNow(r: Weather.Report, a: Airframe): Pair<Weather.Hour, Weather.Verdict>? {
        val now = System.currentTimeMillis() / 1000
        val h = r.hours.lastOrNull { it.epochS <= now } ?: r.hours.firstOrNull() ?: return null
        if (now - h.epochS > 2 * 3600) return null
        val alt = plan?.maxAltitude?.takeIf { it > 0 } ?: 100.0
        return Pair(h, Weather.evaluate(h, r.kpAt(h.epochS), a, alt, plan?.estimatedMinutes()))
    }

    private fun showWeather(r: Weather.Report) {
        if (!canShowDialog()) return
        val a = airframeNow()
        Session.weatherAirframe = a
        val alt = plan?.maxAltitude?.takeIf { it > 0 } ?: 100.0
        val planMin = plan?.estimatedMinutes()
        val now = System.currentTimeMillis() / 1000
        val upcoming = r.hours.filter { it.epochS >= now - 3600 }.take(13)
        if (upcoming.isEmpty()) { onLog(tr("Meteo: informe sin horas útiles")); return }
        val verdicts = upcoming.map { Pair(it, Weather.evaluate(it, r.kpAt(it.epochS), a, alt, planMin)) }
        val (h0, v0) = verdicts[0]
        val sb = StringBuilder()
        sb.append(trf("%1\$s · altura %2\$s m%3\$s\n", a.label, alt.toInt(), if (planMin != null) " · plan ≈${"%.0f".format(planMin)} min" else ""))
        sb.append(trf("Ahora (%1\$s): %2\$s %3\$s\n\n", h0.label, v0.icon, v0.word))
        v0.reasons.forEach { sb.append(it).append('\n') }
        sb.append(tr("\nPróximas horas:\n"))
        for ((h, v) in verdicts.drop(1)) {
            sb.append("${v.icon} ${h.label}  ${"%.1f".format(v.windAlt)} m/s")
            if (!v.gustAlt.isNaN()) sb.append(trf(" · ráf %1\$s", "%.1f".format(v.gustAlt)))
            if (!h.precipProb.isNaN() && h.precipProb >= 20) sb.append(trf(" · lluvia %1\$s %%", h.precipProb.toInt()))
            r.kpAt(h.epochS)?.let { if (it.kp >= 4) sb.append(trf(" · Kp %1\$s", "%.1f".format(it.kp))) }
            sb.append('\n')
        }
        // Mejor ventana: primera racha de ≥2 horas verdes
        val idx = verdicts.indices.firstOrNull { i -> verdicts[i].second.level == 0 && verdicts.getOrNull(i + 1)?.second?.level == 0 }
        sb.append(if (idx != null) trf("\nPrimera ventana buena: desde %1\$s.\n", verdicts[idx].first.label) else tr("\nNo hay 2 horas seguidas en verde en las próximas 12 h.\n"))
        if (r.kpError != null) sb.append(trf("\n(Kp: no se pudo consultar a la NOAA: %1\$s)\n", r.kpError))
        sb.append(tr("\nFuentes: Open-Meteo (previsión), NOAA SWPC (Kp). Viento máximo según manual Parrot ") +
            tr("(Bluegrass 8 m/s, Disco 12 m/s, ANAFI 14 m/s); el resto son criterios prudentes de la app. ") +
            tr("Es solo informativa: nunca impide volar, porque a veces no coincide con lo que hay en el campo."))
        val b = AlertDialog.Builder(this).setTitle(trf("%1\$s Meteo: %2\$s", v0.icon, v0.word))
            .setMessage(sb.toString())
            .setPositiveButton("OK", null)
            .setNeutralButton(tr("Actualizar")) { _, _ -> Session.weather = null; onWeatherClicked() }
        if (link.telemetry.droneModel == 0 && Flavor.FIXED_WING && !Flavor.ARDUPILOT) b.setNegativeButton(if (a == Airframe.DISCO) tr("Ver para Bluegrass") else tr("Ver para Disco")) { _, _ ->
            prefs.edit().putString("airframe", if (a == Airframe.DISCO) "BLUEGRASS" else "DISCO").apply()
            showWeather(r)
        }
        b.show()
    }

    private fun onUploadClicked() {
        val p = plan ?: return
        discoGate(p) { doUpload(p) }
    }

    private fun doUpload(p: FlightPlan) {
        if (p.platform != link.platform && link.platform != Platform.ARDUPILOT) {
            AlertDialog.Builder(this).setTitle(tr("Plan de otro dron"))
                .setMessage(trf("Este plan está hecho para %1\$s, ", if (p.platform == Platform.ANAFI) "ANAFI" else "Bluegrass/Disco (Sequoia)") +
                    trf("pero estás conectado a %1\$s. ", if (link.platform == Platform.ANAFI) "una ANAFI" else "Bluegrass/Disco") +
                    tr("Genera el plan en el planificador eligiendo la cámara correcta."))
                .setPositiveButton(tr("Entendido"), null).show()
            return
        }
        setEnabled(uploadBtn, false)
        planUploaded = false
        link.uploadPlan(p) { ok ->
            planUploaded = ok
            if (ok) { uploadedPlan = p; Crumbs.write("plan subido: ${p.items.size} ítems") }
            if (ok) Toast.makeText(this, tr("Plan subido"), Toast.LENGTH_SHORT).show()
            refreshButtons()
        }
    }

    private fun onStartClicked() {
        val p = plan ?: return
        if ((link.telemetry.droneModel == 2 && !p.isFixedWing) || (link.telemetry.droneModel == 1 && p.isFixedWing)) { discoGate(p) {}; return }
        if (Flavor.ARDUPILOT && p.items.firstOrNull()?.let { it.index == 0 && it.frame == 0 } != true &&
            ((link.telemetry.droneModel == 5 && !p.isFixedWing) || (link.telemetry.droneModel == 4 && (p.isFixedWing || p.isVtol)) ||
             (link.telemetry.droneModel == 6 && !p.isVtol) || (link.telemetry.droneModel == 5 && p.isVtol))) { discoGate(p) {}; return }
        val t = link.telemetry
        val issues = ArrayList<String>()
        if (!t.gpsFix) issues.add(tr("El dron NO tiene fix GPS."))
        val rthLvl = rthBatteryLevel()
        if (t.battery in 0..(if (rthLvl > 0) rthLvl + 5 else 20)) {
            AlertDialog.Builder(this).setTitle(trf("Batería al %1\$s %%", t.battery))
                .setMessage(if (rthLvl > 0) trf("Con la vuelta a casa automática al %1\$s %%, el dron volvería nada más despegar. Cambia la batería.", rthLvl)
                    else tr("Batería demasiado baja para empezar una misión. Cambia la batería."))
                .setPositiveButton(tr("Entendido"), null).show()
            return
        }
        // Calibraciones y fallos que impiden volar con seguridad: no se inicia. Se calibran con la app oficial.
        val official = if (Flavor.FIXED_WING) "FreeFlight Pro" else "FreeFlight 6"
        val blockers = ArrayList<String>()
        if (t.magnetoCalibrationRequired == true) blockers.add(trf("La brújula necesita calibración: hazla con %1\$s.", official))
        if (t.droneModel == 2 && t.pitotState == 3) blockers.add(trf("El pitot de la Disco necesita calibración: hazla con %1\$s.", official))
        if (t.motorError != 0) blockers.add(tr("El dron indica un error de motor: revisa hélices y motores."))
        // IMU, barómetro y magnetómetro son imprescindibles; el resto (GPS, ultrasonidos, cámara vertical) solo avisa.
        val vital = setOf("IMU", tr("Barómetro"), tr("Magnetómetro"))
        t.sensors.filterValues { !it }.keys.forEach {
            if (it in vital) blockers.add(trf("Sensor con fallo: %1\$s. Reinicia el dron; si sigue, revísalo con %2\$s.", it, official))
            else issues.add(trf("Sensor con fallo: %1\$s. Reinicia el dron; si sigue, revísalo con %2\$s.", it, official))
        }
        if (blockers.isNotEmpty()) {
            AlertDialog.Builder(this).setTitle(tr("⛔ No se puede iniciar"))
                .setMessage("• " + blockers.joinToString("\n• "))
                .setPositiveButton(tr("Entendido"), null).show()
            return
        }
        if (t.battery in 0..39) issues.add(trf("Batería del dron al %1\$s %%.", t.battery))
        if (t.magnetoCalibrationRecommended) issues.add(trf("El dron recomienda calibrar la brújula (%1\$s).", official))
        if (t.droneModel == 2 && t.pitotError) issues.add(trf("La última calibración del pitot dio error: repítela con %1\$s.", official))
        if (t.gimbalCalibrated == false) issues.add(trf("El gimbal no está calibrado (%1\$s).", official))
        if (t.batteryHealth in 0..69) issues.add(trf("Salud de la batería al %1\$s %%: autonomía menor de la esperada.", t.batteryHealth))
        // Alarmas activas del dron (ANAFI: magnetómetro, batería, vibraciones, viento…).
        t.extraAlerts.forEach { issues.add(it.removePrefix("⛔ ").removePrefix("⚠ ")) }
        if (t.planAvailable == false) issues.add(tr("El dron dice que el plan NO está disponible."))
        t.components.filterValues { !it }.keys.forEach { issues.add(trf("Comprobación fallida: %1\$s", it)) }
        issues.addAll(p.warnings())

        val known = t.lat != 500.0 && t.lon != 500.0 && !(t.lat == 0.0 && t.lon == 0.0)
        // La casa del plan (despegue/aterrizaje) debe ser donde está el dron AHORA.
        val isDisco = t.droneModel == 2 || t.droneModel == 5
        if (isDisco && known) {
            p.landPoint?.let {
                val dl = FlightPlan.haversine(t.lat, t.lon, it.lat, it.lon)
                if (dl > FixedWing.MAX_LAND_FROM_LAUNCH) {
                    AlertDialog.Builder(this).setTitle(tr("⛔ Aterrizaje lejos"))
                        .setMessage(trf("El punto de toma del plan está a %1\$s m de la Disco. ¿Es el plan de otra parcela? Revísalo en el planificador.", dl.toInt()))
                        .setPositiveButton(tr("Entendido"), null).show()
                    return
                }
            }
            // Ala fija: el aterrizaje está a ~200 m del lanzamiento (cono). Nunca se mueve; solo se avisa del lanzamiento.
            p.takeoffPoint?.takeIf { !(it.lat == 0.0 && it.lon == 0.0) }?.let {
                val d = FlightPlan.haversine(t.lat, t.lon, it.lat, it.lon)
                if (d > 50.0) issues.add(trf("Disco: el punto de lanzamiento del plan está a %1\$s m del dron.", d.toInt()))
            }
        }
        val land = if (isDisco) null else p.homePoint
        if (land != null) {
            if (!known) {
                AlertDialog.Builder(this).setTitle(tr("Sin posición del dron"))
                    .setMessage(tr("El dron aún no informa de su posición GPS, así que no se puede comprobar dónde aterrizará. Espera al fix GPS."))
                    .setPositiveButton(tr("Entendido"), null).show()
                return
            }
            val dHome = FlightPlan.haversine(t.lat, t.lon, land.lat, land.lon)
            if (dHome > 15.0) {
                AlertDialog.Builder(this).setTitle(tr("La casa del plan no es esta"))
                    .setMessage(trf("El plan despegaría/aterrizaría a %1\$s m de donde está el dron.\n\n", dHome.toInt()) +
                        tr("¿Mover la casa del plan a la posición actual del dron? Después tendrás que volver a subirlo."))
                    .setNegativeButton(tr("Cancelar"), null)
                    .setPositiveButton(tr("Mover casa")) { _, _ ->
                        try {
                            val np = p.withHome(t.lat, t.lon)
                            Session.setPlan(np, planName)
                            shownPlanVersion = Session.planVersion
                            showPlan(np); onLog(tr("Casa del plan movida a la posición del dron. Vuelve a subir el plan."))
                            refreshButtons()
                        } catch (e: Exception) { onLog(trf("No se pudo mover la casa: %1\$s", e.message)) }
                    }.show()
                return
            }
        }

        // ¿El plan es de este campo? Bloquea si el primer waypoint está a más de 1 km del dron.
        val first = p.waypoints.firstOrNull()
        if (first != null && known) {
            val dist = FlightPlan.haversine(t.lat, t.lon, first.lat, first.lon)
            if (dist > 1000.0) {
                AlertDialog.Builder(this)
                    .setTitle(tr("Plan bloqueado"))
                    .setMessage(trf("El primer waypoint está a %1\$s km del dron. ", "%.1f".format(dist / 1000)) +
                        tr("Ese plan no es de este campo. Carga el plan correcto."))
                    .setPositiveButton(tr("Entendido"), null).show()
                return
            }
            if (dist > 300.0) issues.add(trf("El primer waypoint está a %1\$s m del dron.", "%.0f".format(dist)))
        } else if (first != null) {
            issues.add(tr("Posición del dron desconocida: no se puede comprobar que el plan sea de este campo."))
        }

        if (t.droneModel == 2 && System.currentTimeMillis() - Session.sequoiaArmedAt > 30 * 60_000)
            issues.add(tr("Sequoia sin preparar (botón «Enviar el plan a la Sequoia»): sin eso no habrá fotos."))
        // Meteo: si hay un informe reciente de esta zona, cuenta; si no, se recuerda consultarlo.
        val wr = Session.weather
        val place = dronePos(t) ?: p.homePoint?.let { LatLon(it.lat, it.lon) } ?: p.waypoints.firstOrNull()?.let { LatLon(it.lat, it.lon) }
        val wv = if (wr != null && place != null && System.currentTimeMillis() - wr.fetchedAt < 60 * 60_000 &&
            GridPlanner.distance(place, LatLon(wr.lat, wr.lon)) < 5000) weatherVerdictNow(wr, airframeNow()) else null
        // La previsión es solo informativa: no cuenta como aviso ni impide volar (a veces no coincide con el campo).
        val meteoNote = when {
            wv == null -> tr("sin consultar (botón «Meteo y Kp»).")
            wv.second.level == 2 -> tr("desfavorable → ") + wv.second.reasons.filter { it.startsWith("⛔") }.joinToString(" ") { it.removePrefix("⛔ ") }
            wv.second.level == 1 -> tr("precaución → ") + wv.second.reasons.filter { it.startsWith("⚠") }.joinToString(" ") { it.removePrefix("⚠ ") }
            else -> tr("favorable.")
        }

        val msg = StringBuilder()
        msg.append(trf("Plan: %1\$s\n%2\$s\n\n", planName, p.summary()))
        if (issues.isEmpty()) msg.append(tr("✔ Sin avisos.\n\n")) else msg.append(trf("AVISOS:\n• %1\$s\n\n", issues.joinToString("\n• ")))
        msg.append(trf("🌤 Previsión (informativa): %1\$s\nManda el viento que veas en el campo.\n\n", meteoNote))
        msg.append(when (t.droneModel) {
            2 -> tr("La Disco ya está en el aire: al iniciar dejará los círculos e irá a la primera pasada. Marca todo para poder volar:")
            6 -> tr("Al pulsar VOLAR el VTOL se arma en AUTO y DESPEGA EN VERTICAL: aléjate y deja despejado alrededor. Marca todo para poder volar:")
            5 -> tr("Al pulsar VOLAR el avión se arma en AUTO: LÁNZALO A MANO de cara al viento; el motor arranca al detectar el lanzamiento. Marca todo para poder volar:")
            4 -> tr("Al pulsar VOLAR el dron se arma y DESPEGA solo (GUIDED) y luego sigue la misión (AUTO). Marca todo para poder volar:")
            else -> tr("Si el dron está en tierra, DESPEGARÁ solo. Marca todo para poder volar:")
        })

        // Lista de comprobación obligatoria
        val calib = Session.calibratedAt
        val checks = listOf(
            tr("Hélices bien montadas, apretadas y sin daños"),
            tr("Batería del dron cargada y bien encajada"),
            if (link.platform == Platform.ANAFI) tr("Tarjeta SD de la ANAFI con espacio y gimbal libre (sin protector)")
            else if (link.platform == Platform.ARDUPILOT) tr("Mando RC encendido, en un modo manual a mano, y failsafes configurados")
            else tr("Sequoia encendida (luz) y con espacio en la tarjeta SD"),
            if (link.platform == Platform.ANAFI) tr("Cámara limpia y sin protector; térmica encendida unos minutos antes de volar")
            else if (link.platform == Platform.ARDUPILOT) tr("Cámara encendida, con tarjeta y disparo configurado en la controladora (CAM_*)")
            else if (calib != null) trf("Calibración de cámara hecha (%1\$s)", calib) else tr("Calibración de cámara hecha (o asumo que no la necesito)"),
            tr("Zona despejada, sin personas debajo, y vuelo permitido (zonas UAS / ENAIRE)"),
            tr("Viento real comprobado en el campo y mando en la mano para tomar el control")
        )
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        box.addView(TextView(this).apply { text = msg.toString(); textSize = 14f; setPadding(0, 0, 0, dp(8)) })
        val cbs = checks.map { c -> android.widget.CheckBox(this).apply { text = c; textSize = 15f } }
        cbs.forEach { box.addView(it) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (issues.isEmpty()) tr("¿Iniciar misión?") else tr("¿Iniciar misión CON AVISOS?"))
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton(tr("Cancelar"), null)
            .setPositiveButton("VOLAR") { _, _ ->
                // Reverificar: el estado puede haber cambiado con el diálogo abierto.
                refreshButtons()
                if (startBtn.isEnabled) {
                    Session.track.clear(); flightMap.track = emptyList()
                    follow = true; updateFollowBtn()
                    Progress.start(this, p, planName)
                    Session.eventsAtStart = link.missionItemEvents
                    Session.missionStartedAt = System.currentTimeMillis(); Session.missionAirborne = false
                    link.startMission()
                }
                else onLog(tr("Inicio cancelado: el estado del dron cambió (enlace, plan o vuelo)."))
            }
            .create()
        dialog.setOnShowListener {
            val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            ok.isEnabled = false
            cbs.forEach { cb -> cb.setOnCheckedChangeListener { _, _ -> ok.isEnabled = cbs.all { it.isChecked } } }
        }
        dialog.show()
    }

    // ------------------------------------------------------------------ reanudar tras cambio de batería

    /** (pasada a reanudar, total, plan activo) según el plan que realmente se lanzó con VOLAR. */
    private fun resumeInfo(): Triple<Int, Int, Progress.Active>? {
        val a = Progress.active(this) ?: return null
        if (a.last < 0) return null
        val p = a.plan
        if (p.isFixedWing) return null // Disco: reanudar aún no está preparado para ala fija
        // Misiones 3D (órbita, fachada, oblicua): reanudar a media altura podría cruzar el objeto.
        if (p.items.any { it.command == FlightPlan.CMD_SET_ROI || (it.command == FlightPlan.CMD_MOUNT_CONTROL && it.p1 > -89.0) }) return null
        val k = p.resumePass(a.last) ?: return null
        val firstCapture = p.items[p.passStarts.first()].index
        if (k == 0 && a.last < firstCapture) return null // no llegó a empezar a capturar
        return Triple(k, p.passStarts.size, a)
    }



    private fun onResumeMissionClicked() {
        val (k, n, active) = resumeInfo() ?: return
        val p = active.plan
        val t = link.telemetry
        AlertDialog.Builder(this)
            .setTitle(tr("Reanudar misión"))
            .setMessage(trf("Se generará un plan que empieza en la pasada %1\$s de %2\$s (la pasada interrumpida se repite entera para no dejar huecos).", k + 1, n) +
                tr("\n\nLa casa será la posición actual del dron. Después: Subir al dron e INICIAR."))
            .setNegativeButton(tr("Cancelar"), null)
            .setPositiveButton(tr("Generar")) { _, _ ->
                try {
                    var r = p.resumeFromPass(k)
                    // Disco: no tocar despegue/aterrizaje (el cono de aterrizaje es del plan original).
                    if (t.droneModel != 2) dronePos(t)?.let { r = r.withHome(it.lat, it.lon) }
                    val base = active.name.removeSuffix(".mavlink").substringBefore(" · reanudar")
                    Session.setPlan(r, trf("%1\$s · reanudar p%2\$s", base, k + 1))
                    shownPlanVersion = Session.planVersion
                    showPlan(r); refreshButtons()
                    onLog(trf("Plan de reanudación listo (pasadas %1\$s-%2\$s). Súbelo e inicia.", k + 1, n))
                } catch (e: Exception) { onLog(trf("No se pudo generar la reanudación: %1\$s", e.message)) }
            }.show()
    }

    // ------------------------------------------------------------------ calibración radiométrica Sequoia

    private fun onCalibrateClicked() {
        if (!link.isConnected) { onLog(tr("Conecta primero con el dron.")); return }
        if (link.platform == Platform.ANAFI) {
            AlertDialog.Builder(this)
                .setTitle(tr("Calibración del sensor térmico (ANAFI Thermal)"))
                .setMessage(tr("Recalibra el sensor térmico (el obturador hace clic). Hazlo con el dron ya encendido unos minutos, ") +
                    tr("justo antes de despegar, para que las temperaturas sean consistentes en todo el vuelo."))
                .setNegativeButton(tr("Cancelar"), null)
                .setPositiveButton("CALIBRAR") { _, _ -> lastCalibResult = -1; calibRequested = true; link.cameraCalibration() }
                .show()
            return
        }
        sequoiaCalibration(false)
    }

    /**
     * Procedimiento de Pix4Dcapture: panel nivelado con la parte de arriba al norte → dron sujeto a 50 cm o más →
     * cuenta atrás de 10 s → la Sequoia hace las fotos del panel y las guarda en su tarjeta.
     * Con [liveTest] además se espera la imagen de vista en vivo para probar el NDVI en tierra.
     */
    private fun sequoiaCalibration(liveTest: Boolean) {
        AlertDialog.Builder(this)
            .setTitle(tr("Calibración radiométrica (Sequoia) · 1/2"))
            .setMessage(tr("Pon el panel de reflectancia en una superficie completamente plana (usa el nivel de burbuja del panel). ") +
                tr("La parte de arriba del panel debe apuntar al norte. Que no haya ninguna sombra sobre el panel."))
            .setNegativeButton(tr("Cancelar"), null)
            .setPositiveButton(tr("Siguiente")) { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle(tr("Calibración radiométrica (Sequoia) · 2/2"))
                    .setMessage(tr("Sujeta el dron con la Sequoia apuntando al panel, a 50 cm o más, y con el sensor de sol de arriba despejado. ") +
                        tr("Sin sombras sobre el sensor ni sobre el panel.\n\nAl pulsar EMPEZAR tienes 10 segundos antes de que empiece: luego no te muevas."))
                    .setNegativeButton(tr("Cancelar"), null)
                    .setPositiveButton(tr("EMPEZAR")) { _, _ -> calibrationCountdown(liveTest) }
                    .show()
            }.show()
    }

    private fun calibrationCountdown(liveTest: Boolean) {
        val num = label(64f).apply { gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(16)); text = "10" }
        var left = 10
        var cancelled = false
        val d = AlertDialog.Builder(this).setTitle(tr("La calibración empieza en…")).setView(num)
            .setNegativeButton(tr("Cancelar")) { _, _ -> cancelled = true }.setCancelable(false).show()
        val h = android.os.Handler(mainLooper)
        val tick = object : Runnable {
            override fun run() {
                if (cancelled) return
                left--
                if (left > 0) { num.text = "$left"; h.postDelayed(this, 1000); return }
                d.dismiss()
                lastCalibResult = -1; calibRequested = true
                if (liveTest) { liveTestUntil = System.currentTimeMillis() + 90_000; liveShown = link.liveLast }
                link.cameraCalibration()
                onLog(tr("Calibrando… no muevas el dron hasta el resultado."))
            }
        }
        h.postDelayed(tick, 1000)
    }

    // ------------------------------------------------------------------ prueba de NDVI en vivo (Sequoia)

    private var liveTestUntil = 0L
    private var liveShown: LiveNdvi.Result? = null

    private var ndviBtn: Button? = null
    private var ndviCount = -1

    private fun updateNdviBtn() {
        val on = prefs.getBoolean("ndvi_live", true)
        val n = link.liveTiles.size
        ndviBtn?.text = if (!on) tr("🌱 NDVI en vivo: APAGADO") else if (n == 0) tr("🌱 NDVI en vivo: listo") else
            trf("🌱 NDVI en vivo: %1\$s imágenes%2\$s", n, link.liveTiles.lastOrNull()?.mean?.let { " · %.2f".format(it) } ?: "")
    }

    /** NDVI en vivo sobre el mapa: activar, ver/ocultar, orientar y borrar. */
    private fun ndviMenu() {
        val on = prefs.getBoolean("ndvi_live", true)
        val rot = prefs.getInt("ndvi_rot", 0)
        val items = arrayOf(
            tr("⬇ Traer el NDVI de la Sequoia (ya en tierra)"),
            if (on) tr("Apagar NDVI en vivo durante los planes") else tr("Encender NDVI en vivo durante los planes"),
            if (flightMap.showNdvi) tr("Ocultar la capa NDVI del mapa") else tr("Mostrar la capa NDVI en el mapa"),
            trf("Girar las imágenes 90° (ahora %1\$s°)", rot),
            tr("Borrar la capa NDVI"),
            tr("Qué significan los colores"))
        AlertDialog.Builder(this).setTitle(tr("🌱 NDVI en vivo")).setItems(items) { _, i ->
            when (i) {
                0 -> onFetchNdvi()
                1 -> { prefs.edit().putBoolean("ndvi_live", !on).apply(); (link as? DroneLink)?.liveDuringPlan = !on }
                2 -> flightMap.showNdvi = !flightMap.showNdvi
                3 -> { val r = (rot + 90) % 360; prefs.edit().putInt("ndvi_rot", r).apply(); flightMap.ndviRotOffset = r.toFloat()
                       onLog(trf("Imágenes NDVI giradas %1\$s° respecto al morro.", r)) }
                4 -> { link.liveTilesClear(); flightMap.ndviTiles = emptyList(); ndviCount = 0 }
                5 -> AlertDialog.Builder(this).setTitle(tr("🌱 Colores del NDVI")).setMessage(
                        tr("Rojo: suelo desnudo o planta muy débil (NDVI < 0,2).\nAmarillo: vegetación floja.\nVerde: vegetación vigorosa (NDVI > 0,8).\n\n") +
                        tr("Es una vista previa para orientarse en el campo: imágenes de baja resolución colocadas con el GPS del dron, con descuadres de algunos metros (más en los giros). El mapa bueno sale del procesado de las fotos.\n\n") +
                        tr("Si las imágenes salen giradas respecto a la parcela, usa «Girar 90°» hasta que cuadren con los lindes."))
                    .setPositiveButton(tr("Vale"), null).show()
            }
            updateNdviBtn()
        }.show()
    }

    // ------------------------------------------------------------------ NDVI al aterrizar (fotos de la Sequoia por WiFi)

    @Volatile private var ndviFetching = false

    /** Baja las fotos rojo + infrarrojo del último vuelo por WiFi, calcula el NDVI y lo pinta en el mapa. */
    private fun onFetchNdvi() {
        if (ndviFetching || seq != null) { Toast.makeText(this, tr("Ya hay una operación con la Sequoia en curso"), Toast.LENGTH_SHORT).show(); return }
        val fs = link.telemetry.flyingStateRaw
        if (fs in 1..5 || fs in 7..8) {
            AlertDialog.Builder(this).setMessage(tr("Primero aterriza: esto usa la WiFi del dron y no se debe cargar el enlace en vuelo."))
                .setPositiveButton(tr("Entendido"), null).show(); return
        }
        val blue = airframeNow() == Airframe.BLUEGRASS
        val key = if (blue) "bluegrass" else "sequoia"; val def = if (blue) "Bluegrass" else "Sequoia"
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        box.addView(label(13f).apply { text = if (blue)
            tr("Bluegrass: las fotos se leen a través de la WiFi del dron. Déjalo encendido, en tierra y cerca. El mando puede seguir conectado por USB.")
            else tr("Las fotos se leen por la WiFi de la Sequoia. Déjala encendida y cerca.") })
        box.addView(label(13f).apply { text = tr("La WiFi empieza por:"); setPadding(0, dp(8), 0, 0) })
        val ssid = android.widget.EditText(this).apply { setText(prefs.getString("${key}_ssid", def)); setTextColor(C_TEXT) }; box.addView(ssid)
        val pass = android.widget.EditText(this).apply { hint = tr("Contraseña (vacío si no tiene)"); setText(prefs.getString("${key}_pass", "")); setTextColor(C_TEXT) }; box.addView(pass)
        fun go(quick: Boolean) {
            val n = ssid.text.toString().trim().ifEmpty { def }
            prefs.edit().putString("${key}_ssid", n).putString("${key}_pass", pass.text.toString()).apply()
            fetchNdvi(if (blue) SequoiaCam.IP_BLUEGRASS else SequoiaCam.IP, n, pass.text.toString(), quick)
        }
        AlertDialog.Builder(this).setTitle(tr("🌱 NDVI al aterrizar")).setView(box)
            .setPositiveButton(tr("Rápido")) { _, _ -> go(true) }
            .setNeutralButton(tr("Todas las fotos")) { _, _ -> go(false) }
            .setNegativeButton(tr("Cancelar"), null).show()
    }

    private fun fetchNdvi(ip: String, ssid: String, pass: String, quick: Boolean) {
        ndviFetching = true
        val s = SequoiaCam.Session(applicationContext, ip)
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val txt = label(14f).apply { text = trf("Buscando la WiFi «%1\$s…»\n(la primera vez Android te pedirá aprobarla)", ssid); setPadding(dp(20), dp(12), dp(20), dp(8)) }
        val dlg = AlertDialog.Builder(this).setTitle(tr("🌱 NDVI al aterrizar")).setView(txt).setCancelable(false)
            .setNegativeButton(tr("Cancelar")) { _, _ -> stop.set(true) }.show()
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        fun say(m: String) = runOnUiThread { txt.text = m }
        fun end(msg: String) {
            if (!closed.compareAndSet(false, true)) return
            runOnUiThread {
                s.release(); ndviFetching = false
                try { dlg.dismiss() } catch (_: Throwable) {}
                onLog(trf("NDVI al aterrizar: %1\$s", msg)); syncNdviTiles()
                if (canShowDialog()) AlertDialog.Builder(this).setTitle(tr("🌱 NDVI al aterrizar")).setMessage(msg).setPositiveButton("OK", null).show()
            }
        }
        val job = { Thread {
            try { end(ndviJob(s, quick, stop, ::say)) }
            catch (_: InterruptedException) { end(tr("Cancelado. Lo que ya se había calculado queda en el mapa.")) }
            catch (t: Throwable) { end("✘ ${t.message ?: t.javaClass.simpleName}") }
        }.start() }
        if ((link as? DroneLink)?.directWifi == true) job()
        else s.connect(ssid, pass, ok = { if (stop.get()) end(tr("Cancelado.")) else job() },
            fail = { why -> end("✘ $why\n" + trf("Comprueba que el aparato está encendido y que su WiFi empieza por «%1\$s».", ssid)) })
    }

    /** Bloqueante (hilo propio). Devuelve el resumen para la pantalla; lanza si algo impide seguir. */
    private fun ndviJob(s: SequoiaCam.Session, quick: Boolean, stop: java.util.concurrent.atomic.AtomicBoolean, say: (String) -> Unit): String {
        fun chk() { if (stop.get()) throw InterruptedException() }
        fun lg(m: String) = runOnUiThread { onLog(trf("NDVI al aterrizar: %1\$s", m)) }
        say(tr("Conectado. Leyendo la lista de fotos…"))
        // Recién unida la red puede tardar en contestar: se reintenta unos segundos.
        var tries = 0
        while (true) { chk(); try { s.files(""); break } catch (t: java.io.IOException) { if (++tries >= 5) throw java.io.IOException(trf("La Sequoia no responde: %1\$s", t.message)); Thread.sleep(1500) } }
        // Cada pasada del plan puede ser una carpeta: se leen de la más nueva hacia atrás hasta tener varios vuelos.
        val all = ArrayList<SequoiaPhoto.Shot>()
        for (disk in listOf("/sd", "/internal")) {
            val dirs = try { s.files(disk).keys } catch (_: java.io.IOException) { emptySet<String>() }
            val num = dirs.sortedByDescending { it.substringAfterLast('/').toIntOrNull() ?: -1 }
            lg(trf("%1\$s: %2\$s carpetas", disk, num.size))
            for (d in num.take(80)) {
                chk(); say(trf("Leyendo la lista de fotos… %1\$s", d))
                all.addAll(SequoiaPhoto.shots(try { s.files(d) } catch (_: java.io.IOException) { continue }))
                if (SequoiaPhoto.flights(all).size > 4) break
            }
        }
        val flights = SequoiaPhoto.flights(all).filter { it.size >= 3 }.take(4)
        if (flights.isEmpty()) return tr("No hay fotos de rojo e infrarrojo en la Sequoia.")
        val fmt = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        var pick = 0
        if (flights.size > 1) {
            val latch = java.util.concurrent.CountDownLatch(1); pick = -1
            runOnUiThread {
                if (!canShowDialog()) { latch.countDown(); return@runOnUiThread }
                AlertDialog.Builder(this).setTitle(tr("¿Qué vuelo? (hora de la Sequoia)"))
                    .setItems(flights.map { trf("%1\$s · %2\$s tomas", fmt.format(java.util.Date(it[0].time * 1000)), it.size) }.toTypedArray()) { _, w -> pick = w }
                    .setOnDismissListener { latch.countDown() }.show()
            }
            latch.await(); if (pick < 0) throw InterruptedException()
        }
        val shots = flights[pick]
        // Posición: del GPS que la Sequoia apunta en el JPG (basta el principio del fichero).
        for ((i, sh) in shots.withIndex()) {
            chk(); if (i == 6 && shots.take(6).none { it.lat != null }) break
            val p = sh.bands["RGB"]?.first ?: continue
            if (i % 5 == 0) say(trf("Leyendo posiciones… %1\$s de %2\$s", i + 1, shots.size))
            try { SequoiaPhoto.meta(s.download(p, 32768) { stop.get() })?.let { sh.lat = it.lat; sh.lon = it.lon } } catch (_: java.io.IOException) {}
        }
        lg(trf("vuelo de %1\$s: %2\$s tomas, %3\$s con GPS", fmt.format(java.util.Date(shots[0].time * 1000)), shots.size, shots.count { it.lat != null }))
        val logs = (java.io.File(PlanStore.dir(this), "vuelos").listFiles { f -> f.name.endsWith(".csv") } ?: emptyArray())
            .sortedByDescending { it.lastModified() }.take(30).mapNotNull { f ->
                val d = Regex("(\\d{4})(\\d{2})(\\d{2})-(\\d{2})(\\d{2})(\\d{2})").find(f.name)?.groupValues?.drop(1)?.map { it.toInt() } ?: return@mapNotNull null
                try { SequoiaPhoto.samples(f.readText(), SequoiaPhoto.wall(d[0], d[1], d[2], d[3], d[4], d[5])) } catch (_: Throwable) { null }
            }
        var loc = SequoiaPhoto.locate(shots, logs, java.util.TimeZone.getDefault().getOffset(shots[0].time * 1000) / 1000L)
        if (loc.fixes.isEmpty()) {
            // Sin registro de ese vuelo en esta app: GPS de las fotos y la altura del plan cargado.
            val g = shots.filter { it.lat != null }
            val alt = plan?.maxAltitude?.takeIf { it > 0 } ?: Session.params.altitude
            if (g.size < 3) return tr("Las fotos no traen posición y esta app no tiene el registro de ese vuelo, así que no sé dónde colocarlas. Hay que volar con esta misma app.")
            loc = SequoiaPhoto.Located(g.mapIndexed { i, x -> val a = g[maxOf(0, i - 1)]; val b = g[minOf(g.size - 1, i + 1)]
                Pair(x, SequoiaPhoto.Fix(x.lat!!, x.lon!!, alt, Math.toDegrees(Math.atan2((b.lon!! - a.lon!!) * Math.cos(Math.toRadians(a.lat!!)), b.lat!! - a.lat!!)))) }, "GPS + plan")
        }
        val todo = if (quick) SequoiaPhoto.thin(loc.fixes) else loc.fixes.take(400)
        lg(trf("%1\$s tomas colocadas por %2\$s; se bajan %3\$s", loc.fixes.size, loc.how, todo.size))
        runOnUiThread { link.liveTilesClear(); ndviCount = -1; syncNdviTiles(); flightMap.showNdvi = true }
        var ok = 0; var bad = 0; var lastErr = ""; var sum = 0.0; val t0 = System.currentTimeMillis()
        for ((i, p) in todo.withIndex()) {
            chk()
            val el = (System.currentTimeMillis() - t0) / 1000.0
            say(trf("Bajando y calculando… %1\$s de %2\$s", i + 1, todo.size) + if (i > 1) trf("\nQuedan unos %1\$s s", (el / i * (todo.size - i)).toInt()) else "")
            try {
                val red = s.download(p.first.bands["RED"]!!.first) { stop.get() }
                if (SequoiaPhoto.meta(red)?.isCalibration == true) continue
                val nd = SequoiaPhoto.ndvi(red, s.download(p.first.bands["NIR"]!!.first) { stop.get() })
                val good = nd.v.filter { !it.isNaN() }; val mean = if (good.isEmpty()) null else good.average()
                val tile = LiveNdvi.GeoTile(p.second.lat, p.second.lon, p.second.alt, p.second.yaw, LiveNdvi.colorize(nd.v, nd.w, nd.h), mean, System.currentTimeMillis())
                runOnUiThread { link.liveTileAdd(tile); syncNdviTiles() }
                ok++; sum += mean ?: 0.0
            } catch (t: InterruptedException) { throw t }
            catch (t: Exception) { bad++; lastErr = t.message ?: t.javaClass.simpleName; lg("✘ ${p.first.bands["RED"]?.first}: $lastErr"); if (bad >= 5 && ok == 0) throw java.io.IOException(lastErr) }
        }
        if (ok == 0) return trf("✘ No se pudo calcular ninguna toma: %1\$s", lastErr)
        return trf("✔ %1\$s tomas en el mapa en %2\$s s · NDVI medio %3\$s", ok, (System.currentTimeMillis() - t0) / 1000, "%.2f".format(sum / ok)) +
            (if (bad > 0) trf("\n⚠ %1\$s tomas fallaron: %2\$s", bad, lastErr) else "") +
            tr("\n\nEs orientativo: sirve para comparar zonas dentro de la parcela, no como valor absoluto. Si las imágenes salen giradas, usa «Girar 90°».")
    }

    /** Lleva al mapa las imágenes NDVI nuevas. */
    private fun syncNdviTiles() {
        val n = link.liveTiles.size
        if (n == ndviCount) return
        ndviCount = n
        flightMap.ndviTiles = link.liveTiles.toList()
        updateNdviBtn()
    }

    private fun onLiveNdviTest() {
        if (!link.isConnected) { onLog(tr("Conecta primero con el dron.")); return }
        AlertDialog.Builder(this).setTitle(tr("🌱 Prueba de NDVI en vivo"))
            .setMessage(tr("Prueba en tierra de la vista en vivo de la Sequoia (la que usan Pix4Dfields/ParrotFields):\n\n") +
                tr("1. La app abre una sesión nueva en la Sequoia y le pide las bandas rojo + infrarrojo.\n") +
                tr("2. Haces la calibración radiométrica con el panel, como siempre.\n") +
                tr("3. Si la Sequoia publica esa foto en la vista en vivo, la app la baja y calcula el NDVI.\n\n") +
                tr("Si no llega ninguna imagen, la foto de calibración no sirve para esto y habrá que probarlo en un vuelo corto con un plan: la app ya queda preparada. ") +
                tr("Todo queda en el registro (Diagnóstico)."))
            .setNegativeButton(tr("Cancelar"), null)
            .setPositiveButton(tr("Empezar")) { _, _ ->
                link.liveNdviStart()
                android.os.Handler(mainLooper).postDelayed({ sequoiaCalibration(true) }, 1500)
            }.show()
    }

    private fun checkLiveNdvi() {
        val r = link.liveLast ?: run {
            if (liveTestUntil > 0 && System.currentTimeMillis() > liveTestUntil) {
                liveTestUntil = 0
                onLog(tr("Vista en vivo: en 90 s no llegó ninguna imagen tras la calibración. Toca probarlo en vuelo con un plan corto."))
            }
            return
        }
        if (r === liveShown) return
        liveShown = r
        if (liveTestUntil == 0L) return  // en vuelo van al mapa, sin ventanas
        liveTestUntil = 0
        showLiveNdvi(r)
    }

    private fun showLiveNdvi(r: LiveNdvi.Result) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        r.png?.let { f -> box.addView(android.widget.ImageView(this).apply {
            setImageBitmap(android.graphics.BitmapFactory.decodeFile(f.absolutePath)); adjustViewBounds = true
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220))) }
        box.addView(label(12f).apply {
            text = (r.ndviMean()?.let { trf("NDVI medio %1\$s (rojo = suelo · verde = vegetación)\n", "%.2f".format(it)) } ?: tr("Sin NDVI: la imagen no trae las dos bandas.\n")) + r.info
        })
        AlertDialog.Builder(this).setTitle(tr("🌱 NDVI en vivo")).setView(box)
            .setNegativeButton(tr("Compartir")) { _, _ ->
                val files = listOfNotNull(r.png, r.png?.let { java.io.File(it.parentFile, it.name.removeSuffix("_ndvi.png") + ".tif") }).filter { it.exists() }
                try {
                    // Copia a Descargas/RacoonMapper (MediaStore) para poder compartirlas sin FileProvider.
                    val uris = ArrayList(files.mapNotNull { f ->
                        if (android.os.Build.VERSION.SDK_INT < 29) null else {
                            val v = android.content.ContentValues().apply {
                                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, f.parentFile?.name + "_" + f.name)
                                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, if (f.name.endsWith(".png")) "image/png" else "image/tiff")
                                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/RacoonMapper")
                            }
                            contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)?.also { u ->
                                contentResolver.openOutputStream(u)?.use { o -> f.inputStream().use { it.copyTo(o) } } }
                        }
                    })
                    if (uris.isEmpty()) throw IllegalStateException()
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
                        .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr("Compartir")))
                } catch (e: Exception) { onLog(trf("Las imágenes están en %1\$s", link.liveDir?.absolutePath)) }
            }
            .setPositiveButton("OK", null).show()
    }

    /** Un doble toque en VOLAR caía en «Pausar» justo debajo (visto en vuelo real): se ignora 2 s tras iniciar. */
    private fun justStarted(): Boolean {
        val recent = System.currentTimeMillis() - Session.missionStartedAt < 2000
        if (recent) onLog(tr("Toque ignorado (la misión acaba de arrancar)"))
        return recent
    }

    private fun onPauseClicked() {
        if (justStarted()) return
        when (link.telemetry.planStateRaw) {
            0 -> link.pauseMission()
            2 -> link.resumeMission()
            else -> onLog(tr("No hay plan en curso que pausar/reanudar."))
        }
    }

    private fun confirmEmergency() {
        AlertDialog.Builder(this)
            .setTitle(tr("¿CORTAR MOTORES?"))
            .setMessage(tr("El dron CAERÁ. Úsalo solo si va a herir a alguien o está fuera de control.\n\n") +
                tr("Para casi todo lo demás: Parar, Volver a casa o Aterrizar."))
            .setNegativeButton(tr("Cancelar"), null)
            .setPositiveButton(tr("CORTAR MOTORES")) { _, _ -> link.emergency() }
            .show()
    }

    /** Junta nuestro registro + el registro interno de ARSDK (logcat de este proceso) para enviarlo. */
    private fun showDiagnostics() {
        val sb = StringBuilder()
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Throwable) { "?" }
        sb.append(trf("Racoon AgroMapper v%1\$s · %2\$s %3\$s · Android %4\$s\n", ver, android.os.Build.MANUFACTURER, android.os.Build.MODEL, android.os.Build.VERSION.RELEASE))
        sb.append(trf("Modo: %1\$s  Estado: %2\$s  Dron: %3\$s\n\n", link.modeName, link.telemetry.connection, link.telemetry.extension))
        sb.append(tr("== Registro de la app ==\n")).append(logLines.reversed().joinToString("\n")).append("\n\n")
        Session.lastCrash?.let { sb.append(tr("== Último fallo Java ==\n")).append(it).append("\n\n") }
        sb.append(tr("== Rastro (sobrevive a cierres) ==\n")).append(Crumbs.tail(160)).append("\n\n")
        uploadedPlan?.let { sb.append(tr("== Último plan subido ==\n")).append(it.text.trim()).append("\n\n") }
        fun logcat(vararg args: String, filter: (String) -> Boolean = { true }, max: Int) {
            try {
                val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time", *args))
                p.inputStream.bufferedReader().readLines().filter(filter).takeLast(max).forEach { sb.append(it).append('\n') }
            } catch (e: Exception) { sb.append(trf("(logcat: %1\$s)\n", e.message)) }
        }
        sb.append(tr("== Fallos (buffer crash) ==\n"))
        logcat("-b", "crash", max = 200)
        // Sin filtro de PID: Android solo nos deja ver nuestros propios registros, también los del proceso anterior.
        val noise = Regex("MiuiMultiWindow|ForceDark|OpenGLRenderer|GraphicsEnvironment|nativeloader|Perf |ViewScrollStub|MessageMonitor|AppScout|CompatibilityChange|NetworkSecurityConfig")
        sb.append(tr("\n== Registro ARSDK / sistema ==\n"))
        logcat("-b", "main,system", filter = { !noise.containsMatchIn(it) }, max = 600)
        val text = sb.toString()
        val tv = TextView(this).apply {
            this.text = text; textSize = 10f; typeface = Typeface.MONOSPACE; setTextIsSelectable(true)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Diagnóstico"))
            .setView(ScrollView(this).apply { addView(tv) })
            .setNegativeButton(tr("Cerrar"), null)
            .setPositiveButton(tr("Compartir")) { _, _ ->
                val i = Intent(Intent.ACTION_SEND).setType(tr("text/plain"))
                    .putExtra(Intent.EXTRA_SUBJECT, tr("Racoon AgroMapper diagnóstico"))
                    .putExtra(Intent.EXTRA_TEXT, if (text.length > 400_000) text.takeLast(400_000) else text)
                startActivity(Intent.createChooser(i, tr("Enviar diagnóstico")))
            }
            .show()
    }

    // ------------------------------------------------------------------ DroneLink.Listener

    private fun fmt(v: Double, digits: Int, unit: String) = if (v.isNaN()) "—" else "%.${digits}f %s".format(v, unit)

    /** Último plan subido al dron (va en el Diagnóstico) y seguimiento en vuelo para saber dónde se atasca. */
    private var uploadedPlan: FlightPlan? = null
    private var lastItemLogged = -2
    private var lastPosLog = 0L

    private fun logPlanProgress(t: DroneLink.Telemetry) {
        val up = uploadedPlan ?: return
        if (!t.planPlaying) { lastItemLogged = -2; return }
        if (t.missionItem != lastItemLogged && t.missionItem >= 0) {
            lastItemLogged = t.missionItem
            val it = up.items.firstOrNull { i -> i.index == t.missionItem }
            onLog(trf("Plan: punto %1\$s alcanzado", t.missionItem) + (it?.let { " (cmd ${it.command})" } ?: ""))
        }
        val now = System.currentTimeMillis()
        if (now - lastPosLog >= 10_000 && t.lat != 500.0 && t.lat != 0.0) {
            lastPosLog = now
            // Siguiente punto con posición después del último alcanzado.
            val next = up.items.firstOrNull { i -> i.index > t.missionItem && i.lat != 0.0 && i.command in setOf(FlightPlan.CMD_WAYPOINT, FlightPlan.CMD_LAND, FlightPlan.CMD_LOITER_TO_ALT, FlightPlan.CMD_VTOL_LAND) }
            val d = next?.let { FlightPlan.haversine(t.lat, t.lon, it.lat, it.lon) }
            Crumbs.write("vuelo: %.6f,%.6f alt %.0f m · v %.1f m/s · siguiente #%s a %s m".format(java.util.Locale.ROOT,
                t.lat, t.lon, t.altitude, t.speed, next?.index ?: "-", d?.let { "%.0f".format(it) } ?: "?"))
            if (d != null) onLog(trf("En vuelo: siguiente punto #%1\$s a %2\$s m", next.index, "%.0f".format(d)))
        }
    }

    override fun onTelemetry(t: DroneLink.Telemetry) {
        logPlanProgress(t)
        // Al empezar/acabar la misión cambia la paleta del dron (fija de mosaico): la lectura tiene que seguirla.
        if (t.planPlaying != lastPlanPlaying) { lastPlanPlaying = t.planPlaying; wasHot = false; updateThermalOverlay() }
        // Progreso: solo índices confirmados por el dron DESPUÉS de este VOLAR.
        if (Session.eventsAtStart >= 0 && link.missionItemEvents > Session.eventsAtStart && t.missionItem >= 0) Progress.record(this, t.missionItem)
        if (calibRequested && t.radioCalibResult >= 0 && t.radioCalibResult != lastCalibResult) {
            calibRequested = false
            lastCalibResult = t.radioCalibResult
            if (t.radioCalibResult == 0) {
                Session.calibratedAt = java.text.SimpleDateFormat(tr("HH:mm"), java.util.Locale.ROOT).format(java.util.Date())
                Toast.makeText(this, tr("Calibración radiométrica OK"), Toast.LENGTH_LONG).show()
            } else Toast.makeText(this, tr("La calibración radiométrica FALLÓ: repítela"), Toast.LENGTH_LONG).show()
        }
        checkLiveNdvi()
        if (ndviBtn != null) syncNdviTiles()
        FlightRecorder.update(applicationContext, t, planName)
        // Cronómetro real de la misión (despegue → aterrizaje) para calibrar la estimación.
        if (Session.missionStartedAt > 0) {
            if (t.flyingStateRaw in 1..4) Session.missionAirborne = true
            else if (t.flyingStateRaw == 0 && Session.missionAirborne) {
                val s = (System.currentTimeMillis() - Session.missionStartedAt) / 1000
                val est = plan?.estimatedMinutes()
                onLog(trf("Misión: %1\$s min %2\$s s de INICIAR a en tierra", s / 60, s % 60) +
                    (if (est != null) trf(" (estimado en vuelo %1\$s min", "%.1f".format(est)) + (if (Session.plannerEstimateS > 0) trf(", planificador %1\$s min", "%.1f".format(Session.plannerEstimateS / 60)) else "") + ")" else ""))
                Session.missionStartedAt = 0L; Session.missionAirborne = false
            }
        }
        updateFlightMap(t)
        updateOsd(t)
        fillHud(t)
        updateAlerts(t)
        rthDiscBtn.text = tr("Si se pierde el enlace: ") + when (link.telemetry.rthOnDisconnect) {
            1 -> tr("VUELVE A CASA"); 0 -> tr("SIGUE EL PLAN"); else -> "—"
        }
        connText.text = buildString {
            append(trf("Estado: %1\$s", t.connection))
            if (t.productName.isNotEmpty()) append("  ·  ${t.productName}")
            if (t.extension.isNotEmpty()) append(trf("\nDron: %1\$s", t.extension))
        }
        connText.setTextColor(if (t.connected) C_GREEN else C_TEXT)

        val pos = if (t.lat == 500.0 || t.lon == 500.0) "—" else "%.6f, %.6f".format(t.lat, t.lon)
        telemText.text = buildString {
            append(trf("Batería     %1\$s", if (t.battery < 0) "—" else "${t.battery} %"))
            if (t.controllerBattery >= 0) append(trf("   (mando %1\$s %%)", t.controllerBattery))
            append(trf("\nGPS         %1\$s  ·  %2\$s sat", if (t.gpsFix) "FIX" else "sin fix", if (t.satellites < 0) "—" else t.satellites))
            append(trf("\nVuelo       %1\$s", t.flyingState))
            append(trf("\nAltura      %1\$s   Vel %2\$s", fmt(t.altitude, 1, "m"), fmt(t.speed, 1, "m/s")))
            append(trf("\nPosición    %1\$s", pos))
            append(trf("\nPlan        %1\$s%2\$s", t.planState, if (t.missionItem >= 0) "  ·  ítem ${t.missionItem}" else ""))
            if (t.planError.isNotEmpty()) append(trf("\n⚠ Error plan: %1\$s", t.planError))
            append(trf("\nCasa        %1\$s", tr(t.navigateHome)))
        }

        checksText.text = if (!t.connected) tr("Conecta para ver las comprobaciones.") else buildString {
            if (t.components.isEmpty()) append(tr("(el dron aún no ha informado)\n"))
            for ((k, v) in t.components) append("${if (v) "✔" else "✘"} $k\n")
            t.planAvailable?.let { append(if (it) tr("✔ Plan disponible para iniciar") else tr("✘ Plan no disponible todavía")) }
            t.magnetoCalibrationRequired?.let { if (it) append(tr("\n✘ Requiere calibrar magnetómetro")) }
            if (t.magnetoCalibrationRecommended) append(tr("\n⚠ Se recomienda calibrar la brújula"))
            if (t.pitotState >= 0) append(trf("\nPitot       %1\$s", arrayOf(tr("calibrado"), tr("preparado"), tr("calibrando"), tr("✘ REQUIERE CALIBRACIÓN")).getOrElse(t.pitotState) { "?" } + if (t.pitotError) tr(" (último intento con error)") else ""))
            t.gimbalCalibrated?.let { append(trf("\nGimbal      %1\$s", if (it) tr("calibrado") else tr("✘ sin calibrar"))) }
            if (t.batteryHealth >= 0) append(trf("\nSalud bat.  %1\$s %%", t.batteryHealth))
            if (link.platform == Platform.BLUEGRASS_SEQUOIA)
                append(if (t.sequoiaSeen) tr("\n✔ Sequoia reconocida por el dron") + (if (t.accessories.isNotEmpty()) " (${t.accessories})" else "")
                       else tr("\n✘ El dron no informa de ninguna Sequoia (¿cable? ¿firmware?)"))
        }.trimEnd()

        if (!t.connected && !link.connecting) planUploaded = false
        refreshButtons()
    }

    private var lastLogMsg = ""
    private var lastLogAt = 0L

    override fun onLog(msg: String) {
        // Los estados repetidos (mismo texto en <3 s) solo ensucian el registro.
        val nowMs = System.currentTimeMillis()
        if (msg == lastLogMsg && nowMs - lastLogAt < 3000 && !msg.endsWith("✓")) return
        lastLogMsg = msg; lastLogAt = nowMs
        val ts = SimpleDateFormat(tr("HH:mm:ss"), Locale.ROOT).format(Date())
        logLines.addFirst("$ts  $msg")
        while (logLines.size > 200) logLines.removeLast()
        logText.text = logLines.joinToString("\n")
    }
}
