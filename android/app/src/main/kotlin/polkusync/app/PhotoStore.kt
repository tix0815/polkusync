package polkusync.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import polkusync.core.SessionSummary
import polkusync.core.Stat
import polkusync.core.WorkoutTime
import polkusync.core.hex
import polkusync.core.matchWorkout

/**
 * Ein Foto auf dem Gerät.
 *
 * @param timeMs die Zeit, die das Archiv nennt, wenn sie stimmen kann
 * @param nearMs sonst die Zeit des Fotos, das im Archiv davor lag: ein Anhaltspunkt für die Suche
 * @param startMs Start des Workouts, zu dem es gehört. Nicht die Kennung: Dasselbe Workout kann erst
 *   als Import und später von der Uhr kommen.
 * @param unchecked automatisch zugeordnet und vom Nutzer noch nicht durchgesehen
 * @param aside vom Nutzer beiseitegelegt: gehört zu keinem Workout und soll nicht mehr nachfragen
 */
data class Photo(
    val id: String, val extension: String, val name: String,
    val timeMs: Long? = null, val nearMs: Long? = null, val startMs: Long? = null, val aside: Boolean = false, val unchecked: Boolean = false,
) {
    fun belongsTo(workoutStartMs: Long) = startMs != null && abs(startMs - workoutStartMs) <= Library.SAME_START_MS
}

enum class PhotoOutcome { NEW, KNOWN, UNREADABLE }

/** Fotos zu Workouts: die Dateien unverändert in files/photos, die Zuordnung in files/photos.json. */
class PhotoStore(private val context: Context) {
    private val dir = File(context.filesDir, "photos")
    private val indexFile = File(context.filesDir, "photos.json")
    private val mutex = Mutex()
    private val _photos = MutableStateFlow(readIndex())
    val photos: StateFlow<List<Photo>> = _photos

    fun file(photo: Photo) = File(dir, "${photo.id}.${photo.extension}")

    fun uri(photo: Photo): Uri = Uri.fromFile(file(photo))

    /** Nimmt ein Foto auf. Dasselbe Bild gibt es nur einmal; [startMs] ordnet auch ein vorhandenes neu zu. */
    suspend fun add(data: ByteArray, name: String, timeMs: Long? = null, nearMs: Long? = null, startMs: Long? = null): PhotoOutcome =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val id = MessageDigest.getInstance("SHA-256").digest(data).hex().take(24)
                if (_photos.value.any { it.id == id }) {
                    if (startMs != null) write(_photos.value.map { if (it.id == id) it.copy(startMs = startMs, aside = false, unchecked = false) else it })
                    return@withLock PhotoOutcome.KNOWN
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                val type = bounds.outMimeType
                if (bounds.outWidth <= 0 || type == null) return@withLock PhotoOutcome.UNREADABLE
                val extension = type.substringAfter('/').replace("jpeg", "jpg").filter { it.isLetterOrDigit() }
                val photo = Photo(id, extension, name, timeMs, nearMs, startMs)
                dir.mkdirs()
                val part = File(dir, "$id.part")
                part.writeBytes(data)
                Files.move(part.toPath(), file(photo).toPath(), StandardCopyOption.REPLACE_EXISTING)
                write(_photos.value + photo)
                PhotoOutcome.NEW
            }
        }

    private suspend fun change(ids: Set<String>, edit: (Photo) -> Photo) = withContext(Dispatchers.IO) {
        mutex.withLock { write(_photos.value.map { if (it.id in ids) edit(it) else it }) }
    }

    /** Ordnet Fotos je einem Workout zu: Kennung des Fotos zu Start des Workouts. */
    suspend fun assign(starts: Map<String, Long>, unchecked: Boolean = false) =
        change(starts.keys) { it.copy(startMs = starts.getValue(it.id), aside = false, unchecked = unchecked) }

    suspend fun confirm(ids: Set<String>) = change(ids) { it.copy(unchecked = false) }

    suspend fun release(id: String) = change(setOf(id)) { it.copy(startMs = null, unchecked = false) }

    suspend fun setAside(ids: Set<String>, aside: Boolean) = change(ids) { it.copy(aside = aside) }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val photo = _photos.value.firstOrNull { it.id == id } ?: return@withLock
            write(_photos.value - photo)
            file(photo).delete()
        }
    }

    /** Nimmt die Liste aus einem Backup auf, wenn die Bilder dazu schon da sind. Vorhandene Einträge bleiben. */
    suspend fun restore(text: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val known = _photos.value.map { it.id }.toSet()
            val fresh = parse(text).filter { it.id !in known }
            if (fresh.isNotEmpty()) write(_photos.value + fresh)
            fresh.isNotEmpty()
        }
    }

    private fun parse(text: String): List<Photo> {
        val array = JSONArray(text)
        fun JSONObject.time(key: String) = if (has(key)) getLong(key) else null
        return List(array.length()) { i ->
            val o = array.getJSONObject(i)
            Photo(
                o.getString("id"), o.getString("extension"), o.getString("name"),
                o.time("time"), o.time("near"), o.time("start"), o.optBoolean("aside"), o.optBoolean("unchecked"),
            )
        }.filter { photo -> (photo.id + photo.extension).all { it.isLetterOrDigit() } && file(photo).exists() }
    }

    private fun readIndex(): List<Photo> {
        if (!indexFile.exists()) return emptyList()
        return try {
            parse(indexFile.readText())
        } catch (error: Exception) {
            // Die Bilder selbst sind noch da; die unlesbare Liste bleibt zum Nachsehen liegen.
            Log.e("PolkuSync", "photos.json unlesbar", error)
            indexFile.renameTo(File(indexFile.path + ".unlesbar"))
            dir.listFiles().orEmpty().filter { it.extension != "part" }.map { Photo(it.nameWithoutExtension, it.extension, it.name) }
        }
    }

    private fun write(next: List<Photo>) {
        val array = JSONArray()
        for (p in next) {
            // put mit null lässt den Schlüssel weg.
            array.put(
                JSONObject().put("id", p.id).put("extension", p.extension).put("name", p.name)
                    .put("time", p.timeMs).put("near", p.nearMs).put("start", p.startMs).put("aside", p.aside).put("unchecked", p.unchecked),
            )
        }
        val part = File(indexFile.path + ".part")
        part.writeText(array.toString())
        Files.move(part.toPath(), indexFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        _photos.value = next
    }
}

