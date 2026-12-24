package polkusync.core

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Schlaf: die Datei der Uhr (Sleep.kt) und der Abruf mit Anlegen, Lesen und Löschen
 * (SleepSync.kt).
 *
 * Alle Werte hier sind erfunden. Der Abgleich mit dem Mitschnitt der Original-App und mit der
 * Datei, die sie dabei gelesen hat, läuft über lokale Vergleichswerte (make_golden.py) und wird
 * ohne sie übersprungen.
 */
class SleepTest {
    private val helsinki = ZoneId.of("Europe/Helsinki")
    private val source = "suunto-247-sleep-000000000000".toByteArray(Charsets.US_ASCII)

    private fun chunk(id: Int, value: ByteArray) = byteArrayOf(id.toByte(), value.size.toByte()) + value

    private fun float(value: Float) = le32(java.lang.Float.floatToRawIntBits(value).toLong() and 0xFFFFFFFFL)

    private fun entry(timeMs: Long, micros: Long = 0) = chunk(14, le64(timeMs * 1000 + micros)) + chunk(13, source)

    private fun ms(text: String) = Instant.parse(text).toEpochMilli()

    /** Ein Abschnitt, wie die 9 Baro ihn schreibt: Beginn-Marke, Ende-Marke, Zusammenfassung. */
    private fun segment(
        start: String, minutes: Int, deepMinutes: Int = 0, quality: Int? = 80, hrMin: Int? = 48, hrAvg: Int? = 54,
        marks: Boolean = true,
    ): ByteArray {
        val from = ms(start)
        // Die Marke des Endes liegt knapp vor der vollen Sekunde: Die Uhr rundet die Dauer auf.
        val until = from + minutes * 60_000L - 400
        val head = if (marks) entry(from, 123) + chunk(1, byteArrayOf(0)) + entry(until, 456) + chunk(1, byteArrayOf(1)) else ByteArray(0)
        return head + entry(from, 123) + chunk(2, le64(from * 1000 + 123)) + chunk(3, float(minutes * 60f)) + chunk(4, float(0f)) +
            chunk(5, byteArrayOf((quality ?: 255).toByte())) + chunk(6, float(deepMinutes * 60f)) +
            chunk(7, float((hrMin ?: 0) / 60f)) + (if (hrAvg != null) chunk(8, float(hrAvg / 60f)) else ByteArray(0))
    }

    private fun file(vararg parts: ByteArray) = parts.fold("SBEM0102".toByteArray(Charsets.US_ASCII)) { all, part -> all + part }

    // Eine Nacht in zwei Abschnitten (Ortszeit Helsinki im Winter: UTC+2), davor eine in einem Stück.
    private val first = segment("2031-01-13T21:40:00Z", minutes = 420, deepMinutes = 120, quality = 90)
    private val evening = segment("2031-01-14T21:10:00Z", minutes = 240, deepMinutes = 90, quality = 80, hrMin = 48, hrAvg = 54)
    private val morning = segment("2031-01-15T01:25:00Z", minutes = 180, deepMinutes = 30, quality = 60, hrMin = 51, hrAvg = 57)

    @Test
    fun readsTheSegmentsOfTheWatch() {
        val records = decodeSleep(file(first, evening, morning))
        assertEquals(3, records.size)
        val one = records[1]
        assertEquals(ms("2031-01-14T21:10:00Z"), one.startMs)
        assertEquals(ms("2031-01-14T21:10:00Z") + 240 * 60_000L - 400, one.endMs)
        assertEquals(240 * 60, one.durationS)
        assertEquals(90 * 60, one.deepS)
        assertEquals(80, one.quality)
        assertEquals(48.0, one.hrMin!!, 1e-4)
        assertEquals(54.0, one.hrAvg!!, 1e-4)
        // roh: genau die Bytes dieses Abschnitts
        assertArrayEquals(evening, one.raw)
    }

    @Test
    fun missingValuesStayMissing() {
        val record = decodeSleep(file(segment("2031-01-14T21:10:00Z", 30, quality = null, hrMin = null, hrAvg = null))).single()
        assertNull(record.quality)
        assertNull(record.hrMin)
        assertNull(record.hrAvg)
        assertEquals(0, record.deepS)
    }

    @Test
    fun withoutMarksTheEndFollowsFromTheDuration() {
        // So sähe ein Eintrag einer Uhr aus, die keine Marken schreibt.
        val record = decodeSleep(file(segment("2031-01-14T21:10:00Z", 45, marks = false))).single()
        assertEquals(record.startMs + 45 * 60_000L, record.endMs)
    }

