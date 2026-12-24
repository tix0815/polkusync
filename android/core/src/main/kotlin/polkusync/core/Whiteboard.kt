package polkusync.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/*
 * Whiteboard/MDS: Request/Response über BLE. Übertragen aus src/suunto/whiteboard.py.
 *
 * Fast nur lesend: gesendet werden Handshake, GET (Lese-Verb), Fetch, Stream-Start/-Stop
 * und Handle-Freigabe. Gelesen wird das Logbuch (/Logbook/...) und, für die Gesundheitsdaten,
 * je eine Reihe unter /Activity/... (HealthSync.kt).
 *
 * Geschrieben (PUT, 0x0E) wird nur an drei Stellen, jede so, wie die Original-App es an
 * einer Suunto 9 Baro tut (Mitschnitt, docs/protocol-notes.md Abschnitt 13): Uhrzeit und
 * Zeitzone (WatchClock.kt), die GPS-Hilfsdaten (Gnss.kt) und das Löschen der Schlafdatei, die
 * die Uhr für das Lesen des Schlafs anlegt (SleepSync.kt). Eine Anmeldung mit Verb 3 gibt es
 * nur dort, für die beiden Pfade /Dev/FileSystem/Stream und /Dev/FileSystem/FileDelete.
 */

const val WHITEBOARD_SERVICE = "61353090-8231-49cc-b57a-886370740041"
const val WRITE_CHAR = "17816557-5652-417f-909f-3aee61e5fa85"
const val NOTIFY_CHAR = "34802252-7185-4d5d-b431-630e7050e8f0"

/**
 * Wörtlicher Mitschnitt der Original-App (Suunto Race), TYPE=0x12, ReqID 0.
 * Inhalt nicht verstanden; die Uhr antwortet mit TYPE=0x13.
 */
val HANDSHAKE: ByteArray =
    ("7ea5122000000009092016455641100441101000000004010200000000000300" + "000000000000004204a8677e").unhex()

private const val STATUS_CONTINUE = 100
private const val PAGE_HEADER = 19
private const val BULK_HEADER = 22

class WhiteboardException(message: String) : Exception(message)

/** Write Without Response auf die Write-Characteristic; stückelt selbst auf die Paketgröße. */
fun interface Transport {
    suspend fun write(data: ByteArray)
}

/** Eine Sitzung mit der Uhr. Strikt seriell: eine Anfrage, eine Antwort. */
class Whiteboard(private val transport: Transport, private val note: (String) -> Unit = {}) {
    private val lock = Any()
    private val decoder = FrameDecoder()

    // Die Uhr zählt ihre eigenen Anfragen ab 1 aufwärts; wir starten weit
    // darüber, damit sich die Nummern nicht überschneiden.
    private var nextId = 0x0100
    private var pending: Pair<Int, CompletableDeferred<Frame>>? = null
    private var handshake: CompletableDeferred<Frame>? = null
    private val bulk = Channel<Frame>(Channel.UNLIMITED)
    private var held: ByteArray? = null

    suspend fun start() {
        val ack = CompletableDeferred<Frame>()
        synchronized(lock) { handshake = ack }
        transport.write(HANDSHAKE)
        withTimeoutOrNull(10_000) { ack.await() }
            ?: throw WhiteboardException(tr("Die Uhr hat den Handshake nicht beantwortet.", "The watch did not answer the handshake."))
    }

    /** Jede Notification der Notify-Characteristic, in Ankunftsreihenfolge. */
    fun onNotify(data: ByteArray) {
        synchronized(lock) {
            for (frame in decoder.feed(data)) {
                val waiting = pending
                when {
                    frame.type == FrameType.HANDSHAKE_ACK && frame.requestId == 0 -> handshake?.complete(frame)
                    frame.type == FrameType.BULK && frame.requestId == 0 -> bulk.trySend(frame)
                    frame.type in FrameType.REQUESTS -> note(
                        tr("Uhr fragt selbst: Typ 0x%02x ReqID %d %s", "Watch sends a request of its own: type 0x%02x ReqID %d %s").format(frame.type, frame.requestId, frame.body.hex())
                    )
                    waiting != null && waiting.first == frame.requestId && !waiting.second.isCompleted ->
                        waiting.second.complete(frame)
                    else -> note(
                        tr("unerwartet: Typ 0x%02x ReqID %d %s", "unexpected: type 0x%02x ReqID %d %s").format(frame.type, frame.requestId, frame.body.hex())
                    )
                }
            }
        }
    }

    suspend fun request(type: Int, body: ByteArray, timeoutMs: Long = 10_000): Frame {
        val requestId = nextId
        nextId = if (nextId < 0xFFFF) nextId + 1 else 0x0100
        val reply = CompletableDeferred<Frame>()
        synchronized(lock) { pending = requestId to reply }
        try {
            transport.write(encodeFrame(type, requestId, body))
            return withTimeoutOrNull(timeoutMs) { reply.await() }
                ?: throw WhiteboardException(tr("keine Antwort auf Typ 0x%02x (ReqID %d)", "no reply to type 0x%02x (ReqID %d)").format(type, requestId))
        } finally {
            synchronized(lock) { pending = null }
        }
    }

