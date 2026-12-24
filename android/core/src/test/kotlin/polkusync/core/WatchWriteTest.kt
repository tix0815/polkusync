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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Die beiden Schreibzugriffe: Uhrzeit (WatchClock.kt) und GPS-Hilfsdaten (Gnss.kt).
 *
 * Alle Werte hier sind erfunden. Der Abgleich mit dem Mitschnitt der Original-App läuft über
 * lokale Vergleichswerte (make_golden.py) und wird ohne sie übersprungen.
 */
class WatchWriteTest {
    private val helsinki = ZoneId.of("Europe/Helsinki")
    private val winter = Instant.parse("2031-01-15T10:00:00Z")
    private val summer = Instant.parse("2031-07-15T10:00:00Z")

    private val example = WatchClock(
        utcTime = 0x70000000,
        utcOffset = 120,
        dstOffset = 180,
        dstActive = false,
        dstChangeTimes = listOf(0x6F000000, 0x71000000, 0x72000000),
        tzName = "Europe/Helsinki",
    )

    /** Von Hand aus dem Aufbau des Mitschnitts zusammengesetzt, nicht mit dem Encoder. */
    private val exampleParameters = "0110354114340000" +
        "00000070" + "7800" + "b400" + "00000000" +
        "03000000" + "20000000" + "2c000000" + "3c000000" + "3d000000" +
        "0000006f" + "00000071" + "00000072" +
        "4575726f70652f48656c73696e6b69" + "00" + "00" + "00"

    @Test
    fun clockParametersHaveTheLayoutOfTheCapture() {
        assertEquals(exampleParameters, clockParameters(example)!!.hex())
        assertEquals(example, parseClockParameters(exampleParameters.unhex()))
    }

    @Test
    fun clockParametersRefuseWhatDoesNotFit() {
        assertNull(clockParameters(example.copy(utcTime = -1)))
        assertNull(clockParameters(example.copy(tzName = "Europe/Hel\u0000sinki")))
        assertNull(clockParameters(example.copy(tzName = "x".repeat(90))))
    }

    /** Die Uhr antwortet mit zwei Füllbytes statt drei und lässt Füllbytes ungeputzt. */
    private fun watchValue(clock: WatchClock): ByteArray {
        val struct = clockParameters(clock)!!.let { it.copyOfRange(8, it.size) }
        struct[9] = 0x9E.toByte(); struct[10] = 0x01; struct[11] = 0x20
        return le16(0x3510) + byteArrayOf((struct.size + 2).toByte(), 0x24, 0x00, 0x00) + struct
    }

    @Test
    fun readsTheValueOfTheWatch() {
        assertEquals(example, decodeWatchClock(watchValue(example)))
        val summerValue = example.copy(dstActive = true)
        assertEquals(180, decodeWatchClock(watchValue(summerValue))!!.localOffset)
    }

    @Test
    fun anUnknownLayoutIsNotRead() {
        val value = watchValue(example)
        assertNull(decodeWatchClock(value.copyOfRange(0, value.size - 1)))
        assertNull(decodeWatchClock(le16(0x3511) + value.copyOfRange(2, value.size)))
        // Offset der Liste verschoben
        assertNull(decodeWatchClock(value.clone().also { it[6 + 16] = 0x24 }))
        // ein vierter Text hinter den dreien
        val longer = value + byteArrayOf(0x41, 0x00)
        longer[2] = (longer[2] + 2).toByte()
        assertNull(decodeWatchClock(longer))
    }

    @Test
    fun clockForAZoneWithSummerTime() {
        val clock = watchClock(winter, helsinki)!!
        assertEquals(winter.epochSecond, clock.utcTime)
        assertEquals(120, clock.utcOffset)
        assertEquals(180, clock.dstOffset)
        assertFalse(clock.dstActive)
        assertEquals("Europe/Helsinki", clock.tzName)
        // die letzte Umstellung und die beiden nächsten, in der EU je um 01:00 UTC
        assertEquals(3, clock.dstChangeTimes.size)
        val (last, next, after) = clock.dstChangeTimes
        assertTrue(last < winter.epochSecond && winter.epochSecond < next && next < after)
        for (time in clock.dstChangeTimes) assertEquals(1, Instant.ofEpochSecond(time).atOffset(ZoneOffset.UTC).hour)
        assertEquals(LocalDate.of(2030, 10, 27), Instant.ofEpochSecond(last).atOffset(ZoneOffset.UTC).toLocalDate())
        assertEquals(LocalDate.of(2031, 3, 30), Instant.ofEpochSecond(next).atOffset(ZoneOffset.UTC).toLocalDate())
        assertEquals(LocalDate.of(2031, 10, 26), Instant.ofEpochSecond(after).atOffset(ZoneOffset.UTC).toLocalDate())

        val inSummer = watchClock(summer, helsinki)!!
        assertTrue(inSummer.dstActive)
        assertEquals(120, inSummer.utcOffset)
        assertEquals(180, inSummer.dstOffset)
        assertEquals(180, inSummer.localOffset)
    }

