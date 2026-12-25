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

/** Was ein Import an Gesundheitsdaten gebracht hat: je Art, wie viel im Archiv stand und wie viel davon neu war. */
class HealthImport(
    val activity: Int,
    val activityNew: Int,
    val recovery: Int,
    val recoveryNew: Int,
    val sleep: Int,
    val sleepNew: Int,
) {
    val total: Int get() = activity + recovery + sleep
    val totalNew: Int get() = activityNew + recoveryNew + sleepNew
}

/**
 * Die Gesundheitsdaten auf dem Gerät (files/health). Gespeichert werden die Sätze so, wie die
 * Uhr sie sendet, hintereinander und zeitlich sortiert: activity.rec mit 40 Byte je
 * 10-Minuten-Block, recovery.rec mit 8 Byte je Wert. So bleiben auch die Bytes erhalten, deren
 * Bedeutung noch niemand kennt. Je Block gilt der zuletzt gelesene Satz.
 *
 * Der Schlaf liegt in sleep.sbm, im Format der Datei, die die Uhr dafür anlegt: alle bisher
 * gelesenen Abschnitte hintereinander, je Beginn einer. Die Uhr liefert jedes Mal alles, was
 * sie noch hat; was sie später vergisst, bleibt hier erhalten.
 *
 * Importierte Daten (Konto-Export der Suunto-App) liegen getrennt daneben, in denselben
 * Formaten: activity-import.rec, recovery-import.rec, sleep-import.sbm. So bleibt erkennbar,
 * was die Uhr selbst geliefert hat. Gezeigt wird beides zusammen; wo es zu einem Block, einem
 * Wert oder einem Schlafbeginn beides gibt, gilt der Satz der Uhr.
 */
class HealthStore(context: Context) {
    private val dir = File(context.filesDir, "health")
    private val activityFile = File(dir, "activity.rec")
    private val recoveryFile = File(dir, "recovery.rec")
    private val sleepFile = File(dir, "sleep.sbm")
    private val activityImportFile = File(dir, "activity-import.rec")
    private val recoveryImportFile = File(dir, "recovery-import.rec")
    private val sleepImportFile = File(dir, "sleep-import.sbm")
    private val mutex = Mutex()

    private val _data = MutableStateFlow<HealthData?>(null)

    /** null, solange noch nichts geladen ist. Uhr und Import zusammen. */
    val data: StateFlow<HealthData?> = _data

    /** Nur was die Uhr geliefert hat, und nur was importiert ist. */
    private var watch: HealthData? = null
    private var imported: HealthData? = null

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

    private fun storedSleep(file: File): List<SleepRecord> = try {
        if (file.exists()) decodeSleep(file.readBytes()) else emptyList()
    } catch (error: SbemException) {
        emptyList()
    }

    private fun stored(activity: File, recovery: File, sleep: File) = HealthData(
        // Über mergeX laufen lassen: sortiert und je Block ein Satz, auch wenn die Datei einmal anders aussähe.
        mergeActivity(emptyList(), chunks(activity, ACTIVITY_RECORD_SIZE).map { ActivityRecord(it) }),
        mergeRecovery(emptyList(), chunks(recovery, RECOVERY_RECORD_SIZE).map { RecoveryRecord(it) }),
        storedSleep(sleep),
    )

    /** Der Bestand; beim ersten Aufruf von der Platte gelesen. */
    suspend fun current(): HealthData = withContext(Dispatchers.IO) {
        mutex.withLock { loaded() }
    }

    /** Nur was die Uhr geliefert hat: Daran richtet sich der Abruf aus, nicht an importierten Daten. */
    suspend fun fromWatch(): HealthData = withContext(Dispatchers.IO) {
        mutex.withLock {
            loaded()
            watch!!
        }
    }

    private fun loaded(): HealthData {
        _data.value?.let { return it }
        watch = stored(activityFile, recoveryFile, sleepFile)
        imported = stored(activityImportFile, recoveryImportFile, sleepImportFile)
        return publish()
    }

    /** Uhr und Import zusammen; der zweite Teil gewinnt, also die Uhr. */
    private fun publish(): HealthData {
        val w = watch!!
        val i = imported!!
        val all = if (i.isEmpty) w else HealthData(mergeActivity(i.activity, w.activity), mergeRecovery(i.recovery, w.recovery), mergeSleep(i.sleep, w.sleep))
        _data.value = all
        return all
    }

