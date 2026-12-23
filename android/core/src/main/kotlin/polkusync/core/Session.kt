package polkusync.core

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Eine Aufzeichnung für die Anzeige, egal ob sie von der Uhr (SBEM) oder aus
 * einer FIT-Datei kommt. Jede Messgröße behält ihre eigenen Zeitstempel: nichts
 * wird auf ein Raster gezogen oder geglättet.
 */

enum class Source { WATCH, FIT }

/** Messgrößen in Anzeige-Einheiten. */
enum class Metric(private val de: String, private val en: String, val unit: String, val digits: Int) {
    ALTITUDE("Höhe", "Altitude", "m", 0),
    HEART_RATE("Puls", "Heart rate", "bpm", 0),
    SPEED("Tempo", "Speed", "km/h", 1),
    CADENCE("Kadenz", "Cadence", "1/min", 0),
    POWER("Leistung", "Power", "W", 0),
    TEMPERATURE("Temperatur", "Temperature", "°C", 1),
    VERTICAL_SPEED("Steigrate", "Vertical speed", "m/min", 1),
    GPS_ALTITUDE("GPS-Höhe", "GPS altitude", "m", 0),
    SATELLITES("Satelliten", "Satellites", "", 0),
    SNR("GPS-Signal", "GPS signal", "dB", 1),
    PRESSURE("Luftdruck", "Air pressure", "hPa", 1),
    SEA_PRESSURE("Druck (NN)", "Sea-level pressure", "hPa", 1),
    BATTERY("Akku", "Battery", "%", 0),
    ;

    /** Der Name in der eingestellten Sprache. */
    val label: String get() = tr(de, en)
}

/** Kennzahlen in SI-Einheiten: s, m, m/s, bpm, 1/min, W, °C, kcal. */
enum class Stat {
    DURATION, ELAPSED, PAUSE,
    DISTANCE, SPEED_AVG, SPEED_MAX,
    ASCENT, DESCENT, ASCENT_TIME, DESCENT_TIME, ALT_MIN, ALT_MAX,
    HR_AVG, HR_MIN, HR_MAX, HR_PERSONAL_MAX,
    CADENCE_AVG, CADENCE_MAX, POWER_AVG, POWER_MAX,
    TEMP_AVG, TEMP_MIN, TEMP_MAX,
    ENERGY, STEPS, RECOVERY, TRAINING_EFFECT, EPOC, FEELING,
}

class Span(val startMs: Long, val endMs: Long) {
    val seconds: Double get() = (endMs - startMs) / 1000.0
}

/** GPS-Fixe in Aufzeichnungsreihenfolge, Koordinaten in Grad (WGS 84). */
class Fixes(
    val timeMs: LongArray,
    val lat: DoubleArray,
    val lon: DoubleArray,
    /** Index des ersten Fixes jedes Abschnitts; nach einer Pause beginnt ein neuer. */
    val segmentStarts: IntArray,
) {
    val size: Int get() = timeMs.size

    /** Meter vom ersten Fix bis zu jedem Fix, über Pausen hinweg ohne den Sprung. */
    val along: DoubleArray by lazy {
        val out = DoubleArray(size)
        val starts = segmentStarts.toSet()
        for (i in 1 until size) {
            out[i] = out[i - 1] + if (i in starts) 0.0 else haversine(lat[i - 1], lon[i - 1], lat[i], lon[i])
        }
        out
    }

    companion object {
        val EMPTY = Fixes(LongArray(0), DoubleArray(0), DoubleArray(0), IntArray(0))
    }
}

class Lap(
    val startMs: Long,
    val endMs: Long,
    /** s ohne Pausen */
    val duration: Double?,
    val distance: Double?,
    val ascent: Double?,
    val descent: Double?,
    val hrAvg: Double?,
    val speedAvg: Double?,
)

class HrZones(
    /** Sekunden in Zone 1 bis 5. */
    val seconds: List<Double>,
    /** Untere Grenze der Zonen 2 bis 5 in bpm, falls bekannt. */
    val lowerLimits: List<Double>,
)