    @Test
    fun noClockForZonesOutsideTheCapture() {
        assertNull(watchClock(winter, ZoneId.of("Asia/Tokyo")))
        assertNull(watchClock(winter, ZoneOffset.UTC))
        assertNull(watchClock(winter, ZoneId.of("+02:00")))
    }

    // ---- eine Uhr aus dem Baukasten ----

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

    private fun watch(answer: (Frame) -> ByteArray): Pair<Watch, Whiteboard> {
        val fake = Watch(answer)
        val whiteboard = Whiteboard(fake)
        fake.whiteboard = whiteboard
        return fake to whiteboard
    }

    private val handle = "f0112a018000".unhex()

    private fun pathOf(frame: Frame) = String(frame.body, 4, frame.body.size - 4, Charsets.US_ASCII)

    private val offsetHandle = "f03a1a018000".unhex()

    /**
     * Eine Uhr, die ihre Zeitangabe hält und sich stellen lässt. [localOffset] sagt, mit welchem
     * Versatz sie rechnet; null: Sie kennt den Pfad dafür nicht.
     */
    private fun clockWatch(
        initial: WatchClock, putStatus: Int = 200, localOffset: ((WatchClock) -> Int)? = null, value: (WatchClock) -> ByteArray = ::watchValue,
    ): Pair<Watch, Whiteboard> {
        var held = initial
        return watch { frame ->
            when (frame.type) {
                FrameType.GET -> when (pathOf(frame)) {
                    CLOCK_PATH -> handle + le16(200)
                    LOCAL_OFFSET_PATH -> if (localOffset != null) offsetHandle + le16(200) else "f5010080".unhex() + ByteArray(2) + le16(404)
                    else -> "f5010080".unhex() + ByteArray(2) + le16(404)
                }
                FrameType.FETCH ->
                    if (frame.body.copyOfRange(0, 6).contentEquals(offsetHandle)) offsetHandle + le16(200) + le16(0x0004) + le16(localOffset!!(held))
                    else handle + le16(200) + value(held)
                FrameType.PUT -> {
                    if (putStatus == 200) held = parseClockParameters(frame.body.copyOfRange(6, frame.body.size))!!
                    handle + le16(putStatus) + ByteArray(2)
                }
                else -> handle + le16(200)
            }
        }
    }

    @Test
    fun setsTheClockLikeTheOriginalApp() = runTest {
        // Die Uhr steht drei Wochen zurück und in einer anderen Zone.
        val stale = example.copy(utcTime = winter.epochSecond - 21 * 86_400L, tzName = "Europe/Lisbon", utcOffset = 0, dstOffset = 60)
        val (fake, whiteboard) = clockWatch(stale)
        val result = syncClock(whiteboard, helsinki) { winter }

        assertEquals(ClockOutcome.SET, result.outcome)
        assertEquals(-21 * 86_400L, result.aheadSeconds)
        assertEquals("Europe/Lisbon", result.before!!.tzName)
        // GET, lesen, schreiben, lesen; kein Release, wie bei der Original-App. Danach die Frage nach dem Versatz.
        assertEquals(listOf(FrameType.GET, FrameType.FETCH, FrameType.PUT, FrameType.FETCH, FrameType.GET), fake.types())
        assertEquals("0180001e" + CLOCK_PATH.toByteArray().hex(), fake.sent[0].body.hex())
        assertEquals(handle.hex() + "00", fake.sent[1].body.hex())
        assertEquals(handle.hex() + clockParameters(watchClock(winter, helsinki)!!)!!.hex(), fake.sent[2].body.hex())
        assertEquals(watchClock(winter, helsinki), result.after)
    }

