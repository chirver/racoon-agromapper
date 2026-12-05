package com.racoonair.mapper

import org.json.JSONArray
import java.net.URLEncoder
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max

/**
 * Buscador de sitios para llevar el mapa a una zona lejana: pueblos, parajes, direcciones…
 * Usa Nominatim (OpenStreetMap, datos ODbL): una búsqueda por pulsación, nunca mientras se escribe.
 * También acepta coordenadas («39.86, -4.02» o «39,86 -4,02»).
 */
object Geocode {
    class Place(val name: String, val lat: Double, val lon: Double, val zoom: Double)

    private val COORDS = Regex("""^\s*(-?\d{1,2}(?:[.,]\d+)?)\s*[,;\s]\s*(-?\d{1,3}(?:[.,]\d+)?)\s*$""")

    fun parseCoords(q: String): Place? {
        // «39.86, -4.02» / «39.86 -4.02» / «39,86 -4,02» (coma decimal solo si las separa un espacio)
        val t = q.trim()
        val m = COORDS.find(t) ?: Regex("""^\s*(-?\d{1,2},\d+)\s+(-?\d{1,3},\d+)\s*$""").find(t) ?: return null
        val lat = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val lon = m.groupValues[2].replace(',', '.').toDoubleOrNull() ?: return null
        if (lat !in -85.0..85.0 || lon !in -180.0..180.0) return null
        return Place("%.5f, %.5f".format(java.util.Locale.ROOT, lat, lon), lat, lon, 16.0)
    }

    /** Hace la petición a internet: llamar fuera del hilo principal. */
    fun search(q: String, lang: String): List<Place> {
        parseCoords(q)?.let { return listOf(it) }
        val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=8&addressdetails=0" +
            "&accept-language=" + URLEncoder.encode("$lang,es", "UTF-8") +
            // Prioriza España y Portugal sin excluir el resto del mundo.
            "&viewbox=-9.6,44.0,4.4,35.9&bounded=0" +
            "&q=" + URLEncoder.encode(q.trim(), "UTF-8")
        val arr = JSONArray(String(Net.get(url, 8000, 10000), Charsets.UTF_8))
        val out = ArrayList<Place>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val lat = o.optString("lat").toDoubleOrNull() ?: continue
            val lon = o.optString("lon").toDoubleOrNull() ?: continue
            var zoom = 15.0
            o.optJSONArray("boundingbox")?.let { b ->
                if (b.length() == 4) {
                    val s = b.optString(0).toDoubleOrNull(); val n = b.optString(1).toDoubleOrNull()
                    val w = b.optString(2).toDoubleOrNull(); val e = b.optString(3).toDoubleOrNull()
                    if (s != null && n != null && w != null && e != null) {
                        val span = max((n - s), (e - w) * cos(Math.toRadians(lat))).coerceAtLeast(1e-4)
                        zoom = (ln(360.0 / span) / ln(2.0)).coerceIn(9.0, 16.0)
                    }
                }
            }
            out.add(Place(o.optString("display_name", "?"), lat, lon, zoom))
        }
        return out
    }
}
