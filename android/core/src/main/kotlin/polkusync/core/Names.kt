package polkusync.core

/** Namen einer Etappe: ein frei vergebener Titel und die Orte an Start und Ziel. */
data class StageNames(val custom: String? = null, val start: String? = null, val end: String? = null) {
    /** „Almdorf – Seehütte“; bei gleichem oder nur einem bekannten Ort dieser eine; sonst null. */
    val route: String?
        get() = if (start != null && end != null && start != end) "$start – $end" else start ?: end

    /**
     * Der Titel einer Etappe: der eigene Name, sonst die Orte, sonst die Sportart.
     * Beginnt und endet sie am selben Ort, bleibt die Sportart dabei: „Mountainbiken ab Almdorf“.
     */
    fun title(sport: String): String = custom ?: when {
        start != null && end != null && start != end -> "$start – $end"
        start != null -> tr("$sport ab $start", "$sport from $start")
        end != null -> tr("$sport nach $end", "$sport to $end")
        else -> sport
    }

    val isEmpty: Boolean get() = custom == null && start == null && end == null

    companion object {
        val NONE = StageNames()
    }
}

/** Objekte, deren eigener Name als Ort taugt, wenn man direkt davorsteht: Hütte, Gipfel, Pass, Bahnhof, Seilbahnstation. */
private val NAMED_SPOTS = mapOf(
    "tourism" to setOf("alpine_hut", "wilderness_hut"),
    "natural" to setOf("peak", "saddle", "volcano"),
    "mountain_pass" to setOf("yes"),
    "railway" to setOf("station", "halt"),
    "aerialway" to setOf("station"),
)

/** Vom Kleinen zum Großen: der erste vorhandene Eintrag der Adresse wird der Ortsname. */
private val ADDRESS_ORDER = listOf("isolated_dwelling", "farm", "hamlet", "village", "town", "city", "municipality", "county", "state")

/** So nah muss ein benanntes Objekt (Hütte, Gipfel …) liegen, damit sein Name statt des Orts gilt. */
const val SPOT_RADIUS_METERS = 250.0

/**
 * Wählt aus der Antwort einer Rückwärtssuche (Nominatim, jsonv2) den Namen, mit dem
 * ein Start- oder Zielpunkt benannt wird. [distanceMeters] ist der Abstand zwischen
 * dem gefragten Punkt und dem gefundenen Objekt.
 */
fun choosePlaceName(category: String?, type: String?, name: String?, address: Map<String, String>, distanceMeters: Double): String? {
    val spot = name?.trim().orEmpty()
    if (spot.isNotEmpty() && distanceMeters <= SPOT_RADIUS_METERS && NAMED_SPOTS[category]?.contains(type) == true) return spot
    for (key in ADDRESS_ORDER) {
        address[key]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    return null
}
