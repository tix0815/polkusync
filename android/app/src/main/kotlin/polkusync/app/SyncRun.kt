package polkusync.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import polkusync.core.ClockOutcome
import polkusync.core.GnssPlan
import polkusync.core.PullListener
import polkusync.core.PullResult
import polkusync.core.RawStore
import polkusync.core.SbemException
import polkusync.core.SleepOutcome
import polkusync.core.Texts
import polkusync.core.Whiteboard
import polkusync.core.WhiteboardException
import polkusync.core.exportWorkout
import polkusync.core.gnssIsStale
import polkusync.core.gnssPlan
import polkusync.core.writesKnownFor
import polkusync.core.pullActivity
import polkusync.core.pullEntries
import polkusync.core.decodeSleep
import polkusync.core.pullRecovery
import polkusync.core.pullSleepFile
import polkusync.core.sleepNights
import polkusync.core.readGnssState
import polkusync.core.syncClock
import polkusync.core.tr
import polkusync.core.uploadGnss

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

/** Eine Abweichung in Worten: 14 s, 3 min, 2 h 5 min, 21 Tage 4 h. */
private fun span(seconds: Long): String {
    val s = kotlin.math.abs(seconds)
    return when {
        s < 60 -> "$s s"
        s < 3_600 -> "${s / 60} min"
        s < 86_400 -> "${s / 3_600} h ${s % 3_600 / 60} min"
        else -> tr("${s / 86_400} Tage ${s % 86_400 / 3_600} h", "${s / 86_400} days ${s % 86_400 / 3_600} h")
    }
}

/** "die Uhr ging 3 min nach" bzw. "stimmte auf 1 s". */
private fun drift(aheadSeconds: Long): String = when {
    kotlin.math.abs(aheadSeconds) <= 2 -> tr("sie stimmte schon", "it was already right")
    aheadSeconds > 0 -> tr("sie ging ${span(aheadSeconds)} vor", "it was ${span(aheadSeconds)} fast")
    else -> tr("sie ging ${span(aheadSeconds)} nach", "it was ${span(aheadSeconds)} slow")
}

/** So weit zurück fragt der erste Abruf der Gesundheitsdaten. Wie viel die Uhr aufbewahrt, ist nicht bekannt. */
private const val HEALTH_FIRST_DAYS = 30L

/**
 * Jeder weitere Abruf setzt so weit vor dem neuesten gespeicherten Satz an. Der letzte Block
 * eines Abrufs kann noch unfertig gewesen sein; so wird er noch einmal gelesen und ersetzt.
 */
private const val HEALTH_REREAD_MS = 20 * 60_000L

/** So lange wartet die App nach dem Schreiben darauf, dass die Uhr einen Stand nennt (Annahme; gesehen ist nur "N/A" nach 0,3 s). */
private const val GNSS_SETTLE_MS = 60_000L

/** Was ein Lauf an der Uhr tun soll. */
enum class SyncMode {
    /** Der normale Abruf. */
    SYNC,

    /** Prüfabruf: alles noch einmal lesen und vergleichen, nichts speichern, nichts schreiben. */
    VERIFY,

    /** Nur die GPS-Hilfsdaten, von Hand ausgelöst: schreibt sie auch bei aktuellem Stand der Uhr. */
    GNSS,
}

/**
 * Ein kompletter Abruf wie `suunto sync` am Mac: alles holen, was die Uhr hat und
 * hier fehlt, dann GPX und FIT schreiben und nach Download/PolkuSync kopieren.
 *
 * [verify] macht daraus einen Prüfabruf: Alle Einträge der Uhr werden noch einmal
 * gelesen und Byte für Byte mit den gespeicherten Rohdaten verglichen. Dabei wird
 * nichts gespeichert und nichts überschrieben, und auf der Uhr wird nur gelesen.
 *
 * Der normale Abruf schreibt an zwei Stellen auf die Uhr, wenn es eingeschaltet ist: Uhrzeit
 * und Zeitzone (core/WatchClock.kt) und die GPS-Hilfsdaten (core/Gnss.kt). Beides kommt nach
 * den Workouts und den Gesundheitsdaten, damit ein Fehler dort das Lesen nicht aufhält.
 *
 * [SyncMode.GNSS] ist kein Abruf: Der Lauf verbindet sich und erneuert nur die GPS-Hilfsdaten.
 */
