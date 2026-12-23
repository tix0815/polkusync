package suunto.core

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.TreeMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.cos
import kotlin.math.hypot

/*
 * Export-Werkzeuge der App: aus einer Aufzeichnung (oder mehreren, als Tour)
 * wird eine Spur mit Optionen (Ausschnitt, Privatzone, Vereinfachung, Marker)
 * und daraus eine Datei in einem der Formate unten.
 *
 * Der feste Export nach dem Abruf (toGpx, encodeFit) bleibt davon unberührt
 * und bytegleich mit dem Python-Code. Was hier steht, gibt es nur in Kotlin.
 */

enum class ExportFormat(
    val label: String,
    val extension: String,
    val mime: String,
    private val aboutDe: String,
    private val aboutEn: String,
    /** Linie auf der Karte: lässt sich vereinfachen und mit Markern versehen. */
    val shape: Boolean,
    /** Ausschnitt und Privatzone wirken. */
    val window: Boolean,
) {
    GPX(
        "GPX", "gpx", "application/gpx+xml",
        "Spur mit Zeit, Höhe, Puls, Temperatur und Kadenz je Punkt. Lesen praktisch alle Karten-, Navigations- und Auswerteprogramme.",
        "Track with time, altitude, heart rate, temperature and cadence per point. Read by practically every mapping, navigation and analysis program.",
        shape = true, window = true,
    ),
    KML(
        "KML", "kml", "application/vnd.google-earth.kml+xml",
        "Linie und Marker für Google Earth und GIS. KML trägt keine Zeit je Punkt, nur die Zeitspanne der Spur.",
        "Line and markers for Google Earth and GIS. KML carries no time per point, only the time span of the track.",
        shape = true, window = true,
    ),
    KMZ(
        "KMZ", "kmz", "application/vnd.google-earth.kmz",
        "Dasselbe wie KML, gepackt (kleiner).",
        "The same as KML, zipped (smaller).",
        shape = true, window = true,
    ),
    GEOJSON(
        "GeoJSON", "geojson", "application/geo+json",
        "Linie und Marker für GIS und Web-Karten; Zeit je Punkt als „coordTimes“.",
        "Line and markers for GIS and web maps; time per point as “coordTimes”.",
        shape = true, window = true,
    ),
    TCX(
        "TCX", "tcx", "application/vnd.garmin.tcx+xml",
        "Training mit Zeit, Ort, Höhe, Distanz, Puls und Kadenz je Punkt. Für Trainingsprogramme, die kein FIT nehmen.",
        "Workout with time, position, altitude, distance, heart rate and cadence per point. For training software that does not take FIT.",
        shape = false, window = true,
    ),
    CSV(
        "CSV", "csv", "text/csv",
        "Tabelle mit einer Zeile je Sekunde und allen Messgrößen. Komma als Trennzeichen, Punkt als Dezimalzeichen.",
        "Table with one row per second and every metric. Comma as separator, point as decimal mark.",
        shape = false, window = true,
    ),
    JSON(
        "JSON", "json", "application/json",
        "Alle Daten unverändert: Kennzahlen, GPS-Fixe und jede Messreihe mit ihren eigenen Zeitstempeln.",
        "All data unchanged: statistics, GPS fixes and every series with its own timestamps.",
        shape = false, window = false,
    ),
    FIT(
        "FIT", "fit", "application/vnd.ant.fit",
        "Das Training im Format der Sportuhren, für Trainingsplattformen. Immer die ganze Aufzeichnung.",
        "The workout in the sports-watch format, for training platforms. Always the whole recording.",
        shape = false, window = false,
    ),
    ;

    /** Wofür das Format taugt, in der eingestellten Sprache. */
    val about: String get() = tr(aboutDe, aboutEn)
}

data class ExportOptions(
    /** Ausschnitt; null = ab Anfang bzw. bis Ende. */
    val fromMs: Long? = null,
    val toMs: Long? = null,
    /** Privatzone: Punkte im Umkreis (Luftlinie) um den ersten und den letzten Punkt weglassen. */
    val privacyMeters: Double = 0.0,
    /** Douglas-Peucker: kein weggelassener Punkt liegt weiter als so viele Meter neben der Linie. */
    val simplifyMeters: Double = 0.0,
    val timestamps: Boolean = true,
    /** Puls, Temperatur, Kadenz je Punkt (GPX). */
    val sensors: Boolean = true,
    /** GPX: Route (rte) statt Track (trk). */
    val asRoute: Boolean = false,
    val markStartEnd: Boolean = false,
    /** Marker alle so viele Kilometer; 0 = keine. */
    val markEveryKm: Int = 0,
    val markSummit: Boolean = false,
    /** Marker für Pausen ab einer Minute. */
    val markPauses: Boolean = false,
)

class ExportException(message: String) : Exception(message)

class TrackPoint(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val ele: Double?,
    val hr: Double?,
    val temp: Double?,
    val cadence: Double?,
)

class ExportTrack(
    val name: String,
    val type: String,
    val description: String,
    val segments: List<List<TrackPoint>>,
) {
    val points: Int get() = segments.sumOf { it.size }
    val first: TrackPoint? get() = segments.firstOrNull()?.firstOrNull()
    val last: TrackPoint? get() = segments.lastOrNull()?.lastOrNull()

    /** Länge entlang der Punkte in Metern, ohne die Sprünge zwischen Abschnitten. */
    val length: Double
        get() {
            var sum = 0.0
            for (segment in segments) {
                for (i in 1 until segment.size) sum += haversine(segment[i - 1].lat, segment[i - 1].lon, segment[i].lat, segment[i].lon)
            }
            return sum
        }
}

enum class MarkerKind(private val de: String, private val en: String, val symbol: String) {
    START("Start", "Start", "Flag, Green"),
    END("Ziel", "Finish", "Flag, Red"),
    DAY("Tag", "Day", "Flag, Blue"),
    KILOMETER("Kilometer", "Kilometre", "Waypoint"),
    SUMMIT("Höchster Punkt", "Highest point", "Summit"),
    PAUSE("Pause", "Pause", "Waypoint"),
    ;

