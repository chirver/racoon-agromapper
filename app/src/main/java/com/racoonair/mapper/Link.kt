package com.racoonair.mapper

/**
 * Enlace con un dron, independiente del SDK:
 *  - DroneLink: ARSDK3 (Bluegrass, Disco, vía SkyController 2 o WiFi).
 *  - AnafiLink: GroundSDK (ANAFI 4K / Thermal / USA, vía SkyController 3 o WiFi).
 * La pantalla de vuelo solo habla con esta interfaz.
 */
interface Link {
    var listener: DroneLink.Listener
    val telemetry: DroneLink.Telemetry
    /** Nombre corto del tipo de enlace, para diagnósticos. */
    val modeName: String
    val isConnected: Boolean
    val connecting: Boolean
    val uploading: Boolean
    /** Contador de eventos "ítem de misión ejecutado" (para guardar el progreso de ESTE vuelo). */
    val missionItemEvents: Int
    /** Familia de dron del enlace: decide el formato del plan que hay que generar. */
    val platform: Platform

    fun connect(choice: ConnectChoice)
    fun disconnect()
    fun uploadPlan(plan: FlightPlan, done: (Boolean) -> Unit)
    fun startMission()
    fun resumeMission()
    fun pauseMission()
    fun stopMission()
    fun returnHome()
    fun cancelReturnHome()
    fun land()
    fun emergency()
    fun setReturnHomeOnDisconnect(on: Boolean)
    /** Sequoia: calibración radiométrica. ANAFI Thermal: calibración del sensor térmico. */
    fun cameraCalibration()
    /** Prueba de NDVI en vivo (Sequoia en Bluegrass): abre una sesión y pide las bandas rojo + NIR. */
    fun liveNdviStart() {}
    /** Carpeta donde se guardan las imágenes en vivo y su NDVI. */
    val liveDir: java.io.File? get() = null
    /** Último NDVI en vivo procesado (para verlo en pantalla). */
    val liveLast: LiveNdvi.Result? get() = null
    /** Imágenes NDVI en vivo colocadas en el mapa durante este vuelo. */
    val liveTiles: List<LiveNdvi.GeoTile> get() = emptyList()
    fun liveTilesClear() {}

    /** Vídeo en directo: el enlace entrega los fotogramas a [videoSink] mientras esté activado. */
    val supportsVideo: Boolean
    var videoSink: VideoSink?
    /** Coloca en el mapa una imagen NDVI calculada fuera del enlace (fotos bajadas tras aterrizar). */
    fun liveTileAdd(t: LiveNdvi.GeoTile) {}
    fun setVideoEnabled(on: Boolean)
    /** Visor propio del SDK (GroundSDK lo decodifica y pinta él). null = usar VideoView con [videoSink]. */
    fun createStreamView(ctx: android.content.Context): android.view.View? = null
    /** La pantalla que tenía el visor se cierra. */
    fun releaseStreamView() {}
    /** Modo gafas con el visor del SDK (GroundSDK). null = el enlace no lo tiene (se usa GogglesView). */
    /** Modo gafas (pantalla partida con corrección de lente) disponible con este dron. */
    val supportsGoggles: Boolean get() = true
    /** ¿Está llegando vídeo al visor propio? null si el enlace no tiene visor propio. */
    fun streamAlive(): Boolean? = null
    /** ANAFI Thermal: ver la cámara térmica (true) o la RGB (false) en el vídeo. */
    val hasThermal: Boolean get() = false
    val thermalView: Boolean get() = false
    /** El vídeo térmico llega coloreado con nuestra paleta (se puede leer la temperatura y detectar puntos calientes). */
    val thermalColored: Boolean get() = true
    fun setThermalView(on: Boolean) {}
    /** Reenviar la paleta según [Session.thermal]. */
    fun applyThermalPrefs() {}
    /** Copia del fotograma que se ve (para leer temperaturas). false si no se puede ahora. */
    fun captureFrame(cb: (android.graphics.Bitmap?) -> Unit): Boolean = false
    /** Foto suelta con la cámara del dron. false si no se puede ahora (p. ej. ya está disparando). */
    fun takePhoto(): Boolean = false
    /** Inclinación actual de la cámara en grados (−90 = abajo), o null si no se sabe. */
    fun gimbalPitch(): Double? = null
    /** Campo de visión de la térmica (horizontal, vertical, grados) para colocar los puntos en el suelo. */
    fun thermalFov(): Pair<Double, Double> = 50.0 to 38.0
    /** Si el enlace tiene su propio diálogo de ajustes de la térmica, lo abre y devuelve true. */
    fun thermalSettings(ctx: android.content.Context): Boolean = false
    /** Parámetro de la controladora ya leído (ArduPilot); null si no se conoce. */
    fun param(name: String): Double? = null
}

/** Opciones del desplegable de conexión. */
enum class ConnectChoice(val label: String, val platform: Platform, val arsdkMode: DroneLink.Mode?) {
    SC2_USB("Bluegrass/Disco · SkyController 2 (cable USB)", Platform.BLUEGRASS_SEQUOIA, DroneLink.Mode.SKYCONTROLLER2_USB),
    BLUEGRASS_WIFI("Bluegrass · WiFi directa", Platform.BLUEGRASS_SEQUOIA, DroneLink.Mode.BLUEGRASS_WIFI),
    DISCO_WIFI("Disco · WiFi directa", Platform.BLUEGRASS_SEQUOIA, DroneLink.Mode.DISCO_WIFI),
    SC2_WIFI("SkyController 2 · WiFi (experimental)", Platform.BLUEGRASS_SEQUOIA, DroneLink.Mode.SKYCONTROLLER2_WIFI),
    ANAFI("ANAFI Thermal / 4K / USA · SkyController 3 o WiFi", Platform.ANAFI, null),
    ARDUPILOT_USB("ArduPilot · radio de telemetría USB (57600)", Platform.ARDUPILOT, null),
    ARDUPILOT_USB_115200("ArduPilot · USB directo / radio a 115200", Platform.ARDUPILOT, null),
    ARDUPILOT_BT("ArduPilot · Bluetooth (mando Skydroid T10/H12, HC-05…)", Platform.ARDUPILOT, null);
    override fun toString() = label
}