    @Test
    fun doesNotWriteToAWatchItDoesNotKnow() = runTest {
        // Pfad unbekannt
        val (unknown, first) = watch { frame -> "f5010080".unhex() + ByteArray(2) + le16(404) }
        assertEquals(ClockOutcome.UNKNOWN_WATCH, syncClock(first, helsinki) { winter }.outcome)
        assertEquals(listOf(FrameType.GET), unknown.types())

        // Wert anders aufgebaut als im Mitschnitt
        val (other, second) = clockWatch(example) { clock -> watchValue(clock).also { it[0] = 0x11 } }
        assertEquals(ClockOutcome.UNKNOWN_WATCH, syncClock(second, helsinki) { winter }.outcome)
        assertEquals(listOf(FrameType.GET, FrameType.FETCH), other.types())
    }

    @Test
    fun doesNotWriteOutsideTheCapturedCase() = runTest {
        val (tokyo, first) = clockWatch(example)
        assertEquals(ClockOutcome.UNSUPPORTED_ZONE, syncClock(first, ZoneId.of("Asia/Tokyo")) { winter }.outcome)
        assertFalse(FrameType.PUT in tokyo.types())

        val (inSummer, second) = clockWatch(example)
        val held = syncClock(second, helsinki) { summer }
        assertEquals(ClockOutcome.SUMMER_UNVERIFIED, held.outcome)
        assertNotNull(held.aheadSeconds)
        assertFalse(FrameType.PUT in inSummer.types())

        val (allowed, third) = clockWatch(example, localOffset = { it.localOffset })
        val set = syncClock(third, helsinki, summerToo = true) { summer }
        assertEquals(ClockOutcome.SET, set.outcome)
        assertEquals(180, set.localOffset)
        assertEquals(180, set.phoneOffset)
        assertTrue(set.written!!.dstActive)
        assertTrue(FrameType.PUT in allowed.types())
        // nur gelesen: GET, Fetch, Release auf dem Pfad des Versatzes
        assertEquals(listOf(FrameType.GET, FrameType.FETCH, FrameType.RELEASE), allowed.types().takeLast(3))
    }

    @Test
    fun noticesAWatchThatCountsDifferently() = runTest {
        // Die Uhr nimmt den Wert an, rechnet in der Sommerzeit aber weiter mit der Normalzeit.
        val (_, whiteboard) = clockWatch(example, localOffset = { it.utcOffset })
        val result = syncClock(whiteboard, helsinki, summerToo = true) { summer }
        assertEquals(ClockOutcome.MISMATCH, result.outcome)
        assertEquals(120, result.localOffset)
        assertEquals(180, result.phoneOffset)

        // Im Winter stimmt dieselbe Uhr.
        val (_, inWinter) = clockWatch(example, localOffset = { it.utcOffset })
        assertEquals(ClockOutcome.SET, syncClock(inWinter, helsinki) { winter }.outcome)
    }

    @Test
    fun reportsARefusalAndAMismatch() = runTest {
        val (_, refusing) = clockWatch(example, putStatus = 403)
        val refused = syncClock(refusing, helsinki) { winter }
        assertEquals(ClockOutcome.REFUSED, refused.outcome)
        assertEquals(403, refused.status)

        // Die Uhr nimmt den Schreibzugriff an, bleibt aber bei ihrer alten Zeit.
        val (_, deaf) = watch { frame ->
            when (frame.type) {
                FrameType.FETCH -> handle + le16(200) + watchValue(example)
                FrameType.PUT -> handle + le16(200) + ByteArray(2)
                else -> handle + le16(200)
            }
        }
        assertEquals(ClockOutcome.MISMATCH, syncClock(deaf, helsinki) { winter }.outcome)
    }

    // ---- GPS-Hilfsdaten ----

    /** Erfundene Datei mit dem Anfang der echten. */
    private fun assistFile(size: Int = 20_000) = ByteArray(size) { (it * 31 + 7).toByte() }.also { "2a12a002".unhex().copyInto(it) }

