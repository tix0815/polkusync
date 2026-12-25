package polkusync.core

import java.io.Closeable
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/*
 * Das Backup auf einem Server des Nutzers. Aufbau: docs/backup-format.md.
 *
 * Grundsatz: Auf dem Server wird nie ein gültiger Inhalt überschrieben, und gelöscht werden nur
 * abgelöste Fassungen ([Backup.tidy]), nie ein Workout oder ein Foto. Jede Datei trägt die Prüfsumme ihres Inhalts im Namen; ein Stand ist eine Liste solcher Namen in einer
 * eigenen Datei. Ein abgebrochener Lauf hinterlässt höchstens Dateien, die noch in keinem Stand
 * stehen, und der nächste macht dort weiter.
 */

const val BACKUP_HEADER = "polkusync-backup.txt"
const val BACKUP_STATES = "states"
private const val BACKUP_FILES = "files"
private const val BACKUP_OBJECTS = "objects"
private const val BACKUP_VERSION = 1

/** Größere Gesundheitsdateien gehen in Stücken: Sie wachsen hinten an, also ändert sich nur das letzte. */
private const val BACKUP_PART = 65_536
private const val KDF_ROUNDS = 600_000
private val CRYPT_START = "PSB1".toByteArray(Charsets.US_ASCII)
private const val CRYPT_EXTRA = 4 + 12 + 16

enum class BackupProblem { UNREACHABLE, HOST_KEY_UNKNOWN, HOST_KEY_CHANGED, LOGIN, FOLDER, PASSPHRASE, FORMAT, DAMAGED, OTHER }

/** [problem] sagt, ob der Nutzer etwas tun muss oder ob Warten hilft. */
class BackupException(val problem: BackupProblem, message: String, cause: Throwable? = null) : IOException(message, cause)

/** Der Speicher auf der Gegenseite. Pfade gelten ab dem gewählten Ordner, mit "/" getrennt. */
interface RemoteStore : Closeable {
    /** Name zu Größe aller Dateien im Ordner; null, wenn es den Ordner nicht gibt. */
    fun list(dir: String): Map<String, Long>?
    fun read(path: String): ByteArray

    /** Legt fehlende Ordner an. Die Datei erscheint erst unter ihrem Namen, wenn sie vollständig ist. */
    fun write(path: String, data: ByteArray)

    /** Löscht eine Datei; fehlt sie schon, ist das kein Fehler. */
    fun delete(path: String)
}

fun sha256(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).hex()

/** Ein Backup-Pfad vom Server darf nie aus dem Ordner der App hinausführen. */
fun safeBackupPath(path: String): Boolean =
    path.isNotEmpty() && path.length < 300 && path.none { it < ' ' || it == '\\' } && path.split("/").none { it.isEmpty() || it == "." || it == ".." }

/** Verschlüsselung mit einem Passwort: AES-256-GCM; [master] kommt aus [derive]. */
class BackupCrypt(private val master: ByteArray) {
    private fun key(use: String, algorithm: String) =
        SecretKeySpec(Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(master, "HmacSHA256")) }.doFinal(use.toByteArray()), algorithm)

    private val fileKey = key("files", "AES")
    private val nameKey = key("names", "HmacSHA256")

    private fun mac(text: String) = Mac.getInstance("HmacSHA256").apply { init(nameKey) }.doFinal(text.toByteArray()).hex()

    /** Woran sich ein falsches Passwort erkennen lässt. */
    val check: String get() = mac("polkusync-backup").take(32)

    /** Der Name verrät weder den Pfad noch die Prüfsumme des Inhalts. */
    fun name(content: String): String = mac("object:$content").take(40)

    /** [place] ist der Pfad auf dem Server; vertauschte Dateien fallen beim Lesen auf. */
    fun seal(place: String, data: ByteArray): ByteArray {
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, fileKey, GCMParameterSpec(128, nonce))
        cipher.updateAAD(place.toByteArray())
        return CRYPT_START + nonce + cipher.doFinal(data)
    }

    fun open(place: String, data: ByteArray): ByteArray {
        if (data.size < CRYPT_EXTRA || !data.copyOf(4).contentEquals(CRYPT_START)) throw damaged(place)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, fileKey, GCMParameterSpec(128, data, 4, 12))
        cipher.updateAAD(place.toByteArray())
        return try {
            cipher.doFinal(data, 16, data.size - 16)
        } catch (error: GeneralSecurityException) {
            throw damaged(place)
        }
    }

    companion object {
        /** PBKDF2-HMAC-SHA256: absichtlich langsam, auf dem Handy mehrere Sekunden. */
        fun derive(passphrase: String, salt: ByteArray, rounds: Int): ByteArray {
            // Dasselbe Passwort soll gelten, gleich wie die Tastatur Umlaute zusammensetzt.
            val chars = Normalizer.normalize(passphrase, Normalizer.Form.NFC).toCharArray()
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(chars, salt, rounds, 256)).encoded
        }
    }
}

