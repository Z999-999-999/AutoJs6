package org.autojs.feature.cloud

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
 * Foreground service keeping the cloud-control connection (and the
 * process) alive: persistent notification shows connection state and
 * the current task, tapping it opens the cloud settings page.
 * START_STICKY so the system restarts it after a kill; the queue and
 * idempotency records are persisted by TaskRunner, so a restart
 * reconciles instead of re-running tasks.
 *
 * A partial wake lock is held only while a task is executing (the
 * screen-off CPU must not sleep mid-flow); idle connection keeping
 * relies on the foreground service + heartbeat, not a wake lock.
 *
 * Framework APIs only (no androidx), like the rest of the feature
 * modules, so ticking cloud adds no library size.
 */
class CloudService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForegroundCompat(buildNotification())
        CloudRuntime.ensureInitialized(this)
        CloudRuntime.addObserver { refreshWakeLock() }
        CloudRuntime.onServiceStarted(this)
        refreshWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Refresh the notification text on every (re)start request.
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, buildNotification())
        refreshWakeLock()
        return START_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        CloudRuntime.onServiceStopped()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "云控",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "云控长连接与任务执行状态"
                setShowBadge(false)
            },
        )
    }

    private fun buildNotification(): Notification {
        val openSettings = PendingIntent.getActivity(
            this,
            0,
            Intent(this, CloudSettingsActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("云控")
            .setContentText(CloudRuntime.statusText())
            .setContentIntent(openSettings)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun refreshWakeLock() {
        val taskRunning = CloudRuntime.currentTask() != null
        if (taskRunning && wakeLock?.isHeld != true) {
            val power = getSystemService(PowerManager::class.java) ?: return
            wakeLock = power.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "autojs:cloud-task",
            ).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        } else if (!taskRunning) {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    companion object {
        private const val CHANNEL_ID = "cloud_control"
        private const val NOTIFICATION_ID = 0xC10D
        /** Safety cap; refreshed on each task change, released when idle. */
        private const val WAKE_LOCK_TIMEOUT_MS = 60 * 60 * 1000L

        @Volatile
        private var running = false

        fun start(context: Context) {
            val intent = Intent(context, CloudService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            running = true
        }

        fun stop(context: Context) {
            running = false
            context.stopService(Intent(context, CloudService::class.java))
        }

        /** Updates the persistent notification text when the service is up. */
        fun refreshNotification(context: Context) {
            if (!running) return
            // Re-starting an already-running service just delivers
            // onStartCommand, which reposts the notification.
            runCatching { start(context) }
        }
    }
}