    @Test
    fun assistDataIsCutLikeTheOriginalApp() {
        val data = assistFile()
        val puts = gnssPuts(data)
        // Beginn ohne Parameter, dann 44 volle Stücke und ein Rest von 68 Byte
        assertEquals(46, puts.size)
        assertEquals("00", puts[0].hex())
        assertEquals("010d0002" + "204e00" + "c50100" + "c501", puts[1].copyOfRange(0, 12).hex())
        assertEquals("010d0002" + "204e00" + "8a0300" + "c501", puts[2].copyOfRange(0, 12).hex())
        assertEquals("010d0002" + "204e00" + "204e00" + "4400", puts.last().copyOfRange(0, 12).hex())
        assertArrayEquals(data, puts.drop(1).fold(ByteArray(0)) { all, put -> all + put.copyOfRange(12, put.size) })
    }

    @Test
    fun assistDataAgesAfterAFewDays() {
        val today = LocalDate.of(2031, 5, 20)
        assertEquals(true, gnssIsStale("N/A", today))
        assertEquals(false, gnssIsStale("2031-05-20T00:00:00Z", today))
        assertEquals(false, gnssIsStale("2031-05-17T00:00:00Z", today))
        assertEquals(true, gnssIsStale("2031-05-16T00:00:00Z", today))
        assertNull(gnssIsStale("gestern", today))
        assertNull(gnssIsStale(null, today))

        // von Hand ausgelöst: auch ein aktueller Stand wird erneuert, sonst bleibt alles gesperrt
        assertEquals(GnssPlan.CURRENT, gnssPlan(GnssState("2031-05-20T00:00:00Z", 2), today))
        assertEquals(GnssPlan.WRITE, gnssPlan(GnssState("2031-05-20T00:00:00Z", 2), today, force = true))
        assertEquals(GnssPlan.WRITE, gnssPlan(GnssState("N/A", 2), today))
        assertEquals(GnssPlan.WRITE, gnssPlan(GnssState("2031-05-16T00:00:00Z", 2), today))
        assertEquals(GnssPlan.UNKNOWN_FORMAT, gnssPlan(GnssState("N/A", 1), today, force = true))
        assertEquals(GnssPlan.UNKNOWN_FORMAT, gnssPlan(GnssState("N/A", null), today, force = true))
        assertEquals(GnssPlan.UNREADABLE, gnssPlan(GnssState("gestern", 2), today, force = true))
        assertEquals(GnssPlan.UNREADABLE, gnssPlan(GnssState(null, 2), today, force = true))
    }

    @Test
    fun onlyTheKnownFileGoesToTheWatch() {
        assertTrue(gnssFileLooksRight(assistFile()))
        assertFalse(gnssFileLooksRight(assistFile(2_000)))
        assertFalse(gnssFileLooksRight("<html><body>503</body></html>".toByteArray() + ByteArray(20_000)))
    }

    /** Eine Uhr, die Hilfsdaten annimmt: Status 100 je Stück, 200 beim letzten, 202 beim Laden. */
    private fun gnssWatch(date: String, format: Int = 2, failAt: Int = -1): Pair<Watch, Whiteboard> {
        val handles = HashMap<String, String>()
        var received = 0
        var total = -1
        var puts = 0
        return watch { frame ->
            val key = frame.body.copyOfRange(0, minOf(6, frame.body.size)).hex()
            when (frame.type) {
                FrameType.GET -> {
                    val id = "f140%02x018000".format(handles.size + 3)
                    handles[id] = pathOf(frame)
                    id.unhex() + le16(200)
                }
                FrameType.FETCH -> key.unhex() + le16(200) + when (handles[key]) {
                    GNSS_DATE_PATH -> le16(0x000C) + date.toByteArray() + byteArrayOf(0)
                    GNSS_FORMAT_PATH -> le16(0x0003) + byteArrayOf(format.toByte())
                    else -> ByteArray(0)
                }
                FrameType.PUT -> {
                    val status = when {
                        handles[key] == GNSS_LOAD_PATH -> 202
                        puts++ == failAt -> 507
                        frame.body.size == 7 -> 100
                        else -> {
                            total = u8(frame.body, 10) or (u8(frame.body, 11) shl 8) or (u8(frame.body, 12) shl 16)
                            received += u16(frame.body, 16)
                            if (received == total) 200 else 100
                        }
                    }
                    key.unhex() + le16(status) + ByteArray(2)
                }
                else -> key.unhex() + le16(200)
            }
        }
    }

