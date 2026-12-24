package polkusync.app

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import polkusync.core.ACTIVITY_RECORD_SIZE
import polkusync.core.ActivityRecord
import polkusync.core.HealthData
import polkusync.core.RECOVERY_RECORD_SIZE
import polkusync.core.RecoveryRecord
import polkusync.core.SbemException
import polkusync.core.SleepRecord
import polkusync.core.decodeSleep
import polkusync.core.mergeActivity
import polkusync.core.mergeRecovery
import polkusync.core.mergeSleep
import polkusync.core.sleepFile

/**
 * Die Gesundheitsdaten auf dem Gerät (files/health). Gespeichert werden die Sätze so, wie die
 * Uhr sie sendet, hintereinander und zeitlich sortiert: activity.rec mit 40 Byte je
 * 10-Minuten-Block, recovery.rec mit 8 Byte je Wert. So bleiben auch die Bytes erhalten, deren
 * Bedeutung noch niemand kennt. Je Block gilt der zuletzt gelesene Satz.
 *
 * Der Schlaf liegt in sleep.sbm, im Format der Datei, die die Uhr dafür anlegt: alle bisher
 * gelesenen Abschnitte hintereinander, je Beginn einer. Die Uhr liefert jedes Mal alles, was
 * sie noch hat; was sie später vergisst, bleibt hier erhalten.
 */
class HealthStore(context: Context) {
    private val dir = File(context.filesDir, "health")
    private val activityFile = File(dir, "activity.rec")
    private val recoveryFile = File(dir, "recovery.rec")
    private val sleepFile = File(dir, "sleep.sbm")
    private val mutex = Mutex()

    private val _data = MutableStateFlow<HealthData?>(null)

    /** null, solange noch nichts geladen ist. */
    val data: StateFlow<HealthData?> = _data

    private fun chunks(file: File, size: Int): List<ByteArray> {
        if (!file.exists()) return emptyList()
        val bytes = file.readBytes()
        return List(bytes.size / size) { bytes.copyOfRange(it * size, (it + 1) * size) }
    }

    private fun write(file: File, records: List<ByteArray>) {
        val out = ByteArrayOutputStream(records.sumOf { it.size })
        for (record in records) out.write(record)
        write(file, out.toByteArray())
    }

    private fun write(file: File, bytes: ByteArray) {
        dir.mkdirs()
        val part = File(file.path + ".part")
        part.writeBytes(bytes)
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun storedSleep(): List<SleepRecord> = try {
        if (sleepFile.exists()) decodeSleep(sleepFile.readBytes()) else emptyList()
    } catch (error: SbemException) {
        emptyList()
    }

    /** Der Bestand; beim ersten Aufruf von der Platte gelesen. */
    suspend fun current(): HealthData = withContext(Dispatchers.IO) {
        mutex.withLock { loaded() }
    }

    private fun loaded(): HealthData = _data.value ?: HealthData(
        // Über mergeX laufen lassen: sortiert und je Block ein Satz, auch wenn die Datei einmal anders aussähe.
        mergeActivity(emptyList(), chunks(activityFile, ACTIVITY_RECORD_SIZE).map { ActivityRecord(it) }),
        mergeRecovery(emptyList(), chunks(recoveryFile, RECOVERY_RECORD_SIZE).map { RecoveryRecord(it) }),
        storedSleep(),
    ).also { _data.value = it }

    /** Nimmt neu gelesene Blöcke auf. Liefert, wie viele davon vorher nicht da waren. */
    suspend fun addActivity(fresh: List<ActivityRecord>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val known = loaded()
            if (fresh.isEmpty()) return@withLock 0
            val merged = mergeActivity(known.activity, fresh)
            write(activityFile, merged.map { it.raw })
            _data.value = HealthData(merged, known.recovery, known.sleep)
            merged.size - known.activity.size
        }
    }

    suspend fun addRecovery(fresh: List<RecoveryRecord>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val known = loaded()
            if (fresh.isEmpty()) return@withLock 0
            val merged = mergeRecovery(known.recovery, fresh)
            write(recoveryFile, merged.map { it.raw })
            _data.value = HealthData(known.activity, merged, known.sleep)
            merged.size - known.recovery.size
        }
    }

    /** Nimmt neu gelesene Schlafabschnitte auf. Liefert, wie viele davon vorher nicht da waren. */
    suspend fun addSleep(fresh: List<SleepRecord>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val known = loaded()
            if (fresh.isEmpty()) return@withLock 0
            val merged = mergeSleep(known.sleep, fresh)
            write(sleepFile, sleepFile(merged))
            _data.value = HealthData(known.activity, known.recovery, merged)
            merged.size - known.sleep.size
        }
    }
}