    @Test
    fun ignoresWhatIsNotASegment() {
        // Marken eines Schlafs, der noch läuft, und ein Chunk, den niemand kennt
        val open = entry(ms("2031-01-15T21:00:00Z")) + chunk(1, byteArrayOf(0))
        val unknown = chunk(24, float(0f))
        val records = decodeSleep(file(first + unknown, open))
        assertEquals(1, records.size)
        assertEquals(420 * 60, records[0].durationS)
        // abgeschnitten mitten im zweiten Abschnitt: Der erste bleibt
        val cut = file(first, evening).let { it.copyOfRange(0, it.size - 5) }
        assertEquals(1, decodeSleep(cut).size)
        assertEquals(0, decodeSleep(file()).size)
        assertThrows<SbemException> { decodeSleep("SBEM0103".toByteArray() + first) }
        assertThrows<SbemException> { decodeSleep(ByteArray(3)) }
    }

    @Test
    fun mergesByStartAndKeepsTheBytes() {
        val known = decodeSleep(file(first, evening))
        // derselbe Beginn, neu gelesen mit anderer Güte: Der neue Satz gilt
        val again = segment("2031-01-14T21:10:00Z", minutes = 240, deepMinutes = 90, quality = 85)
        val merged = mergeSleep(known, decodeSleep(file(morning, again)))
        assertEquals(listOf(90, 85, 60), merged.map { it.quality })
        val stored = sleepFile(merged)
        assertArrayEquals(file(first, again, morning), stored)
        assertEquals(merged.map { it.startMs }, decodeSleep(stored).map { it.startMs })
    }

    @Test
    fun aNightIsWhatBeginsBetweenNoonAndNoon() {
        val nights = sleepNights(decodeSleep(file(first, evening, morning)), helsinki)
        assertEquals(listOf(LocalDate.of(2031, 1, 14), LocalDate.of(2031, 1, 15)), nights.map { it.date })
        val night = nights[1]
        assertEquals(2, night.segments.size)
        assertEquals(1, night.interruptions)
        assertEquals(420 * 60, night.asleepS)
        assertEquals(120 * 60, night.deepS)
        // 21:10 bis 04:25 UTC, weniger die 0,4 s vor der vollen Sekunde
        assertEquals(435 * 60 - 1, night.spanS)
        assertEquals(15 * 60 - 1, night.awakeS)
        // nach Dauer gewichtet: (80 * 240 + 60 * 180) / 420
        assertEquals(71.43, night.quality!!, 0.01)
        assertEquals((54.0 * 240 + 57.0 * 180) / 420, night.hrAvg!!, 1e-3)
        assertEquals(48.0, night.hrMin!!, 1e-4)
        assertEquals(ms("2031-01-14T21:10:00Z"), night.startMs)

        // Ein Abschnitt kurz vor und einer kurz nach 12 Uhr Ortszeit gehören zu verschiedenen Nächten.
        val around = decodeSleep(file(segment("2031-01-16T09:50:00Z", 30), segment("2031-01-16T10:10:00Z", 30)))
        assertEquals(listOf(LocalDate.of(2031, 1, 16), LocalDate.of(2031, 1, 17)), sleepNights(around, helsinki).map { it.date })
    }

    @Test
    fun nightsBecomePartOfTheDays() {
        val days = healthDays(HealthData(emptyList(), emptyList(), decodeSleep(file(first, evening, morning))), helsinki)
        assertEquals(2, days.size)
        val day = days[1]
        assertEquals(LocalDate.of(2031, 1, 15), day.date)
        assertEquals(7.0, day.value(HealthMetric.SLEEP)!!, 1e-9)
        assertEquals(2.0, day.value(HealthMetric.DEEP_SLEEP)!!, 1e-9)
        assertEquals(71.43, day.value(HealthMetric.SLEEP_QUALITY)!!, 0.01)
        assertNull(day.value(HealthMetric.STEPS))
        assertTrue(HealthMetric.SLEEP.sleep && HealthMetric.SLEEP.hours && !HealthMetric.STEPS.sleep)
        assertFalse(HealthData(emptyList(), emptyList(), decodeSleep(file(first))).isEmpty)

        val lines = daysCsv(days).trim().lines()
        assertTrue(lines[0].endsWith("sleep_min,deep_sleep_min,awake_min,sleep_segments,sleep_quality_pct,sleep_hr_avg_bpm,sleep_hr_min_bpm"))
        assertTrue(lines[2].startsWith("2031-01-15,"))
        assertTrue(lines[2].endsWith(",420.0,120.0,15.0,2,71.4,55.3,48.0"), lines[2])

        val sleep = sleepCsv(decodeSleep(file(evening, morning)), helsinki).trim().lines()
        assertEquals("night,start,end,asleep_min,deep_min,quality_pct,hr_min_bpm,hr_avg_bpm", sleep[0])
        assertEquals("2031-01-15,2031-01-14T23:10+02:00,2031-01-15T03:09:59+02:00,240.0,90.0,80,48.0,54.0", sleep[1])
        assertEquals(3, sleep.size)
    }

