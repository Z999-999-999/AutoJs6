package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.service.ListenerForegroundService

/**
 * Keeps the `:debug_adapter` process alive while the listener runs (decision T99). The runtime calls [enter] once the
 * listener reaches `running`; the service follows the published status on its own and leaves the foreground when the
 * listener reaches `stopped` or `failed`.
 * zh-CN: 监听运行期间保持 `:debug_adapter` 进程存活 (决策 T99). 监听进入 `running` 后运行时调用 [enter]; 服务自行跟随发布的状态, 监听进入
 * `stopped` 或 `failed` 时离开前台.
 */
internal fun interface ForegroundHost {

    /**
     * Asks for the foreground service; returns the text of a `warning` event when the listener may not survive in the
     * background, or null.
     * zh-CN: 请求前台服务; 监听在后台可能无法存活时返回 `warning` 事件的文本, 否则返回 null.
     */
    fun enter(): String?

}

/**
 * The real [ForegroundHost]: starts [ListenerForegroundService] and reports background restrictions.
 * zh-CN: 真正的 [ForegroundHost]: 启动 [ListenerForegroundService] 并报告后台限制.
 */
internal class ServiceForegroundHost(context: Context) : ForegroundHost {

    private val context = context.applicationContext

    override fun enter(): String? {
        val warnings = mutableListOf<String>()
        if (isBackgroundRestricted(context)) warnings += BACKGROUND_RESTRICTED_WARNING
        try {
            ContextCompat.startForegroundService(context, ListenerForegroundService.keepAliveIntent(context))
        } catch (error: RuntimeException) {
            // ForegroundServiceStartNotAllowedException (API 31+) is an IllegalStateException.
            // zh-CN: ForegroundServiceStartNotAllowedException (API 31+) 是 IllegalStateException.
            Log.w(TAG, "The foreground service could not be started (${error.javaClass.simpleName})")
            warnings += "the foreground service could not be started (${error.javaClass.simpleName}); the listener runs until Android reclaims the process"
        }
        return warnings.takeIf { it.isNotEmpty() }?.joinToString(separator = "; ")
    }

    companion object {

        private const val TAG = "ProbeForeground"

        const val BACKGROUND_RESTRICTED_WARNING =
            "Android restricts the background activity of 3-Probe Debugger, so the foreground service may be ignored and the listener may stop in the background; allow background activity for the plugin in the system settings"

        /**
         * True when the user or the system restricted the plugin's background activity (API 28+); a foreground service
         * start is then ignored silently on some systems (for example HyperOS).
         * zh-CN: 用户或系统限制了插件的后台活动时为 true (API 28+); 此时某些系统 (例如 HyperOS) 会静默忽略前台服务启动.
         */
        fun isBackgroundRestricted(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
            val manager = context.getSystemService(ActivityManager::class.java) ?: return false
            return manager.isBackgroundRestricted
        }

    }

}
