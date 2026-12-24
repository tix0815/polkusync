package polkusync.app

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import polkusync.core.Session
import polkusync.core.Source
import polkusync.core.Workout
import polkusync.core.exportStem
import polkusync.core.exportWorkout
import polkusync.core.tr

/** Eine fertig erzeugte Datei zum Teilen oder Speichern. */
class ExportFile(val name: String, val mime: String, val bytes: ByteArray)

private val STEM_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm")

/** Für Dateinamen: Kleinbuchstaben, Ziffern und Bindestriche. */
fun slug(text: String): String =
    text.lowercase().replace(Regex("[^a-z0-9äöüß]+"), "-").trim('-').ifEmpty { "export" }

/** Dateiname ohne Endung, z. B. „2025-05-17_1405_wandern“; [title] ist der Titel der Etappe, wenn sie einen hat. */
fun fileStem(session: Session, title: String = session.sport.label): String {
    val start = Instant.ofEpochMilli(session.startMs).atOffset(ZoneOffset.ofTotalSeconds(session.utcOffsetMin * 60))
    return "${STEM_TIME.format(start)}_${slug(title).take(60)}"
}

/** Die FIT-Datei einer Aufzeichnung: bei Importen das Original, bei Uhr-Workouts der eigene Export. */
suspend fun fitBytes(context: Context, session: Session): ByteArray = withContext(Dispatchers.IO) {
    val app = App.instance
    if (session.source == Source.WATCH) {
        val id = session.id.removePrefix("w").toLong()
        dropStaleExports(context)
        val dir = exportsDir(context)
        exportWorkout(app.library.captures, id, dir, skipExported = true)
        val stem = exportStem(Workout.load(app.library.captures.dir, id, samples = false))
        File(dir, "$stem.fit").readBytes()
    } else {
        File(app.library.imports, "${session.id.removePrefix("f")}.fit").readBytes()
    }
}

/** Öffnet den Teilen-Dialog von Android mit dieser Datei. */
suspend fun shareFile(context: Context, file: ExportFile) {
    val target = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        // Alte Kopien wegräumen; die gerade erst geteilten bleiben, falls die Ziel-App noch liest.
        val cutoff = System.currentTimeMillis() - 3_600_000
        dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
        File(dir, file.name).apply { writeBytes(file.bytes) }
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", target)
    val send = Intent(Intent.ACTION_SEND)
        .setType(file.mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(file.name, uri)
    context.startActivity(Intent.createChooser(send, file.name))
}

/** Schreibt die Datei an den Ort, den der Nutzer in „Speichern unter“ gewählt hat. */
suspend fun saveFile(context: Context, uri: Uri, bytes: ByteArray) = withContext(Dispatchers.IO) {
    val stream = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException(tr("Der Speicherort lässt sich nicht öffnen.", "The location cannot be opened."))
    stream.use { it.write(bytes) }
}

/** Legt ein Bild in der Galerie ab (Pictures/PolkuSync); braucht keine Berechtigung. */
suspend fun saveToGallery(context: Context, file: ExportFile) = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
        put(MediaStore.Images.Media.MIME_TYPE, file.mime)
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/${Publisher.FOLDER}")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException(tr("Die Galerie nimmt das Bild nicht an.", "The gallery does not accept the picture."))
    try {
        (resolver.openOutputStream(uri) ?: throw IOException(tr("Die Galerie lässt sich nicht beschreiben.", "The gallery cannot be written."))).use { it.write(file.bytes) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
    } catch (error: Exception) {
        resolver.delete(uri, null, null)
        throw error
    }
}