class SyncRun(private val context: Context, private val output: SyncOutput, private val mode: SyncMode = SyncMode.SYNC) {
    private val verify = mode == SyncMode.VERIFY
    private val store = RawStore(File(context.filesDir, "captures"))
    private val exports = exportsDir(context)
    private val publisher = Publisher(context)
    private val publish = App.instance.settings.publish.value

    /** Was der Abruf der Gesundheitsdaten ergeben hat, für die Zusammenfassung; null, wenn er nicht lief. */
    private var healthNote: String? = null

    /** Was das Stellen der Uhr und die GPS-Hilfsdaten ergeben haben; null, wenn es nichts zu sagen gibt. */
    private var sleepNote: String? = null
    private var clockNote: String? = null
    private var gnssNote: String? = null

    /** Geschrieben wird nur auf das Modell, an dem die Schreibzugriffe mitgeschnitten sind. */
    private var mayWrite = false

    private fun say(text: String) = output.line(text)

    private fun status(text: String) = output.status(text)

    /** Liefert eine Zusammenfassung; wirft, wenn der Abruf nicht durchlief. */
    suspend fun run(): String = withContext(Dispatchers.Default) {
        if (verify) return@withContext verifyRun()
        if (mode == SyncMode.GNSS) return@withContext gnssRun()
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
            healthNote?.let { append(" ").append(it) }
            sleepNote?.let { append(" ").append(it) }
            clockNote?.let { append(" ").append(it) }
            gnssNote?.let { append(" ").append(it) }
        }
        say(summary)
        summary
    }

    /**
     * Liest nach den Workouts die Gesundheitsdaten: Tagesaktivität, dann Ressourcen. Die beiden
     * hängen nicht voneinander ab; scheitert eines, kommt das andere trotzdem an die Reihe, und
     * der Abruf der Workouts gilt weiter als gelungen. Auf der Uhr wird nur gelesen.
     */
    private suspend fun pullHealth(whiteboard: Whiteboard) {
        val app = App.instance
        // Nur der Bestand von der Uhr: Importierte Daten dürfen nicht verschieben, ab wann gelesen wird.
        val known = app.health.fromWatch()
        val now = System.currentTimeMillis()
        val firstCursor = now - HEALTH_FIRST_DAYS * 86_400_000L
        val notes = ArrayList<String>()

        status(tr("Lese die Tagesaktivität …", "Reading the daily activity …"))
        try {
            val since = known.activity.lastOrNull()?.let { it.rawTimeMs - HEALTH_REREAD_MS } ?: firstCursor
            val started = SystemClock.elapsedRealtime()
            var shown = 0L
            val pull = pullActivity(whiteboard, since) { count, newestMs ->
                val at = SystemClock.elapsedRealtime()
                if (at - shown >= 300) {
                    shown = at
                    status(tr("Tagesaktivität: $count Blöcke, bis ${localTime(newestMs / 1000)}", "Daily activity: $count blocks, up to ${localTime(newestMs / 1000)}"))
                }
            }
            val added = app.health.addActivity(pull.records)
            val seconds = (SystemClock.elapsedRealtime() - started) / 1000.0
            say(tr("Tagesaktivität: ${pull.records.size} Blöcke zu 10 Minuten gelesen, $added davon neu (${pull.fragments} Abrufe, ${whole(seconds)} s).", "Daily activity: ${pull.records.size} ten-minute blocks read, $added of them new (${pull.fragments} requests, ${whole(seconds)} s)."))
            if (!pull.complete) say(tr("  Das war noch nicht alles; der nächste Abruf holt den Rest.", "  That was not everything yet; the next sync fetches the rest."))
            notes.add(if (added == 1) tr("1 neuer Block Tagesaktivität", "1 new block of daily activity") else tr("$added neue Blöcke Tagesaktivität", "$added new blocks of daily activity"))
        } catch (error: WhiteboardException) {
            say(tr("Tagesaktivität nicht gelesen: ${error.message}", "Daily activity not read: ${error.message}"))
            notes.add(tr("Tagesaktivität nicht lesbar", "daily activity not readable"))
        }

        status(tr("Lese die Ressourcen …", "Reading the resources …"))
        try {
            val since = known.recovery.lastOrNull()?.let { it.timeS - HEALTH_REREAD_MS / 1000 } ?: (firstCursor / 1000)
            val pull = pullRecovery(whiteboard, since)
            val added = app.health.addRecovery(pull.records)
            say(tr("Ressourcen: ${pull.records.size} Werte gelesen, $added davon neu.", "Resources: ${pull.records.size} values read, $added of them new."))
            if (added > 0) notes.add(tr("$added neue Ressourcen-Werte", "$added new resource values"))
        } catch (error: WhiteboardException) {
            say(tr("Ressourcen nicht gelesen: ${error.message}", "Resources not read: ${error.message}"))
        }

        healthNote = tr("Gesundheit: ${notes.joinToString(", ")}.", "Health: ${notes.joinToString(", ")}.")
    }

    /**
     * Liest den Schlaf: Die Uhr legt dafür eine Datei an, die App liest sie und löscht sie auf der
     * Uhr wieder, wie die Suunto-App. Die Uhr liefert jedes Mal alles, was sie hat.
     */
    private suspend fun pullSleep(whiteboard: Whiteboard) {
        val app = App.instance
        status(tr("Lese den Schlaf …", "Reading sleep …"))
        try {
            val started = SystemClock.elapsedRealtime()
            var shown = 0L
            val check = app.settings.sleepDeleteCheck < 0
            val pull = pullSleepFile(whiteboard, checkDeleted = check) { bytes ->
                val at = SystemClock.elapsedRealtime()
                if (at - shown >= 300) {
                    shown = at
                    status(tr("Schlaf: ${kb(bytes)} gelesen", "Sleep: ${kb(bytes)} read"))
                }
            }
            val file = pull.file
            when {
                pull.outcome == SleepOutcome.UNKNOWN_WATCH -> {
                    sleepNote = tr("Schlaf: Diese Uhr gibt ihn nicht auf dem bekannten Weg heraus (Status ${pull.status}).", "Sleep: this watch does not hand it out the known way (status ${pull.status}).")
                }
                pull.outcome == SleepOutcome.NO_FILE || file == null -> {
                    sleepNote = tr("Schlaf: Die Uhr hat keine Datei angelegt (Status ${pull.status}).", "Sleep: the watch created no file (status ${pull.status}).")
                }
                else -> {
                    val seconds = (SystemClock.elapsedRealtime() - started) / 1000.0
                    val records = decodeSleep(file)
                    val added = app.health.addSleep(records)
                    val nights = sleepNights(records, ZoneId.systemDefault()).size
                    say(tr("Schlaf: ${kb(file.size)} in ${whole(seconds)} s gelesen (${pull.fragments} Abrufe), ${records.size} Abschnitte aus $nights Nächten, $added davon neu.", "Sleep: ${kb(file.size)} read in ${whole(seconds)} s (${pull.fragments} requests), ${records.size} segments from $nights nights, $added of them new."))
                    sleepNote = when {
                        added == 0 -> tr("Schlaf: nichts Neues.", "Sleep: nothing new.")
                        added == 1 -> tr("Schlaf: 1 neuer Abschnitt.", "Sleep: 1 new segment.")
                        else -> tr("Schlaf: $added neue Abschnitte.", "Sleep: $added new segments.")
                    }
                    if (!pull.deleted) {
                        sleepNote += tr(" Die Datei auf der Uhr ließ sich nicht löschen.", " The file on the watch could not be deleted.")
                    }
                    pull.afterDelete?.let { after ->
                        app.settings.sleepDeleteCheck = after
                        // 100 oder 200 hieße: Die Datei ist noch da, das Löschen hat nicht gewirkt.
                        say(
                            if (after == 100 || after == 200) tr("Schlaf: Die Uhr hat das Löschen bestätigt, gibt die Datei danach aber noch heraus (Status $after).", "Sleep: the watch confirmed the deletion but still hands out the file afterwards (status $after).")
                            else tr("Schlaf: Nach dem Löschen ist die Datei auf der Uhr nicht mehr lesbar (Status $after).", "Sleep: after the deletion the file on the watch can no longer be read (status $after)."),
                        )
                    }
                }
            }
        } catch (error: WhiteboardException) {
            sleepNote = tr("Schlaf nicht gelesen: ${error.message}.", "Sleep not read: ${error.message}.")
        } catch (error: SbemException) {
            sleepNote = tr("Schlafdatei nicht lesbar: ${error.message}.", "Sleep file not readable: ${error.message}.")
        }
        sleepNote?.let { say(it) }
    }

    /**
     * Stellt Uhrzeit und Zeitzone der Uhr nach dem Handy. Ein Schreibzugriff, in genau der Form
     * der Suunto-App; was nicht mitgeschnitten ist, wird nicht geschrieben, nur gemeldet.
     */
    private suspend fun setClock(whiteboard: Whiteboard) {
        status(tr("Stelle die Uhrzeit …", "Setting the time …"))
        try {
            val zone = ZoneId.systemDefault()
            // Auch in der Sommerzeit: vom Nutzer am 2026-12-24 freigegeben, obwohl nur der Winter mitgeschnitten ist.
            val result = syncClock(whiteboard, zone, summerToo = true)
            val was = result.aheadSeconds?.let { drift(it) }
            clockNote = when (result.outcome) {
                ClockOutcome.SET -> tr("Uhrzeit gestellt ($was).", "Time set ($was).")
                ClockOutcome.UNKNOWN_WATCH -> tr("Uhrzeit nicht gestellt: Diese Uhr macht ihre Zeitangabe anders als die Testuhr.", "Time not set: this watch reports its time differently from the test watch.")
                ClockOutcome.UNSUPPORTED_ZONE -> tr("Uhrzeit nicht gestellt: Für die Zeitzone ${zone.id} ist nicht bekannt, was die Suunto-App schreibt ($was).", "Time not set: for the time zone ${zone.id} it is not known what the Suunto app writes ($was).")
                ClockOutcome.SUMMER_UNVERIFIED -> tr("Uhrzeit nicht gestellt: Was die Suunto-App in der Sommerzeit schreibt, ist noch nicht mitgeschnitten ($was).", "Time not set: what the Suunto app writes during summer time has not been captured yet ($was).")
                ClockOutcome.REFUSED -> tr("Uhrzeit nicht gestellt: Die Uhr hat mit Status ${result.status} abgelehnt.", "Time not set: the watch refused with status ${result.status}.")
                ClockOutcome.MISMATCH ->
                    if (result.localOffset != null && result.localOffset != result.phoneOffset) {
                        tr("Uhrzeit geschrieben, aber die Uhr rechnet mit ${result.localOffset} min Versatz statt ${result.phoneOffset}. Bitte an der Uhr nachsehen.", "Time written, but the watch uses an offset of ${result.localOffset} min instead of ${result.phoneOffset}. Please check on the watch.")
                    } else {
                        tr("Uhrzeit geschrieben, aber die Uhr meldet danach etwas anderes. Bitte an der Uhr nachsehen.", "Time written, but afterwards the watch reports something else. Please check on the watch.")
                    }
            }
            say(clockNote!!)
        } catch (error: WhiteboardException) {
            clockNote = tr("Uhrzeit nicht gestellt: ${error.message}", "Time not set: ${error.message}")
            say(clockNote!!)
        }
    }

    /**
     * Erneuert die GPS-Hilfsdaten der Uhr, wenn sie veraltet sind: fragt die Uhr nach Stand und
     * Format, lädt die Datei (der dritte Netzzugriff der App) und schreibt sie unverändert auf die Uhr.
     *
     * [force]: von Hand ausgelöst, schreibt auch bei aktuellem Stand (core/Gnss.kt, `gnssPlan`).
     * Liefert, was dabei herauskam, als einen Satz.
     */
    private suspend fun updateGnss(whiteboard: Whiteboard, force: Boolean = false): String {
        status(tr("Prüfe die GPS-Hilfsdaten …", "Checking the GPS assistance data …"))
        try {
            val state = readGnssState(whiteboard)
            when (gnssPlan(state, LocalDate.now(ZoneOffset.UTC), force)) {
                GnssPlan.UNKNOWN_FORMAT ->
                    return tr("GPS-Hilfsdaten: Die Uhr meldet Format ${state.format}; dafür ist der Ablauf nicht bekannt, nichts geschrieben.", "GPS assistance data: the watch reports format ${state.format}; the procedure for it is not known, nothing written.").also(::say)
                GnssPlan.UNREADABLE ->
                    return tr("GPS-Hilfsdaten: Stand der Uhr nicht lesbar (${state.date}), nichts geschrieben.", "GPS assistance data: the watch's date is not readable (${state.date}), nothing written.").also(::say)
                GnssPlan.CURRENT ->
                    return tr("GPS-Hilfsdaten der Uhr sind aktuell (Stand ${state.date?.take(10)}).", "The watch's GPS assistance data is current (date ${state.date?.take(10)}).").also(::say)
                GnssPlan.WRITE -> say(tr("GPS-Hilfsdaten der Uhr: Stand ${state.date?.take(10)}.", "GPS assistance data on the watch: date ${state.date?.take(10)}."))
            }
            status(tr("Lade die GPS-Hilfsdaten …", "Downloading the GPS assistance data …"))
            val data = try {
                withContext(Dispatchers.IO) { GnssFile(context).load() }
            } catch (error: IOException) {
                gnssNote = tr("GPS-Hilfsdaten nicht geladen: ${error.message}.", "GPS assistance data not downloaded: ${error.message}.")
                say(gnssNote!!)
                return gnssNote!!
            }
            say(tr("GPS-Hilfsdaten geladen (${kb(data.size)}), schreibe sie auf die Uhr …", "GPS assistance data downloaded (${kb(data.size)}), writing it to the watch …"))
            val started = SystemClock.elapsedRealtime()
            var shown = 0L
            uploadGnss(whiteboard, data) { sent, total ->
                val at = SystemClock.elapsedRealtime()
                if (at - shown >= 300) {
                    shown = at
                    status(tr("GPS-Hilfsdaten: ${sent * 100L / total} %", "GPS assistance data: ${sent * 100L / total} %"))
                }
            }
            val seconds = (SystemClock.elapsedRealtime() - started) / 1000.0
            // Die Uhr quittiert das Laden mit 202 und arbeitet danach noch: Gleich nach dem Schreiben meldet sie "N/A".
            status(tr("Die Uhr übernimmt die GPS-Hilfsdaten …", "The watch is taking over the GPS assistance data …"))
            var after = readGnssState(whiteboard)
            val deadline = SystemClock.elapsedRealtime() + GNSS_SETTLE_MS
            while (after.date == "N/A" && SystemClock.elapsedRealtime() < deadline) {
                delay(5_000)
                after = readGnssState(whiteboard)
            }
            gnssNote = if (gnssIsStale(after.date, LocalDate.now(ZoneOffset.UTC)) == false) {
                tr("GPS-Hilfsdaten erneuert (Stand ${after.date?.take(10)}).", "GPS assistance data renewed (date ${after.date?.take(10)}).")
            } else if (after.date == "N/A") {
                tr("GPS-Hilfsdaten geschrieben und von der Uhr angenommen; sie nennt aber noch keinen Stand. Der nächste Abruf sieht wieder nach.", "GPS assistance data written and accepted by the watch, but it reports no date yet. The next sync checks again.")
            } else {
                tr("GPS-Hilfsdaten geschrieben, aber die Uhr meldet danach den Stand ${after.date}.", "GPS assistance data written, but afterwards the watch reports the date ${after.date}.")
            }
            say(tr("${gnssNote} ${kb(data.size)} in ${whole(seconds)} s.", "${gnssNote} ${kb(data.size)} in ${whole(seconds)} s."))
        } catch (error: WhiteboardException) {
            gnssNote = tr("GPS-Hilfsdaten nicht erneuert: ${error.message}.", "GPS assistance data not renewed: ${error.message}.")
            say(gnssNote!!)
        }
        return gnssNote!!
    }

    /**
     * Nur die GPS-Hilfsdaten, vom Nutzer in den Einstellungen ausgelöst. Kein Abruf: Weder Logbuch
     * noch Gesundheit werden gelesen, die Uhrzeit wird nicht gestellt, exportiert wird nichts.
     */
    /** Nur lesen: der Stand der GPS-Hilfsdaten fürs Protokoll, wenn das Erneuern ausgeschaltet ist. */
    private suspend fun reportGnss(whiteboard: Whiteboard) {
        try {
            val date = readGnssState(whiteboard).date ?: return
            say(if (date == "N/A") tr("GPS-Hilfsdaten der Uhr: kein Stand (N/A).", "GPS assistance data on the watch: no date (N/A).") else tr("GPS-Hilfsdaten der Uhr: Stand ${date.take(10)}.", "GPS assistance data on the watch: date ${date.take(10)}."))
        } catch (error: WhiteboardException) {
            say(tr("GPS-Hilfsdaten: Stand nicht gelesen: ${error.message}", "GPS assistance data: date not read: ${error.message}"))
        }
    }

    private fun otherModel() = tr(
        "Schlaf, Uhrzeit und GPS-Hilfsdaten ausgelassen: Dafür müsste die App auf die Uhr schreiben, und das ist nur an der Suunto 9 Baro erprobt.",
        "Sleep, time and GPS assistance data left out: for these the app would have to write to the watch, which is tried out on the Suunto 9 Baro only.",
    )

    private suspend fun gnssRun(): String {
        say(tr("GPS-Hilfsdaten jetzt erneuern: Sie werden auch geschrieben, wenn die Uhr ihren Stand für aktuell hält. Sonst wird nichts gelesen und nichts geschrieben.", "Renew GPS assistance data now: it is written even if the watch considers its data current. Nothing else is read or written."))
        return withWatch("gps") { whiteboard -> if (mayWrite) updateGnss(whiteboard, force = true) else otherModel().also { say(it) } }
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

    /**
     * Sucht die Uhr, verbindet sich und führt [block] nach Handshake und Kopplung aus; danach wird
     * die Verbindung geschlossen. [label] benennt den Mitschnitt in files/logs.
     */
    private suspend fun <T> withWatch(label: String, block: suspend (Whiteboard) -> T): T {
        val trace = Trace(File(context.filesDir, "logs"), label)
        val link = WatchLink(context, ::say, trace)
        try {
            status(tr("Suche die Uhr …", "Looking for the watch …"))
            val device = link.find()
            say(tr("Uhr gefunden.", "Watch found."))
            status(tr("Verbinde …", "Connecting …"))
            val whiteboard = Whiteboard(link) { trace.note(it) }
            link.onNotify = whiteboard::onNotify
            link.connect(device)
            mayWrite = writesKnownFor(link.watchName) || writesKnownFor(device.name)
            return link.whileConnected {
                whiteboard.start()
                say(tr("Verbunden, Handshake beantwortet.", "Connected, handshake answered."))
                link.awaitBonded()
                block(whiteboard)
            }
        } finally {
            link.close()
            trace.close()
        }
    }

    /** Holt nach [target], was dort fehlt; im Normalfall sind das die gespeicherten Rohdaten. */
    private suspend fun pull(target: RawStore = store): Pair<Int, PullResult> =
        withWatch(if (verify) "pruef" else "sync") { whiteboard ->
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
                val pulled = pullEntries(whiteboard, entries, entries.map { it.id }, target, listener)
                if (!verify && App.instance.settings.health.value) pullHealth(whiteboard)
                // Der Schlaf endet mit einem Schreibzugriff: Die Datei, die die Uhr dafür anlegt, wird gelöscht.
                if (!verify && !mayWrite && listOf(App.instance.settings.sleep, App.instance.settings.setClock, App.instance.settings.gnss).any { it.value }) {
                    clockNote = otherModel()
                    say(clockNote!!)
                }
                if (!verify && mayWrite && App.instance.settings.health.value && App.instance.settings.sleep.value) pullSleep(whiteboard)
                // Erst nach allem Lesen: die beiden übrigen Schreibzugriffe.
                if (!verify && mayWrite && App.instance.settings.setClock.value) setClock(whiteboard)
                if (!verify && mayWrite && App.instance.settings.gnss.value) updateGnss(whiteboard)
                if (!verify && mayWrite && !App.instance.settings.gnss.value) reportGnss(whiteboard)
                entries.size to pulled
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