class Session(
    val id: String,
    val source: Source,
    val startMs: Long,
    val utcOffsetMin: Int,
    val sport: Sport,
    val stats: Map<Stat, Double>,
    /** Kennzahlen, die nicht vom Gerät stammen, sondern hier aus den Messreihen berechnet sind. */
    val computed: Set<Stat>,
    val fixes: Fixes,
    val channels: Map<Metric, Series>,
    /** Zurückgelegte Meter über der Zeit, wie das Gerät sie mitschreibt; null, wenn es keine gibt. */
    val distance: Series?,
    val pauses: List<Span>,
    val laps: List<Lap>,
    val hrZones: HrZones?,
    /** Alle Rohwerte der Zusammenfassung: (Name, Wert als Text). */
    val details: List<Pair<String, String>>,
) {
    val endMs: Long
        get() {
            val elapsed = stats[Stat.ELAPSED]
            if (elapsed != null) return startMs + (elapsed * 1000).toLong()
            var end = startMs
            if (fixes.size > 0) end = maxOf(end, fixes.timeMs.last())
            for (series in channels.values) if (series.size > 0) end = maxOf(end, series.times.last())
            return end
        }

    /** Meter bei dieser Zeit. Ohne Distanzreihe des Geräts die Länge entlang der Fixe. */
    fun distanceAt(timeMs: Long): Double? {
        distance?.let { if (it.size > 0) return interpolate(it.times, it.values, timeMs) }
        if (fixes.size == 0) return null
        return interpolate(fixes.timeMs, fixes.along, timeMs)
    }

    /** Früheste Zeit, zu der diese Distanz erreicht war. */
    fun timeAtDistance(meters: Double): Long? {
        val times = distance?.takeIf { it.size > 0 }?.times ?: fixes.timeMs
        val values = distance?.takeIf { it.size > 0 }?.values ?: fixes.along
        if (times.isEmpty()) return null
        var low = 0
        var high = values.size - 1
        if (meters <= values[0]) return times[0]
        if (meters >= values[high]) return times[high]
        while (low < high) {
            val mid = (low + high) ushr 1
            if (values[mid] < meters) low = mid + 1 else high = mid
        }
        // low = erster Index mit Wert >= meters; dazwischen linear
        val v0 = values[low - 1]
        val v1 = values[low]
        val f = if (v1 > v0) (meters - v0) / (v1 - v0) else 1.0
        return times[low - 1] + ((times[low] - times[low - 1]) * f).toLong()
    }

    /** Ort bei dieser Zeit, zwischen zwei Fixen linear; null außerhalb der Aufzeichnung. */
    fun positionAt(timeMs: Long): Pair<Double, Double>? {
        val n = fixes.size
        if (n == 0) return null
        val i = lastAtOrBefore(fixes.timeMs, timeMs)
        if (i < 0) return fixes.lat[0] to fixes.lon[0]
        if (i >= n - 1) return fixes.lat[n - 1] to fixes.lon[n - 1]
        val span = fixes.timeMs[i + 1] - fixes.timeMs[i]
        val f = if (span > 0) (timeMs - fixes.timeMs[i]).toDouble() / span else 0.0
        return (fixes.lat[i] + (fixes.lat[i + 1] - fixes.lat[i]) * f) to (fixes.lon[i] + (fixes.lon[i + 1] - fixes.lon[i]) * f)
    }

    /** Letzter Messwert bei oder vor dieser Zeit, höchstens [MAX_AGE_MS] alt. */
    fun valueAt(metric: Metric, timeMs: Long): Double? {
        val series = channels[metric] ?: return null
        val i = series.lastAtOrBefore(timeMs)
        if (i < 0 || timeMs - series.times[i] > MAX_AGE_MS) return null
        return series.values[i]
    }

    fun isPaused(timeMs: Long): Boolean = pauses.any { timeMs >= it.startMs && timeMs < it.endMs }

    /** Sekunden zwischen zwei Zeiten ohne die Pausen darin. */
    fun activeSeconds(fromMs: Long, toMs: Long): Double {
        var ms = toMs - fromMs
        for (pause in pauses) {
            val overlap = minOf(toMs, pause.endMs) - maxOf(fromMs, pause.startMs)
            if (overlap > 0) ms -= overlap
        }
        return maxOf(ms, 0L) / 1000.0
    }
}

/** Was die Übersicht von einer Aufzeichnung braucht, ohne die Messreihen zu laden. */
class SessionSummary(
    val id: String,
    val source: Source,
    val startMs: Long,
    val utcOffsetMin: Int,
    val sport: Sport,
    val stats: Map<Stat, Double>,
    val fixCount: Int,
    /** Vereinfachte Spur für die Vorschau: x0, y0, x1, y1 … in 0..1, Norden oben; NaN-Paar = Lücke. */
    val outline: FloatArray,
    /** Erster und letzter GPS-Fix als (Breite, Länge); null ohne GPS-Spur. */
    val startPoint: Pair<Double, Double>? = null,
    val endPoint: Pair<Double, Double>? = null,
) {
    companion object {
        fun of(session: Session): SessionSummary {
            val fixes = session.fixes
            val last = fixes.size - 1
            return SessionSummary(
                session.id, session.source, session.startMs, session.utcOffsetMin, session.sport,
                session.stats, fixes.size, outline(fixes),
                if (last >= 0) fixes.lat[0] to fixes.lon[0] else null,
                if (last >= 0) fixes.lat[last] to fixes.lon[last] else null,
            )
        }
    }
}