    /** Die Art des Markers in der eingestellten Sprache (in GPX das Feld type). */
    val label: String get() = tr(de, en)
}

class Waypoint(
    val kind: MarkerKind,
    val name: String,
    val description: String,
    val lat: Double,
    val lon: Double,
    val ele: Double?,
    val timeMs: Long?,
)

/** Erster und letzter Fix im Zeitbereich, oder null. */
private fun fixRange(fixes: Fixes, window: LongRange): IntRange? {
    var first = -1
    var last = -1
    for (i in 0 until fixes.size) {
        if (fixes.timeMs[i] in window) {
            if (first < 0) first = i
            last = i
        }
    }
    return if (first < 0) null else first..last
}

/**
 * Der Zeitbereich, der exportiert wird: der gewählte Ausschnitt, an Anfang und
 * Ende um die Privatzone gekürzt. null: es bleibt nichts übrig.
 *
 * Die Privatzone kürzt nur Anfang und Ende. Führt die Spur später noch einmal
 * durch die Zone, bleibt dieses Stück drin.
 */
fun exportWindow(session: Session, options: ExportOptions): LongRange? {
    val from = options.fromMs ?: Long.MIN_VALUE
    val to = options.toMs ?: Long.MAX_VALUE
    if (from > to) return null
    if (options.privacyMeters <= 0 || session.fixes.size == 0) return from..to
    val fixes = session.fixes
    val range = fixRange(fixes, from..to) ?: return null
    var a = range.first
    while (a <= range.last && haversine(fixes.lat[range.first], fixes.lon[range.first], fixes.lat[a], fixes.lon[a]) < options.privacyMeters) a++
    var b = range.last
    while (b >= range.first && haversine(fixes.lat[range.last], fixes.lon[range.last], fixes.lat[b], fixes.lon[b]) < options.privacyMeters) b--
    if (a >= b) return null
    return fixes.timeMs[a]..fixes.timeMs[b]
}

/** Die Spur einer Aufzeichnung mit den Optionen; null, wenn kein Punkt übrig bleibt. */
fun trackOf(session: Session, name: String, options: ExportOptions = ExportOptions()): ExportTrack? {
    val window = exportWindow(session, options) ?: return null
    val fixes = session.fixes
    val starts = if (fixes.segmentStarts.isEmpty()) intArrayOf(0) else fixes.segmentStarts
    val segments = ArrayList<List<TrackPoint>>()
    for (s in starts.indices) {
        val end = if (s + 1 < starts.size) starts[s + 1] else fixes.size
        val points = ArrayList<TrackPoint>()
        for (i in starts[s] until end) {
            val t = fixes.timeMs[i]
            if (t !in window) continue
            points.add(
                TrackPoint(
                    t, fixes.lat[i], fixes.lon[i],
                    session.valueAt(Metric.ALTITUDE, t), session.valueAt(Metric.HEART_RATE, t),
                    session.valueAt(Metric.TEMPERATURE, t), session.valueAt(Metric.CADENCE, t),
                )
            )
        }
        val kept = if (options.simplifyMeters > 0) simplify(points, options.simplifyMeters) else points
        if (kept.isNotEmpty()) segments.add(kept)
    }
    if (segments.isEmpty()) return null
    return ExportTrack(name, session.sport.label, "", segments)
}

private const val EARTH_RADIUS = 6371008.8

private fun distanceToSegment(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
    val dx = bx - ax
    val dy = by - ay
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared == 0.0) return hypot(px - ax, py - ay)
    val t = (((px - ax) * dx + (py - ay) * dy) / lengthSquared).coerceIn(0.0, 1.0)
    return hypot(px - (ax + t * dx), py - (ay + t * dy))
}

/**
 * Douglas-Peucker in der Ebene (ohne Höhe): behält Anfang, Ende und jeden
 * Punkt, ohne den die Linie mehr als [toleranceMeters] vom Original abwiche.
 */
fun simplify(points: List<TrackPoint>, toleranceMeters: Double): List<TrackPoint> {
    val n = points.size
    if (n < 3 || toleranceMeters <= 0) return points
    val kx = Math.toRadians(1.0) * EARTH_RADIUS * cos(Math.toRadians(points[0].lat))
    val ky = Math.toRadians(1.0) * EARTH_RADIUS
    val x = DoubleArray(n) { (points[it].lon - points[0].lon) * kx }
    val y = DoubleArray(n) { (points[it].lat - points[0].lat) * ky }
    val keep = BooleanArray(n)
    keep[0] = true
    keep[n - 1] = true
    val stack = ArrayDeque<IntArray>()
    stack.addLast(intArrayOf(0, n - 1))
    while (stack.isNotEmpty()) {
        val span = stack.removeLast()
        val a = span[0]
        val b = span[1]
        var worst = -1
        var worstDistance = toleranceMeters
        for (i in a + 1 until b) {
            val d = distanceToSegment(x[i], y[i], x[a], y[a], x[b], y[b])
            if (d > worstDistance) {
                worstDistance = d
                worst = i
            }
        }
        if (worst >= 0) {
            keep[worst] = true
            stack.addLast(intArrayOf(a, worst))
            stack.addLast(intArrayOf(worst, b))
        }
    }
    return points.filterIndexed { i, _ -> keep[i] }
}

private fun minutesText(seconds: Double): String {
    val minutes = Math.round(seconds / 60)
    return if (minutes >= 60) "${minutes / 60} h ${minutes % 60} min" else "$minutes min"
}

/**
 * Marker zur Spur einer Aufzeichnung, in der Reihenfolge Start, Kilometer, höchster Punkt, Pausen, Ziel.
 * Start und Ziel tragen den Ortsname aus [names], solange die ganze Spur exportiert wird;
 * bei Ausschnitt oder Privatzone liegt der Anfang woanders, der Name würde dann nicht stimmen.
 */
