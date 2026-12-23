package polkusync.core

import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/* Ein Workout aus den Rohdateien: Kennzahlen, Track, GPX. Übertragen aus src/suunto/workout.py. */

const val PAUSE = "Sample.Events.Array.Pause.State"
const val ALTITUDE_OFFSET = "Sample.Events.Array.Altitude.AltitudeOffset"

/** So alt darf ein HR-/Höhenwert für einen GPS-Punkt höchstens sein. */
const val MAX_AGE_MS = 10_000L

class Point(
    val timeMs: Long,
    /** Grad. */
    val lat: Double,
    val lon: Double,
    /** m, barometrisch; ersatzweise GPS-Höhe. */
    val ele: Double?,
    /** bpm. */
    val hr: Int?,
    /** °C. */
    val temp: Double?,
    /** rpm. */
    val cadence: Int?,
)

/** Werte eines Feldes, nach Zeit sortiert. */
class Series(val times: LongArray, val values: DoubleArray) {
    val size: Int get() = times.size

    /** Index des letzten Werts mit Zeit <= timeMs, sonst -1 (wie bisect_right - 1). */
    fun lastAtOrBefore(timeMs: Long): Int {
        var low = 0
        var high = times.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (times[mid] <= timeMs) low = mid + 1 else high = mid
        }
        return low - 1
    }
}

/** Wie Pythons math.degrees(); nicht Math.toDegrees, das je nach Plattform anders rundet. */
internal const val RAD_TO_DEG = 180.0 / Math.PI

/** Rundet wie Pythons round(): zur nächsten ganzen Zahl, bei genau ,5 zur geraden. */
internal fun pyRound(value: Double): Double = Math.rint(value)

/** Summiert wie Pythons sum() ab 3.12 (Neumaier-Kompensation), damit Mittelwerte bitgleich sind. */
internal fun pySum(values: List<Double>): Double {
    var sum = 0.0
    var c = 0.0
    for (x in values) {
        val t = sum + x
        c += if (Math.abs(sum) >= Math.abs(x)) (sum - t) + x else (x - t) + sum
        sum = t
    }
    return if (c != 0.0 && c.isFinite()) sum + c else sum
}

internal fun pyMean(values: List<Double>): Double? = if (values.isEmpty()) null else pySum(values) / values.size

/** Wie Pythons f"{value:.{digits}f}": korrekt gerundet, bei Gleichstand zur geraden Ziffer. */
internal fun fixed(value: Double, digits: Int): String {
    val text = BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).toPlainString()
    val negative = value < 0 || (value == 0.0 && 1.0 / value < 0)
    return if (negative && !text.startsWith("-")) "-$text" else text
}