    @Test
    fun rhythmIsMeasuredFromNoon() {
        assertEquals(11 * 60 + 10, minutesAfterNoon(ms("2031-01-14T21:10:00Z"), helsinki))
        assertEquals(16 * 60 + 25, minutesAfterNoon(ms("2031-01-15T02:25:00Z"), helsinki))
        val nights = sleepNights(
            decodeSleep(file(segment("2031-01-13T21:00:00Z", 480), segment("2031-01-14T22:00:00Z", 420), segment("2031-01-15T23:00:00Z", 360))),
            helsinki,
        )
        val rhythm = sleepRhythm(nights, helsinki)!!
        assertEquals(3, rhythm.nights)
        // 23:00, 00:00, 01:00 Ortszeit: im Mittel Mitternacht, Streuung 49 Minuten
        assertEquals(720.0, rhythm.bedtime, 1e-9)
        assertEquals(48.99, rhythm.bedtimeDeviation, 0.01)
        // alle drei enden um 07:00 Ortszeit, die Marke 0,4 s davor zählt zur Minute 06:59
        assertEquals(19 * 60 - 1.0, rhythm.wake, 1e-9)
        assertEquals(0.0, rhythm.wakeDeviation, 1e-9)
        assertNull(sleepRhythm(nights.take(2), helsinki))
    }

    // --- Abruf an einer nachgestellten Uhr ---

    private class Watch(private val answer: (Frame) -> ByteArray) : Transport {
        lateinit var whiteboard: Whiteboard
        private val decoder = FrameDecoder()
        val sent = ArrayList<Frame>()

        override suspend fun write(data: ByteArray) {
            for (frame in decoder.feed(data)) {
                sent.add(frame)
                val type = when (frame.type) {
                    FrameType.GET -> 0x02
                    FrameType.RELEASE -> 0x03
                    FrameType.PUT -> 0x07
                    else -> 0x05
                }
                whiteboard.onNotify(encodeFrame(type, frame.requestId, answer(frame)))
            }
        }

        fun types() = sent.map { it.type }
    }

    private val sleepHandle = "f0460c018000".unhex()
    private val streamHandle = "f02309038001".unhex()
    private val deleteHandle = "f02305038001".unhex()
    private val refusal = "f5010080".unhex() + ByteArray(2) + le16(404)

    private fun pathOf(frame: Frame) = String(frame.body, 4, frame.body.size - 4, Charsets.US_ASCII)

    /**
     * Eine Uhr, die [content] als Schlafdatei anlegt und in Stücken zu [piece] Byte herausgibt.
     * [known]: Sie kennt den Schlaf-Pfad. [renderStatus]: ihre Antwort auf die Anfrage.
     * [failAt]: An diesem Offset antwortet sie mit Status 500. [garbleAt]: Dort hat die Antwort
     * einen anderen Typcode.
     */
    private fun sleepWatch(
        content: ByteArray, piece: Int = 451, known: Boolean = true, renderStatus: Int = 201,
        failAt: Int? = null, garbleAt: Int? = null, deleteStatus: Int = 200,
    ): Pair<Watch, Whiteboard> {
        var present = false
        val fake = Watch { frame ->
            val handle = frame.body.copyOfRange(0, minOf(6, frame.body.size))
            when (frame.type) {
                FrameType.GET -> when (pathOf(frame)) {
                    SLEEP_PATH -> if (known) sleepHandle + le16(200) else refusal
                    "/Dev/FileSystem/Stream" -> streamHandle + le16(200)
                    "/Dev/FileSystem/FileDelete" -> deleteHandle + le16(200)
                    else -> refusal
                }
                FrameType.FETCH -> if (handle.contentEquals(sleepHandle)) {
                    present = renderStatus == 201
                    sleepHandle + le16(renderStatus) + ByteArray(2)
                } else {
                    val offset = u32(frame.body, frame.body.size - 4).toInt()
                    when {
                        !present -> streamHandle + le16(404)
                        offset == failAt -> streamHandle + le16(500)
                        else -> {
                            val data = content.copyOfRange(offset, minOf(offset + piece, content.size))
                            val last = offset + data.size >= content.size
                            streamHandle + le16(if (last) 200 else 100) + le16(if (offset == garbleAt) 0x000C else 0x000D) +
                                byteArrayOf(0x02) + le24(data.size) + le24(data.size) + le16(data.size) + data
                        }
                    }
                }
                FrameType.PUT -> {
                    if (deleteStatus == 200) present = false
                    deleteHandle + le16(deleteStatus) + ByteArray(2)
                }
                else -> handle + le16(200)
            }
        }
        val whiteboard = Whiteboard(fake)
        fake.whiteboard = whiteboard
        return fake to whiteboard
    }

