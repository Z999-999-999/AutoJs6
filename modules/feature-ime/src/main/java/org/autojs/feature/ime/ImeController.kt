package org.autojs.feature.ime

import android.content.Context
import android.net.Uri
import android.os.Bundle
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
 * When this package's IME is the system default, service and scripts
 * share a process and mode switching is a plain singleton flag. When
 * another AutoJs package's IME is the default (host vs packaged cloud
 * client on one phone), calls bridge to that package's
 * [ImeBridgeProvider], so ime.inputText works either way. Normal mode
 * shows the Yuyan keyboard (26-key / T9 / double pinyin);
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

    /** (package, class) of the system default IME, or null. */
    fun defaultImeComponent(context: Context): Pair<String, String>? {
        val current = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
        ) ?: return null
        val slash = current.indexOf('/')
        if (slash < 0) return null
        val pkg = current.substring(0, slash)
        var cls = current.substring(slash + 1)
        if (cls.startsWith(".")) cls = pkg + cls
        return pkg to cls
    }

    /** True when ANY AutoJs package's IME is the system default. */
    fun isAnyAutoJsDefaultIme(context: Context): Boolean =
        defaultImeComponent(context)?.second == SERVICE_CLASS

    /** Package whose AutoJs IME is default but is not this package. */
    private fun otherAutoJsDefaultPackage(context: Context): String? {
        val (pkg, cls) = defaultImeComponent(context) ?: return null
        return if (cls == SERVICE_CLASS && pkg != context.packageName) pkg else null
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
        if (isDefaultIme(context)) return setScriptMode(enabled)
        val other = otherAutoJsDefaultPackage(context)
        if (other != null) {
            // Cross-package: the default IME lives in the other AutoJs
            // package; toggle script mode there via its bridge.
            return bridgeCall(context, other, ImeBridgeProvider.METHOD_SET_SCRIPT_MODE,
                Bundle().apply { putBoolean("enabled", enabled) })
        }
        if (!enabled) return setScriptMode(false)
        lastError = "IME_NOT_DEFAULT: 当前默认输入法不是 AutoJs 输入法，" +
            "脚本直输需把「${displayName(context)}」设为默认" +
            "（抽屉「输入法」里按引导开启并设为默认，只需一次）"
        return false
    }

    /** Script mode of whichever AutoJs IME is default (cross-package aware). */
    fun isScriptMode(context: Context): Boolean {
        if (isDefaultIme(context)) return scriptMode
        val other = otherAutoJsDefaultPackage(context) ?: return scriptMode
        val bundle = bridgeBundle(
            context, other, ImeBridgeProvider.METHOD_IS_SCRIPT_MODE, null,
        ) ?: return scriptMode
        return bundle.getBoolean("scriptMode", scriptMode)
    }

    fun isScriptMode(): Boolean = scriptMode

    fun getErrorMsg(): String? = lastError

    /** Human-readable status for the drawer / settings page. */
    fun statusText(context: Context): String = when {
        isDefaultIme(context) && isScriptMode(context) ->
            "已设为默认 · 脚本模式（不弹键盘，开关开）"
        isDefaultIme(context) ->
            "已设为默认 · 正常模式（开关关；打开开关进脚本模式）"
        otherAutoJsDefaultPackage(context) != null ->
            "其他 AutoJs 输入法为默认 · 跨包直输可用" +
                if (isScriptMode(context)) " · 脚本模式" else " · 正常模式"
        !isEnabledIme(context) -> "未开启（点此去系统设置开启并设为默认）"
        else -> "已开启，未设为默认：脚本直输需切换到「${displayName(context)}」"
    }

    // ---- script operations -------------------------------------------------

    fun inputText(context: Context, text: String): Boolean =
        dispatch(context, ImeBridgeProvider.METHOD_INPUT_TEXT,
            Bundle().apply { putString("text", text) }) { it.commitTextDirect(text) }

    fun pressEnter(context: Context): Boolean =
        dispatch(context, ImeBridgeProvider.METHOD_PRESS_ENTER, null) { it.pressEnter() }

    fun pressDelete(context: Context): Boolean =
        dispatch(context, ImeBridgeProvider.METHOD_PRESS_DELETE, null) { it.pressDelete() }

    fun pressKey(context: Context, keyCode: Int): Boolean =
        dispatch(context, ImeBridgeProvider.METHOD_PRESS_KEY,
            Bundle().apply { putInt("keyCode", keyCode) }) { it.pressKey(keyCode) }

    fun clearText(context: Context): Boolean =
        dispatch(context, ImeBridgeProvider.METHOD_CLEAR_TEXT, null) { it.clearText() }

    /**
     * Own package is default: run locally. Another AutoJs package is
     * default: bridge to its provider. Otherwise fail with a clear
     * "switch to this IME" message instead of silently doing nothing.
     */
    private inline fun dispatch(
        context: Context,
        method: String,
        extras: Bundle?,
        action: (ImeInputTarget) -> Boolean,
    ): Boolean {
        if (!isDefaultIme(context)) {
            val other = otherAutoJsDefaultPackage(context)
            if (other != null) return bridgeCall(context, other, method, extras)
            lastError = "IME_NOT_DEFAULT: 当前默认输入法不是 AutoJs 输入法，" +
                "脚本直输需把「${displayName(context)}」设为默认" +
                "（抽屉「输入法」里按引导开启并设为默认，只需一次）"
            return false
        }
        return withTarget(context, action)
    }

    private fun bridgeBundle(
        context: Context, pkg: String, method: String, extras: Bundle?,
    ): Bundle? = runCatching {
        context.contentResolver.call(
            Uri.parse("content://" + pkg + ImeBridgeProvider.AUTHORITY_SUFFIX),
            method, null, extras,
        )
    }.getOrNull()

    private fun bridgeCall(
        context: Context, pkg: String, method: String, extras: Bundle?,
    ): Boolean {
        val bundle = bridgeBundle(context, pkg, method, extras)
        if (bundle == null) {
            lastError = "IME_BRIDGE_UNREACHABLE: 无法连接默认输入法所在应用（$pkg），" +
                "请确认其版本已更新，或把「${displayName(context)}」设为默认输入法"
            return false
        }
        val ok = bundle.getBoolean("ok", false)
        lastError = if (ok) null else bundle.getString("error")
            ?: "IME_INPUT_FAILED: 跨包输入失败（输入框可能已失焦）"
        return ok
    }

    private inline fun withTarget(context: Context, action: (ImeInputTarget) -> Boolean): Boolean {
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
