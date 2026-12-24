package polkusync.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import polkusync.core.Converted
import polkusync.core.TimelineEntry
import polkusync.core.activityOfExport
import polkusync.core.hex
import polkusync.core.parseTimeline
import polkusync.core.photoTime
import polkusync.core.recoveryOfExport
import polkusync.core.sleepOfExport
import polkusync.core.tr

/** Größer wird keine Aufzeichnung; schützt vor einer falsch gewählten Riesendatei. */
private const val MAX_FILE_BYTES = 64L * 1024 * 1024

/**
 * Was außer den Workouts in einem Archiv lag und was daraus wurde. Gefüllt wird das beim
 * Konto-Export der Suunto-App; bei einem einfachen ZIP mit FIT-Dateien bleibt alles 0.
 */
class ArchiveNotes(
    /** Gesundheitsdaten: was im Archiv stand und was davon neu war; null, wenn es keine gab. */
    val health: HealthImport?,
    /** Zeilen der Zeitreihen, die genau doppelt waren, zu einem Block zusammengelegt wurden, nicht passten, unlesbar waren. */
    val healthDuplicates: Int,
    val healthCombined: Int,
    val healthRejected: Int,
    val healthUnreadable: Int,
    val healthUnknownFields: Set<String>,
    /** Workouts, deren FIT-Datei nur die Zusammenfassung enthält und die ihren Track aus dem GPX bekommen haben. */
    val tracksFromGpx: Int,
    /** Dieselben, bei denen das nicht ging. */
    val tracksMissing: Int,
    /** GPX-Dateien, zu denen es eine FIT-Datei gibt: Sie wiederholen deren Inhalt. */
    val gpxTwins: Int,
    /** GPX-Dateien ohne FIT-Datei daneben: nicht übernommen. */
    val gpxAlone: Int,
    /** Routen, unverändert aufgehoben: Die App zeigt noch keine. */
    val routes: Int,
    /** Verschiedene Fotos, davon neu; Dateien, die ein anderes Foto genau wiederholen; unlesbare. */
    val photos: Int,
    val photosNew: Int,
    /** Von den neuen: nach der Zeit eindeutig einem Workout zugeordnet. */
    val photosMatched: Int,
    val photosTwice: Int,
    val photosFailed: Int,
    val others: Int,
) {
    val leftBehind: Boolean get() = gpxAlone + photosFailed > 0 || healthRejected + healthUnreadable > 0 || healthUnknownFields.isNotEmpty() || tracksMissing > 0
}

class ImportReport(val results: List<ImportResult>, val archive: ArchiveNotes? = null) {
    val imported get() = results.count { it.outcome == ImportOutcome.IMPORTED }
    val duplicates get() = results.count { it.outcome == ImportOutcome.DUPLICATE }
    val failed get() = results.filter { it.outcome == ImportOutcome.FAILED }

    fun summary(): String = buildString {
        append(if (imported == 1) tr("1 Workout importiert", "1 workout imported") else tr("$imported Workouts importiert", "$imported workouts imported"))
        if (duplicates > 0) append(tr(", $duplicates schon vorhanden", ", $duplicates already here"))
        if (failed.isNotEmpty()) append(tr(", ${failed.size} nicht lesbar", ", ${failed.size} unreadable"))
        append(".")
    }

