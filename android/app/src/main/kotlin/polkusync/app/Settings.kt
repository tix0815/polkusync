package polkusync.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import polkusync.core.ShareFigure
import polkusync.core.tr

/** Eine Quelle für Kartenkacheln: eine Grundkarte oder eine Überlagerung. */
interface TileSource {
    /** Ordnername im Kachelspeicher; darf sich nicht mehr ändern. */
    val id: String

    /** Vorlage mit {z}, {x}, {y} und wahlweise {s} für einen der Server a, b, c. Null: keine Kacheln. */
    val url: String?
    val maxZoom: Int
}

/** Woher die Karte kommt. Die App geht nur für Kacheln, für Ortsnamen und für die GPS-Hilfsdaten der Uhr ins Netz. */
enum class MapStyle(
    private val labelDe: String,
    private val labelEn: String,
    val operator: String,
    override val url: String?,
    override val maxZoom: Int,
    private val attributionDe: String,
    private val attributionEn: String,
) : TileSource {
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
    CYCLE(
        "CyclOSM (Radkarte)", "CyclOSM (cycling map)", "tile-cyclosm.openstreetmap.fr",
        "https://{s}.tile-cyclosm.openstreetmap.fr/cyclosm/{z}/{x}/{y}.png", 20,
        "Karte: CyclOSM · Daten © OpenStreetMap-Mitwirkende", "Map: CyclOSM · Data © OpenStreetMap contributors",
    ),
    NONE("Ohne Karte (kein Netz)", "No map (no network)", "", null, 22, "", ""),
    ;

    override val id: String get() = name
    val label: String get() = tr(labelDe, labelEn)

    /** Der Urhebervermerk, den die Karte zeigen muss. */
    val attribution: String get() = tr(attributionDe, attributionEn)
}

/**
 * Durchsichtige Ebenen über der Grundkarte: die ausgeschilderten Routen von Waymarked Trails.
 * Bedingungen des Betreibers (Hilfeseite, "Nutzungsbedingungen", gelesen am 2026-12-23): mäßige
 * Zugriffsraten, Kacheln so oft wie möglich zwischenspeichern, kein Massen-Download; das Overlay
 * steht unter CC BY-SA 3.0 DE, zu nennen sind OpenStreetMap und Waymarked Trails. Deshalb sind
 * die Ebenen von sich aus ausgeschaltet und laden nur, was gerade zu sehen ist.
 */
enum class MapOverlay(private val labelDe: String, private val labelEn: String, path: String) : TileSource {
    HIKING("Wanderwege", "Hiking routes", "hiking"),
    CYCLING("Radrouten", "Cycling routes", "cycling"),
    MTB("Mountainbike-Routen", "Mountain bike routes", "mtb"),
    ;

    val operator: String get() = "tile.waymarkedtrails.org"
    override val id: String get() = "overlay-${name.lowercase()}"
    override val url: String = "https://tile.waymarkedtrails.org/$path/{z}/{x}/{y}.png"
    override val maxZoom: Int get() = 18
    val label: String get() = tr(labelDe, labelEn)
    val attribution: String get() = tr("Routen: Waymarked Trails (CC BY-SA 3.0 DE)", "Routes: Waymarked Trails (CC BY-SA 3.0 DE)")
}

/** Was die App selbst auf die Karte zeichnet; jedes Stück lässt sich ausblenden. */
enum class MapFeature(private val labelDe: String, private val labelEn: String, val byDefault: Boolean) {
    TRACK("Spur", "Track", true),
    ENDS("Start und Ziel", "Start and finish", true),
    KM("Kilometermarken", "Kilometre marks", false),
    SUMMIT("Höchster Punkt", "Highest point", true),
    POINTS("Einzelne GPS-Punkte (weit hineingezoomt)", "Single GPS fixes (zoomed far in)", true),
    SCALE("Maßstab", "Scale bar", true),
    ;

    val label: String get() = tr(labelDe, labelEn)
}

