package dev.saimohanty.instagramsavedcleaner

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
import org.json.JSONObject

/**
 * Foreground service keeping an unsave run alive while the user leaves the
 * app. It owns no engine itself: the single WebView/engine lives in
 * [EngineHost] (application scope), this service keeps the process in the
 * foreground with a progress notification + Pause/Cancel actions.
 * A partial WakeLock is held only during an active run so WebView timers
 * are not throttled with the screen off; released on every terminal event.
 */
class UnsavingService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private val listener: (JSONObject) -> Unit = { msg ->
        val type = msg.optString("type")
        when {
            type in setOf("finished", "cancelled", "error") -> stopRun()
            type == "blocked" -> { // circuit breaker: stay foreground, release wake lock, offer Resume
                wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null
                notifyProgress()
            }
            type == "resumed" -> { EngineHost.keepAlive(); acquireWakeLock(); notifyProgress() }
            RunState.active -> notifyProgress()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Unsaving progress", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Shows progress while saved posts are being unsaved in the background" })
        RunState.addListener(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> { EngineHost.keepAlive(); EngineHost.js("ISC.pause()") }
            ACTION_RESUME -> { EngineHost.keepAlive(); EngineHost.js("ISC.resume()") }
            ACTION_CANCEL -> { EngineHost.keepAlive(); EngineHost.js("ISC.cancel()"); stopRun() }
            else -> {
                EngineHost.keepAlive()
                startForegroundCompat(buildNotification())
                acquireWakeLock()
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(NOTIF_ID, n)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ISC:unsave-run").apply {
            setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun stopRun() {
        RunState.removeListener(listener)
        wakeLock?.let { if (it.isHeld) it.release() }; wakeLock = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        RunState.removeListener(listener)
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun notifyProgress() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun action(code: Int, label: String, act: String): Notification.Action {
            val pi = PendingIntent.getService(this, code,
                Intent(this, UnsavingService::class.java).setAction(act),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            return Notification.Action.Builder(null, label, pi).build()
        }
        val blocked = RunState.phase == RunMachine.Phase.BLOCKED
        val paused = RunState.phase == RunMachine.Phase.PAUSED || blocked
        val text = when {
            blocked -> "Paused at ${RunState.done} unsaved. ${RunState.status} Tap Resume to continue."
            paused -> "Paused at ${RunState.done} unsaved. Tap to open."
            RunState.status.isNotEmpty() && RunState.done == 0 -> RunState.status
            RunState.total > 0 -> "Unsaved ${RunState.done} of ${RunState.total}. Safe Mode pacing on."
            else -> "Unsaved ${RunState.done} so far. Safe Mode pacing on."
        }
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Instagram Saved Cleaner")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(if (paused) action(1, "Resume", ACTION_RESUME) else action(1, "Pause", ACTION_PAUSE))
            .addAction(action(2, "Cancel", ACTION_CANCEL))
        if (RunState.total > 0) b.setProgress(RunState.total, RunState.done, false)
        else b.setProgress(0, 0, true)
        return b.build()
    }

    companion object {
        private const val CHANNEL = "unsaving"
        private const val NOTIF_ID = 42
        const val ACTION_PAUSE = "dev.saimohanty.isc.PAUSE"
        const val ACTION_RESUME = "dev.saimohanty.isc.RESUME"
        const val ACTION_CANCEL = "dev.saimohanty.isc.CANCEL"
        fun start(ctx: Context) {
            val i = Intent(ctx, UnsavingService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}
