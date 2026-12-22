package io.github.supermonster003.autojs6.plugin.three.probe.debugger.ui.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.R
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.DebugAdapterRuntime
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.PauseSnapshot
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.RuntimeSnapshot
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.SessionSnapshot

/**
 * One pause notification as the pure rules decide it (roadmap P4.3, decision T149): one per paused thread of a session,
 * keyed by [tag]; [fingerprint] changes when the shown content does.
 * zh-CN: 由纯规则决定的一条暂停通知 (路线图 P4.3, 决策 T149): 会话中每个暂停的线程一条, 以 [tag] 为键; 显示内容变化时 [fingerprint] 随之变化.
 */
internal data class PauseNotice(val sessionId: Int, val scriptName: String?, val clientName: String?, val pause: PauseSnapshot) {

    val tag: String get() = tagOf(sessionId, pause.threadId)

    val fingerprint: String get() = "${pause.serial}|${pause.sourceName}|${pause.line}|${pause.autoContinueAt}|$scriptName"

    /** "file:line" when the top frame is known. zh-CN: 已知栈顶帧时为 "文件:行". */
    val location: String? get() = pause.sourceName?.let { name -> pause.line?.let { "$name:$it" } ?: name }

    companion object {

        fun tagOf(sessionId: Int, threadId: Int) = "pause-s$sessionId-t$threadId"

        /**
         * The notices a snapshot asks for: the paused threads of debugging sessions, at most [MAX_NOTICES] (the newest
         * stops win).
         * zh-CN: 快照所需的通知: 正在调试的会话中暂停的线程, 至多 [MAX_NOTICES] 条 (保留最新的停下).
         */
        fun of(snapshot: RuntimeSnapshot): List<PauseNotice> = snapshot.sessions
            .filter { it.phase == SessionSnapshot.PHASE_DEBUGGING }
            .flatMap { session -> session.pauses.map { PauseNotice(session.id, session.scriptName, session.clientName, it) } }
            .sortedByDescending { it.pause.serial }
            .take(MAX_NOTICES)

        const val MAX_NOTICES = 4

    }

}

/**
 * Shows "Script paused at file:line" with a "Continue" action for every paused thread (roadmap P4.3, decision T149):
 * channel `dap_paused`, silent; a paused UI thread shows the time left until it continues by itself (decision T83) as a
 * countdown. A notice goes away when the thread continues, its target or session ends, or the listener stops. Runs in
 * the `:debug_adapter` process as a snapshot observer of the runtime. Without the notification permission nothing shows
 * (the status page says so).
 * zh-CN: 为每个暂停的线程显示 "脚本已暂停于 文件:行" 与 "继续" 按钮 (路线图 P4.3, 决策 T149): 渠道 `dap_paused`, 静默; 暂停的界面线程以倒计时显示
 * 距自动继续的剩余时间 (决策 T83). 线程继续, 其目标或会话结束, 或监听停止时通知消失. 作为运行时的快照观察者运行在 `:debug_adapter` 进程.
 * 没有通知权限时不显示 (状态页会提示).
 */
internal class PauseNotifier(context: Context) : DebugAdapterRuntime.SnapshotObserver {

    private val context = context.applicationContext

    /** Lifecycle thread only: tag to fingerprint. zh-CN: 仅在生命周期线程上访问: 标签到指纹. */
    private val shown = HashMap<String, String>()

    override fun onSnapshot(snapshot: RuntimeSnapshot) {
        val notices = PauseNotice.of(snapshot).associateBy { it.tag }
        val manager = NotificationManagerCompat.from(context)
        (shown.keys - notices.keys).forEach { tag ->
            manager.cancel(tag, NOTIFICATION_ID)
            shown -= tag
        }
        if (notices.isEmpty()) return
        ensureChannel()
        for ((tag, notice) in notices) {
            if (shown[tag] == notice.fingerprint) continue
            try {
                manager.notify(tag, NOTIFICATION_ID, build(notice))
                shown[tag] = notice.fingerprint
            } catch (error: SecurityException) {
                // No notification permission (Android 13+): the status page shows the hint. zh-CN: 没有通知权限 (Android 13+): 状态页显示提示.
                Log.i(TAG, "Pause notification not shown (${error.javaClass.simpleName})")
                return
            }
        }
    }

