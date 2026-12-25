package polkusync.app

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileNotFoundException
import java.io.IOException
import polkusync.core.BackupException
import polkusync.core.BackupProblem
import polkusync.core.RemoteStore
import polkusync.core.tr

/**
 * Ein Ordner, den der Nutzer in der Dateiauswahl von Android freigegeben hat: Gerätespeicher,
 * SD-Karte, USB-Stick oder was eine andere App als Ordner anbietet. Braucht keine Berechtigung.
 */
class FolderStore(context: Context, private val tree: Uri) : RemoteStore {
    private val resolver = context.contentResolver

    private class Item(val id: String, val size: Long, val dir: Boolean)

    /** Kennungen der Ordner, wie der Anbieter sie nennt; "" ist der gewählte Ordner. */
    private val dirs = HashMap<String, String>()

    init {
        dirs[""] = DocumentsContract.getTreeDocumentId(tree)
        items("") ?: throw gone(null)
    }

    private fun gone(cause: Throwable?) = BackupException(
        BackupProblem.FOLDER,
        tr("Der Ordner ist nicht erreichbar. Fehlt die Speicherkarte, oder wurde er verschoben? Sonst bitte neu wählen.", "The folder cannot be reached. Is the memory card missing, or was the folder moved? Otherwise please choose it again."),
        cause,
    )

    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (error: BackupException) {
        throw error
    } catch (error: SecurityException) {
        throw gone(error)
    } catch (error: FileNotFoundException) {
        throw gone(error)
    } catch (error: IOException) {
        throw BackupException(BackupProblem.OTHER, tr("Schreiben oder Lesen im Ordner fehlgeschlagen (${error.message}); vielleicht ist der Speicher voll", "Writing or reading in the folder failed (${error.message}); the storage may be full"), error)
    } catch (error: RuntimeException) {
        // Fremde Anbieter werfen hier alles Mögliche.
        throw gone(error)
    }

    private fun doc(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    private fun items(dir: String): Map<String, Item>? = guard {
        val id = dirId(dir) ?: return null
        val out = HashMap<String, Item>()
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_SIZE, Document.COLUMN_MIME_TYPE)
        val cursor = resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null) ?: throw gone(null)
        cursor.use {
            while (it.moveToNext()) {
                out[it.getString(1) ?: continue] = Item(it.getString(0), if (it.isNull(2)) -1 else it.getLong(2), it.getString(3) == Document.MIME_TYPE_DIR)
            }
        }
        out
    }

    private fun dirId(dir: String): String? {
        dirs[dir]?.let { return it }
        val item = items(dir.substringBeforeLast('/', ""))?.get(dir.substringAfterLast('/'))?.takeIf { it.dir } ?: return null
        dirs[dir] = item.id
        return item.id
    }

    private fun makeDir(dir: String): String = dirId(dir) ?: guard {
        val parent = makeDir(dir.substringBeforeLast('/', ""))
        val made = DocumentsContract.createDocument(resolver, doc(parent), Document.MIME_TYPE_DIR, dir.substringAfterLast('/')) ?: throw gone(null)
        DocumentsContract.getDocumentId(made).also { dirs[dir] = it }
    }

    override fun list(dir: String): Map<String, Long>? = items(dir)?.filterValues { !it.dir }?.mapValues { it.value.size }

    override fun read(path: String): ByteArray = guard {
        val item = items(path.substringBeforeLast('/', ""))?.get(path.substringAfterLast('/')) ?: throw FileNotFoundException(path)
        resolver.openInputStream(doc(item.id))?.use { it.readBytes() } ?: throw FileNotFoundException(path)
    }

    /** Kennungen vorhandener Dateien je Ordner, damit nicht jede Datei den ganzen Ordner neu auflistet. */
    private val known = HashMap<String, HashMap<String, String>>()

    override fun write(path: String, data: ByteArray): Unit = guard {
        val dir = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        val parent = makeDir(dir)
        val there = known.getOrPut(dir) { HashMap(items(dir).orEmpty().mapValues { it.value.id }) }
        val part = "$name.part"
        // Reste eines abgebrochenen Laufs; ohne Löschen hieße die neue Datei "… (1)".
        for (old in listOf(part, name)) there.remove(old)?.let { DocumentsContract.deleteDocument(resolver, doc(it)) }
        val made = DocumentsContract.createDocument(resolver, doc(parent), "application/octet-stream", part) ?: throw gone(null)
        (resolver.openOutputStream(made, "w") ?: throw gone(null)).use { it.write(data) }
        val final = DocumentsContract.renameDocument(resolver, made, name) ?: made
        val got = resolver.query(final, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        if (got != name) throw BackupException(BackupProblem.OTHER, tr("Der Ordner nimmt den Dateinamen $name nicht an", "The folder does not accept the file name $name"))
        there[name] = DocumentsContract.getDocumentId(final)
    }

    override fun delete(path: String): Unit = guard {
        val dir = path.substringBeforeLast('/', "")
        val there = known.getOrPut(dir) { HashMap(items(dir).orEmpty().mapValues { it.value.id }) }
        there.remove(path.substringAfterLast('/'))?.let { DocumentsContract.deleteDocument(resolver, doc(it)) }
    }

    override fun close() = Unit

    companion object {
        /** Ein lesbarer Name für die Anzeige: „polkusync“ oder „1234-5678: Backup/polkusync“. */
        fun label(tree: Uri): String {
            val id = DocumentsContract.getTreeDocumentId(tree)
            val volume = id.substringBefore(':', "")
            val path = id.substringAfter(':')
            return if (volume.isEmpty() || volume == "primary") path.ifEmpty { id } else "$volume: $path"
        }
    }
}