/** Fotos, zu denen es (noch) kein Workout gibt; auch solche, deren Workout gelöscht wurde. */
fun unassigned(photos: List<Photo>, summaries: List<SessionSummary>): List<Photo> =
    photos.filter { photo -> summaries.none { photo.belongsTo(it.startMs) } }

/** Fotos, bei denen der Nutzer noch etwas tun soll: zuordnen oder die automatische Zuordnung durchsehen. */
fun toReview(photos: List<Photo>, summaries: List<SessionSummary>): Int =
    unassigned(photos, summaries).count { !it.aside } + photos.count { photo -> photo.unchecked && summaries.any { photo.belongsTo(it.startMs) } }

/** Vorschlag je Foto (Kennung zu Workout), wo die Zeit einen hergibt; mit [sureOnly] nur die eindeutigen. */
fun suggestions(photos: List<Photo>, summaries: List<SessionSummary>, sureOnly: Boolean = false): Map<String, SessionSummary> {
    val times = summaries.map { WorkoutTime(it.id, it.startMs, ((it.stats[Stat.DURATION] ?: 0.0) * 1000).toLong(), it.utcOffsetMin) }
    val byId = summaries.associateBy { it.id }
    val out = HashMap<String, SessionSummary>()
    for (photo in photos) {
        val match = photo.timeMs?.let { matchWorkout(it, times) } ?: continue
        if (match.sure || !sureOnly) out[photo.id] = byId.getValue(match.workout.id)
    }
    return out
}

/**
 * Liest alles, was Android kennt, auch HEIC, höchstens [edge] Bildpunkte lang. Dreht nach den Angaben
 * im Foto; Aufnahmeort und andere Angaben kommen nicht mit ins Bild.
 */
fun decodePhoto(context: Context, uri: Uri, edge: Int): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB)) // Handyfotos sind oft Display P3
        val factor = edge.toFloat() / max(info.size.width, info.size.height)
        if (factor < 1) decoder.setTargetSize(max(1, (info.size.width * factor).toInt()), max(1, (info.size.height * factor).toInt()))
    }