    /** Die Zeilen zum Archiv: Gesundheitsdaten und alles, was nicht mitkam. Leer bei einzelnen FIT-Dateien. */
    fun archiveLines(): List<String> {
        val a = archive ?: return emptyList()
        val out = ArrayList<String>()
        if (a.tracksFromGpx > 0) {
            out.add(
                tr(
                    "${a.tracksFromGpx} Workouts haben ihren Track aus der GPX-Datei: Ihre FIT-Datei enthält nur die Zusammenfassung.",
                    "${a.tracksFromGpx} workouts took their track from the GPX file: their FIT file holds only the summary.",
                )
            )
        }
        if (a.tracksMissing > 0) {
            out.add(tr("${a.tracksMissing} Workouts bleiben ohne Track: Die GPX-Datei dazu ließ sich nicht lesen.", "${a.tracksMissing} workouts stay without a track: their GPX file could not be read."))
        }
        a.health?.let { h ->
            fun part(found: Int, fresh: Int, de: String, en: String) =
                if (found == 0) null else tr("$de: $found im Archiv, $fresh neu", "$en: $found in the archive, $fresh new")
            val parts = listOfNotNull(
                part(h.activity, h.activityNew, "Tagesaktivität (Blöcke)", "Daily activity (blocks)"),
                part(h.recovery, h.recoveryNew, "Ressourcen (Werte)", "Resources (values)"),
                part(h.sleep, h.sleepNew, "Schlaf (Abschnitte)", "Sleep (segments)"),
            )
            out.addAll(parts)
            if (h.total > h.totalNew) out.add(tr("Was nicht neu ist, war schon da; Daten von der Uhr gehen vor.", "What is not new was already here; data from the watch takes precedence."))
        }
        if (a.healthDuplicates + a.healthCombined > 0) {
            out.add(
                tr(
                    "Im Archiv selbst: ${a.healthDuplicates} Zeilen doppelt, ${a.healthCombined} Teilblöcke zu ihrem 10-Minuten-Block addiert.",
                    "Within the archive: ${a.healthDuplicates} lines twice, ${a.healthCombined} partial blocks added to their 10-minute block.",
                )
            )
        }
        if (a.healthRejected + a.healthUnreadable > 0) {
            out.add(
                tr(
                    "Nicht übernommen: ${a.healthRejected} Zeilen, die sich nicht ohne Verlust speichern lassen, ${a.healthUnreadable} unlesbare.",
                    "Not taken over: ${a.healthRejected} lines that cannot be stored without loss, ${a.healthUnreadable} unreadable ones.",
                )
            )
        }
        if (a.healthUnknownFields.isNotEmpty()) {
            out.add(tr("Unbekannte Felder, nicht übernommen: ${a.healthUnknownFields.joinToString()}.", "Unknown fields, not taken over: ${a.healthUnknownFields.joinToString()}."))
        }
        if (a.gpxAlone > 0) out.add(tr("${a.gpxAlone} GPX-Dateien ohne FIT-Datei: noch nicht übernommen.", "${a.gpxAlone} GPX files without a FIT file: not taken over yet."))
        if (a.photos > 0) {
            val twice = if (a.photosTwice > 0) tr(" (${a.photosTwice} Dateien waren doppelt)", " (${a.photosTwice} files were duplicates)") else ""
            out.add(tr("Fotos: ${a.photos} im Archiv, ${a.photosNew} neu$twice.", "Photos: ${a.photos} in the archive, ${a.photosNew} new$twice."))
        }
        if (a.photosNew > 0) {
            val open = a.photosNew - a.photosMatched
            out.add(
                tr("${a.photosMatched} Fotos sind nach ihrer Zeit eindeutig einem Workout zugeordnet", "${a.photosMatched} photos clearly belong to a workout by their time and are assigned")
                    + if (open > 0) tr(", $open warten auf deine Entscheidung.", ", $open are waiting for your decision.") else ".",
            )
        }
        if (a.photosFailed > 0) out.add(tr("${a.photosFailed} Fotos sind nicht lesbar.", "${a.photosFailed} photos cannot be read."))
        if (a.routes > 0) {
            out.add(
                tr(
                    "Routen: ${a.routes} gespeichert. Anzeigen kann ${App.name} sie noch nicht; das Archiv wird dafür nicht noch einmal gebraucht.",
                    "Routes: ${a.routes} stored. ${App.name} cannot show them yet; the archive is not needed again for that.",
                )
            )
        }
        return out
    }
}

