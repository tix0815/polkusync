package polkusync.core

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/*
 * Whiteboard/MDS-Framing. Übertragen aus src/suunto/whiteboard.py, das seinerseits
 * nach ref/harbour-suuntosync (MIT, Copyright (c) 2026 Jarno) portiert ist.
 * Beschreibung des Protokolls: docs/protocol-notes.md.
 */

object FrameType {
    const val BULK = 0x01
    const val GET = 0x0A
    const val RELEASE = 0x0B
    const val FETCH = 0x0D
    const val PUT = 0x0E // Schreibzugriff: nur Uhrzeit, GPS-Hilfsdaten und das Löschen der Schlafdatei (Whiteboard.put)
    const val STREAM_START = 0x10
    const val STREAM_STOP = 0x11
    const val HANDSHAKE = 0x12
    const val HANDSHAKE_ACK = 0x13

    /**
     * Frames dieser Typen sind Anfragen. Kommen sie von der Uhr, sind es ihre
     * eigenen Fragen an das "Handy" und nie die Antwort auf eine unserer Anfragen.
     */
    val REQUESTS = setOf(GET, RELEASE, FETCH, PUT, STREAM_START, STREAM_STOP, HANDSHAKE)
}

private const val DELIM = 0x7E
private const val ESC = 0x7D
private const val SYNC = 0xA5

class Frame(val type: Int, val requestId: Int, val body: ByteArray) {
    /** Antworten tragen nach dem 6-Byte-Handle einen HTTP-artigen Status. */
    val status: Int get() = if (body.size >= 8) u16(body, 6) else 0
}

private fun crc32(data: ByteArray, length: Int = data.size): Long =
    CRC32().apply { update(data, 0, length) }.value

fun encodeFrame(type: Int, requestId: Int, body: ByteArray): ByteArray {
    val inner = ByteArrayOutputStream()
    inner.write(SYNC)
    inner.write(type)
    inner.write(le16(body.size))
    inner.write(le16(requestId))
    inner.write(body)
    inner.write(le32(crc32(inner.toByteArray())))
    val out = ByteArrayOutputStream()
    out.write(DELIM)
    for (b in inner.toByteArray()) {
        val v = b.toInt() and 0xFF
        if (v == DELIM || v == ESC) {
            out.write(ESC)
            out.write(v xor 0x20)
        } else {
            out.write(v)
        }
    }
    out.write(DELIM)
    return out.toByteArray()
}

/** Setzt Frames aus beliebig gestückelten Notifications zusammen. */
class FrameDecoder {
    private val buf = ByteArrayOutputStream()
    private var inFrame = false
    private var escape = false

    /** Frames mit falscher Länge oder CRC. */
    var dropped = 0
        private set

    fun feed(data: ByteArray): List<Frame> {
        val frames = mutableListOf<Frame>()
        for (byte in data) {
            val b = byte.toInt() and 0xFF
            when {
                b == DELIM -> {
                    if (inFrame && buf.size() > 0) {
                        val frame = parse(buf.toByteArray())
                        if (frame != null) frames.add(frame) else dropped++
                    }
                    buf.reset()
                    inFrame = true // ein Delimiter beendet und eröffnet
                    escape = false
                }
                !inFrame -> {}
                escape -> {
                    buf.write(b xor 0x20)
                    escape = false
                }
                b == ESC -> escape = true
                else -> buf.write(b)
            }
        }
        return frames
    }

    private fun parse(raw: ByteArray): Frame? {
        if (raw.size < 10 || u8(raw, 0) != SYNC) return null
        val type = u8(raw, 1)
        val length = u16(raw, 2)
        val requestId = u16(raw, 4)
        if (raw.size != 6 + length + 4) return null
        if (crc32(raw, raw.size - 4) != u32(raw, raw.size - 4)) return null
        return Frame(type, requestId, raw.copyOfRange(6, raw.size - 4))
    }
}

/** Ein Eintrag aus /Logbook/Entries. */
class LogEntry(
    /** Unix-Sekunden des Starts. */
    val id: Long,
    /** Unix-Sekunden. */
    val modified: Long,
    /** 16 Bytes, davon nur die Größe gedeutet. */
    val rest: ByteArray,
) {
    /** Länge von /Data (komprimiert) plus /Summary; Annahme aus zwei Workouts. */
    val size: Long get() = u32(rest, 8)
}

private const val ENTRIES_HEADER = 26
private const val ENTRY_SIZE = 24

/** Antwort auf den Entries-Fetch: 26 Byte Kopf, dann 24-Byte-Sätze. */
fun parseEntries(body: ByteArray): List<LogEntry> {
    if (body.size < ENTRIES_HEADER) return emptyList()
    val count = u16(body, 14)
    if (body.size < ENTRIES_HEADER + count * ENTRY_SIZE) return emptyList()
    return List(count) { i ->
        val at = ENTRIES_HEADER + i * ENTRY_SIZE
        LogEntry(u32(body, at), u32(body, at + 4), body.copyOfRange(at + 8, at + ENTRY_SIZE))
    }
}