/** Alles, was das Aussehen der Karte bestimmt. Gilt für jede Kartenansicht der App. */
data class MapLook(
    val style: MapStyle = MapStyle.OSM,
    val overlays: Set<MapOverlay> = emptySet(),
    /** Verschiebt die Kachelstufe gegenüber der Regel: höher zeigt mehr Einzelheiten in kleinerer Schrift. */
    val detail: Int = 0,
    val features: Set<MapFeature> = MapFeature.entries.filter { it.byDefault }.toSet(),
) {
    /** Die Kachelquellen von unten nach oben. "Ohne Karte" heißt ohne Netz, also auch ohne Überlagerungen. */
    val sources: List<TileSource>
        get() = if (style.url == null) emptyList() else listOf<TileSource>(style) + MapOverlay.entries.filter { it in overlays }

    fun shows(feature: MapFeature): Boolean = feature in features

    /** Die Urhebervermerke aller sichtbaren Ebenen. */
    val attribution: String
        get() = (listOf(style.attribution) + sources.filterIsInstance<MapOverlay>().map { it.attribution })
            .filter { it.isNotEmpty() }.distinct().joinToString(" · ")

    companion object {
        const val MIN_DETAIL = -2
        const val MAX_DETAIL = 1
    }
}

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _mapLook = MutableStateFlow(
        MapLook(
            style = runCatching { MapStyle.valueOf(prefs.getString("mapStyle", null) ?: "") }.getOrDefault(MapStyle.OSM),
            overlays = MapOverlay.entries.filter { prefs.getBoolean("mapOverlay.${it.name}", false) }.toSet(),
            detail = prefs.getInt("mapDetail", 0).coerceIn(MapLook.MIN_DETAIL, MapLook.MAX_DETAIL),
            features = MapFeature.entries.filter { prefs.getBoolean("mapFeature.${it.name}", it.byDefault) }.toSet(),
        )
    )

    /** Grundkarte, Überlagerungen, Detailgrad und was die App selbst einzeichnet. */
    val mapLook: StateFlow<MapLook> = _mapLook

    fun setMapStyle(style: MapStyle) {
        prefs.edit().putString("mapStyle", style.name).apply()
        _mapLook.value = _mapLook.value.copy(style = style)
    }

    fun setMapOverlay(overlay: MapOverlay, on: Boolean) {
        prefs.edit().putBoolean("mapOverlay.${overlay.name}", on).apply()
        _mapLook.value = _mapLook.value.let { it.copy(overlays = if (on) it.overlays + overlay else it.overlays - overlay) }
    }

    fun setMapDetail(detail: Int) {
        val level = detail.coerceIn(MapLook.MIN_DETAIL, MapLook.MAX_DETAIL)
        if (level == _mapLook.value.detail) return
        prefs.edit().putInt("mapDetail", level).apply()
        _mapLook.value = _mapLook.value.copy(detail = level)
    }

    fun setMapFeature(feature: MapFeature, on: Boolean) {
        prefs.edit().putBoolean("mapFeature.${feature.name}", on).apply()
        _mapLook.value = _mapLook.value.let { it.copy(features = if (on) it.features + feature else it.features - feature) }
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

    /** Beim Abruf auch die Gesundheitsdaten lesen (Tagesaktivität, Ressourcen). */
    private val _health = MutableStateFlow(prefs.getBoolean("health", true))
    val health: StateFlow<Boolean> = _health

    fun setHealth(on: Boolean) {
        prefs.edit().putBoolean("health", on).apply()
        _health.value = on
    }

    /**
     * Beim Abruf Uhrzeit und Zeitzone der Uhr nach dem Handy stellen, wie es die Suunto-App tut.
     * Einer der beiden Schreibzugriffe auf die Uhr.
     */
    private val _setClock = MutableStateFlow(prefs.getBoolean("setClock", true))
    val setClock: StateFlow<Boolean> = _setClock

    fun setSetClock(on: Boolean) {
        prefs.edit().putBoolean("setClock", on).apply()
        _setClock.value = on
    }

    /**
     * Die Tempo-Kurve bereinigt zeichnen (core/SpeedCurve.kt): Stand gehört nicht zur Linie, steile
     * Flanken werden begrenzt. Betrifft nur die Linie im Diagramm, keine Zahl und keinen Export.
     */
    private val _speedSmooth = MutableStateFlow(prefs.getBoolean("speedSmooth", true))
    val speedSmooth: StateFlow<Boolean> = _speedSmooth

    fun setSpeedSmooth(on: Boolean) {
        prefs.edit().putBoolean("speedSmooth", on).apply()
        _speedSmooth.value = on
    }

    /**
     * Beim Abruf veraltete GPS-Hilfsdaten der Uhr erneuern: eine Datei von einem Server von Suunto
     * laden und unverändert auf die Uhr schreiben. Der zweite Schreibzugriff und der dritte
     * Netzzugriff der App.
     */
    private val _gnss = MutableStateFlow(prefs.getBoolean("gnss", true))
    val gnss: StateFlow<Boolean> = _gnss

    fun setGnss(on: Boolean) {
        prefs.edit().putBoolean("gnss", on).apply()
        _gnss.value = on
    }

    /**
     * Beim Abruf den Schlaf lesen. Dafür legt die Uhr eine Datei an, die die App danach wieder
     * löscht: der dritte Schreibzugriff auf die Uhr.
     */
    private val _sleep = MutableStateFlow(prefs.getBoolean("sleep", true))
    val sleep: StateFlow<Boolean> = _sleep

    fun setSleep(on: Boolean) {
        prefs.edit().putBoolean("sleep", on).apply()
        _sleep.value = on
    }

    /** Wie viel Schlaf je Nacht das Ziel ist, in Minuten; gilt nur in dieser App. */
    private val _sleepGoal = MutableStateFlow(prefs.getInt("sleepGoal", DEFAULT_SLEEP_GOAL))
    val sleepGoal: StateFlow<Int> = _sleepGoal

    fun setSleepGoal(minutes: Int) {
        val goal = minutes.coerceIn(240, 720)
        prefs.edit().putInt("sleepGoal", goal).apply()
        _sleepGoal.value = goal
    }

    /**
     * Mit welchem Status die Uhr nach dem Löschen der Schlafdatei auf ein erneutes Lesen
     * geantwortet hat; -1, solange das noch nicht nachgeprüft ist. Geprüft wird nur einmal.
     */
    var sleepDeleteCheck: Int
        get() = prefs.getInt("sleepDeleteCheck", -1)
        set(value) = prefs.edit().putInt("sleepDeleteCheck", value).apply()

    /** Welche Zahlen auf dem Teilen-Bild stehen; die Auswahl gilt für alle Entwürfe. */
    private val _shareFigures = MutableStateFlow(
        prefs.getStringSet("shareFigures", null)?.let { names -> ShareFigure.entries.filter { it.name in names }.toSet() } ?: ShareFigure.DEFAULT,
    )
    val shareFigures: StateFlow<Set<ShareFigure>> = _shareFigures

    fun setShareFigures(figures: Set<ShareFigure>) {
        prefs.edit().putStringSet("shareFigures", figures.map { it.name }.toSet()).apply()
        _shareFigures.value = figures
    }

    /** Privatzone des Teilen-Bilds in Metern, 0 = aus. */
    private val _sharePrivacy = MutableStateFlow(prefs.getInt("sharePrivacy", 0))
    val sharePrivacy: StateFlow<Int> = _sharePrivacy

    fun setSharePrivacy(meters: Int) {
        prefs.edit().putInt("sharePrivacy", meters).apply()
        _sharePrivacy.value = meters
    }

    /** Ob der Name der App klein auf dem Teilen-Bild steht. */
    /** Tönung hinter dem Datenblock: Farbe und Deckkraft in Prozent, 0 = aus. */
    private val _shareTint = MutableStateFlow(Pair(prefs.getInt("shareTintColor", 0xFF000000.toInt()), prefs.getInt("shareTintPercent", 0)))
    val shareTint: StateFlow<Pair<Int, Int>> = _shareTint

    fun setShareTint(color: Int, percent: Int) {
        prefs.edit().putInt("shareTintColor", color).putInt("shareTintPercent", percent).apply()
        _shareTint.value = Pair(color, percent)
    }

    private val _shareMark = MutableStateFlow(prefs.getBoolean("shareMark", true))
    val shareMark: StateFlow<Boolean> = _shareMark

    fun setShareMark(on: Boolean) {
        prefs.edit().putBoolean("shareMark", on).apply()
        _shareMark.value = on
    }

    /** Tagesziel für Schritte; die Uhr gibt ihr eigenes Ziel nicht heraus. */
    private val _stepGoal = MutableStateFlow(prefs.getInt("stepGoal", DEFAULT_STEP_GOAL))
    val stepGoal: StateFlow<Int> = _stepGoal

    fun setStepGoal(steps: Int) {
        val goal = steps.coerceIn(1_000, 100_000)
        prefs.edit().putInt("stepGoal", goal).apply()
        _stepGoal.value = goal
    }

    /** Die Einstellungen für das Backup. Ohne Zugangsdaten und ohne das, was nur dieses Gerät betrifft. */
    fun export(): JSONObject = JSONObject().apply {
        val look = mapLook.value
        put("mapStyle", look.style.name)
        for (overlay in MapOverlay.entries) put("mapOverlay.${overlay.name}", overlay in look.overlays)
        put("mapDetail", look.detail)
        for (feature in MapFeature.entries) put("mapFeature.${feature.name}", feature in look.features)
        put("publish", publish.value).put("placeLookup", placeLookup.value).put("placeServer", placeServer.value)
        put("health", health.value).put("setClock", setClock.value).put("gnss", gnss.value).put("sleep", sleep.value)
        put("speedSmooth", speedSmooth.value).put("sleepGoal", sleepGoal.value).put("stepGoal", stepGoal.value)
        put("shareFigures", ShareFigure.entries.filter { it in shareFigures.value }.joinToString(" ") { it.name })
        put("sharePrivacy", sharePrivacy.value).put("shareMark", shareMark.value)
        put("shareTintColor", shareTint.value.first).put("shareTintPercent", shareTint.value.second)
    }

    /** Übernimmt, was [export] geschrieben hat; was fehlt oder unbekannt ist, bleibt wie es ist. */
    fun restore(from: JSONObject) {
        fun on(key: String, set: (Boolean) -> Unit) { if (from.has(key)) set(from.getBoolean(key)) }
        fun number(key: String, set: (Int) -> Unit) { if (from.has(key)) set(from.getInt(key)) }
        MapStyle.entries.firstOrNull { it.name == from.optString("mapStyle") }?.let { setMapStyle(it) }
        for (overlay in MapOverlay.entries) on("mapOverlay.${overlay.name}") { setMapOverlay(overlay, it) }
        number("mapDetail", ::setMapDetail)
        for (feature in MapFeature.entries) on("mapFeature.${feature.name}") { setMapFeature(feature, it) }
        on("publish", ::setPublish)
        on("placeLookup", ::setPlaceLookup)
        if (from.has("placeServer")) setPlaceServer(from.getString("placeServer"))
        on("health", ::setHealth)
        on("setClock", ::setSetClock)
        on("gnss", ::setGnss)
        on("sleep", ::setSleep)
        on("speedSmooth", ::setSpeedSmooth)
        number("sleepGoal", ::setSleepGoal)
        number("stepGoal", ::setStepGoal)
        if (from.has("shareFigures")) from.getString("shareFigures").split(" ").let { names -> setShareFigures(ShareFigure.entries.filter { it.name in names }.toSet()) }
        number("sharePrivacy", ::setSharePrivacy)
        on("shareMark", ::setShareMark)
        if (from.has("shareTintColor")) setShareTint(from.getInt("shareTintColor"), from.optInt("shareTintPercent"))
    }

    companion object {
        const val DEFAULT_STEP_GOAL = 10_000
        const val DEFAULT_SLEEP_GOAL = 480
        const val DEFAULT_PLACE_SERVER = "https://nominatim.openstreetmap.org"
        const val PLACE_POLICY = "https://operations.osmfoundation.org/policies/nominatim/"
    }
}
