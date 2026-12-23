package polkusync.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class FramesTest {
    // Testvektoren aus ref/harbour-suuntosync (tests/test_mdswirecodec.cpp), wie im Python-Code geprüft.
    @Test
    fun encodesReferenceVectors() {
        val get = encodeFrame(
            FrameType.GET, 0x04AF,
            byteArrayOf(0x01, 0x80.toByte(), 0x00, 16) + "/Logbook/Entries".toByteArray(),
        )
        assertEquals("7ea50a1400af04018000102f4c6f67626f6f6b2f456e7472696573eecbb1ed7e", get.hex())
        val fetch = encodeFrame(FrameType.FETCH, 0x04C5, "f0240001800000".unhex())
        assertEquals("7ea50d0700c504f0240001800000ffc60b617e", fetch.hex())
    }

    @Test
    fun handshakeIsAValidFrame() {
        val frames = FrameDecoder().feed(HANDSHAKE)
        assertEquals(1, frames.size)
        assertEquals(FrameType.HANDSHAKE, frames[0].type)
        assertEquals(0, frames[0].requestId)
        assertContentEquals(HANDSHAKE, encodeFrame(frames[0].type, 0, frames[0].body))
    }

    @Test
    fun roundTripsEveryByteValueInSmallPieces() {
        val body = ByteArray(256) { it.toByte() }
        val wire = encodeFrame(FrameType.BULK, 0x7E7D, body)
        val decoder = FrameDecoder()
        val frames = wire.toList().chunked(7).flatMap { decoder.feed(it.toByteArray()) }
        assertEquals(1, frames.size)
        assertEquals(0x7E7D, frames[0].requestId)
        assertContentEquals(body, frames[0].body)
        assertEquals(0, decoder.dropped)
    }

    @Test
    fun dropsFramesWithBadCrc() {
        val wire = encodeFrame(FrameType.FETCH, 1, byteArrayOf(1, 2, 3))
        wire[8] = (wire[8].toInt() xor 0x01).toByte()
        val decoder = FrameDecoder()
        assertEquals(0, decoder.feed(wire).size)
        assertEquals(1, decoder.dropped)
    }

    @Test
    fun parsesEntries() {
        val header = ByteArray(26).also { it[14] = 2 }
        fun entry(id: Long, size: Long) = le32(id) + le32(id + 5) + ByteArray(8) + le32(size) + ByteArray(4)
        val entries = parseEntries(header + entry(1700000100, 140264) + entry(1700090200, 259182))
        assertEquals(listOf(1700000100L, 1700090200L), entries.map { it.id })
        assertEquals(listOf(140264L, 259182L), entries.map { it.size })
        assertEquals(0, parseEntries(header + entry(1, 1)).size) // Kopf nennt 2, da ist nur einer
    }
}
