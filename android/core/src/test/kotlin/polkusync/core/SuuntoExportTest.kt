package polkusync.core

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Konto-Export der Suunto-App. Alle Zahlen hier sind erfunden; das echte Archiv prüft der letzte Test, wenn es lokal da ist. */
class SuuntoExportTest {
    /** 2030-03-04 00:00:00 UTC, ein Montag. */
    private val day0 = 1_898_812_800_000L

    private fun line(stamp: String, data: String) = """{"timestamp":"$stamp","entryData":{$data}}"""

    private fun entry(timeMs: Long, vararg values: Pair<String, Double>) = TimelineEntry(timeMs, mapOf(*values))

    @Test
    fun timelineLinesCarryTimeAndNumbers() {
        val text = listOf(
            line("2030-03-04T01:10:00.004+01:00", """"stepCount":12,"energyConsumption":4186.5"""),
            "",
            line("2030-03-04T02:20:00.000+02:00", """"hr":1.25,"stepCount":0,"energyConsumption":0.0"""),
            "kein JSON",
            """{"timestamp":"2030-03-04T00:30:00Z"}""",
        ).joinToString("\n")
        val timeline = parseTimeline(text)
        assertEquals(2, timeline.entries.size)
        assertEquals(2, timeline.unreadable)
        assertEquals(day0 + 600_004, timeline.entries[0].timeMs)
        assertEquals(mapOf("stepCount" to 12.0, "energyConsumption" to 4186.5), timeline.entries[0].values)
        assertEquals(day0 + 1_200_000, timeline.entries[1].timeMs)
        assertEquals(1.25, timeline.entries[1].values["hr"])
    }

    @Test
    fun activityBecomesTheWatchsBlocks() {
        val result = activityOfExport(
            listOf(
                entry(day0 + 2, "stepCount" to 40.0, "energyConsumption" to 1500.5, "hr" to 72 / 60.0),
                entry(day0 + 600_000, "stepCount" to 0.0, "energyConsumption" to 0.0),
                // dieselbe Zeile noch einmal
                entry(day0 + 600_000, "stepCount" to 0.0, "energyConsumption" to 0.0),
                // lässt sich nicht als Satz schreiben: Puls ist kein ganzer Schlag, Schritte passen nicht in 16 Bit
                entry(day0 + 1_200_000, "stepCount" to 5.0, "energyConsumption" to 0.0, "hr" to 1.004),
                entry(day0 + 1_800_000, "stepCount" to 70_000.0, "energyConsumption" to 0.0),
            )
        )
        assertEquals(5, result.entries)
        assertEquals(1, result.duplicates)
        assertEquals(2, result.rejected)
        assertEquals(0, result.combined)
        assertEquals(2, result.records.size)
        val first = result.records[0]
        assertEquals(day0 + 2, first.rawTimeMs)
        assertEquals(day0, first.timeMs)
        assertEquals(40, first.steps)
        assertEquals(1500.5f, first.energyJoule)
        assertTrue(first.heartRateMeasured)
        assertEquals(72, first.heartRate)
        assertFalse(result.records[1].heartRateMeasured)
        assertEquals(0, result.records[1].heartRate)
    }

    @Test
    fun partialBlocksInOneCellAddUp() {
        // Nach einem Neustart: ein Teilblock kurz vor der Marke, der volle Block auf der Marke.
        val result = activityOfExport(
            listOf(
                entry(day0 + 600_000 - 115_000, "stepCount" to 30.0, "energyConsumption" to 100.0),
                entry(day0 + 600_000 + 3, "stepCount" to 50.0, "energyConsumption" to 250.0, "hr" to 1.5),
                entry(day0 + 1_200_000, "stepCount" to 7.0, "energyConsumption" to 0.0, "spo2" to 0.97),
            )
        )
        assertEquals(1, result.combined)
        assertEquals(0, result.rejected)
        assertEquals(setOf("spo2"), result.unknownFields)
        assertEquals(2, result.records.size)
        val merged = result.records[0]
        assertEquals(day0 + 600_000 + 3, merged.rawTimeMs)
        assertEquals(80, merged.steps)
        assertEquals(350f, merged.energyJoule)
        assertEquals(90, merged.heartRate)
        assertEquals(87, result.records.sumOf { it.steps })
    }

    @Test
    fun recoveryBecomesTheWatchsValues() {
        val result = recoveryOfExport(
            listOf(
                entry(day0, "balance" to 0.45, "stressState" to 4.0),
                entry(day0, "balance" to 0.45, "stressState" to 4.0),
                entry(day0 + 1_800_000, "balance" to 1.0, "stressState" to 1.0),
                entry(day0 + 3_600_000, "balance" to 0.455, "stressState" to 2.0),
                entry(day0 + 5_400_500, "balance" to 0.5, "stressState" to 2.0),
            )
        )
        assertEquals(1, result.duplicates)
        assertEquals(2, result.rejected)
        assertEquals(listOf(day0 / 1000, day0 / 1000 + 1800), result.records.map { it.timeS })
        assertEquals(listOf(45, 100), result.records.map { it.balance })
        assertEquals(listOf(4, 1), result.records.map { it.stressState })
    }