/** Liest FIT-Dateien und ZIP-Archive: einfache mit FIT-Dateien und den Konto-Export der Suunto-App. */
class Importer(private val context: Context, private val library: Library, private val health: HealthStore, private val photos: PhotoStore) {
    suspend fun import(uris: List<Uri>, progress: (String) -> Unit = {}): ImportReport = withContext(Dispatchers.IO) {
        val results = ArrayList<ImportResult>()
        var notes: ArchiveNotes? = null
        for (uri in uris) {
            val name = displayName(uri)
            try {
                val zipped = open(uri).buffered().use { input ->
                    input.mark(4)
                    val magic = ByteArray(4)
                    val read = input.read(magic)
                    input.reset()
                    if (read == 4 && magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte()) {
                        true
                    } else {
                        progress(name)
                        results.add(library.importFit(name, readLimited(input)))
                        false
                    }
                }
                if (zipped) notes = importZip(uri, name, results, progress) ?: notes
            } catch (error: Exception) {
                results.add(ImportResult(ImportOutcome.FAILED, name, error.message ?: error.javaClass.simpleName))
            }
        }
        ImportReport(results, notes)
    }

    private fun open(uri: Uri): InputStream =
        context.contentResolver.openInputStream(uri) ?: throw java.io.IOException(tr("Datei lässt sich nicht öffnen", "The file cannot be opened"))

    /** Pfad ohne Endung, klein: so finden FIT- und GPX-Datei desselben Workouts zueinander. */
    private fun stem(path: String) = path.substringBeforeLast('.').lowercase()

