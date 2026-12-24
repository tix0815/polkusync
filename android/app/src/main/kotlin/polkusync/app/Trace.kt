package polkusync.app

import android.os.SystemClock
import java.io.BufferedWriter
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Rohmitschnitt eines Laufs im selben Format wie am Mac (captures/<label>-*.jsonl):
 * jede gesendete (tx) und empfangene (rx) Characteristic als JSON-Zeile, dazu Notizen.
 * Nur zur Fehlersuche; es bleiben die neuesten fünf Dateien.
 */
class Trace(dir: File, label: String) {
    val file: File
    private val writer: BufferedWriter
    private val start = SystemClock.elapsedRealtime()

    init {
        dir.mkdirs()
        dir.listFiles { f -> f.name.endsWith(".jsonl") }?.sortedBy { it.lastModified() }?.dropLast(4)?.forEach { it.delete() }
        file = File(dir, "$label-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.jsonl")
        writer = file.bufferedWriter()
    }

    private fun seconds(): String = "%.4f".format(java.util.Locale.ROOT, (SystemClock.elapsedRealtime() - start) / 1000.0)

    @Synchronized
    fun record(direction: String, data: ByteArray) {
        val hex = data.joinToString("") { "%02x".format(it) }
        val wall = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
        writer.write("{\"t\": ${seconds()}, \"wall\": \"$wall\", \"dir\": \"$direction\", \"len\": ${data.size}, \"hex\": \"$hex\"}\n")
    }

    @Synchronized
    fun note(text: String) {
        val escaped = buildString {
            for (c in text) {
                when {
                    c == '"' || c == '\\' -> append('\\').append(c)
                    c < ' ' -> append("\\u%04x".format(c.code))
                    else -> append(c)
                }
            }
        }
        writer.write("{\"t\": ${seconds()}, \"note\": \"$escaped\"}\n")
        writer.flush()
    }

    @Synchronized
    fun close() {
        try {
            writer.close()
        } catch (_: java.io.IOException) {
            // Speicher voll o. ä.; der Mitschnitt ist nur eine Hilfe zur Fehlersuche
        }
    }
}