/** Merkt sich den abgeleiteten Schlüssel, damit nicht jeder Lauf Sekunden rechnet. */
interface BackupKeys {
    fun find(passphrase: String, salt: ByteArray): ByteArray?
    fun keep(passphrase: String, salt: ByteArray, master: ByteArray)
}

private fun damaged(place: String) =
    BackupException(BackupProblem.DAMAGED, tr("Datei im Backup ist beschädigt: $place", "File in the backup is damaged: $place"))

/** Eine Datei der App, die gesichert wird. [stamp] ändert sich, wenn sich der Inhalt geändert haben kann. */
class BackupSource(val path: String, val stamp: String, val read: () -> ByteArray)

class BackupPart(val place: String, val size: Int)

class BackupEntry(val path: String, val size: Long, val sha: String, val parts: List<BackupPart>)

/** Ein Stand: was zu einem Zeitpunkt auf dem Gerät war. */
class BackupState(val createdS: Long, val device: String, val workouts: Int, val entries: List<BackupEntry>) {
    /** Gleicher Inhalt, gleich wann. */
    fun sameContent(other: BackupState): Boolean =
        entries.size == other.entries.size && entries.map { it.path to it.sha }.toSet() == other.entries.map { it.path to it.sha }.toSet()

    fun text(): String = buildString {
        append("polkusync-state\t$BACKUP_VERSION\n")
        append("created\t").append(Instant.ofEpochSecond(createdS)).append('\n')
        append("device\t").append(device.filter { it >= ' ' }.take(60)).append('\n')
        append("workouts\t$workouts\n")
        for (e in entries.sortedBy { it.path }) {
            append("file\t${e.sha}\t${e.size}\t${e.path}\t")
            append(e.parts.joinToString(" ") { "${it.size}:${it.place}" }).append('\n')
        }
        append("end\t${entries.size}\n")
    }

    companion object {
        fun parse(text: String): BackupState {
            fun bad(): Nothing = throw BackupException(BackupProblem.DAMAGED, tr("Stand im Backup ist nicht lesbar", "A state in the backup cannot be read"))
            val rows = text.trimEnd('\n').split("\n").map { it.split("\t") }
            if (rows.first().getOrNull(0) != "polkusync-state") bad()
            if (rows.first().getOrNull(1) != "$BACKUP_VERSION") throw newer()
            val entries = rows.filter { it[0] == "file" }.map { r ->
                if (r.size != 5 || !safeBackupPath(r[3])) bad()
                val parts = r[4].split(" ").filter { it.isNotEmpty() }.map {
                    val place = it.substringAfter(':')
                    if (!safeBackupPath(place)) bad()
                    BackupPart(place, it.substringBefore(':').toIntOrNull() ?: bad())
                }
                BackupEntry(r[3], r[2].toLongOrNull() ?: bad(), r[1], parts)
            }
            // Die letzte Zeile zählt mit: Ein abgeschnittener Stand soll nicht als vollständig gelten.
            if (rows.last()[0] != "end" || rows.last().getOrNull(1)?.toIntOrNull() != entries.size) bad()
            fun field(name: String) = rows.firstOrNull { it[0] == name }?.getOrNull(1) ?: bad()
            val created = runCatching { Instant.parse(field("created")).epochSecond }.getOrElse { bad() }
            return BackupState(created, field("device"), field("workouts").toIntOrNull() ?: bad(), entries)
        }
    }
}