class Workout(
    val id: Long,
    val table: Table,
    val header: Map<String, Any>,
    val utcOffsetMin: Int,
    val records: List<Record>,
    /** Zusammenfassungen der Uhr (Move, Activity, Runden …) aus /Summary. */
    val windows: List<Map<String, Any>> = emptyList(),
) {
    /** GPS-Punkte, an Pausen getrennt. */
    val segments = mutableListOf<List<Point>>()

    /**
     * Die Gesamt-Zusammenfassung der Uhr (Fenster vom Typ "Move"); leer, wenn sie fehlt.
     * Ihre Werte sind die, die die Suunto-App anzeigt (an zwei Workouts geprüft:
     * Puls Ø/min/max, Tempo Ø/max, Temperatur).
     */
    val totals: Map<String, Any>
        get() = windows.firstOrNull { it["Windows.Window.Type"] == 0.0 } ?: emptyMap()

    fun total(name: String, scale: Double = 1.0): Double? =
        (totals["Windows.Window.$name"] as? Double)?.let { it * scale }

    /** Jedes Fenster mit dem Zeitstempel seines Records (ms, 0 = unbekannt). */
    val windowTimes: List<Pair<Long, Map<String, Any>>>
        get() = windows.map { ((it[TIME] as? Double)?.toLong() ?: 0L) to it }

    fun number(name: String): Double? = header[name] as? Double

    /** Startzeit in der Zeitzone, die die Uhr bei der Aufzeichnung hatte. */
    val start: OffsetDateTime
        get() = Instant.ofEpochMilli((number("Header.DateTime") ?: 0.0).toLong())
            .atOffset(ZoneOffset.ofTotalSeconds(utcOffsetMin * 60))

    val activity: String
        get() {
            val number = number("Header.ActivityType")?.toInt()
            return ACTIVITY_NAMES[number] ?: "Sportart $number"
        }

    /** Sekunden ohne Pausen – der Wert, den die Suunto-App als Dauer zeigt. */
    val duration: Double
        get() = (number("Header.Duration") ?: 0.0) - (number("Header.PauseDuration") ?: 0.0)

    /** Alle Werte eines Feldes, nach Zeit (und bei gleicher Zeit nach Wert) sortiert. */
    fun series(name: String): Series {
        val pairs = ArrayList<Pair<Long, Double>>()
        for (r in records) {
            val time = r.timeMs ?: continue
            if (time == 0L) continue
            val value = r.values[name] as? Double ?: continue
            pairs.add(time to value)
        }
        pairs.sortWith(compareBy<Pair<Long, Double>> { it.first }.thenBy { it.second })
        return Series(LongArray(pairs.size) { pairs[it].first }, DoubleArray(pairs.size) { pairs[it].second })
    }

    /**
     * (Zeit in ms, Versatz in m) jeder Höhenkorrektur, die die Uhr unterwegs vornimmt.
     *
     * Mit FusedAlti gleicht die Uhr ihre barometrische Höhe einige Minuten nach
     * dem Start mit GPS ab und springt um diesen Versatz (an zwei Workouts
     * gesehen: -92 m und -22 m, jeweils nach etwa 15 Minuten).
     */
    val altitudeCorrections: List<Pair<Long, Double>>
        get() = records
            .filter { (it.timeMs ?: 0L) != 0L && it.values[ALTITUDE_OFFSET] is Double }
            .map { it.timeMs!! to it.values.getValue(ALTITUDE_OFFSET) as Double }
            .sortedWith(compareBy<Pair<Long, Double>> { it.first }.thenBy { it.second })

    /**
     * Barometrische Höhe ohne den Sprung der Höhenkorrektur.
     *
     * Die Uhr schreibt die Werte vor einer Korrektur unkorrigiert. Hier wird der
     * Versatz auch auf sie angewandt (Annahme: der Fehler bestand seit dem Start
     * unverändert), damit das Profil durchgeht und der Sprung nicht als Ab- oder
     * Aufstieg zählt. Danach ergibt die Höhenreihe den Abstieg der Uhr.
     */
    fun altitude(): Series {
        val series = series("Sample.Altitude")
        val values = series.values.copyOf()
        for ((at, offset) in altitudeCorrections) {
            for (i in values.indices) {
                if (series.times[i] >= at) break
                values[i] += offset
            }
        }
        return Series(series.times, values)
    }

    val points: List<Point> get() = segments.flatten()

    /** (Zeit in ms, pausiert?) in zeitlicher Reihenfolge. State 1 = pausiert. */
    val pauseEvents: List<Pair<Long, Boolean>>
        get() = records
            .filter { (it.timeMs ?: 0L) != 0L && PAUSE in it.values }
            .map { it.timeMs!! to truthy(it.values.getValue(PAUSE)) }
            .sortedWith(compareBy<Pair<Long, Boolean>> { it.first }.thenBy { it.second })

    /**
     * Werte eines Feldes ohne die, die in Pausen gemessen wurden.
     *
     * Die Uhr misst den Puls in Pausen weiter; ihre eigenen Kennzahlen
     * (Dauer, HR-Zonen) zählen aber nur die aktive Zeit.
     */
    fun active(name: String): List<Double> {
        val events = pauseEvents
        val times = Series(LongArray(events.size) { events[it].first }, DoubleArray(0))
        val series = series(name)
        val out = ArrayList<Double>()
        for (i in 0 until series.size) {
            val at = times.lastAtOrBefore(series.times[i])
            if (at < 0 || !events[at].second) out.add(series.values[i])
        }
        return out
    }

    companion object {
        /** samples=false liest nur die Zusammenfassung (schnell, für Dateinamen). */
        fun load(dir: File, id: Long, samples: Boolean = true): Workout {
            val base = "logbook-$id"
            val table = Table(File(dir, "$base.descriptors.sbem").readBytes())
            var header: Map<String, Any> = emptyMap()
            var utcOffset = 0
            val windows = mutableListOf<Map<String, Any>>()
            for (record in decodeRecords(readChunks(File(dir, "$base.summary.sbem").readBytes()), table)) {
                if ("Header.Duration" in record.values) {
                    header = record.values
                    utcOffset = record.utcOffsetMin ?: 0
                } else if ("Windows.Window.Type" in record.values) {
                    windows.add(record.values)
                }
            }
            if (!samples) return Workout(id, table, header, utcOffset, emptyList(), windows)
            val data = heatshrinkDecode(File(dir, "$base.data.heatshrink").readBytes())
            val workout = Workout(id, table, header, utcOffset, decodeRecords(readChunks(data), table), windows)
            buildTrack(workout)
            return workout
        }
    }
}

