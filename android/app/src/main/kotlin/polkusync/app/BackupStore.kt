package polkusync.app

import android.content.Context
import android.net.Uri
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import polkusync.core.Backup
import polkusync.core.BackupException
import polkusync.core.BackupKeys
import polkusync.core.BackupMemo
import polkusync.core.BackupProblem
import polkusync.core.BackupSource
import polkusync.core.BackupState
import polkusync.core.BackupStateName
import polkusync.core.RemoteStore
import polkusync.core.SftpStore
import polkusync.core.SftpTarget
import polkusync.core.hex
import polkusync.core.tr
import polkusync.core.unhex

/** Die beiden Ziele. Jedes hat eigene Einstellungen und einen eigenen Stand; beide gehen auch zusammen. */
enum class BackupKind(val prefs: String) { SERVER("backup"), FOLDER("backup-folder") }

/** Wohin gesichert wird. */
sealed interface BackupPlace {
    data class Server(val target: SftpTarget, val password: String) : BackupPlace

    /** Ein in der Dateiauswahl freigegebener Ordner. */
    data class Folder(val uri: String) : BackupPlace
}

/** Was der Nutzer eingestellt hat. Passwörter stehen hier nur im Speicher; abgelegt sind sie verschlüsselt. */
data class BackupConfig(
    val place: BackupPlace,
    /** Leer: das Backup ist nicht verschlüsselt. */
    val passphrase: String,
    val on: Boolean = true,
    /** Auch über das Mobilfunknetz sichern, nicht nur im WLAN. */
    val mobile: Boolean = false,
    val everyDays: Int = 1,
)

data class BackupStatus(
    val running: Boolean = false,
    val progress: String = "",
    /** Zuletzt mit dem Server verglichen und für aktuell befunden. */
    val lastOkMs: Long = 0,
    /** Was dabei herauskam: Dateien und Bytes im neuesten Stand. */
    val files: Int = 0,
    val bytes: Long = 0,
    val error: String? = null,
    /** Hilft nur ein Eingriff des Nutzers (Passwort, Ordner, anderer Server-Schlüssel)? */
    val needsUser: Boolean = false,
    val restoring: Boolean = false,
)

/** Was nach dem Wiederherstellen zu sagen ist. */
class RestoreReport(val files: Int, val fresh: Int, val failed: List<String>, val error: String? = null)

/**
 * Ein Backup-Ziel: Einstellungen, was gesichert wird, Sichern und Wiederherstellen.
 *
 * Mit [BackupKind.SERVER] der vierte Netzzugriff der App: von sich aus aus, nur zu dem Server, den
 * der Nutzer einträgt. [BackupKind.FOLDER] schreibt in einen Ordner auf dem Gerät, ohne Netz.
 */
class BackupStore(private val context: Context, val kind: BackupKind) {
    private val prefs = context.getSharedPreferences(kind.prefs, Context.MODE_PRIVATE)

    /** Für den Zeitplan (BackupWork.kt): läuft gerade, und danach noch einmal vergleichen. */
    @Volatile var working = false

    @Volatile var again = false
    private val mutex = Mutex()
    private val memo = BackupMemo()

    private val _config = MutableStateFlow(readConfig())
    val config: StateFlow<BackupConfig?> = _config

    private val _status = MutableStateFlow(
        BackupStatus(
            lastOkMs = prefs.getLong("lastOk", 0), files = prefs.getInt("files", 0), bytes = prefs.getLong("bytes", 0),
            error = prefs.getString("error", null), needsUser = prefs.getBoolean("needsUser", false),
        ),
    )
    val status: StateFlow<BackupStatus> = _status

    /** Kennung dieser Installation, damit sich zwei Handys im selben Ordner nicht in die Quere kommen. */
    private val install: String
        get() = prefs.getString("install", null) ?: UUID.randomUUID().toString().take(8).also { prefs.edit().putString("install", it).apply() }