    /** GET (Lese-Verb) ohne Prüfung: die Antwort der Uhr, wie sie kommt. Status 200 heißt, sie hält jetzt einen Handle. */
    suspend fun register(path: String): Frame {
        val raw = path.toByteArray(Charsets.US_ASCII)
        return request(FrameType.GET, byteArrayOf(0x01, 0x80.toByte(), 0x00, raw.size.toByte()) + raw)
    }

    /** Registriert einen Pfad lesend und liefert den 6-Byte-Handle. */
    suspend fun get(path: String): ByteArray {
        val frame = register(path)
        if (frame.status != 200) {
            throw WhiteboardException(tr("GET $path: Status ${frame.status} (${frame.body.hex()})", "GET $path: status ${frame.status} (${frame.body.hex()})"))
        }
        val handle = frame.body.copyOfRange(0, 6)
        note(tr("GET $path -> Handle ${handle.hex()}", "GET $path -> handle ${handle.hex()}"))
        return handle
    }

    /** Für Abläufe außerhalb dieser Klasse: eine Zeile in den Mitschnitt. */
    fun remark(text: String) = note(text)

    /**
     * Fetch mit einem Zeitstempel als Cursor: ein Parameter vom Typ 0x0008 (64 Bit).
     * Ob Sekunden oder Millisekunden gemeint sind, legt die Ressource fest.
     */
    suspend fun fetchSince(handle: ByteArray, cursor: Long): Frame =
        request(FrameType.FETCH, handle + byteArrayOf(0x01, 0x08, 0x00) + le64(cursor))

    /** Fetch ohne Parameter: der Wert einer Ressource, wie die Uhr ihn gerade hat. */
    suspend fun fetch(handle: ByteArray): Frame = request(FrameType.FETCH, handle + byteArrayOf(0x00))

    /**
     * PUT: ein Schreibzugriff auf die Uhr. [parameters] ist alles nach dem Handle: die Anzahl,
     * dann je Parameter Typcode und Wert; ohne Parameter ein einzelnes Nullbyte.
     *
     * Nur für Pfad und Inhalt, die aus einem Mitschnitt der Original-App an dieser Uhr bekannt
     * sind (WatchClock.kt, Gnss.kt, SleepSync.kt). Die Antwort trägt den Status; geprüft wird er vom Aufrufer.
     */
    suspend fun put(handle: ByteArray, parameters: ByteArray): Frame = request(FrameType.PUT, handle + parameters)

    /** Gibt einen Handle frei. Läuft auch nach einem Abbruch noch, damit auf der Uhr nichts belegt bleibt. */
    suspend fun release(handle: ByteArray) = withContext(NonCancellable) {
        try {
            val reply = request(FrameType.RELEASE, handle)
            if (reply.status != 200) note(tr("Freigabe ${handle.hex()}: Status ${reply.status}", "Release ${handle.hex()}: status ${reply.status}"))
        } catch (error: Exception) { // Verbindung weg o. ä.; die Ursache steht schon im Protokoll
            note(tr("Freigabe ${handle.hex()} unbeantwortet: ${error.message}", "Release ${handle.hex()} unanswered: ${error.message}"))
        }
    }

    /**
     * GET auf /Logbook/byId/...; gibt danach den vorherigen Handle frei.
     *
     * Jedes GET hält einen Handle, nach etwa 30 verweigert die Uhr. Regel der
     * Original-App: nach jedem weiteren GET den Handle des vorherigen lösen.
     */
    private suspend fun getLogbook(path: String): ByteArray {
        val handle = get(path)
        val previous = held
        held = handle
        if (previous != null && !previous.contentEquals(handle)) {
            try {
                val reply = request(FrameType.RELEASE, previous)
                if (reply.status != 200) note(tr("Freigabe ${previous.hex()}: Status ${reply.status}", "Release ${previous.hex()}: status ${reply.status}"))
            } catch (error: WhiteboardException) {
                note(tr("Freigabe ${previous.hex()} unbeantwortet: ${error.message}", "Release ${previous.hex()} unanswered: ${error.message}"))
            }
        }
        return handle
    }

