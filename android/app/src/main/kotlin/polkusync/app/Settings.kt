package polkusync.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import polkusync.core.tr

/** Woher die Karte kommt. Die App geht nur für diese Kacheln und für Ortsnamen ins Netz. */
enum class MapStyle(
    private val labelDe: String,
    private val labelEn: String,
    val operator: String,
    val url: String?,
    val maxZoom: Int,
    private val attributionDe: String,
    private val attributionEn: String,
) {
    OSM(
        "OpenStreetMap", "OpenStreetMap", "tile.openstreetmap.org",
        "https://tile.openstreetmap.org/{z}/{x}/{y}.png", 19,
        "© OpenStreetMap-Mitwirkende", "© OpenStreetMap contributors",
    ),
    TOPO(
        "OpenTopoMap (Höhenlinien)", "OpenTopoMap (contour lines)", "tile.opentopomap.org",
        "https://a.tile.opentopomap.org/{z}/{x}/{y}.png", 17,
        "Daten © OpenStreetMap-Mitwirkende, SRTM · Karte © OpenTopoMap (CC-BY-SA)",
        "Data © OpenStreetMap contributors, SRTM · Map © OpenTopoMap (CC-BY-SA)",
    ),
    NONE("Ohne Karte (kein Netz)", "No map (no network)", "", null, 22, "", ""),
    ;

    val label: String get() = tr(labelDe, labelEn)

    /** Der Urhebervermerk, den die Karte zeigen muss. */
    val attribution: String get() = tr(attributionDe, attributionEn)
}

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _mapStyle = MutableStateFlow(
        runCatching { MapStyle.valueOf(prefs.getString("mapStyle", null) ?: "") }.getOrDefault(MapStyle.OSM)
    )
    val mapStyle: StateFlow<MapStyle> = _mapStyle

    fun setMapStyle(style: MapStyle) {
        prefs.edit().putString("mapStyle", style.name).apply()
        _mapStyle.value = style
    }

    /** GPX und FIT nach jedem Abruf in den Download-Ordner kopieren. */
    private val _publish = MutableStateFlow(prefs.getBoolean("publish", true))
    val publish: StateFlow<Boolean> = _publish

    fun setPublish(on: Boolean) {
        prefs.edit().putBoolean("publish", on).apply()
        _publish.value = on
    }

    /** Ortsnamen für Start und Ziel online nachschlagen (überträgt deren Koordinaten). */
    private val _placeLookup = MutableStateFlow(prefs.getBoolean("placeLookup", true))
    val placeLookup: StateFlow<Boolean> = _placeLookup

    fun setPlaceLookup(on: Boolean) {
        prefs.edit().putBoolean("placeLookup", on).apply()
        _placeLookup.value = on
    }

    /** Server für die Ortsnamen; änderbar, damit sich der Dienst ohne neue App-Version wechseln lässt. */
    private val _placeServer = MutableStateFlow(prefs.getString("placeServer", null) ?: DEFAULT_PLACE_SERVER)
    val placeServer: StateFlow<String> = _placeServer

    fun setPlaceServer(url: String) {
        val clean = url.trim().ifEmpty { DEFAULT_PLACE_SERVER }
        prefs.edit().putString("placeServer", clean).apply()
        _placeServer.value = clean
    }

    companion object {
        const val DEFAULT_PLACE_SERVER = "https://nominatim.openstreetmap.org"
        const val PLACE_POLICY = "https://operations.osmfoundation.org/policies/nominatim/"
    }
}