    private fun build(notice: PauseNotice): android.app.Notification {
        val pause = notice.pause
        val location = notice.location
        val title = when {
            pause.uiThread && location != null -> context.getString(R.string.pause_notification_title_ui_at, location)
            pause.uiThread -> context.getString(R.string.pause_notification_title_ui)
            location != null -> context.getString(R.string.pause_notification_title_at, location)
            else -> context.getString(R.string.pause_notification_title)
        }
        val text = if (pause.uiThread) {
            context.getString(if (pause.autoContinueAt != null) R.string.pause_notification_text_ui_auto else R.string.pause_notification_text_ui)
        } else {
            notice.scriptName ?: context.getString(R.string.pause_notification_text)
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_probe_listener)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(notice.clientName)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(homeIntent())
            .addAction(R.drawable.ic_play_arrow_24, context.getString(R.string.pause_notification_action_continue), continueIntent(notice))
        val autoContinueAt = pause.autoContinueAt
        if (pause.uiThread && autoContinueAt != null) {
            builder.setWhen(autoContinueAt).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
            builder.setTimeoutAfter((autoContinueAt - System.currentTimeMillis()).coerceAtLeast(0L) + TIMEOUT_GRACE_MS)
        } else {
            builder.setShowWhen(false)
        }
        if (pause.uiThread && notice.scriptName != null) builder.setStyle(NotificationCompat.BigTextStyle().bigText("$text\n${notice.scriptName}"))
        return builder.build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.pause_channel_name), NotificationManager.IMPORTANCE_DEFAULT)
        channel.description = context.getString(R.string.pause_channel_description)
        channel.setSound(null, null)
        channel.enableVibration(false)
        channel.setShowBadge(false)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun homeIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_HOME,
        (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun continueIntent(notice: PauseNotice): PendingIntent = PendingIntent.getBroadcast(
        context,
        notice.tag.hashCode(),
        Intent(context, PauseActionReceiver::class.java)
            .setAction(PauseActionReceiver.ACTION_CONTINUE)
            .putExtra(PauseActionReceiver.EXTRA_SESSION, notice.sessionId)
            .putExtra(PauseActionReceiver.EXTRA_THREAD, notice.pause.threadId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    internal companion object {

        private const val TAG = "ProbePauseNotifier"

        const val CHANNEL_ID = "dap_paused"

        const val NOTIFICATION_ID = 8349

        private const val REQUEST_HOME = 3

        /** A notice outlives the countdown briefly, in case the `continued` event is late. zh-CN: 通知在倒计时结束后稍留片刻, 以防 `continued` 事件迟到. */
        private const val TIMEOUT_GRACE_MS = 5_000L

    }

}

/**
 * The "Continue" action of a pause notification (roadmap P4.3); not exported, in the `:debug_adapter` process.
 * zh-CN: 暂停通知的 "继续" 按钮 (路线图 P4.3); 不导出, 位于 `:debug_adapter` 进程.
 */
class PauseActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CONTINUE) return
        val session = intent.getIntExtra(EXTRA_SESSION, -1)
        val thread = intent.getIntExtra(EXTRA_THREAD, -1)
        if (session < 0 || thread < 0) return
        DebugAdapterRuntime.get(context).continueThread(session, thread)
    }

    internal companion object {

        const val ACTION_CONTINUE = "io.github.supermonster003.autojs6.plugin.three.probe.debugger.action.CONTINUE_THREAD"

        const val EXTRA_SESSION = "session"

        const val EXTRA_THREAD = "thread"

    }

}
