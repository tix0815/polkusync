package polkusync.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import polkusync.core.tr

/** Größer wird keine Aufzeichnung; schützt vor einer falsch gewählten Riesendatei. */
private const val MAX_FILE_BYTES = 64L * 1024 * 1024

class ImportReport(val results: List<ImportResult>) {
    val imported get() = results.count { it.outcome == ImportOutcome.IMPORTED }
    val duplicates get() = results.count { it.outcome == ImportOutcome.DUPLICATE }
    val failed get() = results.filter { it.outcome == ImportOutcome.FAILED }

    fun summary(): String = buildString {
        append(if (imported == 1) tr("1 Workout importiert", "1 workout imported") else tr("$imported Workouts importiert", "$imported workouts imported"))
        if (duplicates > 0) append(tr(", $duplicates schon vorhanden", ", $duplicates already here"))
        if (failed.isNotEmpty()) append(tr(", ${failed.size} nicht lesbar", ", ${failed.size} unreadable"))
        append(".")
    }
}

/** Liest FIT-Dateien und ZIP-Archive mit FIT-Dateien aus den gewählten Dokumenten. */
class Importer(private val context: Context, private val library: Library) {
    suspend fun import(uris: List<Uri>, progress: (String) -> Unit = {}): ImportReport = withContext(Dispatchers.IO) {
        val results = ArrayList<ImportResult>()
        for (uri in uris) {
            val name = displayName(uri)
            try {
                val stream = context.contentResolver.openInputStream(uri)
                    ?: throw java.io.IOException(tr("Datei lässt sich nicht öffnen", "The file cannot be opened"))
                stream.buffered().use { input ->
                    input.mark(4)
                    val magic = ByteArray(4)
                    val read = input.read(magic)
                    input.reset()
                    if (read == 4 && magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte()) {
                        importZip(name, input, results, progress)
                    } else {
                        progress(name)
                        results.add(library.importFit(name, readLimited(input)))
                    }
                }
            } catch (error: Exception) {
                results.add(ImportResult(ImportOutcome.FAILED, name, error.message ?: error.javaClass.simpleName))
            }
        }
        ImportReport(results)
    }

    private suspend fun importZip(zipName: String, input: InputStream, results: MutableList<ImportResult>, progress: (String) -> Unit) {
        var found = 0
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory || !entry.name.endsWith(".fit", ignoreCase = true)) continue
                found++
                val name = entry.name.substringAfterLast('/')
                progress(name)
                results.add(
                    try {
                        library.importFit(name, readLimited(zip))
                    } catch (error: Exception) {
                        ImportResult(ImportOutcome.FAILED, name, error.message ?: error.javaClass.simpleName)
                    }
                )
            }
        }
        if (found == 0) results.add(ImportResult(ImportOutcome.FAILED, zipName, tr("Archiv enthält keine FIT-Dateien", "The archive contains no FIT files")))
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