    // --- Einstellungen -----------------------------------------------------

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
        }.generateKey()
    }

    private fun seal(text: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()), Base64.NO_WRAP)
    }

    private fun unseal(text: String): String {
        val data = Base64.decode(text, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12)) }
        return String(cipher.doFinal(data, 12, data.size - 12))
    }

    /** Der abgeleitete Schlüssel liegt neben dem Passwort, genauso verschlüsselt; er gilt nur für dieses Passwort und Salz. */
    private val keys = object : BackupKeys {
        override fun find(passphrase: String, salt: ByteArray): ByteArray? = try {
            prefs.getString("derived", null)?.let { JSONObject(unseal(it)) }
                ?.takeIf { it.getString("passphrase") == passphrase && it.getString("salt") == salt.hex() }?.getString("key")?.unhex()
        } catch (error: Exception) {
            null // dann eben neu rechnen
        }

        override fun keep(passphrase: String, salt: ByteArray, master: ByteArray) {
            prefs.edit().putString("derived", seal(JSONObject().put("passphrase", passphrase).put("salt", salt.hex()).put("key", master.hex()).toString())).apply()
        }
    }

    private fun readConfig(): BackupConfig? {
        return try {
            val place = when (kind) {
                BackupKind.SERVER -> BackupPlace.Server(
                    SftpTarget(
                        prefs.getString("host", null) ?: return null, prefs.getInt("port", 22), prefs.getString("user", "")!!,
                        prefs.getString("folder", "")!!, prefs.getString("hostKey", null),
                    ),
                    unseal(prefs.getString("password", "")!!),
                )
                BackupKind.FOLDER -> BackupPlace.Folder(prefs.getString("uri", null) ?: return null)
            }
            BackupConfig(
                place, prefs.getString("passphrase", null)?.let { unseal(it) } ?: "",
                prefs.getBoolean("on", true), prefs.getBoolean("mobile", false), prefs.getInt("everyDays", 1),
            )
        } catch (error: Exception) {
            Log.e(TAG, "Zugangsdaten des Backups nicht lesbar", error)
            null
        }
    }

    fun save(config: BackupConfig) {
        val before = _config.value
        val edit = prefs.edit()
        when (val place = config.place) {
            is BackupPlace.Server -> edit.putString("host", place.target.host).putInt("port", place.target.port).putString("user", place.target.user)
                .putString("folder", place.target.folder).putString("hostKey", place.target.hostKey).putString("password", seal(place.password))
            is BackupPlace.Folder -> edit.putString("uri", place.uri)
        }
        edit.putString("passphrase", config.passphrase.ifEmpty { null }?.let { seal(it) })
            .putBoolean("on", config.on).putBoolean("mobile", config.mobile).putInt("everyDays", config.everyDays)
            .putLong("since", if (before == null || !before.on) System.currentTimeMillis() else prefs.getLong("since", 0)).apply()
        if (before == null || !samePlace(before.place, config.place) || before.passphrase != config.passphrase) {
            // Ein anderes Ziel: Was über das alte bekannt war, gilt nicht mehr.
            memo.hashes = emptyMap()
            memo.stateName = null
            memo.state = null
            prefs.edit().remove("lastOk").remove("files").remove("bytes").remove("error").remove("needsUser").putLong("since", System.currentTimeMillis()).apply()
            _status.value = BackupStatus()
        }
        prefs.edit().remove("error").remove("needsUser").apply()
        _status.update { it.copy(error = null, needsUser = false) }
        _config.value = config
    }

    private fun samePlace(a: BackupPlace, b: BackupPlace) =
        if (a is BackupPlace.Server && b is BackupPlace.Server) a.target == b.target else a == b

    /** Vergisst Server und Passwörter. Auf dem Server bleibt alles liegen. */
    fun forget() {
        val keep = install
        prefs.edit().clear().putString("install", keep).apply()
        _config.value = null
        _status.value = BackupStatus()
    }

    /** Seit wann kein Abgleich mehr gelungen ist, in Tagen; null, solange das im Rahmen ist. */
    fun overdueDays(now: Long = System.currentTimeMillis()): Int? {
        val config = _config.value?.takeIf { it.on } ?: return null
        val last = maxOf(_status.value.lastOkMs, prefs.getLong("since", now))
        val days = ((now - last) / 86_400_000L).toInt()
        return days.takeIf { it >= config.everyDays + 2 }
    }

    fun due(now: Long = System.currentTimeMillis()): Boolean {
        val config = _config.value?.takeIf { it.on } ?: return false
        // Eine Stunde Luft, damit ein täglicher Lauf nicht jeden Tag etwas später kommt.
        return now - _status.value.lastOkMs >= config.everyDays * 86_400_000L - 3_600_000L
    }

    // --- Was gesichert wird ------------------------------------------------

    private fun sources(): List<BackupSource> {
        val root = context.filesDir
        val out = ArrayList<BackupSource>()
        fun add(file: File, path: String) {
            if (file.isFile && !file.name.endsWith(".part") && !file.name.endsWith(".tmp") && !file.name.startsWith(".")) {
                out.add(BackupSource(path, "${file.length()}/${file.lastModified()}") { file.readBytes() })
            }
        }
        for (dir in FOLDERS) File(root, dir).listFiles().orEmpty().sortedBy { it.name }.forEach { add(it, "$dir/${it.name}") }
        for (name in FILES) add(File(root, name), name)
        val settings = App.instance.settings.export().toString().toByteArray()
        out.add(BackupSource(SETTINGS_FILE, settings.decodeToString()) { settings })
        return out
    }

    // --- Sichern -----------------------------------------------------------

    private fun open(config: BackupConfig): RemoteStore = try {
        connect(config.place)
    } catch (error: polkusync.core.UnknownHostKey) {
        throw BackupException(BackupProblem.HOST_KEY_UNKNOWN, tr("Der Server ist noch nicht bestätigt", "The server has not been confirmed yet"))
    }

    private fun connect(place: BackupPlace): RemoteStore = when (place) {
        is BackupPlace.Server -> SftpStore.connect(place.target, place.password)
        is BackupPlace.Folder -> FolderStore(context, Uri.parse(place.uri))
    }

    /**
     * Vergleicht mit dem Server und lädt hoch, was dort fehlt.
     * [proceed] false: Schluss für diesmal; der nächste Lauf macht weiter.
     */
    suspend fun run(proceed: () -> Boolean = { true }): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            val config = _config.value ?: return@withLock
            val sources = sources()
            // Ein leeres Handy (neu, vor dem Wiederherstellen) hat nichts zu sichern, nur Voreinstellungen.
            if (sources.none { '/' in it.path }) return@withLock
            _status.update { it.copy(running = true, progress = tr("Verbinde …", "Connecting …")) }
            try {
                val workouts = App.instance.library.summaries.value.orEmpty().size
                open(config).use { remote ->
                    _status.update { it.copy(progress = tr("Vergleiche …", "Comparing …")) }
                    val backup = Backup.open(remote, config.passphrase, create = false, keys = keys)
                    val result = backup.update(sources, memo, install, "${Build.MANUFACTURER} ${Build.MODEL}", workouts, System.currentTimeMillis() / 1000) { done, total ->
                        if (!proceed()) throw Paused()
                        _status.update { it.copy(progress = tr("Sichere Datei ${done + 1} von $total …", "Backing up file ${done + 1} of $total …")) }
                    }
                    Log.i(TAG, "Backup: ${result.uploaded} Dateien, ${result.uploadedBytes} Byte hochgeladen, Stand ${result.stateName}, neu: ${result.newState}")
                    val now = System.currentTimeMillis()
                    val bytes = result.state.entries.sumOf { it.size }
                    prefs.edit().putLong("lastOk", now).putInt("files", result.state.entries.size).putLong("bytes", bytes).remove("error").remove("needsUser").apply()
                    _status.value = BackupStatus(lastOkMs = now, files = result.state.entries.size, bytes = bytes)
                    // Das Backup ist fertig; ein Fehler beim Aufräumen ändert daran nichts, der nächste Tag versucht es wieder.
                    if (result.newState) try {
                        val (states, files) = backup.tidy(install) { if (!proceed()) throw Paused() }
                        if (states > 0) Log.i(TAG, "Backup aufgeräumt: $states alte Stände, $files abgelöste Dateien")
                    } catch (error: IOException) {
                        Log.w(TAG, "Backup nicht aufgeräumt: ${error.message ?: error.javaClass.simpleName}")
                    }
                }
            } catch (error: Paused) {
                throw error
            } catch (error: IOException) {
                val problem = (error as? BackupException)?.problem
                fail(error.message ?: error.javaClass.simpleName, problem in USER_PROBLEMS)
                throw error
            } finally {
                _status.update { it.copy(running = false, progress = "") }
            }
        }
    }

    private fun fail(text: String, needsUser: Boolean) {
        Log.w(TAG, "Backup: $text")
        prefs.edit().putString("error", text).putBoolean("needsUser", needsUser).apply()
        _status.update { it.copy(error = text, needsUser = needsUser) }
    }

    /** Kein Fehler: Die Zeit für diesen Lauf ist um oder das Netz passt nicht mehr. */
    class Paused : IOException()

    // --- Einrichten --------------------------------------------------------

    class Found(val exists: Boolean, val encrypted: Boolean)

    /** Prüft Anmeldung und Ordner. Wirft [polkusync.core.UnknownHostKey], solange der Server nicht bestätigt ist. */
    suspend fun probe(place: BackupPlace): Found = withContext(Dispatchers.IO) {
        connect(place).use { remote ->
            val header = Backup.header(remote)
            Found(header != null, header?.encrypted == true)
        }
    }

    /** Legt das Backup im Ordner an oder öffnet das vorhandene; liefert die Stände darin, neuester zuerst. */
    suspend fun prepare(config: BackupConfig): List<BackupStateName> = withContext(Dispatchers.IO) {
        open(config).use { Backup.open(it, config.passphrase, create = true, keys = keys).stateNames() }
    }

    // --- Wiederherstellen --------------------------------------------------

    class Offer(val name: BackupStateName, val state: BackupState)

    /** Die Stände auf dem Server: je Installation die neuesten, höchstens [limit] im Ganzen. */
    suspend fun offers(limit: Int = 12): List<Offer> = withContext(Dispatchers.IO) {
        val config = _config.value ?: return@withContext emptyList()
        open(config).use { remote ->
            val backup = Backup.open(remote, config.passphrase, create = false, keys = keys)
            val names = backup.stateNames()
            // Von jedem Handy zuerst der neueste, damit ein frisch eingerichtetes die alten nicht verdeckt.
            val newest = names.groupBy { it.install }.map { it.value.first() }
            (newest + names).distinctBy { it.name }.take(limit).sortedByDescending { it.name }.mapNotNull { name ->
                try {
                    Offer(name, backup.state(name))
                } catch (error: BackupException) {
                    if (error.problem != BackupProblem.DAMAGED) throw error
                    null
                }
            }
        }
    }

    /**
     * Holt alles aus einem Stand, was hier fehlt. Was schon da ist, bleibt; Gesundheitsdaten, Namen
     * und die Zuordnung der Fotos werden zusammengeführt. Die Einstellungen kommen nur auf ein leeres Gerät.
     */
    suspend fun restore(offer: Offer, progress: (String) -> Unit): RestoreReport = withContext(Dispatchers.IO) {
        mutex.withLock {
            val app = App.instance
            val config = _config.value ?: throw BackupException(BackupProblem.FOLDER, tr("Kein Backup eingerichtet", "No backup set up"))
            _status.update { it.copy(restoring = true) }
            try {
                val empty = app.library.summaries.value.isNullOrEmpty()
                var fresh = 0
                val failed = ArrayList<String>()
                // Erst die Dateien, dann die Listen, die auf sie verweisen.
                val entries = offer.state.entries.sortedBy { if ('/' in it.path) 0 else 1 }
                open(config).use { remote ->
                    val backup = Backup.open(remote, config.passphrase, create = false, keys = keys)
                    for ((index, entry) in entries.withIndex()) {
                        progress(tr("Datei ${index + 1} von ${entries.size}", "File ${index + 1} of ${entries.size}"))
                        val folder = entry.path.substringBefore('/', "")
                        val file = File(context.filesDir, entry.path)
                        try {
                            when {
                                folder == "health" -> if (app.health.restore(file.name, backup.load(entry))) fresh++
                                folder in FOLDERS && entry.path.count { it == '/' } == 1 -> if (!file.exists()) {
                                    val data = backup.load(entry)
                                    file.parentFile!!.mkdirs()
                                    val part = File(file.path + ".part")
                                    part.writeBytes(data)
                                    if (!part.renameTo(file)) throw IOException(tr("nicht speicherbar", "cannot be stored"))
                                    fresh++
                                }
                                entry.path == "names.json" -> if (app.names.restore(backup.load(entry).decodeToString())) fresh++
                                entry.path == "photos.json" -> if (app.photos.restore(backup.load(entry).decodeToString())) fresh++
                                entry.path == SETTINGS_FILE -> if (empty) {
                                    app.settings.restore(JSONObject(backup.load(entry).decodeToString()))
                                    fresh++
                                }
                                else -> Log.w(TAG, "Unbekannt im Backup: ${entry.path}")
                            }
                        } catch (error: Exception) {
                            // Reißt die Verbindung, ist der Rest auch verloren; eine beschädigte Datei hält die übrigen nicht auf.
                            if (error is BackupException && error.problem == BackupProblem.UNREACHABLE) throw error
                            Log.w(TAG, "Wiederherstellen: ${entry.path}", error)
                            failed.add("${entry.path}: ${error.message}")
                        }
                    }
                }
                app.library.refresh()
                RestoreReport(entries.size, fresh, failed)
            } finally {
                _status.update { it.copy(restoring = false) }
            }
        }
    }

    private val _restored = MutableStateFlow<RestoreReport?>(null)

    /** Das Ergebnis des letzten Wiederherstellens, bis es jemand gesehen hat. */
    val restored: StateFlow<RestoreReport?> = _restored

    fun clearRestored() {
        _restored.value = null
    }

    /** Läuft weiter, auch wenn die Seite verlassen wird. */
    fun startRestore(offer: Offer) {
        if (_status.value.restoring) return
        _status.update { it.copy(restoring = true, progress = tr("Verbinde …", "Connecting …")) }
        App.instance.scope.launch {
            _restored.value = try {
                restore(offer) { text -> _status.update { it.copy(progress = tr("Stelle wieder her: $text", "Restoring: $text")) } }
            } catch (error: IOException) {
                RestoreReport(offer.state.entries.size, 0, emptyList(), error.message ?: error.javaClass.simpleName)
            } finally {
                _status.update { it.copy(restoring = false, progress = "") }
            }
            BackupScheduler.requestAll(context)
        }
    }

    companion object {
        /** Hier hilft kein neuer Versuch; Wiederholen führt bei falschem Passwort zur Sperre durch das NAS. */
        private val USER_PROBLEMS = setOf(BackupProblem.LOGIN, BackupProblem.HOST_KEY_CHANGED, BackupProblem.HOST_KEY_UNKNOWN, BackupProblem.PASSPHRASE, BackupProblem.FORMAT)
        private const val TAG = "PolkuSync"
        private const val KEY_ALIAS = "polkusync-backup"
        private const val SETTINGS_FILE = "settings.json"

        /** Alles, was sich nicht neu berechnen oder laden lässt. Nicht dabei: Übersichts-Index, Kartenkacheln, Protokolle. */
        private val FOLDERS = listOf("captures", "exports", "imports", "health", "photos", "routes")
        private val FILES = listOf("names.json", "photos.json")
    }
}