    @Test
    fun readsTheStateOfTheAssistData() = runTest {
        val (fake, whiteboard) = gnssWatch("N/A")
        val state = readGnssState(whiteboard)
        assertEquals("N/A", state.date)
        assertEquals(2, state.format)
        // nur lesend: je Pfad GET, Fetch, Release
        assertEquals(List(2) { listOf(FrameType.GET, FrameType.FETCH, FrameType.RELEASE) }.flatten(), fake.types())

        val (_, dated) = gnssWatch("2031-05-20T00:00:00Z", format = 1)
        val other = readGnssState(dated)
        assertEquals("2031-05-20T00:00:00Z", other.date)
        assertEquals(1, other.format)
    }

    @Test
    fun uploadsTheAssistDataLikeTheOriginalApp() = runTest {
        val data = assistFile()
        val (fake, whiteboard) = gnssWatch("N/A")
        var last = 0 to 0
        uploadGnss(whiteboard, data) { sent, total -> last = sent to total }

        assertEquals(20_000 to 20_000, last)
        // GET Upload/0, Beginn und 45 Stücke, GET Load, PUT; kein Release
        assertEquals(listOf(FrameType.GET) + List(46) { FrameType.PUT } + listOf(FrameType.GET, FrameType.PUT), fake.types())
        assertEquals("0180002b" + GNSS_UPLOAD_PATH.toByteArray().hex(), fake.sent[0].body.hex())
        assertEquals("f14003018000" + "00", fake.sent[1].body.hex())
        assertEquals("f14003018000" + gnssPuts(data)[1].hex(), fake.sent[2].body.hex())
        assertEquals("01800027" + GNSS_LOAD_PATH.toByteArray().hex(), fake.sent[47].body.hex())
        assertEquals("f14004018000" + "00", fake.sent[48].body.hex())
    }

    @Test
    fun uploadStopsAtTheFirstUnexpectedAnswer() = runTest {
        val (fake, whiteboard) = gnssWatch("N/A", failAt = 3)
        assertThrows<WhiteboardException> { uploadGnss(whiteboard, assistFile()) }
        // GET, Beginn, zwei Stücke, das abgelehnte dritte; danach nichts mehr
        assertEquals(listOf(FrameType.GET) + List(4) { FrameType.PUT }, fake.types())

        val (untouched, other) = gnssWatch("N/A")
        assertThrows<WhiteboardException> { uploadGnss(other, ByteArray(20_000)) }
        assertTrue(untouched.sent.isEmpty())
    }

    // ---- Abgleich mit dem Mitschnitt der Original-App (nur lokal) ----

    private fun golden(key: String): String? = Fixtures.golden.getProperty(key)

    @Test
    fun clockMatchesTheCaptureOfTheOriginalApp() {
        val puts = generateSequence(0) { it + 1 }.map { golden("snoop.time.put.$it") }.takeWhile { it != null }.map { it!! }.toList()
        assumeTrue(puts.isNotEmpty(), "kein Mitschnitt der Original-App")
        for (hex in puts) {
            val sent = parseClockParameters(hex.unhex())
            assertNotNull(sent, "PUT der Original-App nicht lesbar")
            // unser Encoder erzeugt dieselben Bytes ...
            assertEquals(hex, clockParameters(sent!!)!!.hex())
            // ... und aus Zeitpunkt und Zone allein entsteht derselbe Wert
            assertEquals(sent, watchClock(Instant.ofEpochSecond(sent.utcTime), ZoneId.of(sent.tzName)))
        }
        val replies = generateSequence(0) { it + 1 }.map { golden("snoop.time.reply.$it") }.takeWhile { it != null }.map { it!! }.toList()
        assertTrue(replies.isNotEmpty())
        for (hex in replies) {
            val read = decodeWatchClock(hex.unhex())
            assertNotNull(read, "Antwort der Uhr nicht lesbar")
            assertEquals(parseClockParameters(puts[0].unhex())!!.copy(utcTime = 0), read!!.copy(utcTime = 0))
        }
    }

    @Test
    fun assistDataMatchesTheCaptureOfTheOriginalApp() {
        val name = golden("snoop.gnss.file")
        assumeTrue(name != null && File(Fixtures.captures, name).isFile, "kein Mitschnitt der Original-App")
        val data = File(Fixtures.captures, name!!).readBytes()
        assertTrue(gnssFileLooksRight(data))
        val puts = gnssPuts(data)
        assertEquals(golden("snoop.gnss.puts")!!.toInt(), puts.size)
        assertEquals(golden("snoop.gnss.digest"), Fixtures.sha256(puts.fold(ByteArray(0)) { all, put -> all + put }))
    }
}