    /**
     * Ein ZIP in zwei Durchgängen. Im ersten: jede FIT-Datei und die Zeitreihen der Gesundheit.
     * Im zweiten, nur wenn nötig: die GPX-Dateien zu FIT-Dateien, die keine Messreihen haben.
     * Liefert null, wenn das Archiv nur FIT-Dateien enthielt.
     */
    private suspend fun importZip(uri: Uri, zipName: String, results: MutableList<ImportResult>, progress: (String) -> Unit): ArchiveNotes? {
        val fitIds = LinkedHashMap<String, String>()
        val gpxStems = HashSet<String>()
        val timelines = mapOf("activity" to ArrayList<TimelineEntry>(), "recovery" to ArrayList(), "sleep" to ArrayList())
        var fits = 0
        var unreadable = 0
        var routes = 0
        var images = 0
        val photosNew = HashSet<String>()
        var photosFailed = 0
        val photoHashes = HashSet<String>()
        var lastPhotoTime: Long? = null
        var others = 0
        open(uri).buffered().use { input ->
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val path = entry.name
                    val name = path.substringAfterLast('/')
                    val folder = path.substringBeforeLast('/', "").substringAfterLast('/').lowercase()
                    val lower = name.lowercase()
                    when {
                        lower.endsWith(".fit") -> {
                            fits++
                            progress(name)
                            val result = try {
                                library.importFit(name, readLimited(zip))
                            } catch (error: Exception) {
                                ImportResult(ImportOutcome.FAILED, name, error.message ?: error.javaClass.simpleName)
                            }
                            results.add(result)
                            result.id?.let { fitIds[stem(path)] = it }
                        }
                        lower.endsWith(".ndjson") && folder in timelines -> {
                            progress(tr("Gesundheitsdaten: $name", "Health data: $name"))
                            val read = parseTimeline(readLimited(zip).toString(Charsets.UTF_8))
                            unreadable += read.unreadable
                            timelines.getValue(folder).addAll(read.entries)
                        }
                        lower.endsWith(".gpx") && folder == "routes" -> {
                            keepRoute(readLimited(zip))
                            routes++
                        }
                        lower.endsWith(".gpx") -> gpxStems.add(stem(path))
                        folder == "images" -> {
                            images++
                            progress(tr("Foto $images", "Photo $images"))
                            val data = readLimited(zip)
                            val id = hash(data)
                            if (photoHashes.add(id)) {
                                val time = photoTime(name, System.currentTimeMillis())
                                when (photos.add(data, name, time, if (time == null) lastPhotoTime else null)) {
                                    PhotoOutcome.NEW -> photosNew.add(id)
                                    PhotoOutcome.KNOWN -> {}
                                    PhotoOutcome.UNREADABLE -> photosFailed++
                                }
                                if (time != null) lastPhotoTime = time
                            }
                        }
                        else -> others++
                    }
                }
            }
        }

        // Nur neue Fotos: Was der Nutzer früher anders zugeordnet hat, bleibt.
        val matched = suggestions(photos.photos.value.filter { it.id in photosNew }, library.summaries.value.orEmpty(), sureOnly = true)
        if (matched.isNotEmpty()) photos.assign(matched.mapValues { it.value.startMs })

        // Zweiter Durchgang: Tracks für FIT-Dateien ohne Messreihen.
        val wanted = HashMap<String, String>()
        for ((stem, id) in fitIds) if (stem in gpxStems && library.wantsTrack(id)) wanted[stem] = id
        var attached = 0
        if (wanted.isNotEmpty()) {
            try {
                open(uri).buffered().use { input ->
                    ZipInputStream(input).use { zip ->
                        while (attached < wanted.size) {
                            val entry = zip.nextEntry ?: break
                            if (entry.isDirectory || !entry.name.endsWith(".gpx", ignoreCase = true)) continue
                            val id = wanted[stem(entry.name)] ?: continue
                            progress(entry.name.substringAfterLast('/'))
                            if (library.attachTrack(id, readLimited(zip))) attached++
                        }
                    }
                }
            } catch (error: java.io.IOException) {
                // Das Archiv ließ sich kein zweites Mal öffnen: Die Workouts bleiben ohne Track und werden so gemeldet.
            }
        }

        val activity = activityOfExport(timelines.getValue("activity"))
        val recovery = recoveryOfExport(timelines.getValue("recovery"))
        val sleep = sleepOfExport(timelines.getValue("sleep"))
        val conversions: List<Converted<*>> = listOf(activity, recovery, sleep)
        val anyHealth = conversions.any { it.entries > 0 }
        if (anyHealth) progress(tr("Gesundheitsdaten werden gespeichert …", "Storing the health data …"))
        val stored = if (anyHealth) health.addImported(activity.records, recovery.records, sleep.records) else null

        if (fits == 0 && !anyHealth && images + routes == 0) {
            results.add(ImportResult(ImportOutcome.FAILED, zipName, tr("Archiv enthält weder FIT-Dateien noch Gesundheitsdaten", "The archive contains neither FIT files nor health data")))
        }
        val gpxAlone = gpxStems.count { it !in fitIds }
        if (!anyHealth && routes + images + gpxAlone + wanted.size == 0) return null
        return ArchiveNotes(
            health = stored,
            healthDuplicates = conversions.sumOf { it.duplicates },
            healthCombined = conversions.sumOf { it.combined },
            healthRejected = conversions.sumOf { it.rejected },
            healthUnreadable = unreadable,
            healthUnknownFields = conversions.flatMapTo(LinkedHashSet()) { it.unknownFields },
            tracksFromGpx = attached,
            tracksMissing = wanted.size - attached,
            gpxTwins = gpxStems.size - gpxAlone,
            gpxAlone = gpxAlone,
            routes = routes,
            photos = photoHashes.size,
            photosNew = photosNew.size,
            photosMatched = matched.size,
            photosTwice = images - photoHashes.size,
            photosFailed = photosFailed,
            others = others,
        )
    }

    private fun hash(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).hex().take(24)

    /** Routen zeigt die App noch nicht; die Datei bleibt unverändert liegen, damit niemand das Archiv ein zweites Mal braucht. */
    private fun keepRoute(data: ByteArray) {
        val dir = File(context.filesDir, "routes").apply { mkdirs() }
        val target = File(dir, "${hash(data)}.gpx")
        if (target.exists()) return
        val part = File(dir, "${target.name}.part")
        part.writeBytes(data)
        if (!part.renameTo(target)) throw java.io.IOException(tr("Route lässt sich nicht speichern", "The route cannot be stored"))
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > MAX_FILE_BYTES) throw java.io.IOException(tr("Datei ist größer als 64 MB", "The file is larger than 64 MB"))
        }
        return out.toByteArray()
    }

    private fun displayName(uri: Uri): String {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        return name ?: uri.lastPathSegment ?: tr("Datei", "File")
    }
}
