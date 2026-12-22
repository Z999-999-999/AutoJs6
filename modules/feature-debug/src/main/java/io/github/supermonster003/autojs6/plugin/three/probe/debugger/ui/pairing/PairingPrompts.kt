package io.github.supermonster003.autojs6.plugin.three.probe.debugger.ui.pairing

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.R
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.DebugAdapterRuntime
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.PairingAnswer
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.PairingPrompter
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.PairingRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The phone side of roadmap P3.5: a heads-up notification with the three answers, whose tap opens [PairingActivity]
 * (on Android 9 and older the screen also opens at once). Both live in the `:debug_adapter` process with the runtime, so
 * the answer goes straight to [DebugAdapterRuntime.answerPairing]. Q160 A: on Android 10+ the notification carries a
 * full-screen intent to the same screen (decision T173), so a sleeping phone shows the question at once (after the
 * unlock on a locked one); where Android 14+ does not allow it ([fullScreen] false) it stays an ordinary notification.
 * Without the notification permission nothing pops up; the plugin's home page shows the request with the three answers
 * (decision T174), and otherwise it runs out after 90 s (counted as a refusal).
 * zh-CN: 路线图 P3.5 的手机一侧: 带三个回答的悬浮通知, 点按打开 [PairingActivity] (Android 9 及更早同时直接打开确认页). 两者与运行时
 * 同在 `:debug_adapter` 进程, 回答直接交给 [DebugAdapterRuntime.answerPairing]. Q160 A: Android 10+ 上通知带有指向同一确认页的全屏意图
 * (决策 T173), 熄屏的手机会立即显示询问 (锁屏时解锁后显示); Android 14+ 不允许时 ([fullScreen] 为 false) 回落为普通通知. 没有通知权限时
 * 什么都不会弹出; 插件首页会显示该请求与三个回答 (决策 T174), 否则请求在 90 s 后超时 (按拒绝计).
 */
internal class NotificationPairingPrompter(
    context: Context,
    private val fullScreen: (Context) -> Boolean = PairingAlerts::fullScreenAllowed,
) : PairingPrompter {

    private val context = context.applicationContext

    override fun show(request: PairingRequest) {
        current.value = request
        try {
            PairingAlerts.ensureChannel(context)
            val fullScreenAllowed = fullScreen(context)
            if (!fullScreenAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                Log.i(TAG, "Full-screen intents are not allowed; the pairing request is an ordinary notification")
            }
            notifications().notify(NOTIFICATION_TAG, request.id, build(request, fullScreenAllowed))
        } catch (error: RuntimeException) {
            Log.w(TAG, "Cannot show the pairing notification (${error.javaClass.simpleName})")
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            runCatching { context.startActivity(PairingActivity.intent(context, request)) }
                .onFailure { Log.w(TAG, "Cannot open the pairing screen (${it.javaClass.simpleName})") }
        }
    }

    override fun dismiss(requestId: Int) {
        if (current.value?.id == requestId) current.value = null
        runCatching { notifications().cancel(NOTIFICATION_TAG, requestId) }
    }

    /**
     * The notification of [request]; [fullScreen] adds the full-screen intent (decision T173). Internal for the device
     * tests of Q160.
     * zh-CN: [request] 的通知; [fullScreen] 时加上全屏意图 (决策 T173). 为 Q160 的设备测试而设为 internal.
     */
    internal fun build(request: PairingRequest, fullScreen: Boolean): Notification = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_probe_listener)
        .setContentTitle(context.getString(R.string.pairing_notification_title))
        .setContentText(context.getString(R.string.pairing_notification_text, request.clientName, request.address))
        .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.pairing_notification_text, request.clientName, request.address)))
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_STATUS)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setOngoing(true)
        .setAutoCancel(false)
        .setOnlyAlertOnce(true)
        .setTimeoutAfter((request.deadlineAt - System.currentTimeMillis()).coerceAtLeast(1L))
        .setContentIntent(screenIntent(request))
        .addAction(0, context.getString(R.string.pairing_action_allow_remember), answerIntent(request.id, PairingAnswer.ALLOW_AND_REMEMBER))
        .addAction(0, context.getString(R.string.pairing_action_allow_once), answerIntent(request.id, PairingAnswer.ALLOW_ONCE))
        .addAction(0, context.getString(R.string.pairing_action_deny), answerIntent(request.id, PairingAnswer.DENY))
        .apply { if (fullScreen) setFullScreenIntent(screenIntent(request), true) }
        .build()

    private fun screenIntent(request: PairingRequest): PendingIntent =
        PendingIntent.getActivity(context, request.id, PairingActivity.intent(context, request), FLAGS)

    private fun answerIntent(requestId: Int, answer: PairingAnswer): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestId * ANSWER_COUNT + answer.ordinal,
        Intent(context, PairingAnswerReceiver::class.java)
            .setAction(ACTION_ANSWER)
            .putExtra(EXTRA_REQUEST_ID, requestId)
            .putExtra(EXTRA_ANSWER, answer.name),
        FLAGS,
    )

    private fun notifications(): NotificationManager = context.getSystemService(NotificationManager::class.java)

    internal companion object {

        const val CHANNEL_ID = "dap_pairing"

        const val ACTION_ANSWER = "io.github.supermonster003.autojs6.plugin.three.probe.debugger.action.PAIRING_ANSWER"

        const val EXTRA_REQUEST_ID = "requestId"

        const val EXTRA_ANSWER = "answer"

        private const val NOTIFICATION_TAG = "pairing"

        private const val TAG = "ProbePairingPrompt"

        private val ANSWER_COUNT = PairingAnswer.entries.size

        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        /**
         * The request on the phone now (null when none); [PairingActivity] closes itself when it changes.
         * zh-CN: 手机上当前的请求 (没有时为 null); 它改变时 [PairingActivity] 自行关闭.
         */
        val current = MutableStateFlow<PairingRequest?>(null)

        val active: StateFlow<PairingRequest?> get() = current

    }

}

