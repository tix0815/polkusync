package polkusync.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import polkusync.core.PullListener
import polkusync.core.PullResult
import polkusync.core.RawStore
import polkusync.core.Texts
import polkusync.core.Whiteboard
import polkusync.core.WhiteboardException
import polkusync.core.exportWorkout
import polkusync.core.pullEntries
import polkusync.core.tr

/** Hochzählen, wenn sich der Inhalt von GPX oder FIT ändert (zuletzt: Kennzahlen der Uhr, Höhenkorrektur). */
const val EXPORT_VERSION = "2"

fun exportsDir(context: Context) = File(context.filesDir, "exports")

/**
 * Hat sich geändert, was in GPX oder FIT steht, werden die alten Exportdateien
 * gelöscht; sie entstehen beim nächsten Export neu. true = es wurde aufgeräumt.
 */
@Synchronized
fun dropStaleExports(context: Context): Boolean {
    val dir = exportsDir(context)
    val versionFile = File(dir, ".version")
    val known = runCatching { versionFile.readText().trim() }.getOrNull()
    if (known == EXPORT_VERSION) return false
    val old = dir.listFiles()?.filter { it.name.endsWith(".gpx") || it.name.endsWith(".fit") } ?: emptyList()
    old.forEach { it.delete() }
    dir.mkdirs()
    versionFile.writeText(EXPORT_VERSION)
    return old.isNotEmpty()
}

/** Was die Oberfläche vom Abruf erfährt. Aufrufe kommen von einem Hintergrund-Thread. */
interface SyncOutput {
    /** Eine Zeile fürs Protokoll. */
    fun line(text: String)

    /** Der aktuelle Stand, überschreibt den vorigen. */
    fun status(text: String)
}

private const val TAG = "PolkuSync"
/** Startzeit eines Workouts im Protokoll: 18.05.2025 09:30 bzw. 2025-05-18 09:30. */
private fun localTime(epochSeconds: Long): String =
    DateTimeFormatter.ofPattern(tr("dd.MM.yyyy HH:mm", "yyyy-MM-dd HH:mm")).withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochSecond(epochSeconds))

private fun kb(bytes: Number): String = String.format(Texts.locale, "%.0f kB", bytes.toDouble() / 1000)

private fun whole(value: Double): String = String.format(Locale.ROOT, "%.0f", value)

/**
 * Ein kompletter Abruf wie `suunto sync` am Mac: alles holen, was die Uhr hat und
 * hier fehlt, dann GPX und FIT schreiben und nach Download/PolkuSync kopieren.
 *
 * [verify] macht daraus einen Prüfabruf: Alle Einträge der Uhr werden noch einmal
 * gelesen und Byte für Byte mit den gespeicherten Rohdaten verglichen. Dabei wird
 * nichts gespeichert und nichts überschrieben; auf der Uhr wird wie immer nur gelesen.
 */
class SyncRun(private val context: Context, private val output: SyncOutput, private val verify: Boolean = false) {
    private val store = RawStore(File(context.filesDir, "captures"))
    private val exports = exportsDir(context)
    private val publisher = Publisher(context)
    private val publish = App.instance.settings.publish.value

    private fun say(text: String) = output.line(text)

    private fun status(text: String) = output.status(text)

