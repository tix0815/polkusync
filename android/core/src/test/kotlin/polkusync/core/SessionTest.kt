package polkusync.core

import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Session aus Uhr-Workouts und aus FIT-Dateien; Vergleichswerte aus Python und dem Garmin-SDK. */
class SessionTest {
    private fun near(expected: Double, actual: Double?, tolerance: Double, what: String) {
        assertNotNull(actual, what)
        assertTrue(abs(expected - actual) <= tolerance, "$what: erwartet $expected, ist $actual")
    }

    private fun golden(key: String, id: Long) = Fixtures.golden(key, id).toDouble()

    @Test
    fun watchSessionCarriesTheWatchSummary() {
        Fixtures.requireCaptures()
        for (id in Fixtures.ids) {
            val workout = Workout.load(Fixtures.captures, id)
            val session = sessionOf(workout)
            assertEquals("w$id", session.id)
            assertEquals(Fixtures.golden("points", id).toInt(), session.fixes.size)
            assertEquals(Fixtures.golden("segments", id).toInt(), session.fixes.segmentStarts.size)
            near(golden("fit.hr_avg", id), session.stats[Stat.HR_AVG], 0.5, "Puls Ø")
            near(golden("fit.hr_min", id), session.stats[Stat.HR_MIN], 0.5, "Puls min")
            near(golden("fit.hr_max", id), session.stats[Stat.HR_MAX], 0.5, "Puls max")
            near(golden("fit.timer", id), session.stats[Stat.DURATION], 0.001, "Dauer")
            near(golden("fit.distance", id), session.stats[Stat.DISTANCE], 0.01, "Distanz")
            assertTrue(session.computed.isEmpty(), "nichts berechnet: ${session.computed}")
            // Pausen aus den Events ergeben zusammen die Pausendauer der Uhr.
            near(session.stats[Stat.PAUSE] ?: 0.0, session.pauses.sumOf { it.seconds }, 2.0, "Pausen")
            assertEquals(Fixtures.golden("pauses", id).toInt(), session.pauses.size)
            // Die Distanzreihe der Uhr endet bei der Distanz der Zusammenfassung.
            near(session.stats.getValue(Stat.DISTANCE), session.distance!!.values.last(), 15.0, "Distanzreihe")
            // Aufstieg aus der Höhenreihe trifft den Wert der Uhr auf wenige Prozent.
            val altitude = session.channels.getValue(Metric.ALTITUDE)
            val climbed = climb(altitude, session.pauses, session.startMs, session.endMs)
            near(session.stats.getValue(Stat.ASCENT), climbed.ascent, session.stats.getValue(Stat.ASCENT) * 0.05, "Aufstieg")
            near(session.stats.getValue(Stat.DESCENT), climbed.descent, session.stats.getValue(Stat.DESCENT) * 0.10, "Abstieg")
            // Zeit <-> Distanz ist umkehrbar.
            val half = session.stats.getValue(Stat.DISTANCE) / 2
            near(half, session.distanceAt(session.timeAtDistance(half)!!), 1.5, "Hälfte der Strecke")
            assertNotNull(session.positionAt(session.startMs + 600_000))
        }
    }

    @Test
    fun fitFileReadsBackWhatGarminsDecoderSees() {
        Fixtures.requireCaptures()
        for (id in Fixtures.ids) {
            val file = File(Fixtures.exports, Fixtures.golden("stem", id) + ".fit")
            val fit = readFit(file.readBytes())
            assertTrue(fit.intact)
            assertEquals(Fixtures.golden("fit.records", id).toInt(), fit.messages.count { it.number == 20 })
            assertEquals(Fixtures.golden("fit.hr_sum", id).toLong(), fit.messages.filter { it.number == 20 }.sumOf { it.long(3) ?: 0 })
            val session = sessionOfFit("f1", file.readBytes())
            assertEquals(Source.FIT, session.source)
            assertEquals(Fixtures.golden("fit.positions", id).toInt(), session.fixes.size)
            near(golden("fit.timer", id), session.stats[Stat.DURATION], 0.001, "Dauer")
            near(golden("fit.elapsed", id), session.stats[Stat.ELAPSED], 0.001, "Gesamtzeit")
            near(golden("fit.distance", id), session.stats[Stat.DISTANCE], 0.01, "Distanz")
            near(golden("fit.hr_avg", id), session.stats[Stat.HR_AVG], 0.0, "Puls Ø")
            near(golden("fit.hr_min", id), session.stats[Stat.HR_MIN], 0.0, "Puls min")
            near(golden("fit.hr_max", id), session.stats[Stat.HR_MAX], 0.0, "Puls max")
            near(golden("fit.ascent", id), session.stats[Stat.ASCENT], 0.0, "Aufstieg")
            near(golden("fit.speed_max", id), session.stats[Stat.SPEED_MAX], 0.0005, "Tempo max")
            near(golden("fit.alt_first", id), session.channels.getValue(Metric.ALTITUDE).values.first(), 0.001, "erste Höhe")
            near(golden("fit.lat_span", id), session.fixes.lat.max() - session.fixes.lat.min(), 1e-7, "Ausdehnung Nord-Süd")
            assertEquals(Fixtures.golden("fit.offset_min", id).toInt(), session.utcOffsetMin)
            assertEquals(Fixtures.golden("fit.start_ms", id).toLong(), session.startMs)

            // Dieselbe Aufzeichnung über beide Wege: gleiche Sportart, gleiche Pausen, gleiche Spur.
            val watch = sessionOf(Workout.load(Fixtures.captures, id))
            assertEquals(watch.sport, session.sport)
            assertEquals(watch.pauses.size, session.pauses.size)
            assertEquals(watch.fixes.segmentStarts.size, session.fixes.segmentStarts.size)
            near(watch.fixes.along.last(), session.fixes.along.last(), watch.fixes.along.last() * 0.001, "Spurlänge")
        }
    }