fun markersOf(session: Session, options: ExportOptions, names: StageNames = StageNames.NONE): List<Waypoint> {
    val whole = options.fromMs == null && options.toMs == null && options.privacyMeters <= 0
    val startName = names.start?.takeIf { whole }?.let { "Start · $it" } ?: "Start"
    val finish = tr("Ziel", "Finish")
    val endName = names.end?.takeIf { whole }?.let { "$finish · $it" } ?: finish
    val window = exportWindow(session, options) ?: return emptyList()
    val fixes = session.fixes
    val range = fixRange(fixes, window) ?: return emptyList()
    val from = fixes.timeMs[range.first]
    val to = fixes.timeMs[range.last]
    val out = ArrayList<Waypoint>()

    fun atFix(kind: MarkerKind, name: String, description: String, i: Int) =
        Waypoint(kind, name, description, fixes.lat[i], fixes.lon[i], session.valueAt(Metric.ALTITUDE, fixes.timeMs[i]), fixes.timeMs[i])

    fun atTime(kind: MarkerKind, name: String, description: String, timeMs: Long): Waypoint? {
        val position = session.positionAt(timeMs) ?: return null
        return Waypoint(kind, name, description, position.first, position.second, session.valueAt(Metric.ALTITUDE, timeMs), timeMs)
    }

    if (options.markStartEnd) out.add(atFix(MarkerKind.START, startName, "", range.first))
    if (options.markEveryKm > 0) {
        // Kilometer zählen ab dem Anfang der exportierten Spur.
        val d0 = session.distanceAt(from) ?: 0.0
        val d1 = session.distanceAt(to) ?: d0
        val step = options.markEveryKm * 1000.0
        var k = 1
        while (k * step <= d1 - d0 && k <= 5000) {
            val t = session.timeAtDistance(d0 + k * step)
            if (t != null && t in from..to) atTime(MarkerKind.KILOMETER, "km ${k * options.markEveryKm}", "", t)?.let { out.add(it) }
            k++
        }
    }
    if (options.markSummit) {
        session.channels[Metric.ALTITUDE]?.let { altitude ->
            var best = -1
            for (i in 0 until altitude.size) {
                if (altitude.times[i] !in from..to) continue
                if (best < 0 || altitude.values[i] > altitude.values[best]) best = i
            }
            if (best >= 0) {
                atTime(MarkerKind.SUMMIT, MarkerKind.SUMMIT.label, "${Math.round(altitude.values[best])} m", altitude.times[best])?.let { out.add(it) }
            }
        }
    }
    if (options.markPauses) {
        for (pause in session.pauses) {
            if (pause.seconds < 60 || pause.startMs !in from..to) continue
            // Ort der Pause ist der letzte Fix davor, nicht ein Punkt auf der Linie zum nächsten.
            val i = lastAtOrBefore(fixes.timeMs, pause.startMs)
            if (i >= range.first) out.add(atFix(MarkerKind.PAUSE, "Pause ${minutesText(pause.seconds)}", "", i))
        }
    }
    if (options.markStartEnd) out.add(atFix(MarkerKind.END, endName, "", range.last))
    return out
}

// ---------------------------------------------------------------------------
// Tour: mehrere Aufzeichnungen als eine Datei, ein Tag nach dem anderen

data class TourOptions(
    val simplifyMeters: Double = 0.0,
    val timestamps: Boolean = true,
    val sensors: Boolean = true,
    /** Alle Tage als Abschnitte eines einzigen Tracks statt ein Track je Aufzeichnung. */
    val singleTrack: Boolean = false,
    val markDayStart: Boolean = true,
    val markDayEnd: Boolean = false,
)

class TourStage(
    /** Tag 1, 2, … in der Reihenfolge der Kalendertage, an denen etwas aufgezeichnet wurde. */
    val day: Int,
    val date: LocalDate,
    val session: Session,
    /** null: diese Aufzeichnung hat keine GPS-Spur. */
    val track: ExportTrack?,
)

class Tour(val name: String, val stages: List<TourStage>, val tracks: List<ExportTrack>, val waypoints: List<Waypoint>)

private val DAY_DE = DateTimeFormatter.ofPattern("dd.MM.yyyy")
private val DAY_ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd")
private val CLOCK_TEXT = DateTimeFormatter.ofPattern("HH:mm")

/** Datum für Namen in Exportdateien: deutsch 17.05.2025, englisch 2025-05-17 (eindeutig und sortierbar). */
private fun dayText(date: java.time.LocalDate): String = (if (Texts.lang == Lang.DE) DAY_DE else DAY_ISO).format(date)

private fun localStart(session: Session) =
    Instant.ofEpochMilli(session.startMs).atOffset(ZoneOffset.ofTotalSeconds(session.utcOffsetMin * 60))

private fun hmsText(seconds: Double): String {
    val total = Math.round(seconds)
    return String.format(java.util.Locale.ROOT, "%d:%02d:%02d", total / 3600, total % 3600 / 60, total % 60)
}

/** Kurzfassung einer Aufzeichnung für Beschreibungen: „5,06 km · ↑ 806 m · 2:03:39“. */
fun stageSummary(session: Session): String {
    val parts = ArrayList<String>()
    session.stats[Stat.DISTANCE]?.takeIf { it > 0 }?.let { parts.add(decimal(it / 1000, 2) + " km") }
    session.stats[Stat.ASCENT]?.takeIf { it >= 1 }?.let { parts.add("↑ ${Math.round(it)} m") }
    session.stats[Stat.DURATION]?.let { parts.add(hmsText(it)) }
    return parts.joinToString(" · ")
}

/**
 * Vorschlag für den Namen: „Almdorf – Talstadt · 17.05.–18.05.2025“, wenn der Start der
 * ersten und das Ziel der letzten Etappe benannt sind, sonst „Tour 17.05.–18.05.2025“.
 */