    /** Liefert eine Zusammenfassung; wirft, wenn der Abruf nicht durchlief. */
    suspend fun run(): String = withContext(Dispatchers.Default) {
        if (verify) return@withContext verifyRun()
        var failure: Exception? = null
        var result: PullResult? = null
        var onWatch = 0
        try {
            val pulled = pull()
            onWatch = pulled.first
            result = pulled.second
        } catch (error: WatchException) {
            failure = error
        } catch (error: WhiteboardException) {
            failure = error
        }
        // Auch wenn die Uhr nicht erreichbar war: was schon hier liegt, wird exportiert.
        status(tr("Exportiere …", "Exporting …"))
        val exported = exportAndPublish()
        failure?.let { throw it }
        val summary = buildString {
            val fetched = result!!.done.size
            append(if (fetched == 1) tr("1 neues Workout geholt", "1 new workout fetched") else tr("$fetched neue Workouts geholt", "$fetched new workouts fetched"))
            append(tr(" (die Uhr hat $onWatch)", " (the watch has $onWatch)"))
            if (exported > 0) append(tr(", $exported Dateien nach Download/${Publisher.FOLDER} kopiert", ", $exported files copied to Download/${Publisher.FOLDER}"))
            append(".")
            if (result.failed.isNotEmpty()) append(tr(" ${result.failed.size} unvollständig übertragen – bitte noch einmal versuchen.", " ${result.failed.size} transferred incompletely – please try again."))
        }
        say(summary)
        summary
    }

    private suspend fun verifyRun(): String {
        val scratch = RawStore(File(context.cacheDir, "pruefabruf"))
        scratch.dir.deleteRecursively()
        try {
            say(tr("Prüfabruf: Alle Workouts werden noch einmal von der Uhr gelesen, gespeichert wird nichts.", "Verification: every workout is read from the watch once more; nothing is saved."))
            val started = SystemClock.elapsedRealtime()
            val (onWatch, result) = pull(scratch)
            val seconds = (SystemClock.elapsedRealtime() - started) / 1000.0
            status(tr("Vergleiche …", "Comparing …"))
            var same = 0
            var differ = 0
            var unknown = 0
            var bytes = 0L
            for (id in result.done) {
                var equal = true
                var known = true
                for ((_, suffix) in RawStore.PARTS) {
                    val name = RawStore.rawName(id, suffix)
                    val fresh = scratch.file(name).readBytes()
                    bytes += fresh.size
                    val kept = store.file(name)
                    when {
                        !kept.exists() -> known = false
                        !kept.readBytes().contentEquals(fresh) -> {
                            equal = false
                            say(tr("  $name weicht ab: jetzt ${fresh.size} Byte, gespeichert ${kept.length()} Byte.", "  $name differs: now ${fresh.size} bytes, stored ${kept.length()} bytes."))
                        }
                    }
                }
                val time = localTime(id)
                when {
                    !known -> { unknown++; say(tr("  $time: hier noch nicht gespeichert (ein normaler Abruf holt es).", "  $time: not stored here yet (a normal sync fetches it).")) }
                    equal -> { same++; say(tr("  $time: bytegleich mit den gespeicherten Rohdaten.", "  $time: byte-identical to the stored raw data.")) }
                    else -> differ++
                }
            }
            val summary = buildString {
                val count = result.done.size
                append(tr("Prüfabruf: ", "Verification: "))
                append(if (count == 1) tr("1 Workout", "1 workout") else tr("$count Workouts", "$count workouts"))
                append(tr(" erneut gelesen (${kb(bytes)} in ${whole(seconds)} s; die Uhr hat $onWatch). ", " read again (${kb(bytes)} in ${whole(seconds)} s; the watch has $onWatch). "))
                append(tr("$same bytegleich mit den gespeicherten Rohdaten", "$same byte-identical to the stored raw data"))
                if (differ > 0) append(tr(", $differ WEICHEN AB", ", $differ DIFFER"))
                if (unknown > 0) append(tr(", $unknown hier noch nicht gespeichert", ", $unknown not stored here yet"))
                append(".")
                if (result.failed.isNotEmpty()) append(tr(" ${result.failed.size} unvollständig übertragen.", " ${result.failed.size} transferred incompletely."))
            }
            say(summary)
            return summary
        } finally {
            scratch.dir.deleteRecursively()
        }
    }

