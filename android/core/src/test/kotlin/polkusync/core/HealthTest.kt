package polkusync.core

import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Alle Zeiten und Werte hier sind erfunden, bis auf die eine Antwort aus dem Referenzprojekt. */
class HealthTest {
    private val utc: ZoneId = ZoneOffset.UTC

    /** 2030-03-04 00:00:00 UTC, ein Montag. */
    private val day0 = 1_898_812_800_000L

    private fun record(timeMs: Long, steps: Int, joule: Float, heartRate: Int): ByteArray {
        val out = ByteArray(ACTIVITY_RECORD_SIZE)
        le32(joule.toRawBits().toLong() and 0xFFFFFFFFL).copyInto(out, 0)
        le16(steps).copyInto(out, 4)
        le64(timeMs).copyInto(out, 8)
        out[16] = 1
        out[17] = heartRate.toByte()
        return out
    }

    @Test
    fun aHeartRateWithoutMeasurementIsNoHeartRate() {
        // Byte 16 = 0: Die Uhr hat nicht gemessen, in Byte 17 steht ein stehengebliebener Wert.
        val stale = record(day0, 0, 0f, 77).also { it[16] = 0 }
        assertEquals(77, ActivityRecord(record(day0, 0, 0f, 77)).heartRate)
        assertTrue(ActivityRecord(record(day0, 0, 0f, 77)).heartRateMeasured)
        assertEquals(0, ActivityRecord(stale).heartRate)
        assertFalse(ActivityRecord(stale).heartRateMeasured)
        // der Rohsatz bleibt, wie die Uhr ihn gesendet hat
        assertEquals(77, ActivityRecord(stale).raw[17].toInt())
    }