private fun truthy(value: Any): Boolean = (value as? Double)?.let { it != 0.0 } ?: true

private fun buildTrack(workout: Workout) {
    // Jeder Sensor schreibt seine eigenen Chunks mit eigenen Zeitstempeln; die
    // Reihenfolge im Container springt deshalb um bis zu ~1,5 s. Zugeordnet wird
    // über die Zeit, nicht über die Position im Strom.
    val lookups = listOf("Sample.HR", "Sample.Temperature", "Sample.Cadence")
        .associateWith { workout.series(it) } + ("Sample.Altitude" to workout.altitude())

    fun latest(name: String, timeMs: Long): Double? {
        val series = lookups.getValue(name)
        val i = series.lastAtOrBefore(timeMs)
        return if (i >= 0 && timeMs - series.times[i] <= MAX_AGE_MS) series.values[i] else null
    }

    /** Der nächste Wert nach dieser Zeit, wenn er bald genug kommt. */
    fun upcoming(name: String, timeMs: Long): Double? {
        val series = lookups.getValue(name)
        val i = series.lastAtOrBefore(timeMs) + 1
        return if (i < series.size && series.times[i] - timeMs <= MAX_AGE_MS) series.values[i] else null
    }

    val events = workout.records
        .filter { (it.timeMs ?: 0L) != 0L && (PAUSE in it.values || "Sample.Latitude" in it.values) }
        .sortedBy { it.timeMs }
    var segment = ArrayList<Point>()
    for (record in events) {
        val timeMs = record.timeMs!!
        val values = record.values
        val pause = values[PAUSE]
        if (pause != null) {
            // State 1 = pausiert, 0 = fortgesetzt (Summe der Pausen stimmt mit
            // Header.PauseDuration überein). Nur der Beginn einer Pause beendet
            // das Segment: der erste Fix nach einer Pause trägt mitunter einen
            // Zeitstempel knapp vor dem Fortsetzen und gehört zum neuen Segment.
            if (truthy(pause) && segment.isNotEmpty()) {
                workout.segments.add(segment)
                segment = ArrayList()
            }
            continue
        }
        val lat = values["Sample.Latitude"] as? Double ?: continue
        val lon = values["Sample.Longitude"] as? Double ?: continue
        val hr = latest("Sample.HR", timeMs)
        val temp = latest("Sample.Temperature", timeMs)
        val cadence = latest("Sample.Cadence", timeMs)
        // Der erste Barometerwert kommt einige Sekunden nach dem ersten Fix; bis
        // dahin gilt er, statt die Quelle mitten in der Spur zu wechseln.
        val ele = latest("Sample.Altitude", timeMs) ?: upcoming("Sample.Altitude", timeMs)
        segment.add(
            Point(
                timeMs,
                lat * RAD_TO_DEG,
                lon * RAD_TO_DEG,
                ele ?: (values["Sample.GPSAltitude"] as? Double),
                hr?.let { pyRound(it * 60).toInt() }, // Schema liefert Hz
                temp?.let { it - 273.15 }, // Schema liefert Kelvin
                cadence?.let { pyRound(it * 60).toInt() },
            )
        )
    }
    if (segment.isNotEmpty()) workout.segments.add(segment)
}