    /** Nimmt neu gelesene Blöcke auf. Liefert, wie viele davon vorher nicht da waren. */
    suspend fun addActivity(fresh: List<ActivityRecord>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val before = loaded().activity.size
            if (fresh.isEmpty()) return@withLock 0
            val w = watch!!
            val merged = mergeActivity(w.activity, fresh)
            write(activityFile, merged.map { it.raw })
            watch = HealthData(merged, w.recovery, w.sleep)
            publish().activity.size - before
        }
    }

    suspend fun addRecovery(fresh: List<RecoveryRecord>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val before = loaded().recovery.size
            if (fresh.isEmpty()) return@withLock 0
            val w = watch!!
            val merged = mergeRecovery(w.recovery, fresh)
            write(recoveryFile, merged.map { it.raw })
            watch = HealthData(w.activity, merged, w.sleep)
            publish().recovery.size - before
        }
    }

    /** Nimmt neu gelesene Schlafabschnitte auf. Liefert, wie viele davon vorher nicht da waren. */
    suspend fun addSleep(fresh: List<SleepRecord>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val before = loaded().sleep.size
            if (fresh.isEmpty()) return@withLock 0
            val w = watch!!
            val merged = mergeSleep(w.sleep, fresh)
            write(sleepFile, sleepFile(merged))
            watch = HealthData(w.activity, w.recovery, merged)
            publish().sleep.size - before
        }
    }

    /**
     * Nimmt eine Datei dieses Speichers aus einem Backup auf. Was hier schon steht, geht vor: Es ist
     * vom selben Tag oder neuer. true, wenn etwas dazukam.
     */
    suspend fun restore(name: String, data: ByteArray): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            loaded()
            fun parts(size: Int) = List(data.size / size) { data.copyOfRange(it * size, (it + 1) * size) }
            val byWatch = !name.contains("-import.")
            val now = if (byWatch) watch!! else imported!!
            val next = when (name) {
                activityFile.name, activityImportFile.name -> HealthData(mergeActivity(parts(ACTIVITY_RECORD_SIZE).map { ActivityRecord(it) }, now.activity), now.recovery, now.sleep)
                recoveryFile.name, recoveryImportFile.name -> HealthData(now.activity, mergeRecovery(parts(RECOVERY_RECORD_SIZE).map { RecoveryRecord(it) }, now.recovery), now.sleep)
                sleepFile.name, sleepImportFile.name -> HealthData(now.activity, now.recovery, mergeSleep(decodeSleep(data), now.sleep))
                else -> return@withLock false
            }
            val file = File(dir, name)
            when {
                next.activity.size > now.activity.size -> write(file, next.activity.map { it.raw })
                next.recovery.size > now.recovery.size -> write(file, next.recovery.map { it.raw })
                next.sleep.size > now.sleep.size -> write(file, sleepFile(next.sleep))
                else -> return@withLock false
            }
            if (byWatch) watch = next else imported = next
            publish()
            true
        }
    }

    /**
     * Nimmt importierte Sätze auf. Sie stehen neben denen der Uhr und treten hinter sie zurück;
     * derselbe Import noch einmal ändert nichts. Neu ist, was danach zu sehen ist und vorher nicht war.
     */
    suspend fun addImported(activity: List<ActivityRecord>, recovery: List<RecoveryRecord>, sleep: List<SleepRecord>): HealthImport =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val before = loaded()
                val i = imported!!
                val nextActivity = if (activity.isEmpty()) i.activity else mergeActivity(i.activity, activity)
                val nextRecovery = if (recovery.isEmpty()) i.recovery else mergeRecovery(i.recovery, recovery)
                val nextSleep = if (sleep.isEmpty()) i.sleep else mergeSleep(i.sleep, sleep)
                if (activity.isNotEmpty()) write(activityImportFile, nextActivity.map { it.raw })
                if (recovery.isNotEmpty()) write(recoveryImportFile, nextRecovery.map { it.raw })
                if (sleep.isNotEmpty()) write(sleepImportFile, sleepFile(nextSleep))
                imported = HealthData(nextActivity, nextRecovery, nextSleep)
                val after = publish()
                HealthImport(
                    activity.size, after.activity.size - before.activity.size,
                    recovery.size, after.recovery.size - before.recovery.size,
                    sleep.size, after.sleep.size - before.sleep.size,
                )
            }
        }
}