    /** Holt nach [target], was dort fehlt; im Normalfall sind das die gespeicherten Rohdaten. */
    private suspend fun pull(target: RawStore = store): Pair<Int, PullResult> {
        val trace = Trace(File(context.filesDir, "logs"), if (verify) "pruef" else "sync")
        val link = WatchLink(context, ::say, trace)
        try {
            status(tr("Suche die Uhr …", "Looking for the watch …"))
            val device = link.find()
            say(tr("Uhr gefunden.", "Watch found."))
            status(tr("Verbinde …", "Connecting …"))
            val whiteboard = Whiteboard(link) { trace.note(it) }
            link.onNotify = whiteboard::onNotify
            link.connect(device)
            return link.whileConnected {
                whiteboard.start()
                say(tr("Verbunden, Handshake beantwortet.", "Connected, handshake answered."))
                link.awaitBonded()
                status(tr("Lese das Logbuch …", "Reading the logbook …"))
                val entries = whiteboard.listEntries()
                val missing = entries.filter { !target.isComplete(it.id) }
                say(
                    if (verify) tr("Die Uhr hat ${entries.size} Einträge; alle werden noch einmal gelesen.", "The watch has ${entries.size} entries; all of them are read again.")
                    else tr("Die Uhr hat ${entries.size} Einträge, ${missing.size} davon fehlen hier.", "The watch has ${entries.size} entries, ${missing.size} of them are missing here."),
                )
                var index = 0
                var started = 0L
                var shown = 0L
                val listener = object : PullListener {
                    override fun entryStarted(id: Long) {
                        index++
                        started = SystemClock.elapsedRealtime()
                        say(tr("Hole ${localTime(id)} ($index von ${missing.size}) …", "Fetching ${localTime(id)} ($index of ${missing.size}) …"))
                        status(tr("Workout $index von ${missing.size}: Kopfdaten …", "Workout $index of ${missing.size}: header …"))
                    }

                    override fun progress(id: Long, received: Int, expected: Long) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - shown < 300) return
                        shown = now
                        val percent = if (expected > 0) " (${received * 100L / expected} %)" else ""
                        status(tr("Workout $index von ${missing.size}: ${kb(received)}$percent", "Workout $index of ${missing.size}: ${kb(received)}$percent"))
                    }

                    override fun saved(name: String, bytes: Int) {
                        if (name.endsWith(".data.heatshrink")) {
                            val seconds = (SystemClock.elapsedRealtime() - started) / 1000.0
                            say("  ${kb(bytes)} in ${whole(seconds)} s ${if (verify) tr("gelesen", "read") else tr("gespeichert", "saved")}.")
                        }
                    }

                    override fun notSaved(id: Long, reason: String) = say(tr("  NICHT gespeichert: $reason", "  NOT saved: $reason"))
                }
                entries.size to pullEntries(whiteboard, entries, entries.map { it.id }, target, listener)
            }
        } finally {
            link.close()
            trace.close()
        }
    }

    /** Schreibt fehlende Exporte und kopiert Rohdaten und Exporte in den Download-Ordner. */
    private fun exportAndPublish(): Int {
        var count = 0
        if (dropStaleExports(context)) say(tr("Exportformat hat sich geändert: GPX und FIT werden neu geschrieben.", "The export format has changed: GPX and FIT are written again."))
        for (id in store.completeIds()) {
            try {
                for (file in exportWorkout(store, id, exports, skipExported = true)) say(tr("Exportiert: ${file.name}", "Exported: ${file.name}"))
                if (publish) {
                    for ((_, suffix) in RawStore.PARTS) publisher.publish(store.file(RawStore.rawName(id, suffix)), "roh")
                }
            } catch (error: Exception) {
                Log.e(TAG, "Export $id", error)
                say(tr("Export von $id fehlgeschlagen: ${error.message}", "Export of $id failed: ${error.message}"))
            }
        }
        if (!publish) return 0
        for (file in exports.listFiles()?.filter { !it.name.startsWith(".") }?.sortedBy { it.name } ?: emptyList()) {
            try {
                if (publisher.publish(file)) count++
            } catch (error: Exception) {
                Log.e(TAG, "Kopie ${file.name}", error)
                say(tr("Kopie von ${file.name} fehlgeschlagen: ${error.message}", "Copy of ${file.name} failed: ${error.message}"))
            }
        }
        return count
    }
}