    /** Antwort wie von der Uhr: Handle, Status, Rest des 26-Byte-Kopfs, dann die Sätze. */
    private fun activityBody(status: Int, records: List<ByteArray>, slots: Int = records.size): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("f0050e018000".unhex())
        out.write(le16(status))
        out.write(ByteArray(6))
        out.write(le16(slots))
        out.write(ByteArray(10))
        for (r in records) out.write(r)
        out.write(ByteArray((slots - records.size) * ACTIVITY_RECORD_SIZE))
        return out.toByteArray()
    }

    private fun blocks(fromMs: Long, count: Int, steps: (Int) -> Int = { 10 }, heartRate: (Int) -> Int = { 60 }): List<ActivityRecord> =
        List(count) { ActivityRecord(record(fromMs + it * ACTIVITY_INTERVAL_MS + 300, steps(it), 4184f, heartRate(it))) }

    /**
     * Die einzige bekannte Antwort einer 9 Baro: die ersten 64 Byte aus
     * ref/harbour-suuntosync, tests/test_activitydecoder.cpp (MIT). 106 Byte, davon nur der
     * erste Satz echt.
     */
    @Test
    fun decodesTheSingleRecordReplyOfA9Baro() {
        val head = ("f0050e018000c80001055e240000020000000c00000000000000000000000100" +
            "00004c14cc8da101000000000000000000001500000000910040100000000000").unhex()
        val body = head + ByteArray(106 - head.size)
        val page = decodeActivity(body)
        assertEquals(1, page.records.size)
        assertFalse(page.cutShort)
        val one = page.records[0]
        assertEquals(1_793_380_324_428L, one.rawTimeMs)
        assertEquals(1_793_380_200_000L, one.timeMs)
        assertEquals(1, one.steps)
        assertEquals(0, one.heartRate)
        assertEquals(0f, one.energyJoule)
    }

    @Test
    fun decodesAFullPage() {
        val records = List(10) { record(day0 + it * ACTIVITY_INTERVAL_MS + 37 * it, 100 + it, 1000.5f * it, 50 + it) }
        val page = decodeActivity(activityBody(202, records))
        assertEquals(10, page.records.size)
        assertEquals(List(10) { day0 + it * ACTIVITY_INTERVAL_MS }, page.records.map { it.timeMs })
        assertEquals(List(10) { 100 + it }, page.records.map { it.steps })
        assertEquals(List(10) { 50 + it }, page.records.map { it.heartRate })
        assertEquals(3001.5f, page.records[3].energyJoule)
        assertEquals(1.0, ActivityRecord(record(day0, 0, 4184f, 0)).energyKcal, 1e-9)
    }

    @Test
    fun stopsAtEmptyAndStaleSlots() {
        val real = List(3) { record(day0 + it * ACTIVITY_INTERVAL_MS, 5, 0f, 0) }
        assertEquals(3, decodeActivity(activityBody(200, real, slots = 10)).records.size)
        // ein alter Satz auf einem unbenutzten Platz: früher als sein Vorgänger, also kein Satz mehr
        val stale = real + listOf(record(day0 - 50 * ACTIVITY_INTERVAL_MS, 9, 0f, 0))
        val page = decodeActivity(activityBody(200, stale))
        assertEquals(3, page.records.size)
        assertFalse(page.cutShort)
    }

    @Test
    fun acceptsARecordOffTheGridAndReportsALongGap() {
        // Uhr neu gestartet: erster Satz mitten im Block, danach wieder im Takt
        val restart = listOf(record(day0 + 124_428, 1, 0f, 0)) + List(4) { record(day0 + (it + 1) * ACTIVITY_INTERVAL_MS + 200, 7, 0f, 0) }
        assertEquals(5, decodeActivity(activityBody(200, restart)).records.size)
        // mehr als eine Woche Lücke: der Satz dahinter wird nicht mehr gelesen, aber gemeldet
        val gap = List(2) { record(day0 + it * ACTIVITY_INTERVAL_MS, 7, 0f, 0) } + listOf(record(day0 + 9L * 86_400_000, 7, 0f, 0))
        val page = decodeActivity(activityBody(200, gap))
        assertEquals(2, page.records.size)
        assertTrue(page.cutShort)
    }

    @Test
    fun nothingNewIsNotAnError() {
        val statusOnly = "f0050e018000c8000800".unhex()
        assertTrue(decodeActivity(statusOnly).records.isEmpty())
        assertTrue(decodeRecovery(statusOnly).isEmpty())
    }

    private fun recoveryBody(records: List<Triple<Long, Int, Int>>, tail: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("f0050e018000c800".unhex())
        out.write(ByteArray(3)) // elf Byte vor den Sätzen, wie in der Referenz beschrieben
        for ((time, balance, state) in records) {
            out.write(le32(time))
            out.write(balance)
            out.write(state)
            out.write(byteArrayOf(0x33, 0x44))
        }
        out.write(tail)
        return out.toByteArray()
    }

    @Test
    fun decodesRecovery() {
        val start = day0 / 1000
        val body = recoveryBody(List(5) { Triple(start + it * RECOVERY_INTERVAL_S, 40 + it, it % 3) }, tail = ByteArray(16))
        val records = decodeRecovery(body)
        assertEquals(5, records.size)
        assertEquals(List(5) { 40 + it }, records.map { it.balance })
        assertEquals(start * 1000, records[0].timeMs)
        assertEquals(2, records[2].stressState)
        // ein einzelner Satz hat keinen Takt und wird trotzdem gelesen
        assertEquals(1, decodeRecovery(recoveryBody(listOf(Triple(start, 72, 1)))).size)
        // ein "Prozentwert" über 100 beendet die Reihe
        assertEquals(2, decodeRecovery(recoveryBody(listOf(Triple(start, 50, 0), Triple(start + 1800, 60, 0), Triple(start + 3600, 180, 0)))).size)
    }

    @Test
    fun mergeKeepsOneRecordPerBlockAndTheLatestRead() {
        val known = blocks(day0, 3, steps = { 10 })
        val fresh = blocks(day0 + 2 * ACTIVITY_INTERVAL_MS, 2, steps = { 99 })
        val merged = mergeActivity(known, fresh)
        assertEquals(4, merged.size)
        assertEquals(listOf(10, 10, 99, 99), merged.map { it.steps })
        assertEquals(merged.map { it.timeMs }.sorted(), merged.map { it.timeMs })
    }

    @Test
    fun daysFollowTheZoneOfThePhone() {
        // 23:50 UTC gehört in UTC+2 schon zum nächsten Tag
        val data = HealthData(blocks(day0 + 23 * 3_600_000L + 50 * 60_000L, 2, steps = { 100 }), emptyList())
        assertEquals(listOf(LocalDate.of(2030, 3, 4), LocalDate.of(2030, 3, 5)), healthDays(data, utc).map { it.date })
        val plusTwo = healthDays(data, ZoneOffset.ofHours(2))
        assertEquals(listOf(LocalDate.of(2030, 3, 5)), plusTwo.map { it.date })
        assertEquals(200, plusTwo[0].steps)
    }

    @Test
    fun restingHeartRateIsTheLowestHalfHour() {
        // ein einzelner Ausreißer nach unten zählt nicht, drei ruhige Blöcke hintereinander schon
        val rates = listOf(70, 38, 72, 71, 55, 54, 56, 80, 0, 50, 50)
        val day = healthDays(HealthData(blocks(day0, rates.size, heartRate = { rates[it] }), emptyList()), utc).single()
        assertEquals(55.0, day.restingHr)
        assertEquals(38, day.hrMin)
        assertEquals(80, day.hrMax)
        assertEquals(rates.filter { it > 0 }.average(), day.hrAvg)
        // ohne Puls kein Ruhepuls, aber Schritte
        val bare = healthDays(HealthData(blocks(day0, 4, heartRate = { 0 }), emptyList()), utc).single()
        assertNull(bare.restingHr)
        assertNull(bare.hrAvg)
        assertEquals(40, bare.steps)
        assertEquals(4.0, bare.energyKcal, 1e-9)
    }

    private fun dayOf(date: LocalDate, steps: Int): HealthDay {
        val start = date.atStartOfDay(utc).toInstant().toEpochMilli()
        return HealthDay(date, listOf(ActivityRecord(record(start + 12 * 3_600_000L, steps, 0f, 0))), emptyList())
    }

    @Test
    fun trendLeavesGapsAndAveragesPerDay() {
        val end = LocalDate.of(2030, 3, 17) // Sonntag
        val days = listOf(dayOf(end.minusDays(9), 4000), dayOf(end.minusDays(2), 8000), dayOf(end, 6000))
        val week = trend(days, HealthMetric.STEPS, TrendSpan.WEEK, end)
        assertEquals(7, week.size)
        assertEquals(listOf(null, null, null, null, 8000.0, null, 6000.0), week.map { it.value })
        assertEquals(end.minusDays(6), week.first().from)

        val weeks = trend(days, HealthMetric.STEPS, TrendSpan.HALF_YEAR, end)
        assertEquals(26, weeks.size)
        assertEquals(LocalDate.of(2030, 3, 11), weeks.last().from) // Montag
        assertEquals(7000.0, weeks.last().value) // Durchschnitt der zwei Tage mit Daten
        assertEquals(2, weeks.last().days)
        assertEquals(4000.0, weeks[24].value)

        val months = trend(days, HealthMetric.STEPS, TrendSpan.YEAR, end)
        assertEquals(12, months.size)
        assertEquals(LocalDate.of(2030, 3, 1), months.last().from)
        assertEquals(end, months.last().to)
        assertEquals(6000.0, months.last().value)

        val stats = trendStats(days, HealthMetric.STEPS, TrendSpan.WEEK, end)!!
        assertEquals(7000.0, stats.mean)
        assertEquals(4000.0, stats.previousMean)
        assertEquals(2, stats.daysWithData)
        assertNull(trendStats(emptyList(), HealthMetric.STEPS, TrendSpan.WEEK, end))
    }

    @Test
    fun rollingMeanBaselineAndWeekdays() {
        assertEquals(listOf(null, 2.0, 2.0, 3.0), rollingMean(listOf(1.0, 3.0, null, 3.0), window = 3, atLeast = 2))
        val end = LocalDate.of(2030, 3, 17)
        val days = List(10) { dayOf(end.minusDays(10L - it), if (it % 2 == 0) 4000 else 6000) }
        val usual = baseline(days, HealthMetric.STEPS, end)!!
        assertEquals(5000.0, usual.mean)
        assertEquals(1000.0, usual.deviation, 1e-9)
        assertNull(baseline(days.take(3), HealthMetric.STEPS, end))
        val means = weekdayMeans(listOf(dayOf(LocalDate.of(2030, 3, 4), 100), dayOf(LocalDate.of(2030, 3, 11), 300)), HealthMetric.STEPS, LocalDate.of(2030, 3, 1), end)
        assertEquals(200.0, means[0]) // Montag
        assertNull(means[1])
    }

    @Test
    fun csvHasOneRowPerBlock() {
        val csv = activityCsv(blocks(day0, 2, steps = { 12 }, heartRate = { if (it == 0) 0 else 61 }), ZoneOffset.ofHours(1))
        assertEquals(
            "time,steps,active_energy_kcal,heart_rate_bpm\n2030-03-04T01:00+01:00,12,1.00,\n2030-03-04T01:10+01:00,12,1.00,61\n",
            csv,
        )
        val days = daysCsv(healthDays(HealthData(blocks(day0, 3), emptyList()), utc))
        // danach sieben leere Felder für den Schlaf: Zu diesem Tag gibt es keine Nacht
        assertEquals("2030-03-04,30,3.0,60.0,60,60.0,60,3,,,,,,,,,", days.lines()[1])
    }

    /** Eine Uhr aus dem Baukasten: beantwortet GET, Fetch und Freigabe und merkt sich, was gesendet wurde. */
    private class FakeWatch(private val pages: List<ByteArray>, private val getStatus: Int = 200) : Transport {
        lateinit var whiteboard: Whiteboard
        private val decoder = FrameDecoder()
        val sent = ArrayList<Frame>()
        private var page = 0
        private val handle = "f0050e018000".unhex()

        override suspend fun write(data: ByteArray) {
            for (frame in decoder.feed(data)) {
                sent.add(frame)
                val reply = when (frame.type) {
                    FrameType.GET -> if (getStatus == 200) handle + le16(200) else "f5010080".unhex() + ByteArray(2) + le16(getStatus)
                    FrameType.FETCH -> pages[minOf(page++, pages.size - 1)]
                    else -> handle + le16(200)
                }
                whiteboard.onNotify(encodeFrame(0x05, frame.requestId, reply))
            }
        }
    }

    private fun watch(pages: List<ByteArray>, getStatus: Int = 200): Pair<FakeWatch, Whiteboard> {
        val fake = FakeWatch(pages, getStatus)
        val whiteboard = Whiteboard(fake)
        fake.whiteboard = whiteboard
        return fake to whiteboard
    }

    @Test
    fun activityPullFollowsTheCursorOfTheWatch() = runTest {
        val first = List(10) { record(day0 + it * ACTIVITY_INTERVAL_MS + 90, 1, 0f, 0) }
        val second = List(4) { record(day0 + (10 + it) * ACTIVITY_INTERVAL_MS + 270, 2, 0f, 0) }
        val (fake, whiteboard) = watch(listOf(activityBody(202, first), activityBody(200, second, slots = 10)))
        val since = day0 - 3_600_000L
        val pull = pullActivity(whiteboard, since)

        assertEquals(14, pull.records.size)
        assertEquals(2, pull.fragments)
        assertTrue(pull.complete)
        assertEquals(listOf(FrameType.GET, FrameType.FETCH, FrameType.FETCH, FrameType.RELEASE), fake.sent.map { it.type })
        assertEquals("01800013" + ACTIVITY_PATH.toByteArray().hex(), fake.sent[0].body.hex())
        // Fetch: Handle, ein Parameter, Typ 0x0008, Zeitstempel in Millisekunden
        assertEquals("f0050e018000" + "010800" + le64(since).hex(), fake.sent[1].body.hex())
        assertEquals("f0050e018000" + "010800" + le64(day0 + 9 * ACTIVITY_INTERVAL_MS + 90).hex(), fake.sent[2].body.hex())
        assertEquals("f0050e018000", fake.sent[3].body.hex())
    }

    @Test
    fun activityPullStopsWhenTheWatchRepeatsItself() = runTest {
        val same = List(10) { record(day0 + it * ACTIVITY_INTERVAL_MS, 1, 0f, 0) }
        val (fake, whiteboard) = watch(listOf(activityBody(202, same)))
        val pull = pullActivity(whiteboard, day0 - 1)
        assertEquals(2, pull.fragments) // die zweite Antwort bringt nichts Neues
        assertTrue(pull.complete)
        assertEquals(10, mergeActivity(emptyList(), pull.records).size)
        assertEquals(FrameType.RELEASE, fake.sent.last().type)
    }

    @Test
    fun activityPullRespectsTheLimit() = runTest {
        val pages = List(5) { p -> activityBody(202, List(10) { record(day0 + (p * 10 + it) * ACTIVITY_INTERVAL_MS, 1, 0f, 0) }) }
        val (fake, whiteboard) = watch(pages)
        val pull = pullActivity(whiteboard, day0 - 1, maxFragments = 3)
        assertEquals(30, pull.records.size)
        assertFalse(pull.complete)
        assertEquals(FrameType.RELEASE, fake.sent.last().type)
    }

    @Test
    fun aRefusedPathIsReportedAndNothingIsHeld() = runTest {
        val (fake, whiteboard) = watch(emptyList(), getStatus = 404)
        val error = runCatching { pullActivity(whiteboard, 0) }.exceptionOrNull()
        assertTrue(error is WhiteboardException && "404" in error.message!!, error.toString())
        assertEquals(listOf(FrameType.GET), fake.sent.map { it.type })
        assertEquals(404, probe(whiteboard, SLEEP_PATH))
        assertEquals(listOf(FrameType.GET, FrameType.GET), fake.sent.map { it.type })
    }

    @Test
    fun probeReleasesAHandleItWasGiven() = runTest {
        val (fake, whiteboard) = watch(emptyList())
        assertEquals(200, probe(whiteboard, SLEEP_PATH))
        assertEquals(listOf(FrameType.GET, FrameType.RELEASE), fake.sent.map { it.type })
    }

    @Test
    fun recoveryPullUsesSeconds() = runTest {
        val start = day0 / 1000
        val body = recoveryBody(List(3) { Triple(start + it * RECOVERY_INTERVAL_S, 50, 1) })
        val (fake, whiteboard) = watch(listOf(body))
        val pull = pullRecovery(whiteboard, start - 60)
        assertEquals(3, pull.records.size)
        assertEquals(1, pull.fragments)
        assertEquals("f0050e018000" + "010800" + le64(start - 60).hex(), fake.sent[1].body.hex())
        assertEquals(FrameType.RELEASE, fake.sent.last().type)
    }
}