    suspend fun listEntries(): List<LogEntry> {
        val handle = get("/Logbook/Entries")
        val entries = LinkedHashMap<Long, LogEntry>()
        // Erste Seite wie in der Referenz: Handle mit f0 vorn, keine Parameter.
        var fetchHandle = byteArrayOf(0xF0.toByte()) + handle.copyOfRange(1, 3) + byteArrayOf(0x01, 0x80.toByte(), 0x00)
        var params = byteArrayOf(0x00)
        for (page in 0 until 16) {
            val frame = request(FrameType.FETCH, fetchHandle + params)
            val new = parseEntries(frame.body).filter { it.id !in entries }
            for (entry in new) entries[entry.id] = entry
            note(tr("Entries Seite $page: ${new.size} neu, ${frame.body.size} Byte, Status ${frame.status}", "Entries page $page: ${new.size} new, ${frame.body.size} bytes, status ${frame.status}"))
            if (frame.status != STATUS_CONTINUE || new.isEmpty()) {
                if (entries.isEmpty() && frame.status != 200) {
                    throw WhiteboardException(tr("Entries: Status ${frame.status} (${frame.body.hex()})", "Entries: status ${frame.status} (${frame.body.hex()})"))
                }
                break
            }
            // Folgeseite: Cursor ist die letzte gesehene ID, Typcode 0x0007.
            fetchHandle = handle
            params = byteArrayOf(0x01, 0x07, 0x00) + le32(new.last().id)
        }
        return entries.values.sortedBy { it.id }
    }

    /** /Summary und /Descriptors: Seiten zu je 19 Byte Kopf + Nutzdaten. */
    suspend fun readPaged(path: String): ByteArray {
        val handle = getLogbook(path)
        var out = ByteArray(0)
        while (true) {
            val frame = request(FrameType.FETCH, handle + byteArrayOf(0x01, 0x06, 0x00) + le32(out.size.toLong()))
            if (frame.body.size < PAGE_HEADER) {
                if (frame.status in 200..299) break
                throw WhiteboardException(tr("$path @ ${out.size}: Status ${frame.status} (${frame.body.hex()})", "$path @ ${out.size}: status ${frame.status} (${frame.body.hex()})"))
            }
            val payload = frame.body.copyOfRange(PAGE_HEADER, frame.body.size)
            val declared = u16(frame.body, 11)
            if (declared != payload.size) {
                note(tr("$path @ ${out.size}: Kopf nennt $declared Byte, Seite hat ${payload.size}", "$path @ ${out.size}: header says $declared bytes, page has ${payload.size}"))
            }
            out += payload
            if (frame.status != STATUS_CONTINUE || payload.isEmpty()) break
        }
        return out
    }

    /** /Data: GET, Stream-Start, Chunk-Flut bis 2 s Stille, Stream-Stop. */
    suspend fun readBulk(path: String, progress: ((Int) -> Unit)? = null): ByteArray {
        val handle = getLogbook(path)
        while (bulk.tryReceive().isSuccess) {
            // Reste eines früheren Streams verwerfen
        }
        val started = request(FrameType.STREAM_START, handle + byteArrayOf(0x00))
        note(tr("Stream-Start $path: Typ 0x%02x Status %d %s", "Stream start $path: type 0x%02x status %d %s").format(started.type, started.status, started.body.hex()))
        val out = java.io.ByteArrayOutputStream()
        var problem: String? = null
        var wait = 6_000L // bis zum ersten Chunk großzügiger als zwischen Chunks
        try {
            while (true) {
                val frame = withTimeoutOrNull(wait) { bulk.receive() } ?: break
                wait = 2_000L
                val body = frame.body
                if (body.size < BULK_HEADER) {
                    problem = tr("Bulk-Chunk zu kurz: ${body.hex()}", "Bulk chunk too short: ${body.hex()}")
                    break
                }
                val offset = u32(body, 10)
                val size = u16(body, 14)
                if (offset != out.size().toLong() || BULK_HEADER + size > body.size) {
                    problem = tr("Lücke im Bulk-Stream: erwartet Offset ${out.size()}, bekommen $offset (+$size)", "Gap in the bulk stream: expected offset ${out.size()}, got $offset (+$size)")
                    break
                }
                out.write(body, BULK_HEADER, size)
                progress?.invoke(out.size())
            }
        } finally {
            // Pflicht: ohne Stop liefert kein weiterer /Data-Abruf mehr Daten.
            withContext(NonCancellable) {
                try {
                    val stopped = request(FrameType.STREAM_STOP, handle + byteArrayOf(0x00))
                    note(tr("Stream-Stop: Typ 0x%02x Status %d", "Stream stop: type 0x%02x status %d").format(stopped.type, stopped.status))
                } catch (error: Exception) { // Verbindung weg o. ä.; Ursache steht oben
                    note(tr("Stream-Stop unbeantwortet: ${error.message}", "Stream stop unanswered: ${error.message}"))
                }
            }
        }
        problem?.let { throw WhiteboardException(it) }
        if (out.size() == 0) {
            throw WhiteboardException(tr("$path: keine Bulk-Daten (Start-Status ${started.status})", "$path: no bulk data (start status ${started.status})"))
        }
        if (decoder.dropped > 0) note(tr("${decoder.dropped} Frames mit CRC-/Längenfehler verworfen", "${decoder.dropped} frames with CRC or length errors dropped"))
        return out.toByteArray()
    }
}
