package polkusync.core

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session as SshSession
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64

/** Wohin gesichert wird. [hostKey]: der bestätigte Schlüssel des Servers in Base64, null beim ersten Mal. */
data class SftpTarget(val host: String, val port: Int, val user: String, val folder: String, val hostKey: String?)

/** Der Fingerabdruck, wie ihn auch `ssh` und `ssh-keygen -l` zeigen. */
fun hostKeyFingerprint(key: String): String =
    "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(key)))

/** Die Art steht am Anfang des Schlüssels: Länge (4 Byte), dann der Name. */
fun hostKeyType(key: String): String {
    val bytes = Base64.getDecoder().decode(key)
    return String(bytes, 4, bytes[3].toInt(), Charsets.US_ASCII)
}

/** Der Server zeigt einen Schlüssel, den der Nutzer noch nicht bestätigt hat. Das Passwort wurde nicht gesendet. */
class UnknownHostKey(val key: String) : Exception()

private class PinnedKey(private val expected: String?) : HostKeyRepository {
    var seen: String? = null

    override fun check(host: String?, key: ByteArray): Int {
        seen = Base64.getEncoder().encodeToString(key)
        return when (expected) {
            null -> HostKeyRepository.NOT_INCLUDED
            seen -> HostKeyRepository.OK
            else -> HostKeyRepository.CHANGED
        }
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID() = "polkusync"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

/** Manche Server fragen das Passwort nur im Dialog ab (keyboard-interactive); beantwortet wird genau eine verdeckte Frage. */
private class PasswordAnswer(private val password: String) : UserInfo, UIKeyboardInteractive {
    override fun getPassphrase(): String? = null
    override fun getPassword(): String = password
    override fun promptPassword(message: String?) = true
    override fun promptPassphrase(message: String?) = false
    override fun promptYesNo(message: String?) = false
    override fun showMessage(message: String?) = Unit
    override fun promptKeyboardInteractive(destination: String?, name: String?, instruction: String?, prompt: Array<String>, echo: BooleanArray): Array<String>? =
        if (prompt.isEmpty()) emptyArray() else if (prompt.size == 1 && !echo[0]) arrayOf(password) else null
}

/** Ein Ordner auf einem SFTP-Server. */
class SftpStore private constructor(private val session: SshSession, private val sftp: ChannelSftp, private val base: String) : RemoteStore {
    private val made = HashSet<String>()

    private fun full(path: String) = if (path.isEmpty()) base else "${base.trimEnd('/')}/$path"

    private inline fun <T> guard(path: String, block: () -> T): T = try {
        block()
    } catch (error: SftpException) {
        throw translate(path, error)
    }

    private fun translate(path: String, error: SftpException): BackupException = when {
        !session.isConnected || !sftp.isConnected -> BackupException(BackupProblem.UNREACHABLE, tr("Verbindung zum Server abgebrochen", "Connection to the server lost"), error)
        error.id == ChannelSftp.SSH_FX_PERMISSION_DENIED -> BackupException(BackupProblem.FOLDER, tr("Kein Schreib- oder Leserecht für $path", "No permission to read or write $path"), error)
        error.id == ChannelSftp.SSH_FX_NO_SUCH_FILE -> BackupException(BackupProblem.FOLDER, tr("Gibt es auf dem Server nicht: $path", "Does not exist on the server: $path"), error)
        else -> BackupException(BackupProblem.OTHER, tr("Server meldet einen Fehler bei $path (${error.message}); vielleicht ist der Speicher voll", "The server reports an error for $path (${error.message}); its storage may be full"), error)
    }

    override fun list(dir: String): Map<String, Long>? {
        val out = HashMap<String, Long>()
        try {
            sftp.ls(quote(full(dir))) { entry ->
                if (!entry.attrs.isDir) out[entry.filename] = entry.attrs.size
                ChannelSftp.LsEntrySelector.CONTINUE
            }
        } catch (error: SftpException) {
            if (error.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return null
            throw translate(full(dir), error)
        }
        return out
    }

    override fun read(path: String): ByteArray = guard(path) {
        ByteArrayOutputStream().also { sftp.get(quote(full(path)), it) }.toByteArray()
    }

    private fun exists(path: String): Boolean = try {
        sftp.stat(quote(path))
        true
    } catch (error: SftpException) {
        if (error.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw translate(path, error)
        false
    }

    /** Legt den Ordner samt fehlender Eltern an. */
    private fun makeDirs(path: String) {
        if (path.isEmpty() || path == "/" || path in made) return
        if (!exists(path)) {
            makeDirs(path.substringBeforeLast('/', "").ifEmpty { if (path.startsWith("/")) "/" else "" })
            try {
                sftp.mkdir(path)
            } catch (error: SftpException) {
                throw BackupException(
                    BackupProblem.FOLDER,
                    tr("Der Ordner $path fehlt und lässt sich nicht anlegen. Auf einer Synology beginnt der Pfad mit einem freigegebenen Ordner, etwa /backup/polkusync.", "The folder $path is missing and cannot be created. On a Synology the path starts with a shared folder, such as /backup/polkusync."),
                    error,
                )
            }
        }
        made.add(path)
    }

    override fun write(path: String, data: ByteArray) {
        val target = full(path)
        makeDirs(target.substringBeforeLast('/', ""))
        guard(path) {
            val part = "$target.part"
            sftp.put(ByteArrayInputStream(data), quote(part), ChannelSftp.OVERWRITE)
            // Hierher kommt nur, was fehlt oder unvollständig ist; ein Rest unter dem Namen steht dem Umbenennen im Weg.
            if (exists(target)) sftp.rm(quote(target))
            sftp.rename(quote(part), quote(target))
        }
    }

    override fun delete(path: String) {
        val target = full(path)
        guard(path) { if (exists(target)) sftp.rm(quote(target)) }
    }

    override fun close() {
        sftp.disconnect()
        session.disconnect()
    }

    companion object {
        /** JSch liest * ? und \ in Pfaden als Muster. */
        private fun quote(path: String) = path.replace(Regex("""([\\*?])"""), """\\$1""")

        /** Verbindet sich und meldet sich an. Wirft [UnknownHostKey], bevor das Passwort gesendet wird. */
        fun connect(target: SftpTarget, password: String, timeoutMs: Int = 20_000): SftpStore {
            val keys = PinnedKey(target.hostKey)
            val session = JSch().getSession(target.user, target.host, target.port)
            session.hostKeyRepository = keys
            session.setConfig("StrictHostKeyChecking", "yes")
            session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
            session.setConfig("MaxAuthTries", "1") // Fehlversuche führen auf vielen NAS zur Sperre
            target.hostKey?.let { hostKeyType(it) }?.let { type ->
                // Denselben Schlüssel verlangen, den der Nutzer bestätigt hat; ein Server hat oft mehrere.
                session.setConfig("server_host_key", if (type == "ssh-rsa") "rsa-sha2-512,rsa-sha2-256" else type)
            }
            session.setPassword(password)
            session.userInfo = PasswordAnswer(password)
            session.timeout = timeoutMs
            session.serverAliveInterval = 15_000
            session.serverAliveCountMax = 2
            try {
                session.connect(timeoutMs)
                val sftp = session.openChannel("sftp") as ChannelSftp
                sftp.connect(timeoutMs)
                val folder = target.folder.trim().trimEnd('/')
                val base = if (folder.startsWith("/")) folder.ifEmpty { "/" } else listOf(sftp.home.trimEnd('/'), folder).filter { it.isNotEmpty() }.joinToString("/").ifEmpty { "/" }
                return SftpStore(session, sftp, base)
            } catch (error: JSchException) {
                session.disconnect()
                throw explain(error, keys, target)
            } catch (error: SftpException) {
                session.disconnect()
                throw BackupException(BackupProblem.OTHER, tr("SFTP antwortet nicht richtig: ${error.message}", "SFTP does not answer properly: ${error.message}"), error)
            }
        }

        private fun explain(error: JSchException, keys: PinnedKey, target: SftpTarget): Exception {
            val seen = keys.seen
            val text = error.message.orEmpty()
            val where = "${target.host}:${target.port}"
            return when {
                target.hostKey == null && seen != null -> UnknownHostKey(seen)
                target.hostKey != null && seen != null && seen != target.hostKey -> BackupException(
                    BackupProblem.HOST_KEY_CHANGED,
                    tr("Der Server weist sich mit einem anderen Schlüssel aus als bisher. Das ist normal nach einem neu aufgesetzten Server, kann aber auch ein fremder Rechner sein. Es wurde nichts gesendet.", "The server identifies itself with a different key than before. That is normal after the server was set up anew, but it can also be a stranger's machine. Nothing was sent."),
                )
                text.contains("Auth fail", true) || text.contains("Auth cancel", true) || text.contains("Too many authentication", true) ->
                    BackupException(BackupProblem.LOGIN, tr("Benutzer oder Passwort stimmt nicht, oder der Benutzer darf kein SFTP", "Wrong user or password, or the user may not use SFTP"), error)
                error.cause is java.net.UnknownHostException -> BackupException(BackupProblem.UNREACHABLE, tr("Den Server „${target.host}“ gibt es nicht, oder das Handy ist offline", "The server “${target.host}” does not exist, or the phone is offline"), error)
                error.cause is java.net.ConnectException -> BackupException(BackupProblem.UNREACHABLE, tr("$where nimmt keine Verbindung an: Ist SFTP eingeschaltet, und stimmt der Port?", "$where accepts no connection: is SFTP switched on, and is the port right?"), error)
                text.contains("timeout", true) || text.contains("timed out", true) || error.cause is java.net.SocketTimeoutException -> BackupException(BackupProblem.UNREACHABLE, tr("$where antwortet nicht", "$where does not answer"), error)
                else -> BackupException(BackupProblem.UNREACHABLE, tr("Keine Verbindung zu $where: $text", "No connection to $where: $text"), error)
            }
        }
    }
}
