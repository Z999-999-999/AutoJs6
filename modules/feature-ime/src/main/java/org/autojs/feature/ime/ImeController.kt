package org.autojs.feature.ime

import android.content.Context
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import java.lang.ref.WeakReference

/**
 * The operations the running IME service exposes to scripts. Implemented
 * by [AutoJsImeService] over the current InputConnection; every method
 * returns false when there is no focused input field.
 */
interface ImeInputTarget {
    fun commitTextDirect(text: String): Boolean
    fun pressEnter(): Boolean
    fun pressDelete(): Boolean
    fun pressKey(keyCode: Int): Boolean
    fun clearText(): Boolean
    fun hasInputConnection(): Boolean

    /** Rebuild/hide the input view after a script-mode change. */
    fun onScriptModeChanged(scriptMode: Boolean)
}

/**
 * Process-wide dual-mode IME state and script entry point.
 *
 * The IME service and scripts run in the same process, so mode switching
 * is a plain singleton flag: no re-selecting the input method in system
 * settings, no broadcast. Normal mode shows the simple pinyin keyboard;
 * script mode shows no keyboard at all (tapping an input field does not
 * pop anything up) and scripts inject text via [inputText] etc.
 *
 * The user enables this IME and sets it as default ONCE in system
 * settings; after that scripts toggle modes automatically and script
 * stop restores normal mode (bridge lifecycle), so it is never left in
 * script mode by accident.
 */
object ImeController {

    const val SERVICE_CLASS = "org.autojs.feature.ime.AutoJsImeService"

    /**
     * Display name of this IME: "<app name> 输入法". Follows the host
     * app label, so the host shows "AutoJs6 输入法" and a packaged app
     * shows its project name instead of the host name (the manifest
     * service label is rewritten the same way at packaging time).
     */
    fun displayName(context: Context): String {
        val appLabel = runCatching {
            context.applicationInfo.loadLabel(context.packageManager)
                ?.toString()?.takeIf { it.isNotBlank() }
        }.getOrNull() ?: "AutoJs6"
        return if (appLabel.endsWith("输入法")) appLabel else "$appLabel 输入法"
    }

    @Volatile
    var scriptMode: Boolean = false
        private set

    @Volatile
    var lastError: String? = null
        private set

    private var targetRef: WeakReference<ImeInputTarget>? = null

    /** Called by the IME service on create/destroy. */
    fun registerTarget(target: ImeInputTarget?) {
        targetRef = target?.let { WeakReference(it) }
    }

    private fun target(): ImeInputTarget? = targetRef?.get()

    /** True when this IME is the system default input method. */
    fun isDefaultIme(context: Context): Boolean {
        val current = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
        ) ?: return false
        // Flattened component: "<package>/<class>" (class may be relative).
        val slash = current.indexOf('/')
        if (slash < 0) return false
        val pkg = current.substring(0, slash)
        var cls = current.substring(slash + 1)
        if (cls.startsWith(".")) cls = pkg + cls
        return pkg == context.packageName && cls == SERVICE_CLASS
    }

    /** True when this IME is enabled in system settings (may not be default). */
    fun isEnabledIme(context: Context): Boolean {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
            as? InputMethodManager ?: return false
        return imm.enabledInputMethodList.any {
            it.packageName == context.packageName && it.serviceName == SERVICE_CLASS
        }
    }

    fun setScriptMode(enabled: Boolean): Boolean {
        scriptMode = enabled
        lastError = null
        target()?.onScriptModeChanged(enabled)
        return true
    }

    /**
     * Script entry point: enabling script mode requires this IME to be
     * the system default, otherwise the flag would silently do nothing.
     * Disabling always succeeds (restore path).
     */
    fun setScriptMode(context: Context, enabled: Boolean): Boolean {
        if (enabled && !isDefaultIme(context)) {
            lastError = "IME_NOT_DEFAULT: ${displayName(context)}不是当前默认输入法，" +
                "请在抽屉「输入法」里按引导开启并设为默认（只需一次）"
            return false
        }
        return setScriptMode(enabled)
    }

    fun isScriptMode(): Boolean = scriptMode

    fun getErrorMsg(): String? = lastError

    /** Human-readable status for the drawer / settings page. */
    fun statusText(context: Context): String = when {
        !isEnabledIme(context) -> "未开启（点此去系统设置开启）"
        !isDefaultIme(context) -> "已开启，未设为默认输入法"
        scriptMode -> "脚本模式（不弹键盘）"
        else -> "正常模式（拼音键盘）"
    }

    // ---- script operations -------------------------------------------------

    fun inputText(context: Context, text: String): Boolean =
        withTarget(context) { it.commitTextDirect(text) }

    fun pressEnter(context: Context): Boolean =
        withTarget(context) { it.pressEnter() }

    fun pressDelete(context: Context): Boolean =
        withTarget(context) { it.pressDelete() }

    fun pressKey(context: Context, keyCode: Int): Boolean =
        withTarget(context) { it.pressKey(keyCode) }

    fun clearText(context: Context): Boolean =
        withTarget(context) { it.clearText() }

    private inline fun withTarget(context: Context, action: (ImeInputTarget) -> Boolean): Boolean {
        if (!isDefaultIme(context)) {
            lastError = "IME_NOT_DEFAULT: ${displayName(context)}不是当前默认输入法，" +
                "请在抽屉「输入法」里按引导开启并设为默认（只需一次）"
            return false
        }
        val target = target()
        if (target == null || !target.hasInputConnection()) {
            lastError = "IME_NO_INPUT_FOCUS: 没有焦点输入框，" +
                "请先点击目标输入框再调用 ime 接口"
            return false
        }
        val ok = runCatching { action(target) }.getOrDefault(false)
        lastError = if (ok) {
            null
        } else {
            "IME_INPUT_FAILED: 输入连接拒绝了本次操作（输入框可能已失焦）"
        }
        return ok
    }
}