fun tourName(sessions: List<Session>, names: Map<String, StageNames> = emptyMap()): String {
    if (sessions.isEmpty()) return "Tour"
    val ordered = sessions.sortedBy { it.startMs }
    val first = localStart(ordered.first()).toLocalDate()
    val last = localStart(ordered.last()).toLocalDate()
    val days = when {
        first == last -> dayText(first)
        Texts.lang != Lang.DE -> "${dayText(first)} – ${dayText(last)}"
        first.year == last.year -> "${DateTimeFormatter.ofPattern("dd.MM.").format(first)}–${dayText(last)}"
        else -> "${dayText(first)}–${dayText(last)}"
    }
    val from = names[ordered.first().id]?.start
    val to = names[ordered.last().id]?.end
    return when {
        from != null && to != null && from != to -> "$from – $to · $days"
        from != null && to != null -> tr("Tour ab $from · $days", "Tour from $from · $days")
        else -> tr("Tour $days", "Tour $days")
    }
}

/**
 * [names] je Aufzeichnung (Schlüssel: ihre id): Der Track eines Tages heißt dann
 * „Tag 1 · 17.05.2025 · Almdorf – Seehütte“ oder nach dem eigenen Namen,
 * und die Tagesmarker tragen den Ort.
 */
fun tourOf(
    sessions: List<Session>,
    name: String,
    options: TourOptions = TourOptions(),
    names: Map<String, StageNames> = emptyMap(),
): Tour {
    fun namesOf(session: Session) = names[session.id] ?: StageNames.NONE

    /** Kennzahlen der Etappe; trägt sie einen eigenen Namen, stehen die Orte davor, damit sie nicht verloren gehen. */
    fun about(session: Session): String {
        val n = namesOf(session)
        return listOfNotNull(n.route?.takeIf { n.custom != null }, stageSummary(session)).joinToString(" · ")
    }
    val ordered = sessions.sortedBy { it.startMs }
    val dates = ordered.map { localStart(it).toLocalDate() }
    val dayOf = dates.distinct().withIndex().associate { it.value to it.index + 1 }
    val perDay = dates.groupingBy { it }.eachCount()
    val trackOptions = ExportOptions(simplifyMeters = options.simplifyMeters)

    val stages = ordered.mapIndexed { i, session ->
        val date = dates[i]
        val day = dayOf.getValue(date)
        val clock = if (perDay.getValue(date) > 1) " ${CLOCK_TEXT.format(localStart(session))}" else ""
        val title = "${tr("Tag", "Day")} $day · ${dayText(date)} · ${namesOf(session).title(session.sport.label)}$clock"
        val track = trackOf(session, title, trackOptions)?.let { ExportTrack(it.name, it.type, about(session), it.segments) }
        TourStage(day, date, session, track)
    }

    val waypoints = ArrayList<Waypoint>()
    for ((date, day) in dayOf) {
        val ofDay = stages.filter { it.date == date }
        val withTrack = ofDay.filter { it.track != null }
        if (withTrack.isEmpty()) continue
        val description = ofDay.joinToString("\n") { "${namesOf(it.session).title(it.session.sport.label)}: ${about(it.session)}" }
        if (options.markDayStart) {
            val p = withTrack.first().track!!.first!!
            val place = namesOf(withTrack.first().session).start?.let { " · $it" } ?: ""
            waypoints.add(Waypoint(MarkerKind.DAY, "${tr("Tag", "Day")} $day · ${dayText(date)}$place", description, p.lat, p.lon, p.ele, p.timeMs))
        }
        if (options.markDayEnd) {
            val p = withTrack.last().track!!.last!!
            val place = namesOf(withTrack.last().session).end?.let { " · $it" } ?: ""
            waypoints.add(Waypoint(MarkerKind.END, tr("Ziel Tag $day$place", "Finish day $day$place"), "", p.lat, p.lon, p.ele, p.timeMs))
        }
    }
    waypoints.sortBy { it.timeMs }

    val each = stages.mapNotNull { it.track }
    val tracks = if (options.singleTrack && each.isNotEmpty()) {
        listOf(ExportTrack(name, "", each.joinToString("\n") { "${it.name}: ${it.description}" }, each.flatMap { it.segments }))
    } else {
        each
    }
    return Tour(name, stages, tracks, waypoints)
}

// ---------------------------------------------------------------------------
// Formate

private val ISO_MS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
private val ISO_S = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC)

private fun iso(ms: Long): String = ISO_MS.format(Instant.ofEpochMilli(ms))