private fun newer() = BackupException(
    BackupProblem.FORMAT,
    tr("Das Backup stammt von einer neueren Fassung der App. Bitte erst die App aktualisieren.", "The backup was made by a newer version of the app. Please update the app first."),
)

/** Der Name eines Stands auf dem Server: Zeitpunkt (UTC) und Kennung der Installation. */
class BackupStateName(val name: String) {
    val install: String = name.substringAfter('-').substringBefore('.')
    val timeS: Long? = runCatching { Instant.from(STATE_TIME.parse(name.substringBefore('-'))).epochSecond }.getOrNull()

    companion object {
        val STATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
        fun of(timeS: Long, install: String) = BackupStateName("${STATE_TIME.format(Instant.ofEpochSecond(timeS))}-$install.txt")
    }
}

private const val DAY_S = 86_400L
private const val KEEP_DAYS = 30
private const val KEEP_MONTHS = 12

/**
 * Welche Stände einer Installation bleiben: je Tag (UTC) der letzte für 30 Tage, davor je Monat der
 * letzte für ein Jahr, immer der neueste. Gerechnet ab dem neuesten Stand, nicht ab der Uhr des Geräts.
 */
fun statesToKeep(own: List<BackupStateName>): Set<String> {
    val sorted = own.filter { it.timeS != null }.sortedByDescending { it.name }
    val newest = sorted.firstOrNull()?.timeS ?: return emptySet()
    fun month(timeS: Long) = Instant.ofEpochSecond(timeS).atZone(ZoneOffset.UTC).let { it.year * 12 + it.monthValue }
    val slots = HashSet<String>()
    return sorted.filter {
        val time = it.timeS!!
        val day = Math.floorDiv(time, DAY_S)
        when {
            Math.floorDiv(newest, DAY_S) - day < KEEP_DAYS -> slots.add("d$day")
            month(newest) - month(time) <= KEEP_MONTHS -> slots.add("m${month(time)}")
            else -> false
        }
    }.map { it.name }.toSet()
}

/** Dateien, die die App fortschreibt; nur von ihnen gibt es im Backup alte Fassungen. Alles andere bleibt für immer. */
private fun rewritten(path: String) = path.startsWith("health/") || '/' !in path && path.endsWith(".json")

class BackupHeader(val salt: ByteArray?, val rounds: Int, val check: String) {
    val encrypted: Boolean get() = salt != null

    fun text(): String = buildString {
        append("polkusync-backup\t$BACKUP_VERSION\n")
        append("encryption\t").append(if (salt == null) "none" else "aes-256-gcm pbkdf2-hmac-sha256").append('\n')
        if (salt != null) append("salt\t${salt.hex()}\nrounds\t$rounds\ncheck\t$check\n")
        append("\nBackup of PolkuSync. Please do not change or delete anything in this folder.\n")
        append("Format: https://github.com/tix0815/polkusync/blob/main/docs/backup-format.md\n")
    }

    companion object {
        fun parse(text: String): BackupHeader {
            val fields = text.split("\n").map { it.trimEnd('\r').split("\t") }.filter { it.size == 2 }.associate { it[0] to it[1] }
            when (fields["polkusync-backup"]) {
                "$BACKUP_VERSION" -> {}
                null -> throw BackupException(BackupProblem.FORMAT, tr("$BACKUP_HEADER im Ordner ist nicht lesbar", "$BACKUP_HEADER in the folder cannot be read"))
                else -> throw newer()
            }
            if (fields["encryption"] == "none") return BackupHeader(null, 0, "")
            val salt = fields["salt"]?.takeIf { it.length in 16..128 && it.length % 2 == 0 && it.all { c -> c in "0123456789abcdef" } }
            // Obergrenze: Ein fremder Kopf soll das Handy nicht minutenlang rechnen lassen.
            val rounds = fields["rounds"]?.toIntOrNull()?.takeIf { it in 1_000..5_000_000 }
            if (salt == null || rounds == null) throw BackupException(BackupProblem.FORMAT, tr("$BACKUP_HEADER im Ordner ist nicht lesbar", "$BACKUP_HEADER in the folder cannot be read"))
            return BackupHeader(salt.unhex(), rounds, fields["check"] ?: "")
        }
    }
}

