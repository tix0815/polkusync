package polkusync.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import polkusync.core.tr

/** Was die Oberfläche vom Abruf sieht. */
data class SyncSnapshot(
    val running: Boolean = false,
    val status: String = "",
    val lines: List<String> = emptyList(),
    /** Zusammenfassung des letzten Laufs, null wenn noch keiner lief oder er scheiterte. */
    val result: String? = null,
    val error: String? = null,
)

object SyncState {
    private val _flow = MutableStateFlow(SyncSnapshot())
    val flow: StateFlow<SyncSnapshot> = _flow

    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss")

    fun begin() = _flow.update { SyncSnapshot(running = true, status = tr("Starte …", "Starting …"), lines = it.lines + tr("— Abruf gestartet —", "— Sync started —").stamped()) }

    fun status(text: String) = _flow.update { it.copy(status = text) }

    fun line(text: String) = _flow.update { it.copy(lines = (it.lines + text.stamped()).takeLast(400)) }

    fun finish(result: String?, error: String?) =
        _flow.update { it.copy(running = false, status = result ?: tr("Nicht fertig geworden: $error", "Not finished: $error"), result = result, error = error) }

    private fun String.stamped() = "${LocalTime.now().format(CLOCK)}  $this"
}

private const val TAG = "PolkuSync"
private const val CHANNEL_PROGRESS = "sync"
private const val CHANNEL_RESULT = "result"
private const val ID_PROGRESS = 1
private const val ID_RESULT = 2

/**
 * Der Abruf von der Uhr als Vordergrunddienst: er läuft weiter, wenn die App
 * verlassen oder der Bildschirm ausgeschaltet wird, und zeigt solange eine
 * Benachrichtigung.
 */
class SyncService : Service(), SyncOutput {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var shown = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (job?.isActive == true) return START_NOT_STICKY
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_PROGRESS, tr("Abruf läuft", "Sync running"), NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(CHANNEL_RESULT, tr("Abruf fertig", "Sync finished"), NotificationManager.IMPORTANCE_DEFAULT))
        manager.cancel(ID_RESULT)
        startForeground(ID_PROGRESS, progress(tr("Suche die Uhr …", "Looking for the watch …")), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        // Bei ausgeschaltetem Bildschirm darf der Prozessor nicht einschlafen, sonst reißt der Datenstrom ab.
        val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "polkusync:sync")
            .apply { acquire(45 * 60_000L) }
        val mode = intent?.getStringExtra(EXTRA_MODE)?.let { name -> SyncMode.entries.firstOrNull { it.name == name } } ?: SyncMode.SYNC
        SyncState.begin()
        job = scope.launch {
            var result: String? = null
            var failure: String? = null
            try {
                result = SyncRun(applicationContext, this@SyncService, mode).run()
            } catch (error: CancellationException) {
                failure = tr("abgebrochen", "cancelled")
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Abruf", error)
                line(tr("Fehler: ${error.message}", "Error: ${error.message}"))
                failure = error.message ?: error.javaClass.simpleName
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
                SyncState.finish(result, failure)
                App.instance.scope.launch {
                    App.instance.library.refresh()
                    BackupScheduler.requestAll(applicationContext)
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                manager.notify(ID_RESULT, done(result ?: tr("Abruf nicht fertig geworden: $failure", "Sync not finished: $failure")))
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun line(text: String) {
        Log.i(TAG, text) // auch per `adb logcat -s PolkuSync` mitzulesen
        SyncState.line(text)
    }

    override fun status(text: String) {
        SyncState.status(text)
        val now = System.currentTimeMillis()
        if (now - shown < 1000) return // Benachrichtigungen nicht öfter als einmal je Sekunde ändern
        shown = now
        getSystemService(NotificationManager::class.java).notify(ID_PROGRESS, progress(text))
    }

    private fun open(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun progress(text: String): Notification = Notification.Builder(this, CHANNEL_PROGRESS)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(tr("Abruf von der Uhr", "Sync from the watch"))
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(open())
        .build()

    private fun done(text: String): Notification = Notification.Builder(this, CHANNEL_RESULT)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(tr("Abruf von der Uhr", "Sync from the watch"))
        .setContentText(text)
        .setStyle(Notification.BigTextStyle().bigText(text))
        .setAutoCancel(true)
        .setContentIntent(open())
        .build()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_MODE = "mode"

        /** [mode]: Abruf, Prüfabruf oder nur die GPS-Hilfsdaten, siehe [SyncRun]. */
        fun start(context: Context, mode: SyncMode = SyncMode.SYNC) {
            context.startForegroundService(Intent(context, SyncService::class.java).putExtra(EXTRA_MODE, mode.name))
        }
    }
}