/** Meter entlang der Punkte (Haversine), als Gegenprobe zur Distanz der Uhr. */
fun trackLength(points: List<Point>): Double {
    var total = 0.0
    for (i in 1 until points.size) {
        val a = points[i - 1]
        val b = points[i]
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val s1 = Math.sin((p2 - p1) / 2)
        val s2 = Math.sin(Math.toRadians(b.lon - a.lon) / 2)
        val h = s1 * s1 + Math.cos(p1) * Math.cos(p2) * s2 * s2
        total += 2 * 6371008.8 * Math.asin(Math.sqrt(h))
    }
    return total
}

private val ISO_MS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
private val NAME_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val STEM_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm")

private fun iso(timeMs: Long): String = ISO_MS.format(Instant.ofEpochMilli(timeMs))

private fun escape(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/** Dateiname ohne Endung, wie auf dem Mac: 2025-05-18_0930_mountain-biking. */
fun exportStem(workout: Workout): String =
    "${STEM_TIME.format(workout.start)}_${workout.activity.lowercase().replace(' ', '-')}"

/** GPX 1.1 mit Garmin-TrackPointExtension (HR, Temperatur, Kadenz). */
fun toGpx(workout: Workout): String {
    val name = "${workout.activity} ${NAME_TIME.format(workout.start)}"
    val out = StringBuilder()
    out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    out.append(
        "<gpx version=\"1.1\" creator=\"suunto (BLE, ohne Cloud)\"" +
            " xmlns=\"http://www.topografix.com/GPX/1/1\"" +
            " xmlns:gpxtpx=\"http://www.garmin.com/xmlschemas/TrackPointExtension/v1\">\n"
    )
    out.append(" <metadata><time>${iso((workout.number("Header.DateTime") ?: 0.0).toLong())}</time></metadata>\n")
    out.append(" <trk><name>${escape(name)}</name><type>${escape(workout.activity)}</type>\n")
    for (segment in workout.segments) {
        out.append("  <trkseg>\n")
        for (p in segment) {
            out.append("   <trkpt lat=\"${fixed(p.lat, 7)}\" lon=\"${fixed(p.lon, 7)}\">")
            if (p.ele != null) out.append("<ele>${fixed(p.ele, 1)}</ele>")
            out.append("<time>${iso(p.timeMs)}</time>")
            val extension = StringBuilder()
            if (p.temp != null) extension.append("<gpxtpx:atemp>${fixed(p.temp, 1)}</gpxtpx:atemp>")
            if (p.hr != null) extension.append("<gpxtpx:hr>${p.hr}</gpxtpx:hr>")
            if (p.cadence != null) extension.append("<gpxtpx:cad>${p.cadence}</gpxtpx:cad>")
            if (extension.isNotEmpty()) {
                out.append("<extensions><gpxtpx:TrackPointExtension>$extension</gpxtpx:TrackPointExtension></extensions>")
            }
            out.append("</trkpt>\n")
        }
        out.append("  </trkseg>\n")
    }
    out.append(" </trk>\n</gpx>\n")
    return out.toString()
}