class BackupResult(val state: BackupState, val stateName: String, val uploaded: Int, val uploadedBytes: Long, val newState: Boolean)

/** Welche Prüfsumme eine Datei bei welchem [BackupSource.stamp] hatte: erspart das erneute Lesen. */
class BackupMemo(var hashes: Map<String, Pair<String, BackupEntry>> = emptyMap(), var stateName: String? = null, var state: BackupState? = null)

/** Sichern, prüfen und lesen. Ein Objekt je Verbindung. */
class Backup private constructor(private val remote: RemoteStore, private val crypt: BackupCrypt?) {
    private fun put(place: String, data: ByteArray) = remote.write(place, crypt?.seal(place, data) ?: data)

    private fun get(place: String): ByteArray = remote.read(place).let { crypt?.open(place, it) ?: it }

    private fun place(path: String, index: Int, sha: String): String {
        if (crypt != null) return "$BACKUP_OBJECTS/${crypt.name(sha)}"
        val dir = path.substringBeforeLast('/', "")
        val file = path.substringAfterLast('/')
        val stem = file.substringBeforeLast('.')
        val extension = file.substringAfterLast('.', "").let { if (it.isEmpty() || stem.isEmpty()) "" else ".$it" }
        val part = if (index < 0) "" else "-%03d".format(java.util.Locale.ROOT, index)
        return listOf(BACKUP_FILES, dir, "$stem$part.${sha.take(16)}$extension").filter { it.isNotEmpty() }.joinToString("/")
    }

    private fun entry(path: String, data: ByteArray): BackupEntry {
        val sha = sha256(data)
        if (!path.startsWith("health/") || data.size <= BACKUP_PART) return BackupEntry(path, data.size.toLong(), sha, listOf(BackupPart(place(path, -1, sha), data.size)))
        val parts = (0 until data.size step BACKUP_PART).mapIndexed { i, from ->
            val part = data.copyOfRange(from, minOf(from + BACKUP_PART, data.size))
            BackupPart(place(path, i, sha256(part)), part.size)
        }
        return BackupEntry(path, data.size.toLong(), sha, parts)
    }

    private fun stored(part: BackupPart): Long = part.size.toLong() + if (crypt == null) 0 else CRYPT_EXTRA

    /** Was von diesen Einträgen auf dem Server fehlt oder dort nicht die richtige Größe hat. */
    private fun missing(entries: List<BackupEntry>): Set<String> {
        val parts = entries.flatMap { it.parts }
        val listings = parts.map { it.place.substringBeforeLast('/') }.distinct().associateWith { remote.list(it) ?: emptyMap() }
        return parts.filter { listings.getValue(it.place.substringBeforeLast('/'))[it.place.substringAfterLast('/')] != stored(it) }.map { it.place }.toSet()
    }

    fun stateNames(): List<BackupStateName> =
        remote.list(BACKUP_STATES).orEmpty().keys.filter { it.endsWith(".txt") }.map { BackupStateName(it) }.filter { it.timeS != null }.sortedByDescending { it.name }

    fun state(name: BackupStateName): BackupState = BackupState.parse(get("$BACKUP_STATES/${name.name}").toString(Charsets.UTF_8))