    private val name = "6d6473536c702e73626d00" // "mdsSlp.sbm" mit Nullbyte

    @Test
    fun sendsExactlyTheFramesOfTheCapture() = runTest {
        val content = file(first, evening, morning) + ByteArray(700) { it.toByte() }
        val (fake, whiteboard) = sleepWatch(content)
        var seen = 0
        val pull = pullSleepFile(whiteboard) { seen = it }
        assertEquals(SleepOutcome.READ, pull.outcome)
        assertArrayEquals(content, pull.file)
        assertTrue(pull.deleted)
        assertEquals(content.size, seen)
        val pieces = (content.size + 450) / 451
        assertEquals(pieces, pull.fragments)
        assertNull(pull.afterDelete)

        val sent = fake.sent.map { it.body.hex() }
        // Von Hand aus dem Mitschnitt, nicht mit dem Encoder
        assertEquals("0180001a" + "/Daily/Sleep/Timeline/Data".toByteArray().hex(), sent[0])
        assertEquals(sleepHandle.hex() + "0208" + "00" + "009004af60010000" + "0c00" + name, sent[1])
        assertEquals("03800116" + "/Dev/FileSystem/Stream".toByteArray().hex(), sent[2])
        assertEquals(streamHandle.hex() + "020c00" + name + "0600" + "00000000", sent[3])
        assertEquals(streamHandle.hex() + "020c00" + name + "0600" + "c3010000", sent[4])
        assertEquals("0380011a" + "/Dev/FileSystem/FileDelete".toByteArray().hex(), sent[3 + pieces])
        assertEquals(deleteHandle.hex() + "010c00" + name, sent[4 + pieces])
        assertEquals(5 + pieces, sent.size)
        // kein Handle wird freigegeben, und geschrieben wird genau einmal
        assertFalse(FrameType.RELEASE in fake.types())
        assertEquals(1, fake.types().count { it == FrameType.PUT })
    }

    @Test
    fun aWatchWithoutThePathGetsNothingElse() = runTest {
        val (fake, whiteboard) = sleepWatch(ByteArray(0), known = false)
        val pull = pullSleepFile(whiteboard)
        assertEquals(SleepOutcome.UNKNOWN_WATCH, pull.outcome)
        assertEquals(404, pull.status)
        assertEquals(listOf(FrameType.GET), fake.types())
    }

    @Test
    fun withoutAFileNothingIsReadOrDeleted() = runTest {
        val (fake, whiteboard) = sleepWatch(ByteArray(0), renderStatus = 204)
        val pull = pullSleepFile(whiteboard)
        assertEquals(SleepOutcome.NO_FILE, pull.outcome)
        assertNull(pull.file)
        assertEquals(listOf(FrameType.GET, FrameType.FETCH), fake.types())

        val (refusing, second) = sleepWatch(ByteArray(0), renderStatus = 500)
        assertThrows<WhiteboardException> { pullSleepFile(second) }
        assertEquals(listOf(FrameType.GET, FrameType.FETCH), refusing.types())
    }

    @Test
    fun theFileIsDeletedEvenWhenReadingFails() = runTest {
        val content = ByteArray(2000) { (it * 7).toByte() }
        val (fake, whiteboard) = sleepWatch(content, failAt = 902)
        assertThrows<WhiteboardException> { pullSleepFile(whiteboard) }
        assertEquals(FrameType.PUT, fake.types().last())
        assertEquals(deleteHandle.hex() + "010c00" + name, fake.sent.last().body.hex())

        val (garbled, second) = sleepWatch(content, garbleAt = 451)
        assertThrows<WhiteboardException> { pullSleepFile(second) }
        assertEquals(FrameType.PUT, garbled.types().last())
    }