internal fun lastAtOrBefore(times: LongArray, timeMs: Long): Int {
    var low = 0
    var high = times.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (times[mid] <= timeMs) low = mid + 1 else high = mid
    }
    return low - 1
}

/** Linear zwischen den Stützstellen, außerhalb der erste bzw. letzte Wert. */
internal fun interpolate(times: LongArray, values: DoubleArray, timeMs: Long): Double {
    val i = lastAtOrBefore(times, timeMs)
    if (i < 0) return values[0]
    if (i >= times.size - 1) return values[times.size - 1]
    val span = times[i + 1] - times[i]
    if (span <= 0) return values[i]
    return values[i] + (values[i + 1] - values[i]) * (timeMs - times[i]) / span
}

/** Großkreis-Entfernung in Metern (mittlerer Erdradius). */
fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val s1 = sin((p2 - p1) / 2)
    val s2 = sin(Math.toRadians(lon2 - lon1) / 2)
    val h = s1 * s1 + cos(p1) * cos(p2) * s2 * s2
    return 2 * 6371008.8 * asin(sqrt(h))
}

/** Höchstens so viele Punkte hat die Vorschau-Spur. */
private const val OUTLINE_POINTS = 96

private fun outline(fixes: Fixes): FloatArray {
    val n = fixes.size
    if (n < 2) return FloatArray(0)
    var south = Double.MAX_VALUE
    var north = -Double.MAX_VALUE
    var west = Double.MAX_VALUE
    var east = -Double.MAX_VALUE
    for (i in 0 until n) {
        south = minOf(south, fixes.lat[i]); north = maxOf(north, fixes.lat[i])
        west = minOf(west, fixes.lon[i]); east = maxOf(east, fixes.lon[i])
    }
    // Längengrade auf der mittleren Breite stauchen, damit die Form stimmt.
    val squeeze = cos(Math.toRadians((south + north) / 2))
    val width = (east - west) * squeeze
    val height = north - south
    val extent = maxOf(width, height, 1e-9)
    val offsetX = (extent - width) / 2
    val offsetY = (extent - height) / 2
    val step = maxOf(1, n / OUTLINE_POINTS)
    val starts = fixes.segmentStarts.toSet()
    val out = ArrayList<Float>()
    var i = 0
    var sinceStart = 0
    while (i < n) {
        if (i in starts && out.isNotEmpty()) {
            out.add(Float.NaN); out.add(Float.NaN)
            sinceStart = 0
        }
        val last = i == n - 1 || (i + 1) in starts
        if (sinceStart % step == 0 || last) {
            out.add((((fixes.lon[i] - west) * squeeze + offsetX) / extent).toFloat())
            out.add(((north - fixes.lat[i] + offsetY) / extent).toFloat())
        }
        sinceStart++
        i++
    }
    return out.toFloatArray()
}

/** Auf- und Abstieg in Metern aus einer Höhenreihe. */
class Climb(val ascent: Double, val descent: Double)

/**
 * Auf-/Abstieg zwischen zwei Zeiten aus der Höhenreihe: gezählt wird erst, wenn
 * sich die Höhe um [threshold] Meter vom letzten gezählten Stand entfernt hat.
 * Höhenänderungen während einer Pause zählen nicht.
 *
 * Näherung, nicht der Algorithmus der Uhr: mit 2 m trifft sie deren Aufstieg an
 * zwei Workouts auf 0 % und 2 %, den Abstieg auf 0 % und 7 %.
 */
fun climb(altitude: Series, pauses: List<Span>, fromMs: Long, toMs: Long, threshold: Double = 2.0): Climb {
    var up = 0.0
    var down = 0.0
    var reference = Double.NaN
    var pauseIndex = 0
    val ordered = pauses.sortedBy { it.startMs }
    var i = maxOf(0, altitude.lastAtOrBefore(fromMs))
    while (i < altitude.size && altitude.times[i] < fromMs) i++
    while (i < altitude.size && altitude.times[i] <= toMs) {
        val time = altitude.times[i]
        val value = altitude.values[i]
        var crossed = false
        while (pauseIndex < ordered.size && ordered[pauseIndex].startMs <= time) {
            crossed = true
            pauseIndex++
        }
        if (reference.isNaN() || crossed) {
            reference = value
        } else if (value - reference >= threshold) {
            up += value - reference
            reference = value
        } else if (reference - value >= threshold) {
            down += reference - value
            reference = value
        }
        i++
    }
    return Climb(up, down)
}