    /**
     * Bringt den Server auf den Stand von [sources]: vergleicht, was dort wirklich liegt, lädt
     * Fehlendes hoch, sieht nach, ob alles ankam, und schreibt erst dann einen neuen Stand.
     *
     * @param step wird vor jeder Datei gerufen; wirft, wenn der Lauf enden soll
     */
    fun update(
        sources: List<BackupSource>, memo: BackupMemo, install: String, device: String, workouts: Int, nowS: Long,
        step: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): BackupResult {
        val byPath = sources.associateBy { it.path }
        val hashes = HashMap<String, Pair<String, BackupEntry>>()
        for (source in sources) {
            require(safeBackupPath(source.path)) { source.path }
            val known = memo.hashes[source.path]?.takeIf { it.first == source.stamp }
            hashes[source.path] = known ?: Pair(source.stamp, entry(source.path, source.read()))
        }
        memo.hashes = hashes
        var entries = hashes.values.map { it.second }
        val lacking = missing(entries)
        val todo = entries.filter { e -> e.parts.any { it.place in lacking } }
        val total = todo.sumOf { e -> e.parts.count { it.place in lacking } }
        var uploaded = 0
        var bytes = 0L
        val sent = HashSet<String>()
        for (old in todo) {
            val data = byPath.getValue(old.path).read()
            // Zwischen Rechnen und Senden kann sich die Datei geändert haben: gesendet wird, was jetzt gilt.
            val now = entry(old.path, data)
            hashes[old.path] = Pair(hashes.getValue(old.path).first, now)
            var from = 0
            for (part in now.parts) {
                val piece = data.copyOfRange(from, from + part.size)
                from += part.size
                if ((part.place !in lacking && now.sha == old.sha) || !sent.add(part.place)) continue
                step(uploaded, maxOf(total, uploaded + 1))
                put(part.place, piece)
                uploaded++
                bytes += piece.size
            }
        }
        entries = hashes.values.map { it.second }
        if (uploaded > 0) {
            val still = missing(entries)
            if (still.isNotEmpty()) {
                throw BackupException(BackupProblem.OTHER, tr("${still.size} Dateien sind nach dem Hochladen nicht vollständig auf dem Server", "${still.size} files are not complete on the server after the upload"))
            }
        }
        val next = BackupState(nowS, device, workouts, entries)
        val names = stateNames()
        val mine = names.firstOrNull { it.install == install }
        val last = when {
            mine == null -> null
            mine.name == memo.stateName -> memo.state
            else -> try {
                state(mine)
            } catch (error: BackupException) {
                if (error.problem != BackupProblem.DAMAGED) throw error
                null // ein unlesbarer Stand: einfach einen neuen schreiben
            }
        }
        if (last != null && last.sameContent(next)) {
            memo.stateName = mine!!.name
            memo.state = last
            return BackupResult(last, mine.name, uploaded, bytes, false)
        }
        // Nie einen vorhandenen Stand treffen, auch nicht bei zwei Läufen in einer Sekunde oder verstellter Uhr.
        var time = maxOf(nowS, (mine?.timeS ?: 0) + 1)
        while (names.any { it.name == BackupStateName.of(time, install).name }) time++
        val name = BackupStateName.of(time, install).name
        put("$BACKUP_STATES/$name", next.text().toByteArray())
        memo.stateName = name
        memo.state = next
        return BackupResult(next, name, uploaded, bytes, true)
    }

    /**
     * Räumt alte Stände dieser Installation auf ([statesToKeep]) und die Dateien, die nur sie brauchten.
     * Ein Stand bleibt, solange er als einziger etwas enthält, das die App nicht fortschreibt, etwa ein
     * inzwischen gelöschtes Workout. Lässt sich ein Stand im Ordner nicht lesen, wirft das, bevor etwas
     * gelöscht ist. Läuft nur beim ersten neuen Stand eines Tages, weil es alle Stände liest.
     *
     * @return Zahl der gelöschten Stände und Dateien
     */
    fun tidy(install: String, step: () -> Unit = {}): Pair<Int, Int> {
        val names = stateNames()
        val own = names.filter { it.install == install }
        if (own.size < 2 || own[0].timeS!! / DAY_S == own[1].timeS!! / DAY_S) return Pair(0, 0)
        val keep = statesToKeep(own)
        if (own.all { it.name in keep }) return Pair(0, 0)
        val states = names.associate { step(); it.name to state(it) }
        val (stay, old) = names.partition { it.install != install || it.name in keep }
        val used = stay.flatMap { states.getValue(it.name).entries }.flatMap { it.parts }.mapTo(HashSet()) { it.place }
        val gone = ArrayList<BackupStateName>()
        for (name in old) {
            val entries = states.getValue(name.name).entries
            if (entries.any { e -> !rewritten(e.path) && e.parts.any { it.place !in used } }) entries.forEach { e -> e.parts.forEach { used.add(it.place) } } else gone.add(name)
        }
        val files = gone.flatMap { states.getValue(it.name).entries }.flatMap { it.parts }.map { it.place }.toSet() - used
        // Die Stände zuletzt: Nach einem Abbruch findet der nächste Lauf über sie die übrigen Dateien.
        for (place in files) {
            step()
            require(place.startsWith("$BACKUP_FILES/") || place.startsWith("$BACKUP_OBJECTS/")) { place }
            remote.delete(place)
        }
        for (name in gone) remote.delete("$BACKUP_STATES/${name.name}")
        return Pair(gone.size, files.size)
    }