    @Test
    fun aFailedDeletionIsReportedNotThrown() = runTest {
        val content = file(first)
        val (_, whiteboard) = sleepWatch(content, deleteStatus = 403)
        val pull = pullSleepFile(whiteboard, checkDeleted = true)
        assertEquals(SleepOutcome.READ, pull.outcome)
        assertArrayEquals(content, pull.file)
        assertFalse(pull.deleted)
        // ohne bestätigtes Löschen keine Nachprüfung
        assertNull(pull.afterDelete)
    }

    @Test
    fun theCheckAfterDeletingAsksOnceMore() = runTest {
        val content = file(first, evening)
        val (fake, whiteboard) = sleepWatch(content)
        val pull = pullSleepFile(whiteboard, checkDeleted = true)
        assertEquals(404, pull.afterDelete)
        // dieselbe Leseanfrage wie die erste
        assertEquals(streamHandle.hex() + "020c00" + name + "0600" + "00000000", fake.sent.last().body.hex())
        assertEquals(listOf(FrameType.PUT, FrameType.GET, FrameType.FETCH), fake.types().takeLast(3))
    }

    @Test
    fun readsOnlyAnswersWithTheKnownLayout() {
        val data = byteArrayOf(1, 2, 3)
        val good = streamHandle + le16(100) + le16(0x000D) + byteArrayOf(0x02) + le24(3) + le24(3) + le16(3) + data
        assertArrayEquals(data, fileChunk(good))
        assertNull(fileChunk(good.copyOfRange(0, good.size - 1)))
        assertNull(fileChunk(good + byteArrayOf(0)))
        assertNull(fileChunk(good.clone().also { it[10] = 0x01 }))
        assertNull(fileChunk(streamHandle + le16(404)))
        assertEquals(0, fileChunk(streamHandle + le16(200) + le16(0x000D) + byteArrayOf(0x02) + ByteArray(8))!!.size)
    }

    // --- Abgleich mit dem Mitschnitt und der Datei der eigenen Uhr (lokal) ---

    private fun golden(key: String): String? = Fixtures.golden.getProperty(key)

    @Test
    fun framesMatchTheCaptureOfTheOriginalApp() = runTest {
        val file = golden("snoop.sleep.file")
        assumeTrue(file != null, "kein Mitschnitt")
        val content = File(Fixtures.captures, file!!).readBytes()
        val (fake, whiteboard) = sleepWatch(content)
        val pull = pullSleepFile(whiteboard)
        assertArrayEquals(content, pull.file)

        val render = fake.sent.single { it.type == FrameType.FETCH && it.body.copyOfRange(0, 6).contentEquals(sleepHandle) }
        assertEquals(golden("snoop.sleep.render"), render.body.copyOfRange(6, render.body.size).hex())
        val gets = fake.sent.filter { it.type == FrameType.GET }.map { it.body.hex() }
        assertEquals(golden("snoop.sleep.stream.get"), gets[1])
        assertEquals(golden("snoop.sleep.delete.get"), gets[2])
        val reads = fake.sent.filter { it.type == FrameType.FETCH && it.body.copyOfRange(0, 6).contentEquals(streamHandle) }
        assertEquals(golden("snoop.sleep.reads")!!.toInt(), reads.size)
        val digest = MessageDigest.getInstance("SHA-256")
        for (read in reads) digest.update(read.body, 6, read.body.size - 6)
        assertEquals(golden("snoop.sleep.reads.digest"), digest.digest().hex())
        val put = fake.sent.single { it.type == FrameType.PUT }
        assertEquals(golden("snoop.sleep.delete.put"), put.body.copyOfRange(6, put.body.size).hex())
    }

    @Test
    fun theFileOfTheWatchDecodesLikeInPython() {
        val file = golden("snoop.sleep.file")
        assumeTrue(file != null, "kein Mitschnitt")
        val content = File(Fixtures.captures, file!!).readBytes()
        val records = decodeSleep(content)
        assertEquals(golden("sleep.segments")!!.toInt(), records.size)
        fun bits(value: Double?) = value?.let { "%016x".format(java.lang.Double.doubleToRawLongBits(it)) } ?: ""
        val digest = MessageDigest.getInstance("SHA-256")
        for (r in records) {
            digest.update("${r.startMs}|${r.endMs}|${r.durationS}|${r.deepS}|${r.quality ?: ""}|${bits(r.hrMin)}|${bits(r.hrAvg)}\n".toByteArray())
        }
        assertEquals(golden("sleep.digest"), digest.digest().hex())
        // Der Bestand im Format der Uhr ist die Datei selbst: Nichts geht verloren, nichts kommt dazu.
        assertArrayEquals(content, sleepFile(records))
        assertNotNull(sleepNights(records, ZoneId.of("UTC")).firstOrNull())
    }
}
