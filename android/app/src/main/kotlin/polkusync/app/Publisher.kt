package polkusync.app

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import polkusync.core.tr

/**
 * Legt Kopien im öffentlichen Download-Ordner ab (Download/PolkuSync), damit die
 * Dateien für andere Apps und am Rechner sichtbar sind und eine Deinstallation
 * überleben. Braucht ab Android 10 keine Berechtigung.
 */
class Publisher(private val context: Context) {
    private val published = context.getSharedPreferences("published", Context.MODE_PRIVATE)

    /**
     * Kopiert die Datei, wenn genau dieser Stand noch nicht kopiert wurde; eine
     * ältere Kopie dieser App mit gleichem Namen wird ersetzt. true = jetzt kopiert.
     */
    fun publish(file: File, subfolder: String = ""): Boolean {
        val key = "$subfolder/${file.name}"
        val stamp = "${file.length()}/${file.lastModified()}"
        if (published.all[key] == stamp) return false
        val folder = Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + if (subfolder.isEmpty()) "" else "/$subfolder"
        val resolver = context.contentResolver
        // Trifft nur Dateien, die diese App selbst angelegt hat; fremde sieht sie nicht.
        resolver.delete(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
            arrayOf(file.name, "$folder/"),
        )
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, folder)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException(tr("Download-Ordner nicht beschreibbar (${file.name})", "Download folder not writable (${file.name})"))
        try {
            (resolver.openOutputStream(uri) ?: throw IOException(tr("kein Schreibzugriff auf $uri", "no write access to $uri"))).use { out ->
                file.inputStream().use { it.copyTo(out) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
        published.edit().remove(key).putString(key, stamp).apply()
        return true
    }

    companion object {
        const val FOLDER = "PolkuSync"
    }
}
