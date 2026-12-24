package polkusync.core

import java.time.Instant
import java.time.OffsetDateTime

/*
 * Der Track einer GPX-Datei, soweit die App ihn braucht: Zeit, Ort, Höhe und Puls je Punkt.
 * Gebraucht wird das für den Konto-Export der Suunto-App: Zu jedem Workout liegt dort eine FIT-
 * und eine GPX-Datei. Die FIT-Datei ist das Original; bei einzelnen Workouts enthält sie aber
 * nur die Zusammenfassung, und der Track steht allein im GPX (docs/protocol-notes.md, Abschnitt 14).
 */

class GpxException(message: String) : Exception(message)

/** Punkte in der Reihenfolge der Datei. [ele] und [hr] sind NaN, wo der Punkt keinen Wert nennt. */
class GpxTrack(val timeMs: LongArray, val lat: DoubleArray, val lon: DoubleArray, val ele: DoubleArray, val hr: DoubleArray) {
    val size: Int get() = timeMs.size
}

private val ATTRIBUTE_LAT = Regex("""\blat\s*=\s*["']([^"']+)["']""")
private val ATTRIBUTE_LON = Regex("""\blon\s*=\s*["']([^"']+)["']""")
private val CHILD_ELE = Regex("""<ele>\s*([^<\s]+)""")
private val CHILD_TIME = Regex("""<time>\s*([^<\s]+)""")
private val CHILD_HR = Regex("""<(?:[A-Za-z0-9_]+:)?hr>\s*([^<\s]+)""")

private fun gpxTime(text: String): Long? = try {
    Instant.parse(text).toEpochMilli()
} catch (error: Exception) {
    try {
        OffsetDateTime.parse(text).toInstant().toEpochMilli()
    } catch (second: Exception) {
        null
    }
}

/** Liest alle Trackpunkte mit Zeit und Ort. Punkte ohne Zeit fallen weg: Ohne sie lässt sich nichts zuordnen. */
fun readGpxTrack(data: ByteArray): GpxTrack {
    val text = String(data, Charsets.UTF_8)
    val times = ArrayList<Long>()
    val lats = ArrayList<Double>()
    val lons = ArrayList<Double>()
    val eles = ArrayList<Double>()
    val rates = ArrayList<Double>()
    var at = 0
    var seen = 0
    while (true) {
        val open = text.indexOf("<trkpt", at)
        if (open < 0) break
        val tagEnd = text.indexOf('>', open)
        if (tagEnd < 0) break
        seen++
        val tag = text.substring(open, tagEnd + 1)
        val selfClosed = tag.endsWith("/>")
        val close = if (selfClosed) tagEnd + 1 else text.indexOf("</trkpt>", tagEnd)
        if (close < 0) break
        val body = if (selfClosed) "" else text.substring(tagEnd + 1, close)
        at = if (selfClosed) close else close + "</trkpt>".length
        val lat = ATTRIBUTE_LAT.find(tag)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
        val lon = ATTRIBUTE_LON.find(tag)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
        val time = CHILD_TIME.find(body)?.groupValues?.get(1)?.let(::gpxTime) ?: continue
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
        times.add(time)
        lats.add(lat)
        lons.add(lon)
        eles.add(CHILD_ELE.find(body)?.groupValues?.get(1)?.toDoubleOrNull() ?: Double.NaN)
        rates.add(CHILD_HR.find(body)?.groupValues?.get(1)?.toDoubleOrNull() ?: Double.NaN)
    }
    if (seen == 0) throw GpxException(tr("GPX-Datei ohne Trackpunkte", "GPX file without track points"))
    return GpxTrack(times.toLongArray(), lats.toDoubleArray(), lons.toDoubleArray(), eles.toDoubleArray(), rates.toDoubleArray())
}

/**
 * Gibt einer Aufzeichnung, die nur aus einer Zusammenfassung besteht, den Track aus dem GPX:
 * Spur, Höhe und Puls. Die Kennzahlen bleiben die der FIT-Datei; nur eine fehlende Distanz wird
 * aus der Spur gerechnet und als berechnet markiert. Eine Aufzeichnung mit eigenen Messreihen
 * bleibt, wie sie ist.
 *
 * Der Export schreibt je Sekunde einen Punkt und wiederholt dabei den letzten Ort, bis ein neuer
 * kommt; die Uhr hat seltener gemessen. In die Spur geht deshalb nur, wo sich der Ort ändert,
 * und (0, 0) nie: So schreibt der Export Workouts ohne GPS.
 */
fun withGpxTrack(session: Session, track: GpxTrack): Session {
    if (session.fixes.size > 0 || session.channels.isNotEmpty() || track.size == 0) return session
    val order = (0 until track.size).sortedBy { track.timeMs[it] }
    val fixTimes = ArrayList<Long>()
    val fixLat = ArrayList<Double>()
    val fixLon = ArrayList<Double>()
    val altitude = ArrayList<Pair<Long, Double>>()
    val rate = ArrayList<Pair<Long, Double>>()
    for (i in order) {
        val time = track.timeMs[i]
        val lat = track.lat[i]
        val lon = track.lon[i]
        if (!(lat == 0.0 && lon == 0.0) && (fixLat.isEmpty() || fixLat.last() != lat || fixLon.last() != lon)) {
            if (fixTimes.isEmpty() || time > fixTimes.last()) {
                fixTimes.add(time)
                fixLat.add(lat)
                fixLon.add(lon)
            }
        }
        if (!track.ele[i].isNaN() && (altitude.isEmpty() || time > altitude.last().first)) altitude.add(time to track.ele[i])
        if (!track.hr[i].isNaN() && track.hr[i] > 0 && (rate.isEmpty() || time > rate.last().first)) rate.add(time to track.hr[i])
    }
    if (fixTimes.isEmpty() && altitude.isEmpty() && rate.isEmpty()) return session
    fun series(points: List<Pair<Long, Double>>) = Series(LongArray(points.size) { points[it].first }, DoubleArray(points.size) { points[it].second })
    val fixes = Fixes(fixTimes.toLongArray(), fixLat.toDoubleArray(), fixLon.toDoubleArray(), if (fixTimes.isEmpty()) IntArray(0) else intArrayOf(0))
    val channels = LinkedHashMap<Metric, Series>()
    // Höhe ohne Ort gibt es im Export nicht als Messung: nur mit Spur übernehmen.
    if (altitude.isNotEmpty() && fixTimes.isNotEmpty()) channels[Metric.ALTITUDE] = series(altitude)
    if (rate.isNotEmpty()) channels[Metric.HEART_RATE] = series(rate)
    val stats = LinkedHashMap(session.stats)
    val computed = LinkedHashSet(session.computed)
    if (Stat.DISTANCE !in stats && fixes.size > 1) {
        stats[Stat.DISTANCE] = fixes.along.last()
        computed.add(Stat.DISTANCE)
    }
    val details = ArrayList(session.details)
    details.add(
        tr("Messreihen", "Samples") to tr(
            "aus der GPX-Datei des Exports (die FIT-Datei enthält nur die Zusammenfassung): ${fixes.size} Orte, ${rate.size} Pulswerte",
            "from the export's GPX file (the FIT file holds only the summary): ${fixes.size} positions, ${rate.size} heart-rate values",
        )
    )
    return Session(
        id = session.id,
        source = session.source,
        startMs = session.startMs,
        utcOffsetMin = session.utcOffsetMin,
        sport = session.sport,
        stats = stats,
        computed = computed,
        fixes = fixes,
        channels = channels,
        distance = null,
        pauses = session.pauses,
        laps = session.laps,
        hrZones = session.hrZones,
        details = details,
    )
}