private fun xml(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

private fun json(text: String): String {
    val out = StringBuilder("\"")
    for (c in text) {
        when {
            c == '"' -> out.append("\\\"")
            c == '\\' -> out.append("\\\\")
            c == '\n' -> out.append("\\n")
            c == '\r' -> out.append("\\r")
            c == '\t' -> out.append("\\t")
            c < ' ' -> out.append(String.format(java.util.Locale.ROOT, "\\u%04x", c.code))
            else -> out.append(c)
        }
    }
    return out.append('"').toString()
}

private fun jsonNumber(value: Double): String = if (value.isNaN() || value.isInfinite()) "null" else value.toString()

/** GPX 1.1: Marker als wpt, dann je Spur ein trk (oder rte) mit einem trkseg je Abschnitt. */
fun gpxDocument(
    name: String,
    tracks: List<ExportTrack>,
    waypoints: List<Waypoint> = emptyList(),
    timestamps: Boolean = true,
    sensors: Boolean = true,
    asRoute: Boolean = false,
): String {
    val out = StringBuilder()
    out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    out.append(
        "<gpx version=\"1.1\" creator=\"suunto (BLE, ohne Cloud)\"" +
            " xmlns=\"http://www.topografix.com/GPX/1/1\"" +
            " xmlns:gpxtpx=\"http://www.garmin.com/xmlschemas/TrackPointExtension/v1\">\n"
    )
    out.append(" <metadata><name>${xml(name)}</name>")
    val start = tracks.firstNotNullOfOrNull { it.first }?.timeMs
    if (timestamps && start != null) out.append("<time>${iso(start)}</time>")
    out.append("</metadata>\n")
    for (w in waypoints) {
        out.append(" <wpt lat=\"${fixed(w.lat, 7)}\" lon=\"${fixed(w.lon, 7)}\">")
        w.ele?.let { out.append("<ele>${fixed(it, 1)}</ele>") }
        if (timestamps) w.timeMs?.let { out.append("<time>${iso(it)}</time>") }
        out.append("<name>${xml(w.name)}</name>")
        if (w.description.isNotEmpty()) out.append("<desc>${xml(w.description)}</desc>")
        out.append("<sym>${xml(w.kind.symbol)}</sym><type>${xml(w.kind.label)}</type></wpt>\n")
    }
    for (track in tracks) {
        val head = StringBuilder("<name>${xml(track.name)}</name>")
        if (track.description.isNotEmpty()) head.append("<desc>${xml(track.description)}</desc>")
        if (track.type.isNotEmpty()) head.append("<type>${xml(track.type)}</type>")
        if (asRoute) {
            out.append(" <rte>$head\n")
            for (segment in track.segments) {
                for (p in segment) {
                    out.append("  <rtept lat=\"${fixed(p.lat, 7)}\" lon=\"${fixed(p.lon, 7)}\">")
                    p.ele?.let { out.append("<ele>${fixed(it, 1)}</ele>") }
                    out.append("</rtept>\n")
                }
            }
            out.append(" </rte>\n")
            continue
        }
        out.append(" <trk>$head\n")
        for (segment in track.segments) {
            out.append("  <trkseg>\n")
            for (p in segment) {
                out.append("   <trkpt lat=\"${fixed(p.lat, 7)}\" lon=\"${fixed(p.lon, 7)}\">")
                p.ele?.let { out.append("<ele>${fixed(it, 1)}</ele>") }
                if (timestamps) out.append("<time>${iso(p.timeMs)}</time>")
                if (sensors) {
                    val extension = StringBuilder()
                    p.temp?.let { extension.append("<gpxtpx:atemp>${fixed(it, 1)}</gpxtpx:atemp>") }
                    p.hr?.let { extension.append("<gpxtpx:hr>${pyRound(it).toInt()}</gpxtpx:hr>") }
                    p.cadence?.let { extension.append("<gpxtpx:cad>${pyRound(it).toInt()}</gpxtpx:cad>") }
                    if (extension.isNotEmpty()) {
                        out.append("<extensions><gpxtpx:TrackPointExtension>$extension</gpxtpx:TrackPointExtension></extensions>")
                    }
                }
                out.append("</trkpt>\n")
            }
            out.append("  </trkseg>\n")
        }
        out.append(" </trk>\n")
    }
    out.append("</gpx>\n")
    return out.toString()
}

/** Linienfarben für KML, in fester Reihenfolge (RRGGBB). */
private val LINE_COLORS = listOf("257de0", "f47230", "00b894", "f2a600", "ee7fac", "008a17", "6a4ce2", "ec4647")

private fun kmlCoordinate(lat: Double, lon: Double, ele: Double?): String =
    "${fixed(lon, 7)},${fixed(lat, 7)}" + (ele?.let { ",${fixed(it, 1)}" } ?: "")

/** KML 2.2: je Spur eine Linie (am Boden geführt), Marker als Punkte. */
fun kmlDocument(name: String, tracks: List<ExportTrack>, waypoints: List<Waypoint> = emptyList(), timestamps: Boolean = true): String {
    val out = StringBuilder()
    out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    out.append("<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n<Document>\n")
    out.append(" <name>${xml(name)}</name>\n")
    for ((i, rgb) in LINE_COLORS.withIndex()) {
        // KML schreibt Farben als aabbggrr.
        val color = "ff" + rgb.substring(4, 6) + rgb.substring(2, 4) + rgb.substring(0, 2)
        out.append(" <Style id=\"line$i\"><LineStyle><color>$color</color><width>4</width></LineStyle></Style>\n")
    }
    for ((i, track) in tracks.withIndex()) {
        out.append(" <Placemark>\n  <name>${xml(track.name)}</name>\n")
        if (track.description.isNotEmpty()) out.append("  <description>${xml(track.description)}</description>\n")
        val first = track.first
        val last = track.last
        if (timestamps && first != null && last != null) {
            out.append("  <TimeSpan><begin>${iso(first.timeMs)}</begin><end>${iso(last.timeMs)}</end></TimeSpan>\n")
        }
        out.append("  <styleUrl>#line${i % LINE_COLORS.size}</styleUrl>\n")
        if (track.segments.size > 1) out.append("  <MultiGeometry>\n")
        for (segment in track.segments) {
            out.append("  <LineString><tessellate>1</tessellate><coordinates>")
            segment.joinTo(out, " ") { kmlCoordinate(it.lat, it.lon, it.ele) }
            out.append("</coordinates></LineString>\n")
        }
        if (track.segments.size > 1) out.append("  </MultiGeometry>\n")
        out.append(" </Placemark>\n")
    }
    for (w in waypoints) {
        out.append(" <Placemark>\n  <name>${xml(w.name)}</name>\n")
        if (w.description.isNotEmpty()) out.append("  <description>${xml(w.description)}</description>\n")
        if (timestamps) w.timeMs?.let { out.append("  <TimeStamp><when>${iso(it)}</when></TimeStamp>\n") }
        out.append("  <Point><coordinates>${kmlCoordinate(w.lat, w.lon, w.ele)}</coordinates></Point>\n </Placemark>\n")
    }
    out.append("</Document>\n</kml>\n")
    return out.toString()
}

/** KMZ: die KML-Datei als doc.kml in einem ZIP. */
fun kmz(kml: String): ByteArray {
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
        zip.putNextEntry(ZipEntry("doc.kml"))
        zip.write(kml.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }
    return bytes.toByteArray()
}

private fun geoPosition(lat: Double, lon: Double, ele: Double?): String =
    "[${fixed(lon, 7)},${fixed(lat, 7)}" + (ele?.let { ",${fixed(it, 1)}" } ?: "") + "]"

/** GeoJSON (RFC 7946): je Spur ein MultiLineString, Marker als Point. */
fun geoJsonDocument(name: String, tracks: List<ExportTrack>, waypoints: List<Waypoint> = emptyList(), timestamps: Boolean = true): String {
    val out = StringBuilder()
    out.append("{\"type\":\"FeatureCollection\",\"name\":${json(name)},\"features\":[\n")
    var first = true
    for (track in tracks) {
        if (!first) out.append(",\n")
        first = false
        out.append("{\"type\":\"Feature\",\"properties\":{\"name\":${json(track.name)}")
        if (track.type.isNotEmpty()) out.append(",\"type\":${json(track.type)}")
        if (track.description.isNotEmpty()) out.append(",\"desc\":${json(track.description)}")
        if (timestamps) {
            track.first?.let { out.append(",\"time\":\"${iso(it.timeMs)}\"") }
            out.append(",\"coordTimes\":[")
            track.segments.joinTo(out, ",") { segment -> segment.joinToString(",", "[", "]") { "\"${iso(it.timeMs)}\"" } }
            out.append("]")
        }
        out.append("},\"geometry\":{\"type\":\"MultiLineString\",\"coordinates\":[")
        track.segments.joinTo(out, ",") { segment -> segment.joinToString(",", "[", "]") { geoPosition(it.lat, it.lon, it.ele) } }
        out.append("]}}")
    }
    for (w in waypoints) {
        if (!first) out.append(",\n")
        first = false
        out.append("{\"type\":\"Feature\",\"properties\":{\"name\":${json(w.name)},\"type\":${json(w.kind.label)}")
        if (w.description.isNotEmpty()) out.append(",\"desc\":${json(w.description)}")
        if (timestamps) w.timeMs?.let { out.append(",\"time\":\"${iso(it)}\"") }
        out.append("},\"geometry\":{\"type\":\"Point\",\"coordinates\":${geoPosition(w.lat, w.lon, w.ele)}}}")
    }
    out.append("\n]}\n")
    return out.toString()
}

private class Counted(val text: String, val rows: Int)

private fun covers(session: Session, window: LongRange) = window.first <= session.startMs && window.last >= session.endMs

/**
 * TCX: eine Aktivität mit einer Runde; je Abschnitt zwischen zwei Pausen ein Track.
 * Ohne GPS-Fixe ein Punkt je Pulswert, ohne Ort.
 */
private fun tcxDocument(session: Session, window: LongRange): Counted {
    val fixes = session.fixes
    val range = fixRange(fixes, window)
    val heart = session.channels[Metric.HEART_RATE]
    val from: Long
    val to: Long
    if (range != null) {
        from = fixes.timeMs[range.first]
        to = fixes.timeMs[range.last]
    } else {
        val times = heart?.times?.filter { it in window } ?: emptyList()
        if (times.isEmpty()) throw ExportException(tr("Im gewählten Bereich gibt es weder GPS-Punkte noch Pulswerte.", "The selected range has neither GPS points nor heart-rate values."))
        from = times.first()
        to = times.last()
    }
    val whole = covers(session, window)
    val part = rangeStats(session, from, to)
    val seconds = if (whole) session.stats[Stat.DURATION] ?: part.activeSeconds else part.activeSeconds
    val d0 = session.distanceAt(from) ?: 0.0
    val meters = if (whole) session.stats[Stat.DISTANCE] ?: (part.distance ?: 0.0) else part.distance ?: 0.0
    val heartStats = part.metrics[Metric.HEART_RATE]
    val hrAvg = if (whole) session.stats[Stat.HR_AVG] ?: heartStats?.first else heartStats?.first
    val hrMax = if (whole) session.stats[Stat.HR_MAX] ?: heartStats?.third else heartStats?.third
    // Metric.SPEED ist in km/h, TCX will m/s.
    val speedMax = if (whole) session.stats[Stat.SPEED_MAX] ?: part.metrics[Metric.SPEED]?.third?.div(3.6) else part.metrics[Metric.SPEED]?.third?.div(3.6)
    val cadence = if (whole) session.stats[Stat.CADENCE_AVG] ?: part.metrics[Metric.CADENCE]?.first else part.metrics[Metric.CADENCE]?.first
    // Für einen Ausschnitt ist der Energieverbrauch nicht bekannt.
    val calories = if (whole) session.stats[Stat.ENERGY] ?: 0.0 else 0.0
    val sport = when (session.sport.group) {
        SportGroup.RUN -> "Running"
        SportGroup.BIKE -> "Biking"
        else -> "Other"
    }

    val out = StringBuilder()
    out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
    out.append(
        "<TrainingCenterDatabase xmlns=\"http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2\"" +
            " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"" +
            " xsi:schemaLocation=\"http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2" +
            " http://www.garmin.com/xmlschemas/TrainingCenterDatabasev2.xsd\">\n"
    )
    out.append(" <Activities>\n  <Activity Sport=\"$sport\">\n   <Id>${iso(from)}</Id>\n   <Lap StartTime=\"${iso(from)}\">\n")
    out.append("    <TotalTimeSeconds>${fixed(seconds, 1)}</TotalTimeSeconds>\n")
    out.append("    <DistanceMeters>${fixed(meters, 1)}</DistanceMeters>\n")
    speedMax?.let { out.append("    <MaximumSpeed>${fixed(it, 2)}</MaximumSpeed>\n") }
    out.append("    <Calories>${Math.round(calories).coerceIn(0, 65535)}</Calories>\n")
    hrAvg?.let { out.append("    <AverageHeartRateBpm><Value>${Math.round(it)}</Value></AverageHeartRateBpm>\n") }
    hrMax?.let { out.append("    <MaximumHeartRateBpm><Value>${Math.round(it)}</Value></MaximumHeartRateBpm>\n") }
    out.append("    <Intensity>Active</Intensity>\n")
    cadence?.let { out.append("    <Cadence>${Math.round(it).coerceIn(0, 254)}</Cadence>\n") }
    out.append("    <TriggerMethod>Manual</TriggerMethod>\n")

    var rows = 0
    fun point(timeMs: Long, lat: Double?, lon: Double?) {
        out.append("     <Trackpoint><Time>${iso(timeMs)}</Time>")
        if (lat != null && lon != null) {
            out.append("<Position><LatitudeDegrees>${fixed(lat, 7)}</LatitudeDegrees><LongitudeDegrees>${fixed(lon, 7)}</LongitudeDegrees></Position>")
        }
        session.valueAt(Metric.ALTITUDE, timeMs)?.let { out.append("<AltitudeMeters>${fixed(it, 1)}</AltitudeMeters>") }
        session.distanceAt(timeMs)?.let { out.append("<DistanceMeters>${fixed(maxOf(it - d0, 0.0), 1)}</DistanceMeters>") }
        session.valueAt(Metric.HEART_RATE, timeMs)?.let { out.append("<HeartRateBpm><Value>${Math.round(it)}</Value></HeartRateBpm>") }
        session.valueAt(Metric.CADENCE, timeMs)?.let { out.append("<Cadence>${Math.round(it).coerceIn(0, 254)}</Cadence>") }
        out.append("</Trackpoint>\n")
        rows++
    }
    if (range != null) {
        val starts = fixes.segmentStarts.toSet()
        var open = false
        for (i in range) {
            if (!open || i in starts) {
                if (open) out.append("    </Track>\n")
                out.append("    <Track>\n")
                open = true
            }
            point(fixes.timeMs[i], fixes.lat[i], fixes.lon[i])
        }
        if (open) out.append("    </Track>\n")
    } else {
        out.append("    <Track>\n")
        for (t in heart!!.times) if (t in from..to) point(t, null, null)
        out.append("    </Track>\n")
    }
    out.append("   </Lap>\n  </Activity>\n </Activities>\n</TrainingCenterDatabase>\n")
    return Counted(out.toString(), rows)
}

private val CSV_COLUMNS = mapOf(
    Metric.ALTITUDE to "altitude_m",
    Metric.HEART_RATE to "heart_rate_bpm",
    Metric.SPEED to "speed_kmh",
    Metric.CADENCE to "cadence_rpm",
    Metric.POWER to "power_w",
    Metric.TEMPERATURE to "temperature_c",
    Metric.VERTICAL_SPEED to "vertical_speed_m_min",
    Metric.GPS_ALTITUDE to "gps_altitude_m",
    Metric.SATELLITES to "satellites",
    Metric.SNR to "gps_snr_db",
    Metric.PRESSURE to "pressure_hpa",
    Metric.SEA_PRESSURE to "sea_level_pressure_hpa",
    Metric.BATTERY to "battery_percent",
)

/**
 * CSV: eine Zeile je Sekunde, in der etwas gemessen wurde. Jede Zelle ist der
 * letzte Messwert dieser Sekunde; nichts wird aufgefüllt oder interpoliert.
 */
private fun csvDocument(session: Session, window: LongRange): Counted {
    val metrics = Metric.entries.filter { it in session.channels }
    val columns = 3 + metrics.size // lat, lon, distance, dann die Messgrößen
    val rows = TreeMap<Long, Array<String?>>()
    fun row(timeMs: Long) = rows.getOrPut(Math.floorDiv(timeMs, 1000L)) { arrayOfNulls<String>(columns) }
    val fixes = session.fixes
    for (i in 0 until fixes.size) {
        if (fixes.timeMs[i] !in window) continue
        val cells = row(fixes.timeMs[i])
        cells[0] = fixed(fixes.lat[i], 7)
        cells[1] = fixed(fixes.lon[i], 7)
    }
    session.distance?.let { distance ->
        for (i in 0 until distance.size) if (distance.times[i] in window) row(distance.times[i])[2] = fixed(distance.values[i], 1)
    }
    for ((m, metric) in metrics.withIndex()) {
        val series = session.channels.getValue(metric)
        val digits = maxOf(metric.digits, 1)
        for (i in 0 until series.size) if (series.times[i] in window) row(series.times[i])[3 + m] = fixed(series.values[i], digits)
    }
    if (rows.isEmpty()) throw ExportException(tr("Im gewählten Bereich liegt kein Messwert.", "The selected range contains no measured value."))
    val out = StringBuilder("time_utc,elapsed_s,lat,lon,distance_m")
    for (metric in metrics) out.append(',').append(CSV_COLUMNS.getValue(metric))
    out.append(",paused\r\n")
    val startSecond = Math.floorDiv(session.startMs, 1000L)
    for ((second, cells) in rows) {
        out.append(ISO_S.format(Instant.ofEpochSecond(second))).append(',').append(second - startSecond)
        for (cell in cells) out.append(',').append(cell ?: "")
        out.append(',').append(if (session.isPaused(second * 1000)) '1' else '0').append("\r\n")
    }
    return Counted(out.toString(), rows.size)
}

private fun jsonSeries(out: StringBuilder, series: Series) {
    out.append("{\"timeMs\":[")
    series.times.joinTo(out, ",")
    out.append("],\"values\":[")
    series.values.joinTo(out, ",") { jsonNumber(it) }
    out.append("]}")
}

/** Alle Daten einer Aufzeichnung als JSON, ohne Auswahl und ohne Rundung. Einheiten wie in [Stat] und [Metric]. */
fun sessionJson(session: Session, names: StageNames = StageNames.NONE): String {
    val out = StringBuilder()
    out.append("{\"format\":\"polkusync-session\",\"version\":1")
    out.append(",\"id\":${json(session.id)},\"source\":${json(session.source.name)}")
    if (!names.isEmpty) {
        fun text(value: String?) = value?.let { json(it) } ?: "null"
        out.append(",\"names\":{\"custom\":${text(names.custom)},\"start\":${text(names.start)},\"end\":${text(names.end)}}")
    }
    out.append(",\"start\":\"${iso(session.startMs)}\",\"startMs\":${session.startMs},\"endMs\":${session.endMs}")
    out.append(",\"utcOffsetMin\":${session.utcOffsetMin}")
    out.append(",\"sport\":{\"label\":${json(session.sport.label)},\"group\":${json(session.sport.group.name)}}")
    out.append(",\n\"stats\":{")
    session.stats.entries.joinTo(out, ",") { "${json(it.key.name)}:${jsonNumber(it.value)}" }
    out.append("},\"computed\":[")
    session.computed.joinTo(out, ",") { json(it.name) }
    out.append("],\n\"pauses\":[")
    session.pauses.joinTo(out, ",") { "{\"startMs\":${it.startMs},\"endMs\":${it.endMs}}" }
    out.append("],\"laps\":[")
    session.laps.joinTo(out, ",") { lap ->
        fun n(value: Double?) = value?.let { jsonNumber(it) } ?: "null"
        "{\"startMs\":${lap.startMs},\"endMs\":${lap.endMs},\"duration\":${n(lap.duration)},\"distance\":${n(lap.distance)}," +
            "\"ascent\":${n(lap.ascent)},\"descent\":${n(lap.descent)},\"hrAvg\":${n(lap.hrAvg)},\"speedAvg\":${n(lap.speedAvg)}}"
    }
    out.append("]")
    session.hrZones?.let { zones ->
        out.append(",\"hrZones\":{\"seconds\":[")
        zones.seconds.joinTo(out, ",") { jsonNumber(it) }
        out.append("],\"lowerLimits\":[")
        zones.lowerLimits.joinTo(out, ",") { jsonNumber(it) }
        out.append("]}")
    }
    val fixes = session.fixes
    out.append(",\n\"fixes\":{\"timeMs\":[")
    fixes.timeMs.joinTo(out, ",")
    out.append("],\"lat\":[")
    fixes.lat.joinTo(out, ",") { jsonNumber(it) }
    out.append("],\"lon\":[")
    fixes.lon.joinTo(out, ",") { jsonNumber(it) }
    out.append("],\"segmentStarts\":[")
    fixes.segmentStarts.joinTo(out, ",")
    out.append("]}")
    session.distance?.let {
        out.append(",\n\"distance\":")
        jsonSeries(out, it)
    }
    out.append(",\n\"channels\":{")
    var first = true
    for ((metric, series) in session.channels) {
        if (!first) out.append(",\n")
        first = false
        out.append("${json(metric.name)}:{\"label\":${json(metric.label)},\"unit\":${json(metric.unit)},\"series\":")
        jsonSeries(out, series)
        out.append("}")
    }
    out.append("},\n\"details\":[")
    session.details.joinTo(out, ",") { "[${json(it.first)},${json(it.second)}]" }
    out.append("]}\n")
    return out.toString()
}

// ---------------------------------------------------------------------------
// Einstieg für die App

class Exported(
    val bytes: ByteArray,
    /** GPS-Fixe der Aufzeichnung(en) vor allen Optionen. */
    val sourcePoints: Int,
    /** Punkte bzw. Zeilen in der Datei. */
    val points: Int,
    val segments: Int,
    val markers: Int,
    /** Länge der exportierten Linie; null bei Formaten ohne Linie. */
    val lengthMeters: Double?,
)

private fun shapeBytes(
    format: ExportFormat, name: String, tracks: List<ExportTrack>, waypoints: List<Waypoint>,
    timestamps: Boolean, sensors: Boolean, asRoute: Boolean,
): ByteArray = when (format) {
    ExportFormat.GPX -> gpxDocument(name, tracks, waypoints, timestamps, sensors, asRoute).toByteArray(Charsets.UTF_8)
    ExportFormat.KML -> kmlDocument(name, tracks, waypoints, timestamps).toByteArray(Charsets.UTF_8)
    ExportFormat.KMZ -> kmz(kmlDocument(name, tracks, waypoints, timestamps))
    ExportFormat.GEOJSON -> geoJsonDocument(name, tracks, waypoints, timestamps).toByteArray(Charsets.UTF_8)
    else -> throw IllegalArgumentException(tr("${format.label} ist kein Linienformat", "${format.label} is not a line format"))
}

/** Eine Aufzeichnung in einem Format (außer FIT: das ist die Originaldatei und entsteht nicht hier). */
fun exportSession(
    session: Session,
    format: ExportFormat,
    name: String,
    options: ExportOptions = ExportOptions(),
    names: StageNames = StageNames.NONE,
): Exported {
    val source = session.fixes.size
    if (format == ExportFormat.FIT) throw IllegalArgumentException("FIT entsteht nicht aus der Session")
    if (format == ExportFormat.JSON) {
        return Exported(sessionJson(session, names).toByteArray(Charsets.UTF_8), source, source, session.fixes.segmentStarts.size, 0, null)
    }
    val nothing = tr("Mit diesen Einstellungen bleibt kein Punkt übrig.", "These settings leave no point to export.")
    if (!format.shape) {
        val window = exportWindow(session, options) ?: throw ExportException(nothing)
        val result = if (format == ExportFormat.TCX) tcxDocument(session, window) else csvDocument(session, window)
        return Exported(result.text.toByteArray(Charsets.UTF_8), source, result.rows, 0, 0, null)
    }
    if (source < 2) throw ExportException(tr("Diese Aufzeichnung hat keine GPS-Spur.", "This recording has no GPS track."))
    val track = trackOf(session, name, options) ?: throw ExportException(nothing)
    val waypoints = markersOf(session, options, names)
    val bytes = shapeBytes(format, name, listOf(track), waypoints, options.timestamps, options.sensors, options.asRoute)
    return Exported(bytes, source, track.points, track.segments.size, waypoints.size, track.length)
}

/** Mehrere Aufzeichnungen als eine Datei (nur Linienformate). */
fun exportTour(tour: Tour, format: ExportFormat, options: TourOptions = TourOptions()): Exported {
    if (tour.tracks.isEmpty()) throw ExportException(tr("Keine der gewählten Aufzeichnungen hat eine GPS-Spur.", "None of the selected recordings has a GPS track."))
    val bytes = shapeBytes(format, tour.name, tour.tracks, tour.waypoints, options.timestamps, options.sensors, false)
    return Exported(
        bytes, tour.stages.sumOf { it.session.fixes.size }, tour.tracks.sumOf { it.points },
        tour.tracks.sumOf { it.segments.size }, tour.waypoints.size, tour.tracks.sumOf { it.length },
    )
}