    @Test
    fun sleepBecomesSegmentsTheSleepFileCanHold() {
        val start = day0 - 2 * 3_600_000 + 956
        val result = sleepOfExport(
            listOf(
                entry(start, "duration" to 13_204.0, "deepSleepDuration" to 2_093.0, "quality" to 0.92, "hrAvg" to 0.95, "hrMin" to 0.8666667),
                entry(start, "duration" to 13_204.0, "deepSleepDuration" to 2_093.0, "quality" to 0.92, "hrAvg" to 0.95, "hrMin" to 0.8666667),
                // ältere Zeile: nur Dauer und Tiefschlaf; hrMin 0 heißt kein Wert
                entry(start + 86_400_000, "duration" to 10_519.0, "deepSleepDuration" to 5_541.0, "hrMin" to 0.0),
                entry(start + 2 * 86_400_000, "duration" to 0.0, "deepSleepDuration" to 0.0),
            )
        )
        assertEquals(1, result.duplicates)
        assertEquals(1, result.rejected)
        assertEquals(2, result.records.size)
        // Als Datei im Format der Uhr geschrieben und wieder gelesen: dieselben Abschnitte.
        val again = decodeSleep(sleepFile(result.records))
        assertEquals(2, again.size)
        val night = again[0]
        assertEquals(start, night.startMs)
        assertEquals(13_204, night.durationS)
        assertEquals(2_093, night.deepS)
        assertEquals(92, night.quality)
        assertEquals(57.0, night.hrAvg!!, 1e-4)
        assertEquals(52.0, night.hrMin!!, 1e-4)
        assertEquals(start + 13_204_000L, night.endMs)
        assertNull(again[1].quality)
        assertNull(again[1].hrMin)
        assertNull(again[1].hrAvg)
        assertContentEquals(result.records[1].raw, again[1].raw)
    }

    private fun gpx(points: String) =
        """<?xml version="1.0"?><gpx xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v1"><trk><trkseg>$points</trkseg></trk></gpx>"""
            .toByteArray()

    private fun point(lat: String, lon: String, time: String, ele: String? = null, hr: String? = null) =
        """<trkpt lat="$lat" lon="$lon">""" + (ele?.let { "<ele>$it</ele>" } ?: "") + "<time>$time</time>" +
            (hr?.let { "<extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>$it</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions>" } ?: "") + "</trkpt>"

    private fun summaryOnly() = Session(
        id = "f1", source = Source.FIT, startMs = day0, utcOffsetMin = 60, sport = fitSport(17, null),
        stats = mapOf(Stat.ELAPSED to 600.0, Stat.ASCENT to 30.0), computed = emptySet(),
        fixes = Fixes(LongArray(0), DoubleArray(0), DoubleArray(0), IntArray(0)), channels = emptyMap(), distance = null,
        pauses = emptyList(), laps = emptyList(), hrZones = null, details = emptyList(),
    )

    @Test
    fun gpxTrackFillsARecordingThatIsOnlyASummary() {
        val track = readGpxTrack(
            gpx(
                point("61.5000", "23.7000", "2030-03-04T00:00:01Z", "100.0", "80") +
                    // derselbe Ort noch einmal: der Export hält den letzten Ort, bis ein neuer kommt
                    point("61.5000", "23.7000", "2030-03-04T00:00:02Z", "100.5", "81") +
                    point("61.5010", "23.7000", "2030-03-04T00:00:05.500Z", "101.0") +
                    // außer der Reihe
                    point("61.5005", "23.7000", "2030-03-04T00:00:03Z", "100.8", "82") +
                    "<trkpt lat=\"61.6\" lon=\"23.7\"><ele>1</ele></trkpt>"
            )
        )
        assertEquals(4, track.size)
        assertEquals(day0 + 5500, track.timeMs[2])
        assertTrue(track.hr[2].isNaN())
        val session = withGpxTrack(summaryOnly(), track)
        assertEquals(3, session.fixes.size)
        assertContentEquals(longArrayOf(day0 + 1000, day0 + 3000, day0 + 5500), session.fixes.timeMs)
        assertContentEquals(doubleArrayOf(80.0, 81.0, 82.0), session.channels.getValue(Metric.HEART_RATE).values)
        assertEquals(4, session.channels.getValue(Metric.ALTITUDE).size)
        // Die Kennzahlen der Zusammenfassung bleiben; nur die fehlende Distanz kommt aus der Spur.
        assertEquals(30.0, session.stats[Stat.ASCENT])
        assertEquals(setOf(Stat.DISTANCE), session.computed)
        assertEquals(111.0, session.stats.getValue(Stat.DISTANCE), 1.0)
    }

