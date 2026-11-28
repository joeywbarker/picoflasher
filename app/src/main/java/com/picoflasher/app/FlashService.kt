package com.picoflasher.app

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

/**
 * Runs a .uf2 write as a foreground service holding a PARTIAL_WAKE_LOCK, so the screen timing out or
 * switching apps can't stop a flash halfway. The job itself is the same code the activity used to run.
 */
class FlashService : Service() {

    /** Work handed over by [run]: gets a progress callback, returns the result message. */
    class Job(
        val title: String,
        val work: (progress: (Float) -> Unit) -> String,
        val onProgress: (Float) -> Unit,
        val onDone: (String) -> Unit,
    )

    private var wakeLock: PowerManager.WakeLock? = null
    private var lastPercent = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val job = pending ?: run { stopSelf(); return START_NOT_STICKY }
        pending = null
        goForeground(job.title, 0)
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PicoFlasher:flash")
            .apply { setReferenceCounted(false); acquire(WAKE_LOCK_MAX_MS) }
        Thread {
            val result = try {
                job.work { p ->
                    job.onProgress(p)
                    val pct = (p * 100).toInt()
                    if (pct / 5 != lastPercent / 5) { lastPercent = pct; goForeground(job.title, pct) }
                }
            } catch (e: Exception) {
                "Error: ${e.message}"
            }
            running = false
            job.onDone(result)
            wakeLock?.let { if (it.isHeld) it.release() }
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
            stopSelf(startId)
        }.apply { name = "uf2-flash" }.start()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun goForeground(title: String, percent: Int) {
        val n = notification(title, percent)
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun notification(title: String, percent: Int): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) {
            if (nm.getNotificationChannel(CHANNEL) == null)
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Flashing", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, CHANNEL)
        } else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText("$percent% · keep the board plugged in")
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "flash"
        private const val NOTIFICATION_ID = 1
        private const val WAKE_LOCK_MAX_MS = 10 * 60 * 1000L
        @Volatile private var pending: Job? = null
        /** True while a flash is in progress. */
        @Volatile var running = false
            private set

        /** Starts [job] in the foreground service. Returns false if a flash is already running. */
        fun run(ctx: Context, job: Job): Boolean {
            if (running) return false
            running = true
            pending = job
            val intent = Intent(ctx, FlashService::class.java)
            val started = runCatching {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent) else ctx.startService(intent)
            }.isSuccess
            if (!started) {
                // Couldn't start the service: still flash, just without its protection.
                pending = null
                Thread {
                    val result = try { job.work(job.onProgress) } catch (e: Exception) { "Error: ${e.message}" }
                    running = false
                    job.onDone(result)
                }.start()
            }
            return true
        }
    }
}
