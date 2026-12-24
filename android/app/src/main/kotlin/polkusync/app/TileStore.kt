package polkusync.app

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class TileKey(val source: TileSource, val z: Int, val x: Int, val y: Int)

private const val TAG = "PolkuSync"

/** So lange gilt eine gespeicherte Kachel als frisch; danach wird sie bei Gelegenheit neu geholt. */
private const val FRESH_MS = 30L * 24 * 3600 * 1000

/** Nach einem Fehlschlag frühestens nach dieser Zeit noch einmal versuchen. */
private const val RETRY_MS = 30_000L

/** So viele Kacheln bleiben mindestens und höchstens im Arbeitsspeicher (je etwa 260 kB). */
private const val MEMORY_MIN = 160
private const val MEMORY_MAX = TileStore.MAX_VISIBLE * 3 / 2

/**
 * Kartenkacheln: Arbeitsspeicher -> Datei -> Netz, für Grundkarten und Überlagerungen.
 * Höchstens zwei Abrufe gleichzeitig über alle Server, und nur für Kacheln, die gerade
 * zu sehen sind; gespeicherte Kacheln werden nicht erneut geladen.
 */
class TileStore(context: Context) {
    private val dir = File(context.filesDir, "tiles")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val memory = LruCache<TileKey, ImageBitmap>(MEMORY_MIN)

    /** Steht für eine Kachel, die es beim Server nicht gibt; so wird nicht immer wieder danach gefragt. */
    private val nothing: ImageBitmap = ImageBitmap(1, 1)
    private val lock = Any()
    private var wanted: List<TileKey> = emptyList()

    /** Kacheln für ein Teilen-Bild; sie laufen über dieselben zwei Abrufe wie die der Karte. */
    private var forPicture: List<TileKey> = emptyList()
    private val busy = HashSet<TileKey>()
    private val failedAt = HashMap<TileKey, Long>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val userAgent = "${context.getString(R.string.app_name)}/${BuildConfig.VERSION_NAME} (Android; ${context.packageName})"

    private val _generation = MutableStateFlow(0)

    /** Zählt jeden abgeschlossenen Versuch, auch einen gescheiterten. */
    private val settled = MutableStateFlow(0)

    /** Zählt hoch, sobald eine neue Kachel da ist; wer zeichnet, liest das mit. */
    val generation: StateFlow<Int> = _generation

    init {
        repeat(2) { scope.launch { worker() } }
    }

    fun cached(key: TileKey): ImageBitmap? = memory.get(key)

    /**
     * Meldet, welche Kacheln gerade fehlen (wichtigste zuerst), und wie viele die Karte insgesamt zeigt.
     * Ersetzt die vorige Meldung. Der Arbeitsspeicher wächst mit, damit sichtbare Kacheln einander
     * nicht verdrängen, wenn mehrere Ebenen oder ein hoher Detailgrad viele auf einmal brauchen.
     */
    fun want(keys: List<TileKey>, visible: Int) {
        val room = (visible * 3 / 2).coerceIn(MEMORY_MIN, MEMORY_MAX)
        if (room > memory.maxSize() || room * 3 < memory.maxSize()) memory.resize(room)
        synchronized(lock) { wanted = keys }
        if (keys.isNotEmpty()) wake.trySend(Unit)
    }

    /**
     * Holt genau diese Kacheln für ein Teilen-Bild, das gerade zu sehen ist. Was nach [timeoutMs]
     * oder nach einem Fehlschlag nicht da ist, fehlt im Ergebnis.
     */
    suspend fun fetch(keys: Set<TileKey>, timeoutMs: Long = 40_000): Map<TileKey, ImageBitmap> {
        val got = HashMap<TileKey, ImageBitmap>()
        fun open(): List<TileKey> {
            for (key in keys) if (key !in got) memory.get(key)?.let { got[key] = it }
            val now = System.currentTimeMillis()
            return synchronized(lock) { keys.filter { it !in got && now - (failedAt[it] ?: 0) > RETRY_MS } }
        }
        var asked: List<TileKey> = emptyList()
        try {
            withTimeoutOrNull(timeoutMs) {
                while (true) {
                    val seen = settled.value
                    val open = open()
                    if (open.isEmpty()) break
                    asked = open
                    synchronized(lock) { forPicture = open }
                    wake.trySend(Unit)
                    settled.first { it != seen }
                }
            }
        } finally {
            synchronized(lock) { if (forPicture === asked) forPicture = emptyList() }
        }
        return got
    }

    private fun next(): TileKey? = synchronized(lock) {
        val now = System.currentTimeMillis()
        val key = (wanted.asSequence() + forPicture).firstOrNull {
            it.source.url != null && memory.get(it) == null && it !in busy && now - (failedAt[it] ?: 0) > RETRY_MS
        }
        if (key != null) {
            busy.add(key)
            wake.trySend(Unit) // der andere Abruf kann an der nächsten arbeiten
        }
        key
    }

    private suspend fun worker() {
        while (true) {
            val key = next()
            if (key == null) {
                wake.receive()
                continue
            }
            try {
                val bitmap = load(key)
                if (bitmap != null) {
                    memory.put(key, bitmap)
                    _generation.value++
                } else {
                    synchronized(lock) { failedAt[key] = System.currentTimeMillis() }
                }
            } catch (error: Exception) {
                Log.w(TAG, "Kachel ${key.z}/${key.x}/${key.y}: ${error.message}")
                synchronized(lock) { failedAt[key] = System.currentTimeMillis() }
            } finally {
                synchronized(lock) { busy.remove(key) }
                settled.value++
            }
        }
    }

    private fun file(key: TileKey) = File(dir, "${key.source.id}/${key.z}/${key.x}/${key.y}.png")

    private fun load(key: TileKey): ImageBitmap? {
        val file = file(key)
        val stored = if (file.exists()) decode(file.readBytes()) else null
        if (stored != null && System.currentTimeMillis() - file.lastModified() < FRESH_MS) return stored
        val fetched = runCatching { fetch(key) }.getOrNull() ?: return stored // ohne Netz bleibt die alte Kachel
        if (fetched.isEmpty()) return stored ?: nothing
        val image = decode(fetched) ?: return stored
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeBytes(fetched)
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        return image
    }

    private fun decode(bytes: ByteArray): ImageBitmap? {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        // Wo eine Überlagerung nichts zeigt, kommt eine winzige, ganz durchsichtige Kachel; die braucht keinen Speicher.
        if (bytes.size < 1024 && bitmap.hasAlpha()) {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            if (pixels.all { it ushr 24 == 0 }) return nothing
        }
        return bitmap.asImageBitmap()
    }

    /** Holt eine Kachel. Ein leeres Ergebnis heißt: Der Server hat an dieser Stelle keine (HTTP 404). */
    private fun fetch(key: TileKey): ByteArray? {
        val template = key.source.url ?: return null
        val url = template.replace("{s}", "abc"[(key.x + key.y) % 3].toString())
            .replace("{z}", key.z.toString()).replace("{x}", key.x.toString()).replace("{y}", key.y.toString())
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", userAgent)
            if (connection.responseCode == 404) return ByteArray(0)
            if (connection.responseCode != 200) throw java.io.IOException("HTTP ${connection.responseCode}")
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    suspend fun sizeBytes(): Long = withContext(Dispatchers.IO) {
        dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        dir.deleteRecursively()
        memory.evictAll()
        _generation.value++
    }

    companion object {
        /** Mehr Kacheln zeigt eine Karte nicht auf einmal; sonst verdrängten sie einander aus dem Arbeitsspeicher. */
        const val MAX_VISIBLE = 320
    }
}