/** Kennzahlen eines Ausschnitts, berechnet aus den Messreihen. */
class RangeStats(
    val seconds: Double,
    val activeSeconds: Double,
    val distance: Double?,
    val climb: Climb?,
    /** je Messgröße: Mittel, Minimum, Maximum über die aktive Zeit */
    val metrics: Map<Metric, Triple<Double, Double, Double>>,
)

fun rangeStats(session: Session, fromMs: Long, toMs: Long): RangeStats {
    val d0 = session.distanceAt(fromMs)
    val d1 = session.distanceAt(toMs)
    val metrics = LinkedHashMap<Metric, Triple<Double, Double, Double>>()
    for ((metric, series) in session.channels) {
        var sum = 0.0
        var count = 0
        var min = Double.MAX_VALUE
        var max = -Double.MAX_VALUE
        var i = series.lastAtOrBefore(fromMs - 1) + 1
        while (i < series.size && series.times[i] <= toMs) {
            if (!session.isPaused(series.times[i])) {
                val v = series.values[i]
                sum += v; count++
                if (v < min) min = v
                if (v > max) max = v
            }
            i++
        }
        if (count > 0) metrics[metric] = Triple(sum / count, min, max)
    }
    return RangeStats(
        seconds = (toMs - fromMs) / 1000.0,
        activeSeconds = session.activeSeconds(fromMs, toMs),
        distance = if (d0 != null && d1 != null) abs(d1 - d0) else null,
        climb = session.channels[Metric.ALTITUDE]?.let { climb(it, session.pauses, fromMs, toMs) },
        metrics = metrics,
    )
}

/** Was die GPS-Aufzeichnung über sich selbst verrät. */
class GpsQuality(
    val fixes: Int,
    val segments: Int,
    /** Sekunden zwischen aufeinanderfolgenden Fixen innerhalb eines Abschnitts */
    val intervalMedian: Double?,
    val intervalMax: Double?,
    /** Anteil der Abstände über 2 s */
    val gapShare: Double?,
    /** Meter entlang der Fixe (Großkreis, ohne Höhe) */
    val trackLength: Double,
    val satellitesAvg: Double?,
    val satellitesMin: Double?,
    val snrAvg: Double?,
    /** Mittel von GPS-Höhe minus Höhe des Geräts in Metern */
    val altitudeBias: Double?,
)

fun gpsQuality(session: Session): GpsQuality {
    val fixes = session.fixes
    val starts = fixes.segmentStarts.toSet()
    val gaps = ArrayList<Double>()
    for (i in 1 until fixes.size) if (i !in starts) gaps.add((fixes.timeMs[i] - fixes.timeMs[i - 1]) / 1000.0)
    gaps.sort()
    val satellites = session.channels[Metric.SATELLITES]
    val snr = session.channels[Metric.SNR]
    val gpsAltitude = session.channels[Metric.GPS_ALTITUDE]
    val altitude = session.channels[Metric.ALTITUDE]
    var bias: Double? = null
    if (gpsAltitude != null && altitude != null && gpsAltitude.size > 0) {
        var sum = 0.0
        var count = 0
        for (i in 0 until gpsAltitude.size) {
            val j = altitude.lastAtOrBefore(gpsAltitude.times[i])
            if (j >= 0 && gpsAltitude.times[i] - altitude.times[j] <= MAX_AGE_MS) {
                sum += gpsAltitude.values[i] - altitude.values[j]
                count++
            }
        }
        if (count > 0) bias = sum / count
    }
    return GpsQuality(
        fixes = fixes.size,
        segments = fixes.segmentStarts.size,
        intervalMedian = gaps.getOrNull(gaps.size / 2),
        intervalMax = gaps.lastOrNull(),
        gapShare = if (gaps.isEmpty()) null else gaps.count { it > 2.0 }.toDouble() / gaps.size,
        trackLength = if (fixes.size == 0) 0.0 else fixes.along.last(),
        satellitesAvg = satellites?.values?.takeIf { it.isNotEmpty() }?.average(),
        satellitesMin = satellites?.values?.minOrNull(),
        snrAvg = snr?.values?.takeIf { it.isNotEmpty() }?.average(),
        altitudeBias = bias,
    )
}
