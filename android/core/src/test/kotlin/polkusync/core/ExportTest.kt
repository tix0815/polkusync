package polkusync.core

import org.w3c.dom.Document
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Export-Werkzeuge: Formate, Vereinfachung, Privatzone, Marker, Tour, Koordinaten. */
class ExportTest {
    private fun sessions(): List<Session> = Fixtures.ids.map { sessionOf(Workout.load(Fixtures.captures, it)) }

    private fun parse(bytes: ByteArray): Document =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(bytes))

    private fun Document.count(tag: String): Int = getElementsByTagName(tag).length

    private fun Document.texts(tag: String): List<String> =
        (0 until getElementsByTagName(tag).length).map { getElementsByTagName(tag).item(it).textContent }

    /** Prüft, dass der Text gültiges JSON ist (Grammatik nach RFC 8259), und zählt die Werte. */
    private class JsonCheck(private val text: String) {
        private var at = 0
        var values = 0

        fun run() {
            value()
            space()
            check(at == text.length) { "Rest nach dem JSON-Wert bei $at" }
        }

        private fun space() {
            while (at < text.length && text[at] in " \n\r\t") at++
        }

        private fun expect(c: Char) {
            check(at < text.length && text[at] == c) { "erwartet '$c' bei $at" }
            at++
        }

        private fun value() {
            space()
            values++
            check(at < text.length) { "unerwartetes Ende" }
            when (val c = text[at]) {
                '{' -> {
                    at++
                    space()
                    if (text[at] == '}') { at++; return }
                    while (true) {
                        space(); string(); space(); expect(':'); value(); space()
                        if (text[at] == ',') { at++; continue }
                        expect('}'); return
                    }
                }
                '[' -> {
                    at++
                    space()
                    if (text[at] == ']') { at++; return }
                    while (true) {
                        value(); space()
                        if (text[at] == ',') { at++; continue }
                        expect(']'); return
                    }
                }
                '"' -> string()
                else -> {
                    val match = Regex("""-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?|true|false|null""").matchAt(text, at)
                    check(match != null) { "kein JSON-Wert bei $at: '$c'" }
                    at += match.value.length
                }
            }
        }

        private fun string() {
            expect('"')
            while (text[at] != '"') {
                check(text[at] >= ' ') { "Steuerzeichen im String bei $at" }
                at += if (text[at] == '\\') 2 else 1
            }
            at++
        }
    }

    /** Größter Abstand eines Punkts der Vorlage von der vereinfachten Linie, in Metern. */
    private fun worstDeviation(original: List<TrackPoint>, simplified: List<TrackPoint>): Double {
        val k = Math.toRadians(1.0) * 6371008.8
        var worst = 0.0
        var j = 0
        for (p in original) {
            while (j + 1 < simplified.size - 1 && simplified[j + 1].timeMs <= p.timeMs) j++
            val a = simplified[j]
            val b = simplified[minOf(j + 1, simplified.size - 1)]
            val kx = k * cos(Math.toRadians(p.lat))
            val ax = (a.lon - p.lon) * kx
            val ay = (a.lat - p.lat) * k
            val bx = (b.lon - p.lon) * kx
            val by = (b.lat - p.lat) * k
            val dx = bx - ax
            val dy = by - ay
            val length = dx * dx + dy * dy
            val t = if (length == 0.0) 0.0 else ((-ax * dx - ay * dy) / length).coerceIn(0.0, 1.0)
            worst = maxOf(worst, hypot(ax + t * dx, ay + t * dy))
        }
        return worst
    }

    @Test
    fun gpxKeepsEveryFixByDefault() {
        Fixtures.requireCaptures()
        for (session in sessions()) {
            val result = exportSession(session, ExportFormat.GPX, "Probe & <Test>")
            val gpx = parse(result.bytes)
            assertEquals(session.fixes.size, gpx.count("trkpt"))
            assertEquals(session.fixes.segmentStarts.size, gpx.count("trkseg"))
            assertEquals(0, gpx.count("wpt"))
            assertEquals(session.fixes.size, result.points)
            assertEquals("Probe & <Test>", gpx.texts("name").first())
            // Länge der Linie = Länge entlang der Fixe.
            assertTrue(abs(result.lengthMeters!! - session.fixes.along.last()) < 0.5)
            // Ohne Zeit und Sensoren steht beides nicht in der Datei.
            val bare = String(exportSession(session, ExportFormat.GPX, "x", ExportOptions(timestamps = false, sensors = false)).bytes)
            assertTrue("<time>" !in bare && "gpxtpx:hr" !in bare)
            // Als Route: rtept statt trkpt.
            val route = parse(exportSession(session, ExportFormat.GPX, "x", ExportOptions(asRoute = true, simplifyMeters = 10.0)).bytes)
            assertEquals(0, route.count("trkpt"))
            assertTrue(route.count("rtept") in 2 until session.fixes.size)
        }
    }

    @Test
    fun simplificationStaysWithinTolerance() {
        Fixtures.requireCaptures()
        for (session in sessions()) {
            val full = trackOf(session, "x")!!
            var before = full.points
            for (tolerance in listOf(2.0, 10.0, 50.0)) {
                val slim = trackOf(session, "x", ExportOptions(simplifyMeters = tolerance))!!
                assertTrue(slim.points < before, "$tolerance m: ${slim.points} statt $before Punkte")
                before = slim.points
                assertEquals(full.segments.size, slim.segments.size)
                for ((a, b) in full.segments.zip(slim.segments)) {
                    assertEquals(a.first().timeMs, b.first().timeMs)
                    assertEquals(a.last().timeMs, b.last().timeMs)
                    val worst = worstDeviation(a, b)
                    assertTrue(worst <= tolerance + 0.05, "Abweichung $worst m bei Toleranz $tolerance m")
                }
            }
        }
    }

    @Test
    fun privacyZoneAndWindowCutTheTrack() {
        Fixtures.requireCaptures()
        for (session in sessions()) {
            val fixes = session.fixes
            val n = fixes.size
            val track = trackOf(session, "x", ExportOptions(privacyMeters = 300.0))!!
            val first = track.first!!
            val last = track.last!!
            assertTrue(haversine(fixes.lat[0], fixes.lon[0], first.lat, first.lon) >= 300.0)
            assertTrue(haversine(fixes.lat[n - 1], fixes.lon[n - 1], last.lat, last.lon) >= 300.0)
            // Der Fix davor bzw. danach läge noch in der Zone.
            val a = fixes.timeMs.indexOf(first.timeMs)
            val b = fixes.timeMs.indexOf(last.timeMs)
            assertTrue(a > 0 && haversine(fixes.lat[0], fixes.lon[0], fixes.lat[a - 1], fixes.lon[a - 1]) < 300.0)
            assertTrue(b < n - 1 && haversine(fixes.lat[n - 1], fixes.lon[n - 1], fixes.lat[b + 1], fixes.lon[b + 1]) < 300.0)
            // Auch Marker und die anderen Formate halten sich an den gekürzten Bereich.
            val options = ExportOptions(privacyMeters = 300.0, markStartEnd = true)
            val markers = markersOf(session, options)
            assertEquals(first.timeMs, markers.first().timeMs)
            assertEquals(last.timeMs, markers.last().timeMs)
            val tcx = parse(exportSession(session, ExportFormat.TCX, "x", options).bytes)
            assertEquals(b - a + 1, tcx.count("Trackpoint"))

            // Ausschnitt: nur Punkte im Zeitfenster.
            val from = session.startMs + 600_000
            val to = from + 900_000
            val cut = trackOf(session, "x", ExportOptions(fromMs = from, toMs = to))!!
            assertTrue(cut.points in 1 until n)
            assertTrue(cut.segments.flatten().all { it.timeMs in from..to })
            // Eine Zone, größer als die ganze Tour, lässt nichts übrig.
            assertNull(trackOf(session, "x", ExportOptions(privacyMeters = 1e7)))
            assertFailsWith<ExportException> { exportSession(session, ExportFormat.KML, "x", ExportOptions(privacyMeters = 1e7)) }
        }
    }

    @Test
    fun markersSitOnTheTrack() {
        Fixtures.requireCaptures()
        for (session in sessions()) {
            val options = ExportOptions(markStartEnd = true, markEveryKm = 1, markSummit = true, markPauses = true)
            val markers = markersOf(session, options)
            assertEquals(MarkerKind.START, markers.first().kind)
            assertEquals(MarkerKind.END, markers.last().kind)
            val kilometers = markers.filter { it.kind == MarkerKind.KILOMETER }
            val distance = session.distance!!.values.let { it.last() - it.first() }
            assertTrue(abs(kilometers.size - (distance / 1000).toInt()) <= 1, "${kilometers.size} Marker auf ${distance / 1000} km")
            assertEquals("km 1", kilometers.first().name)
            assertTrue(kilometers.zipWithNext().all { (a, b) -> a.timeMs!! < b.timeMs!! })
            val summit = markers.single { it.kind == MarkerKind.SUMMIT }
            // Höchster Punkt der Spur: größte Höhe zwischen erstem und letztem Fix. (Die Uhr kann davor
            // oder danach höher gemessen haben; dort gibt es aber keinen Ort für einen Marker.)
            val altitude = session.channels.getValue(Metric.ALTITUDE)
            val spanned = session.fixes.timeMs.first()..session.fixes.timeMs.last()
            val highest = (0 until altitude.size).filter { altitude.times[it] in spanned }.maxOf { altitude.values[it] }
            assertEquals(highest, summit.ele!!, 0.001)
            assertTrue(highest <= session.stats.getValue(Stat.ALT_MAX) + 0.5)
            val pauses = markers.filter { it.kind == MarkerKind.PAUSE }
            assertEquals(session.pauses.count { it.seconds >= 60 }, pauses.size)
            // Jeder Marker liegt nah an einem Fix (Kilometermarken liegen zwischen zwei Fixen, die bis zu 60 s auseinander sind).
            for (marker in markers) {
                val nearest = (0 until session.fixes.size).minOf { haversine(marker.lat, marker.lon, session.fixes.lat[it], session.fixes.lon[it]) }
                assertTrue(nearest < 250.0, "${marker.name}: $nearest m neben der Spur")
            }
            val gpx = parse(exportSession(session, ExportFormat.GPX, "x", options).bytes)
            assertEquals(markers.size, gpx.count("wpt"))
        }
    }

    @Test
    fun everyFormatIsWellFormed() {
        Fixtures.requireCaptures()
        for (session in sessions()) {
            val options = ExportOptions(markStartEnd = true)
            val segments = session.fixes.segmentStarts.size
            val kmlBytes = exportSession(session, ExportFormat.KML, "x", options).bytes
            val kml = parse(kmlBytes)
            assertEquals(segments, kml.count("LineString"))
            assertEquals(1 + 2, kml.count("Placemark"))
            assertEquals(2, kml.count("Point"))
            // Alle Koordinaten der Linien = alle Fixe; dazu die zwei Marker.
            val coordinates = kml.texts("coordinates").sumOf { it.trim().split(' ').size }
            assertEquals(session.fixes.size + 2, coordinates)

            val kmz = ZipInputStream(ByteArrayInputStream(exportSession(session, ExportFormat.KMZ, "x", options).bytes))
            assertEquals("doc.kml", kmz.nextEntry!!.name)
            assertTrue(kmz.readBytes().contentEquals(kmlBytes))

            val geo = String(exportSession(session, ExportFormat.GEOJSON, "x", options).bytes)
            JsonCheck(geo).run()
            assertTrue("\"MultiLineString\"" in geo && "\"coordTimes\"" in geo)
            assertEquals(2, Regex("\"type\":\"Point\"").findAll(geo).count())

            val tcx = parse(exportSession(session, ExportFormat.TCX, "x").bytes)
            assertEquals(session.fixes.size, tcx.count("Trackpoint"))
            assertEquals(segments, tcx.count("Track"))
            assertEquals(session.stats.getValue(Stat.DURATION), tcx.texts("TotalTimeSeconds").single().toDouble(), 0.06)
            assertEquals(Math.round(session.stats.getValue(Stat.HR_AVG)).toString(), tcx.getElementsByTagName("AverageHeartRateBpm").item(0).textContent.trim())

            val csvResult = exportSession(session, ExportFormat.CSV, "x")
            val lines = String(csvResult.bytes).trimEnd().split("\r\n")
            assertTrue(lines[0].startsWith("time_utc,elapsed_s,lat,lon,distance_m,"))
            assertTrue(lines[0].endsWith(",paused"))
            val commas = lines[0].count { it == ',' }
            assertTrue(lines.all { line -> line.count { it == ',' } == commas })
            assertEquals(csvResult.points, lines.size - 1)
            // Jeder Fix steht in einer Zeile; zwei Fixe in derselben Sekunde teilen sich eine.
            val withPosition = lines.drop(1).count { it.split(',')[2].isNotEmpty() }
            assertEquals(session.fixes.timeMs.map { Math.floorDiv(it, 1000L) }.distinct().size, withPosition)
            assertTrue(lines.drop(1).zipWithNext().all { (a, b) -> a.substringBefore(',') < b.substringBefore(',') })

            val json = sessionJson(session)
            val check = JsonCheck(json)
            check.run()
            // Mindestens ein Wert je Fix (Zeit, Breite, Länge) und je Messwert (Zeit, Wert).
            assertTrue(check.values > session.fixes.size * 3 + session.channels.values.sumOf { it.size } * 2)
            assertFailsWith<IllegalArgumentException> { exportSession(session, ExportFormat.FIT, "x") }
        }
    }

    @Test
    fun tourJoinsDaysInOrder() {
        Fixtures.requireCaptures()
        val all = sessions()
        if (all.size < 2) return
        val tour = tourOf(all.reversed(), tourName(all))
        assertTrue(tour.name.startsWith("Tour "))
        assertEquals(all.size, tour.tracks.size)
        assertEquals((1..all.size).toList(), tour.stages.map { it.day })
        assertTrue(tour.stages.zipWithNext().all { (a, b) -> a.session.startMs < b.session.startMs })
        assertTrue(tour.tracks[0].name.startsWith("Tag 1 · ") && tour.tracks[1].name.startsWith("Tag 2 · "))
        assertEquals(all.size, tour.waypoints.size)
        assertTrue(tour.waypoints.all { it.kind == MarkerKind.DAY })
        // Der Marker des Tages liegt auf dem ersten Punkt dieses Tages.
        for ((stage, marker) in tour.stages.zip(tour.waypoints)) {
            assertEquals(stage.session.fixes.timeMs[0], marker.timeMs)
            assertTrue(marker.name.startsWith("Tag ${stage.day} · "))
            assertTrue("km" in marker.description)
        }
        val gpx = parse(exportTour(tour, ExportFormat.GPX).bytes)
        assertEquals(all.size, gpx.count("trk"))
        assertEquals(all.size, gpx.count("wpt"))
        assertEquals(all.sumOf { it.fixes.size }, gpx.count("trkpt"))

        val options = TourOptions(singleTrack = true, markDayEnd = true, simplifyMeters = 10.0)
        val single = tourOf(all, "Alles", options)
        assertEquals(1, single.tracks.size)
        assertEquals(all.sumOf { it.fixes.segmentStarts.size }, single.tracks[0].segments.size)
        assertEquals(all.size * 2, single.waypoints.size)
        val result = exportTour(single, ExportFormat.KML, options)
        assertTrue(result.points < result.sourcePoints)
        assertEquals(1 + all.size * 2, parse(result.bytes).count("Placemark"))
        JsonCheck(String(exportTour(single, ExportFormat.GEOJSON, options).bytes)).run()
    }

    @Test
    fun namesTitleEveryCase() {
        assertEquals("Wandern", StageNames().title("Wandern"))
        assertEquals("Almdorf – Seehütte", StageNames(start = "Almdorf", end = "Seehütte").title("Wandern"))
        assertEquals("Wandern ab Almdorf", StageNames(start = "Almdorf", end = "Almdorf").title("Wandern"))
        assertEquals("Wandern ab Almdorf", StageNames(start = "Almdorf").title("Wandern"))
        assertEquals("Wandern nach Seehütte", StageNames(end = "Seehütte").title("Wandern"))
        assertEquals("Königsetappe", StageNames("Königsetappe", "Almdorf", "Seehütte").title("Wandern"))
        assertEquals("Almdorf – Seehütte", StageNames("Königsetappe", "Almdorf", "Seehütte").route)
        assertEquals("Almdorf", StageNames(start = "Almdorf", end = "Almdorf").route)
        assertNull(StageNames("Königsetappe").route)
    }

    @Test
    fun placeNameComesFromTheSmallestPlace() {
        // Antworten in der Form, die Nominatim (jsonv2) liefert; die Namen sind erfunden.
        val village = mapOf("road" to "Dorfstraße", "hamlet" to "Hinterweiler", "village" to "Almdorf", "town" to "Talstadt", "state" to "Land")
        assertEquals("Hinterweiler", choosePlaceName("highway", "residential", "Dorfstraße", village, 12.0))
        assertEquals("Almdorf", choosePlaceName("highway", "residential", "Dorfstraße", village - "hamlet", 12.0))
        assertEquals("Talstadt", choosePlaceName("boundary", "administrative", "Talstadt", mapOf("town" to "Talstadt", "county" to "Bezirk"), 9000.0))
        assertEquals("Großstadt", choosePlaceName("place", "house", "", mapOf("suburb" to "Altstadt", "city" to "Großstadt"), 3.0))
        // Eine Hütte oder ein Gipfel direkt am Punkt gibt den Namen, ein Café oder Museum nicht.
        assertEquals("Seehütte", choosePlaceName("tourism", "alpine_hut", "Seehütte", village, 40.0))
        assertEquals("Hinterweiler", choosePlaceName("tourism", "alpine_hut", "Seehütte", village, 900.0))
        assertEquals("Hinterweiler", choosePlaceName("tourism", "museum", "Passmuseum", village, 5.0))
        assertEquals("Hohe Spitze", choosePlaceName("natural", "peak", "Hohe Spitze", mapOf("town" to "Talstadt"), 30.0))
        assertNull(choosePlaceName("highway", "path", "Steig", mapOf("road" to "Steig", "country" to "Land"), 5.0))
        assertNull(choosePlaceName(null, null, null, emptyMap(), 0.0))
    }

    @Test
    fun namesReachTourAndMarkers() {
        Fixtures.requireCaptures()
        val all = sessions()
        if (all.size < 2) return
        val first = all[0]
        val second = all[1]
        val names = mapOf(
            first.id to StageNames(start = "Almdorf", end = "Seehütte"),
            second.id to StageNames(custom = "Königsetappe <1&2>", start = "Seehütte", end = "Talstadt"),
        )
        assertTrue(tourName(all, names).startsWith("Almdorf – Talstadt · "))
        assertTrue(tourName(all).startsWith("Tour "))
        val tour = tourOf(all, "T", TourOptions(markDayEnd = true), names)
        assertTrue(tour.tracks[0].name.endsWith(" · Almdorf – Seehütte"))
        assertTrue(tour.tracks[1].name.endsWith(" · Königsetappe <1&2>"))
        val days = tour.waypoints.filter { it.kind == MarkerKind.DAY }
        val ends = tour.waypoints.filter { it.kind == MarkerKind.END }
        assertTrue(days[0].name.endsWith(" · Almdorf") && days[1].name.endsWith(" · Seehütte"))
        assertEquals(listOf("Ziel Tag 1 · Seehütte", "Ziel Tag 2 · Talstadt"), ends.map { it.name })
        assertTrue(days[1].description.startsWith("Königsetappe <1&2>: Seehütte – Talstadt · "))
        assertTrue(tour.tracks[1].description.startsWith("Seehütte – Talstadt · "))
        assertTrue("km" in days[0].description && "Almdorf" !in days[0].description.substringAfter(": "))
        // Sonderzeichen im Namen dürfen kein Format brechen.
        parse(exportTour(tour, ExportFormat.GPX).bytes)
        parse(exportTour(tour, ExportFormat.KML).bytes)
        JsonCheck(String(exportTour(tour, ExportFormat.GEOJSON).bytes)).run()

        // Einzelne Aufzeichnung: Start und Ziel tragen den Ort, aber nicht bei Ausschnitt oder Privatzone.
        val marked = ExportOptions(markStartEnd = true)
        assertEquals(listOf("Start · Almdorf", "Ziel · Seehütte"), markersOf(first, marked, names.getValue(first.id)).map { it.name })
        assertEquals(listOf("Start", "Ziel"), markersOf(first, marked.copy(privacyMeters = 100.0), names.getValue(first.id)).map { it.name })
        assertEquals(listOf("Start", "Ziel"), markersOf(first, marked).map { it.name })
        val json = String(exportSession(second, ExportFormat.JSON, "x", ExportOptions(), names.getValue(second.id)).bytes)
        JsonCheck(json).run()
        assertTrue("\"names\":{\"custom\":\"Königsetappe <1&2>\",\"start\":\"Seehütte\",\"end\":\"Talstadt\"}" in json)
        assertTrue("\"names\"" !in String(exportSession(second, ExportFormat.JSON, "x").bytes))
    }

    @Test
    fun coordinatesInEveryNotation() {
        // Vergleichswerte aus pyproj (EPSG:326xx/327xx); frei gewählte Punkte, darunter die Sonderzonen
        // Norwegen und Spitzbergen und ein Punkt knapp vor einer Zonengrenze.
        val reference = listOf(
            Triple(43.642567, -79.387139, "17 630084.301 4833438.586"),
            Triple(0.0, 3.0, "31 500000.000 0.000"),
            Triple(-33.9, 18.4, "34 259583.222 6245888.045"),
            Triple(60.0, 5.0, "32 276979.926 6658157.202"),
            Triple(78.2, 15.6, "33 513696.945 8680760.053"),
            Triple(47.0, 11.999, "32 727993.547 5209529.935"),
            Triple(-79.5, -179.9, "1 441025.357 1172753.137"),
            Triple(35.0, 139.99, "54 407834.182 3873509.033"),
        )
        for ((lat, lon, expected) in reference) {
            val (zone, easting, northing) = expected.split(' ')
            val result = assertNotNull(utm(lat, lon))
            assertEquals(zone.toInt(), result.zone)
            assertEquals(easting.toDouble(), result.easting, 0.02, "Ostwert für $lat, $lon")
            assertEquals(northing.toDouble(), result.northing, 0.02, "Nordwert für $lat, $lon")
        }
        assertEquals('T', utm(43.642567, -79.387139)!!.band)
        assertEquals('N', utm(0.0, 3.0)!!.band)
        assertEquals('H', utm(-33.9, 18.4)!!.band)
        assertEquals('X', utm(78.2, 15.6)!!.band)
        assertNull(utm(84.5, 10.0))
        assertNull(utm(-80.5, 10.0))

        assertEquals("52.500000, 13.350000", formatCoordinate(52.5, 13.35, CoordinateFormat.DD))
        assertEquals("N 52° 30.000' E 013° 21.000'", formatCoordinate(52.5, 13.35, CoordinateFormat.DMM))
        assertEquals("52°30'00.0\"N 13°21'00.0\"E", formatCoordinate(52.5, 13.35, CoordinateFormat.DMS))
        assertEquals("S 33° 54.000' W 070° 15.300'", formatCoordinate(-33.9, -70.255, CoordinateFormat.DMM))
        // Rundung läuft in den nächsten Grad über, statt 60 Minuten zu schreiben.
        assertEquals("N 52° 00.000' E 013° 00.000'", formatCoordinate(51.9999999, 12.9999999, CoordinateFormat.DMM))
        assertEquals("52°00'00.0\"N 13°00'00.0\"E", formatCoordinate(51.9999999, 12.9999999, CoordinateFormat.DMS))
        assertEquals("17T 630084 4833439", formatCoordinate(43.642567, -79.387139, CoordinateFormat.UTM))
    }
}
