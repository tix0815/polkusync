package polkusync.app

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import polkusync.core.GNSS_URL
import polkusync.core.gnssFileLooksRight
import polkusync.core.tr

/** Eine am selben Tag schon geladene Datei wird so lange wiederverwendet. */
private const val KEEP_MS = 6 * 3_600_000L

/** Mehr als das ist die Datei nie; alles darüber wird nicht gelesen. */
private const val MAX_BYTES = 300_000

/**
 * Die GPS-Hilfsdatei für die Uhr, wie sie die Suunto-App lädt (core/Gnss.kt).
 *
 * Neben Kartenkacheln und Ortsnamen der dritte Netzzugriff der App, vom Nutzer so gewollt:
 * ein schlichtes GET ohne Konto, ohne Schlüssel und ohne Angaben zu Nutzer, Uhr oder Workouts.
 * Geladen wird nur, wenn die Uhr veraltete Daten meldet und die Einstellung eingeschaltet ist,
 * oder wenn der Nutzer es in den Einstellungen von Hand auslöst ("Jetzt erneuern").
 */
class GnssFile(context: Context) {
    private val file = File(context.cacheDir, "gnss/sony.bin")
    private val userAgent = "${context.getString(R.string.app_name)}/${BuildConfig.VERSION_NAME} (Android; ${context.packageName})"

    /** Die Datei von heute; wirft [IOException], wenn sie nicht zu bekommen ist oder nicht aussieht wie erwartet. */
    fun load(): ByteArray {
        if (file.isFile && System.currentTimeMillis() - file.lastModified() in 0..KEEP_MS) {
            val kept = file.readBytes()
            if (gnssFileLooksRight(kept)) return kept
        }
        val connection = URL(GNSS_URL).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", userAgent)
            if (connection.responseCode != 200) throw IOException(tr("Server antwortet mit ${connection.responseCode}", "the server answers ${connection.responseCode}"))
            val data = connection.inputStream.use { it.readNBytes(MAX_BYTES + 1) }
            if (!gnssFileLooksRight(data) || data.size > MAX_BYTES) {
                throw IOException(tr("die Datei sieht nicht aus wie erwartet (${data.size} Byte)", "the file does not look as expected (${data.size} bytes)"))
            }
            file.parentFile?.mkdirs()
            val partial = File(file.path + ".part")
            partial.writeBytes(data)
            if (!partial.renameTo(file)) partial.delete()
            return data
        } finally {
            connection.disconnect()
        }
    }
}
