package polkusync.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import polkusync.core.tr

private const val WORK_RUN = "backup"
private const val WORK_WATCH = "backup-watch"
private const val CHANNEL = "backup"
private const val ID_BACKUP = 3
private const val KEY_MANUAL = "manual"
private const val KEY_KIND = "kind"

/** Android beendet einen Lauf nach zehn Minuten; vorher selbst aufhören und später weitermachen. */
private const val RUN_LIMIT_MS = 8 * 60_000L

/** Nach einem gelungenen Abgleich fragt ein App-Start so lange nicht noch einmal nach. */
private const val FRESH_MS = 5 * 60_000L

/** Stößt Backups an. Android führt sie aus, sobald das erlaubte Netz da ist, auch ohne offene App. */
object BackupScheduler {
    private val stores get() = App.instance.backups

    private fun workName(store: BackupStore) = "$WORK_RUN-${store.kind.name}"

    /** Nach jeder Änderung der Einstellungen und bei jedem Start der App. */
    fun plan(context: Context) {
        val work = WorkManager.getInstance(context)
        val active = stores.filter { it.config.value?.on == true }
        for (store in stores - active.toSet()) {
            work.cancelUniqueWork(workName(store))
            BackupNotice.clear(context, store.kind)
        }
        if (active.isEmpty()) {
            work.cancelUniqueWork(WORK_WATCH)
            return
        }
        // Der Wecker selbst braucht kein Netz: So kann er auch melden, dass lange kein WLAN da war.
        work.enqueueUniquePeriodicWork(
            WORK_WATCH, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<BackupWatch>(12, TimeUnit.HOURS).setInitialDelay(12, TimeUnit.HOURS).build(),
        )
    }

    /** Nach einem Abruf, einem Import oder einer Änderung: alle eingeschalteten Ziele. */
    fun requestAll(context: Context) = stores.forEach { request(context, it) }

    /** Bald sichern. [manual]: sofort und über jedes Netz. */
    fun request(context: Context, store: BackupStore, manual: Boolean = false) {
        val config = store.config.value ?: return
        if (!manual && (!config.on || store.status.value.needsUser)) return
        if (store.working) {
            store.again = true
            return
        }
        val network = when {
            store.kind == BackupKind.FOLDER -> NetworkType.NOT_REQUIRED
            manual || config.mobile -> NetworkType.CONNECTED
            else -> NetworkType.UNMETERED
        }
        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .setInputData(androidx.work.Data.Builder().putBoolean(KEY_MANUAL, manual).putString(KEY_KIND, store.kind.name).build())
            .build()
        // Ersetzen statt behalten: Ein wartender Lauf könnte noch lange in der Pause nach einem Fehler stecken.
        WorkManager.getInstance(context).enqueueUniqueWork(workName(store), ExistingWorkPolicy.REPLACE, request)
    }

    /** Beim Öffnen der App nachsehen, ob alle Ziele aktuell sind. */
    fun onAppOpened(context: Context) {
        plan(context)
        for (store in stores) if (System.currentTimeMillis() - store.status.value.lastOkMs > FRESH_MS) request(context, store)
    }
}

/** Ein Lauf für ein Ziel: vergleichen, hochladen, was fehlt. */
class BackupWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val store = App.instance.backups.firstOrNull { it.kind.name == inputData.getString(KEY_KIND) } ?: return Result.success()
        val config = store.config.value ?: return Result.success()
        // Beim Start der App ist die Übersicht noch nicht geladen; ihre Zahl steht im Stand.
        withTimeoutOrNull(20_000) { App.instance.library.summaries.filterNotNull().first() }
        val end = SystemClock.elapsedRealtime() + RUN_LIMIT_MS
        val anyNetwork = store.kind == BackupKind.FOLDER || inputData.getBoolean(KEY_MANUAL, false) || config.mobile
        fun proceed() = !isStopped && SystemClock.elapsedRealtime() < end && (anyNetwork || onWifi())
        store.working = true
        return try {
            do {
                store.again = false
                store.run(::proceed)
            } while (store.again && proceed())
            BackupNotice.clear(applicationContext, store.kind)
            Result.success()
        } catch (error: BackupStore.Paused) {
            Result.retry()
        } catch (error: IOException) {
            // Ein falsches Passwort wird durch Wiederholen nicht richtig, führt auf dem Server aber zur Sperre.
            if (store.status.value.needsUser) {
                BackupNotice.show(applicationContext, store.kind, tr("Backup braucht dich: ${error.message}", "Backup needs you: ${error.message}"))
                Result.failure()
            } else if (runAttemptCount >= 5) {
                Result.failure() // der Wecker versucht es später wieder
            } else {
                Result.retry()
            }
        } finally {
            store.working = false
        }
    }

    /** Wechselt das Handy mitten im Lauf ins Mobilfunknetz, hört er auf, bevor es Datenvolumen kostet. */
    private fun onWifi(): Boolean {
        val manager = applicationContext.getSystemService(ConnectivityManager::class.java)
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }
}

/** Zweimal am Tag: fällige Backups anstoßen und Bescheid geben, wenn lange keines gelungen ist. */
class BackupWatch(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        for (store in App.instance.backups) {
            if (store.due()) BackupScheduler.request(applicationContext, store)
            val days = store.overdueDays() ?: continue
            val prefs = applicationContext.getSharedPreferences(store.kind.prefs, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            if (now - prefs.getLong("warned", 0) > 3 * 86_400_000L) {
                prefs.edit().putLong("warned", now).apply()
                val why = store.status.value.error?.let { " $it." } ?: tr(" Es war kein passendes Netz da.", " There was no suitable network.")
                BackupNotice.show(applicationContext, store.kind, tr("Seit $days Tagen kein Backup mehr.$why", "No backup for $days days.$why"))
            }
        }
        return Result.success()
    }
}

private object BackupNotice {
    fun clear(context: Context, kind: BackupKind) = context.getSystemService(NotificationManager::class.java).cancel(ID_BACKUP + kind.ordinal)

    /** Ohne Berechtigung für Benachrichtigungen zeigt Android nichts; der Hinweis in der Übersicht bleibt. */
    fun show(context: Context, kind: BackupKind, text: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Backup", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, 1, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            ID_BACKUP + kind.ordinal,
            Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle("Backup").setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(open).build(),
        )
    }
}