/**
 * The pairing notification's channel and the full-screen permission, shared by the `:debug_adapter` process (the
 * notification) and the settings screen (Q160 A, decision T175: switching the listener to the LAN checks them).
 * zh-CN: 配对通知的通道与全屏权限, 由 `:debug_adapter` 进程 (通知) 与设置页共用 (Q160 A, 决策 T175: 监听切到局域网时检查它们).
 */
internal object PairingAlerts {

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            NotificationPairingPrompter.CHANNEL_ID,
            context.getString(R.string.pairing_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        )
        channel.description = context.getString(R.string.pairing_channel_description)
        channel.setShowBadge(false)
        notifications(context).createNotificationChannel(channel)
    }

    /**
     * Android 8+: the user turned the `dap_pairing` channel off (a channel not created yet is not blocked).
     * zh-CN: Android 8+: 用户关闭了 `dap_pairing` 通道 (尚未创建的通道不算关闭).
     */
    fun channelBlocked(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val channel = notifications(context).getNotificationChannel(NotificationPairingPrompter.CHANNEL_ID) ?: return false
        return channel.importance == NotificationManager.IMPORTANCE_NONE
    }

    /**
     * Whether the notification carries the full-screen intent: from Android 10 (before, [PairingActivity] opens at once),
     * on Android 14+ only while the user allows it (decision T173).
     * zh-CN: 通知是否带全屏意图: 从 Android 10 起 (更早的版本直接打开 [PairingActivity]), Android 14+ 上仅在用户允许时 (决策 T173).
     */
    fun fullScreenAllowed(context: Context): Boolean = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> false
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> notifications(context).canUseFullScreenIntent()
        else -> true
    }

    /** Android 14+ only: full-screen notifications are not allowed now. zh-CN: 仅 Android 14+: 当前不允许全屏通知. */
    fun fullScreenNeedsGrant(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !notifications(context).canUseFullScreenIntent()

    /**
     * The settings of the `dap_pairing` channel (Android 8+), or the app's details before.
     * zh-CN: `dap_pairing` 通道的设置 (Android 8+), 更早的版本为应用详情.
     */
    fun openChannelSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ensureChannel(context)
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, NotificationPairingPrompter.CHANNEL_ID)
        } else {
            appDetails(context)
        }
        runCatching { context.startActivity(intent) }
    }

    /**
     * Android 14+: the page that allows full-screen notifications for this app (App info where a system lacks it).
     * zh-CN: Android 14+: 允许本应用全屏通知的页面 (系统没有该页面时为应用信息).
     */
    fun openFullScreenSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.fromParts("package", context.packageName, null))
        runCatching { context.startActivity(intent) }.onFailure { runCatching { context.startActivity(appDetails(context)) } }
    }

    private fun appDetails(context: Context) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

    private fun notifications(context: Context): NotificationManager = context.getSystemService(NotificationManager::class.java)

}

/**
 * Takes an answer from the notification's buttons (not exported; `:debug_adapter` process).
 * zh-CN: 接收通知按钮的回答 (不导出; `:debug_adapter` 进程).
 */
class PairingAnswerReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != NotificationPairingPrompter.ACTION_ANSWER) return
        val requestId = intent.getIntExtra(NotificationPairingPrompter.EXTRA_REQUEST_ID, 0)
        val answer = PairingAnswer.of(intent.getStringExtra(NotificationPairingPrompter.EXTRA_ANSWER)) ?: return
        if (requestId > 0) DebugAdapterRuntime.get(context).answerPairing(requestId, answer)
    }

}