    @Test
    fun fitReaderHandlesCompressedTimestampsBigEndianAndDeveloperFields() {
        // Von Hand gebaute Datei: Definition big-endian mit Entwicklerfeld, dann
        // ein normaler Record und zwei mit Kurzkopf (Zeitversatz 5 Bit).
        val body = java.io.ByteArrayOutputStream()
        // file_id, little-endian: type=4 (activity)
        body.write(byteArrayOf(0x40, 0, 0, 0, 0, 1, 0, 1, 0x00))
        body.write(byteArrayOf(0x00, 4))
        // record lokal 1, big-endian, Felder: timestamp u32, heart_rate u8, altitude u16; 1 Entwicklerfeld (2 Byte)
        body.write(byteArrayOf(0x61, 0, 1, 0, 20, 3, 253.toByte(), 4, 0x86.toByte(), 3, 1, 0x02, 2, 2, 0x84.toByte(), 1, 0, 2, 0))
        body.write(byteArrayOf(0x01, 0x40, 0, 0, 0x3B, 100, 0x0B, 0xB8.toByte(), 9, 9)) // t=0x4000003B, hr 100, alt 3000 -> 100 m
        // Kurzkopf nur für Typ ohne timestamp-Feld sinnvoll: eigene Definition lokal 2 (hr, altitude), little-endian
        body.write(byteArrayOf(0x42, 0, 0, 20, 0, 2, 3, 1, 0x02, 2, 2, 0x84.toByte()))
        body.write(byteArrayOf((0x80 or (2 shl 5) or 0x1D).toByte(), 110, 0xC4.toByte(), 0x09)) // Versatz 29 -> +2 s
        body.write(byteArrayOf((0x80 or (2 shl 5) or 0x01).toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())) // Versatz 1 -> Überlauf, alles ungültig
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(12, 0x20, 0, 0) + le32(body.size().toLong()) + ".FIT".toByteArray())
        out.write(body.toByteArray())
        out.write(le16(fitCrc16(out.toByteArray())))

        val fit = readFit(out.toByteArray())
        assertTrue(fit.intact)
        val records = fit.messages.filter { it.number == 20 }
        assertEquals(3, records.size)
        assertEquals(listOf(0x4000003BL, 0x4000003DL, 0x40000041L), records.map { it.long(FIT_TIMESTAMP) })
        assertEquals(listOf(100L, 110L, null), records.map { it.long(3) })
        assertEquals(listOf(3000L, 2500L, null), records.map { it.long(2) })

        val session = sessionOfFit("f2", out.toByteArray()) { 120 }
        assertEquals(120, session.utcOffsetMin)
        assertEquals((0x4000003BL + FIT_EPOCH_OFFSET) * 1000, session.startMs)
        assertEquals(listOf(100.0, 0.0), session.channels.getValue(Metric.ALTITUDE).values.toList())
        assertEquals(setOf(Stat.ELAPSED, Stat.DURATION, Stat.HR_AVG, Stat.HR_MIN, Stat.HR_MAX, Stat.ALT_MIN, Stat.ALT_MAX, Stat.ASCENT, Stat.DESCENT), session.computed)
        assertEquals(100.0, session.stats[Stat.DESCENT])
        assertNull(session.stats[Stat.DISTANCE])

        // Abgeschnitten: liest, was vollständig da ist, und meldet es.
        val cut = readFit(out.toByteArray().copyOf(out.size() - 5))
        assertTrue(!cut.intact)
        assertEquals(2, cut.messages.count { it.number == 20 })
        assertFailsWith<FitException> { readFit("keine FIT-Datei, nur Text".toByteArray()) }
        // Kein Aktivitätstyp (z. B. Kurs = 6) wird abgelehnt.
        val course = out.toByteArray().also { it[12 + 10] = 6 }
        assertFailsWith<FitException> { sessionOfFit("f3", course) }
    }
}
