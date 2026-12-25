package dev.porthub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import dev.porthub.diagnostics.Log
import dev.porthub.setup.SetupStages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the process alive, and the device awake, while multi-gigabyte downloads or copies run. It
 * does no work itself; the jobs live in [Services.appScope]. It follows them, and stops when none is left.
 */
class WorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wake: PowerManager.WakeLock
    private var following = false
    private var latest = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PortHub:work").apply { setReferenceCounted(false) }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onDestroy() {
        scope.cancel()
        wake.release()
        super.onDestroy()
    }

    /**
     * Android 15: the dataSync time budget ran out. A service that doesn't stop within seconds
     * crashes the app, so stop it; the jobs carry on while PortHub stays open.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w("WorkService", "foreground time limit reached; leaving the foreground")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latest = startId
        val jobs = PortHubApp.services.jobs
        if (intent?.action == ACTION_PAUSE) PortHubApp.services.actions.pauseAll()
        // Always enter the foreground first: every startForegroundService() must be answered by
        // startForeground(), even when the job already finished (a quick import) and we stop at once.
        try {
            val n = notification(WorkNote.of(jobs.state.value))
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n)
        } catch (e: Exception) {
            // Android 15 allows dataSync services 6 hours a day and then refuses to start one
            // (ForegroundServiceStartNotAllowedException). The jobs keep running while PortHub is
            // open; only the "keep running in the background" guarantee is lost.
            Log.w("WorkService", "can't run in the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!following) { following = true; scope.launch { follow(jobs) } }
        // Killed for memory, Android starts it again, and [Actions.carryOn] picks up what was downloading.
        return START_STICKY
    }

    private suspend fun follow(jobs: Jobs) {
        var shown: WorkNote? = null
        jobs.state.collect { all ->
            if (jobs.anyRunning()) {
                val note = WorkNote.of(all)
                if (note.busy) wake.acquire(WAKE_MS) else wake.release()
                if (note != shown) { shown = note; getSystemService(NotificationManager::class.java).notify(ID, notification(note)) }
            } else {
                // One job often starts right after another.
                delay(1_000)
                if (!jobs.anyRunning()) {
                    wake.release()
                    // Stays when it was started again meanwhile.
                    if (stopSelfResult(latest)) stopForeground(STOP_FOREGROUND_REMOVE)
                }
            }
            // Android drops updates that come faster.
            delay(1_000)
        }
    }

    private fun notification(note: WorkNote): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(note.title)
            .setContentText(note.text)
            .setProgress(100, note.percent ?: 0, note.percent == null && note.busy)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .apply {
                if (note.pausable) {
                    val pause = PendingIntent.getService(this@WorkService, 1, Intent(this@WorkService, WorkService::class.java).setAction(ACTION_PAUSE), PendingIntent.FLAG_IMMUTABLE)
                    addAction(Notification.Action.Builder(null, "Pause", pause).build())
                }
            }
            .build()
    }

    companion object {
        private const val CHANNEL = "work"
        private const val ID = 1
        private const val ACTION_PAUSE = "dev.porthub.PAUSE"
        /** Renewed with every change of a job, so work that hangs doesn't keep the device awake for good. */
        private const val WAKE_MS = 10 * 60_000L

        /** Call it once the job is in [Jobs]: the service stops by itself when there is none. */
        fun start(ctx: Context) {
            runCatching { ctx.startForegroundService(Intent(ctx, WorkService::class.java)) }
        }
    }
}

/** What the notification says. [busy]: something is really being worked on, so the device has to stay awake. */
internal data class WorkNote(val title: String, val text: String, val percent: Int?, val busy: Boolean, val pausable: Boolean) {
    companion object {
        fun of(jobs: Map<String, JobState>): WorkNote {
            val running = jobs.filterValues { it.running }
            // A setup's parts have jobs of their own; those say what's going on.
            val parts = running.filterKeys { !it.startsWith("setup:") }.values
            val working = parts.filter { !it.idle && !SetupStages.waits(it.message) }
            val main = working.firstOrNull() ?: parts.firstOrNull { !it.idle } ?: parts.firstOrNull() ?: running.values.firstOrNull()
            val setups = running.keys.count { it.startsWith("setup:") }
            return WorkNote(
                title = main?.label ?: "PortHub",
                text = listOfNotNull(main?.message?.ifBlank { null }, "${setups - 1} more".takeIf { setups > 1 }).joinToString(" · ").ifEmpty { "Working…" },
                percent = main?.progress?.let { (it * 100).toInt() }, busy = working.isNotEmpty(),
                pausable = running.values.any { it.pausable },
            )
        }
    }
}
