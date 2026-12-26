package io.github.supermonster003.autojs6.plugin.three.probe.debugger.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.R
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.DebugAdapterRuntime
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.ServerStatus
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract

/**
 * The foreground service that keeps the `:debug_adapter` process alive while the DAP listener runs (roadmap P3.1,
 * decision T99). Not exported: only the runtime starts it, and its notification shows the state, the endpoint, the open
 * DAP sessions and a Stop action (the user's stop, decision T97). It follows the runtime's published status and leaves
 * the foreground on its own once the listener reaches `stopped` or `failed`.
 * zh-CN: DAP 监听运行期间保持 `:debug_adapter` 进程存活的前台服务 (路线图 P3.1, 决策 T99). 不导出: 只由运行时启动, 通知显示状态, 端点,
 * 打开的 DAP 会话数与停止按钮 (用户的停止, 决策 T97). 它跟随运行时发布的状态, 监听进入 `stopped` 或 `failed` 后自行离开前台.
 */
class ListenerForegroundService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())

    private val runtime by lazy { DebugAdapterRuntime.get(this) }

    private val observer = DebugAdapterRuntime.StatusObserver { status -> mainHandler.post { onStatus(status) } }

    private var foreground = false

    private var lastStartId = 0

    override fun onCreate() {
        super.onCreate()
        runtime.addStatusObserver(observer)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // A service started through startForegroundService() must call startForeground() promptly, even when the
        // command only asks it to stop. zh-CN: 经 startForegroundService() 启动的服务必须及时调用 startForeground(), 即使命令只是要求停止.
        enterForeground(runtime.currentStatus)
        when (intent?.action) {
            ACTION_STOP -> runtime.userStop()
            else -> if (!holdsForeground(runtime.currentStatus)) finishForeground()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runtime.removeStatusObserver(observer)
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun onStatus(status: ServerStatus) {
        if (!foreground) return
        if (holdsForeground(status)) {
            notifications().notify(NOTIFICATION_ID, buildNotification(status))
        } else {
            finishForeground()
        }
    }

    private fun enterForeground(status: ServerStatus) {
        val notification = buildNotification(status)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foreground = true
        } catch (error: RuntimeException) {
            Log.w(TAG, "startForeground failed (${error.javaClass.simpleName})")
            stopSelf()
        }
    }

    private fun finishForeground() {
        if (!foreground) {
            stopSelfResult(lastStartId)
            return
        }
        foreground = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        notifications().cancel(NOTIFICATION_ID)
        // A start command the system accepted after this decision keeps the service. zh-CN: 此后系统已接受的启动命令会保留服务.
        if (!stopSelfResult(lastStartId) && holdsForeground(runtime.currentStatus)) enterForeground(runtime.currentStatus)
    }

    private fun buildNotification(status: ServerStatus): Notification {
        ensureChannel()
        val title = when (status.state) {
            DebugAdapterContract.STATE_RUNNING -> R.string.listener_notification_title_running
            DebugAdapterContract.STATE_STOPPING -> R.string.listener_notification_title_stopping
            else -> R.string.listener_notification_title_starting
        }
        val text = when {
            !status.hostAvailable -> getString(R.string.listener_notification_text_host_unavailable)
            status.isRunning -> getString(
                R.string.listener_notification_text_endpoint,
                status.endpoints.firstOrNull() ?: ServerStatus.loopbackEndpoint(status.dapPort),
                status.activeSessionCount,
            )
            else -> null
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_probe_listener)
            .setContentTitle(getString(title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(homePendingIntent())
            .addAction(0, getString(R.string.listener_notification_action_stop), stopPendingIntent())
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.listener_channel_name), NotificationManager.IMPORTANCE_LOW)
        channel.description = getString(R.string.listener_channel_description)
        channel.setShowBadge(false)
        notifications().createNotificationChannel(channel)
    }

    private fun homePendingIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        REQUEST_HOME,
        (packageManager.getLaunchIntentForPackage(packageName) ?: Intent()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun stopPendingIntent(): PendingIntent = PendingIntent.getService(
        this,
        REQUEST_STOP,
        Intent(this, ListenerForegroundService::class.java).setAction(ACTION_STOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun notifications(): NotificationManager = getSystemService(NotificationManager::class.java)

    internal companion object {

        private const val TAG = "ProbeListenerService"

        const val CHANNEL_ID = "dap_listener"

        const val NOTIFICATION_ID = 8347

        const val ACTION_KEEP_ALIVE = "io.github.supermonster003.autojs6.plugin.three.probe.debugger.action.KEEP_ALIVE"

        const val ACTION_STOP = "io.github.supermonster003.autojs6.plugin.three.probe.debugger.action.STOP_LISTENER"

        private const val REQUEST_HOME = 1

        private const val REQUEST_STOP = 2

        fun keepAliveIntent(context: Context): Intent =
            Intent(context, ListenerForegroundService::class.java).setAction(ACTION_KEEP_ALIVE)

        /**
         * The foreground service stays while the listener is starting, running or stopping on the way to a restart.
         * zh-CN: 监听处于启动中, 运行中或重启途中的停止中时, 前台服务保留.
         */
        fun holdsForeground(status: ServerStatus): Boolean = when (status.state) {
            DebugAdapterContract.STATE_STARTING, DebugAdapterContract.STATE_RUNNING, DebugAdapterContract.STATE_STOPPING -> true
            else -> false
        }

    }

}