    /** Liest eine Datei eines Stands und prüft sie gegen ihre Prüfsumme. */
    fun load(entry: BackupEntry): ByteArray {
        val out = java.io.ByteArrayOutputStream(entry.size.coerceIn(0, 50_000_000).toInt())
        for (part in entry.parts) out.write(get(part.place))
        val data = out.toByteArray()
        if (data.size.toLong() != entry.size || sha256(data) != entry.sha) throw damaged(entry.path)
        return data
    }

    companion object {
        /** Der Kopf des Backups im Ordner; null, wenn dort noch keines liegt. */
        fun header(remote: RemoteStore): BackupHeader? {
            if (remote.list("")?.containsKey(BACKUP_HEADER) != true) return null
            return BackupHeader.parse(remote.read(BACKUP_HEADER).toString(Charsets.UTF_8))
        }

        /**
         * Öffnet das Backup im Ordner oder legt mit [create] eines an. [passphrase] leer: unverschlüsselt.
         * Ohne [create] ist ein fehlendes Backup ein Fehler: Dann wurde der Ordner verschoben oder geleert.
         */
        fun open(remote: RemoteStore, passphrase: String, create: Boolean, rounds: Int = KDF_ROUNDS, keys: BackupKeys? = null): Backup {
            val header = header(remote)
            if (header == null) {
                if (!create) throw BackupException(BackupProblem.FOLDER, tr("Im Ordner liegt kein Backup", "There is no backup in the folder"))
                if (passphrase.isEmpty()) {
                    remote.write(BACKUP_HEADER, BackupHeader(null, 0, "").text().toByteArray())
                    return Backup(remote, null)
                }
                val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
                val master = BackupCrypt.derive(passphrase, salt, rounds)
                keys?.keep(passphrase, salt, master)
                val crypt = BackupCrypt(master)
                remote.write(BACKUP_HEADER, BackupHeader(salt, rounds, crypt.check).text().toByteArray())
                return Backup(remote, crypt)
            }
            if (!header.encrypted) {
                // Wer ein Passwort gesetzt hat, soll nicht unbemerkt unverschlüsselt sichern.
                if (passphrase.isNotEmpty()) throw BackupException(BackupProblem.PASSPHRASE, tr("Das Backup in diesem Ordner ist nicht verschlüsselt", "The backup in this folder is not encrypted"))
                return Backup(remote, null)
            }
            if (passphrase.isEmpty()) throw BackupException(BackupProblem.PASSPHRASE, tr("Das Backup ist verschlüsselt und braucht sein Passwort", "The backup is encrypted and needs its password"))
            keys?.find(passphrase, header.salt!!)?.let { BackupCrypt(it) }?.takeIf { it.check == header.check }?.let { return Backup(remote, it) }
            val master = BackupCrypt.derive(passphrase, header.salt!!, header.rounds)
            val crypt = BackupCrypt(master)
            if (crypt.check != header.check) throw BackupException(BackupProblem.PASSPHRASE, tr("Das Passwort des Backups stimmt nicht", "The backup password is wrong"))
            keys?.keep(passphrase, header.salt, master)
            return Backup(remote, crypt)
        }
    }
}