    @Test
    fun aGpxWithoutPlacesAddsNoTrack() {
        // So schreibt der Export Workouts ohne GPS: jeder Punkt bei (0, 0).
        val track = readGpxTrack(gpx(point("0.0", "0.0", "2030-03-04T00:00:01Z", "0.0", "90") + point("0.0", "0.0", "2030-03-04T00:00:02Z", "0.0", "91")))
        val session = withGpxTrack(summaryOnly(), track)
        assertEquals(0, session.fixes.size)
        assertFalse(Metric.ALTITUDE in session.channels)
        assertEquals(2, session.channels.getValue(Metric.HEART_RATE).size)
    }

    /** Das echte Archiv, wenn es lokal liegt (captures/suuntoapp-export-…/…zip). Es ist privat und fehlt im Repository. */
    @Test
    fun theLocalArchiveConvertsWithoutLoss() {
        val archive = Fixtures.captures.listFiles { f -> f.isDirectory && f.name.startsWith("suuntoapp-export-") }
            ?.flatMap { it.listFiles { f -> f.name.endsWith(".zip") }?.toList() ?: emptyList() }?.maxByOrNull(File::getName)
        assumeTrue(archive != null, "kein Export-Archiv")
        ZipFile(archive!!).use { zip ->
            val entries = zip.entries().toList().filter { !it.isDirectory }
            fun folder(name: String) = entries.filter { it.name.substringBeforeLast('/', "").substringAfterLast('/') == name }
            fun timeline(name: String): List<TimelineEntry> {
                val out = ArrayList<TimelineEntry>()
                for (file in folder(name).filter { it.name.endsWith(".ndjson") }) {
                    val read = parseTimeline(zip.getInputStream(file).readBytes().toString(Charsets.UTF_8))
                    assertEquals(0, read.unreadable, file.name)
                    out.addAll(read.entries)
                }
                return out
            }
            val activity = activityOfExport(timeline("activity"))
            val recovery = recoveryOfExport(timeline("recovery"))
            val sleep = sleepOfExport(timeline("sleep"))
            for ((name, result) in listOf("activity" to activity, "recovery" to recovery, "sleep" to sleep)) {
                println("$name: ${result.entries} Zeilen, ${result.records.size} Sätze, ${result.duplicates} doppelt, ${result.combined} zusammengelegt, ${result.rejected} abgelehnt, unbekannt ${result.unknownFields}")
                assertEquals(0, result.rejected, name)
                assertTrue(result.unknownFields.isEmpty(), name)
                assertEquals(result.entries, result.records.size + result.duplicates + result.combined, name)
            }
            // Schlaf übersteht den Weg durch die Datei im Format der Uhr.
            val again = decodeSleep(sleepFile(sleep.records))
            assertEquals(sleep.records.size, again.size)
            for (i in again.indices) assertContentEquals(sleep.records[i].raw, again[i].raw)

            val fits = folder("workouts").filter { it.name.endsWith(".fit") }
            val gpxByStem = folder("workouts").filter { it.name.endsWith(".gpx") }.associateBy { it.name.removeSuffix(".gpx") }
            var summaryOnly = 0
            var filled = 0
            val starts = HashSet<Long>()
            val sports = HashMap<String, Int>()
            for (fit in fits) {
                var session = sessionOfFit("f", zip.getInputStream(fit).readBytes())
                sports.merge(session.sport.de, 1, Int::plus)
                assertTrue(starts.add(session.startMs / 1000), "zwei Workouts mit demselben Beginn")
                if (session.fixes.size == 0 && session.channels.isEmpty()) {
                    summaryOnly++
                    val twin = gpxByStem[fit.name.removeSuffix(".fit")]
                    if (twin != null) session = withGpxTrack(session, readGpxTrack(zip.getInputStream(twin).readBytes()))
                    if (session.fixes.size > 0 || session.channels.isNotEmpty()) filled++
                }
            }
            println("workouts: ${fits.size} FIT, $summaryOnly nur Zusammenfassung, $filled davon mit Messreihen aus dem GPX; $sports")
            assertEquals(summaryOnly, filled)
            // Die roh von der Uhr geholten Workouts stehen auch im Archiv: derselbe Beginn, also als doppelt erkennbar.
            if (Fixtures.ids.isNotEmpty() && Fixtures.ids.all { RawStore(Fixtures.captures).isComplete(it) }) {
                for (id in Fixtures.ids) assertTrue((-2L..2L).any { (id + it) in starts }, "Workout der Uhr fehlt im Archiv")
            }
        }
    }
}
