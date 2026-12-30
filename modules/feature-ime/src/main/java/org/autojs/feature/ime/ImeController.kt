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
 * Dual-mode IME state and script entry point.
 *
 * The IME service runs in a dedicated ":ime" process (HID hard-keyboard
 * state changes make some systems kill and relaunch the default IME
 * process; isolation keeps that from taking the host UI down with it).
 * Scripts and host UI run in the main process, so every operation
 * bridges to the default IME package's [ImeBridgeProvider] -- own
 * package included -- and ime.inputText works whichever AutoJs IME is
 * the system default. Normal mode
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

    // Script-mode state is persisted by the :ime process so a system
    // relaunch of that process (HID keyboard state change) restores
    // script mode instead of popping the keyboard mid-script. The
    // timestamp lets the main process reconcile a stale "on" left by a
    // dead script without racing a script that just turned it on.
    private const val PREFS_SCRIPT_MODE = "ime_script_mode_state"
    private const val KEY_SCRIPT_MODE = "script_mode"
    private const val KEY_UPDATED_AT = "updated_at"

    @Volatile
    var scriptModeUpdatedAt: Long = 0L
        private set

    /** :ime-process side: apply + persist script mode synchronously. */
    fun setScriptModeLocal(context: Context, enabled: Boolean): Boolean {
        scriptMode = enabled
        scriptModeUpdatedAt = System.currentTimeMillis()
        lastError = null
        runCatching {
            context.getSharedPreferences(PREFS_SCRIPT_MODE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SCRIPT_MODE, enabled)
                .putLong(KEY_UPDATED_AT, scriptModeUpdatedAt)
                .commit()
        }
        target()?.onScriptModeChanged(enabled)
        return true
    }

    /** :ime-process side: reload persisted state after process relaunch. */
    fun restorePersistedScriptMode(context: Context): Boolean {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_SCRIPT_MODE, Context.MODE_PRIVATE)
            scriptMode = prefs.getBoolean(KEY_SCRIPT_MODE, false)
            scriptModeUpdatedAt = prefs.getLong(KEY_UPDATED_AT, 0L)
        }
        return scriptMode
    }

    /**
     * Main-process cold start: no script can be running yet in this
     * process, so a script mode switched on before [processStartedAt]
     * is stale (script/host died while it was on) and is cleared via
     * the bridge. A mode switched on after process start belongs to a
     * live script or the user and is left alone. Call off the main
     * thread; bridging may start the :ime process.
     */
    fun reconcileScriptModeOnMainColdStart(context: Context, processStartedAt: Long) {
        val bundle = bridgeBundle(
            context, context.packageName,
            ImeBridgeProvider.METHOD_IS_SCRIPT_MODE, null,
        ) ?: return
        if (!bundle.getBoolean("scriptMode", false)) return
        if (bundle.getLong("updatedAt", 0L) >= processStartedAt) return
        bridgeCall(
            context, context.packageName,
            ImeBridgeProvider.METHOD_SET_SCRIPT_MODE,
            Bundle().apply { putBoolean("enabled", false) },
        )
    }

    /**
     * Script entry point: enabling script mode requires this IME to be
     * the system default, otherwise the flag would silently do nothing.
     * Disabling always succeeds (restore path).
     */
    fun setScriptMode(context: Context, enabled: Boolean): Boolean {
        val defaultPkg = defaultImeComponent(context)
            ?.takeIf { it.second == SERVICE_CLASS }?.first
        if (defaultPkg != null) {
            // The default IME lives in that package's :ime process
            // (own package included); toggle script mode via its bridge.
            return bridgeCall(context, defaultPkg, ImeBridgeProvider.METHOD_SET_SCRIPT_MODE,
                Bundle().apply { putBoolean("enabled", enabled) })
        }
        if (!enabled) {
            // Restore path: also clear any persisted state in own :ime
            // process so it cannot resurrect on the next relaunch.
            return bridgeCall(context, context.packageName,
                ImeBridgeProvider.METHOD_SET_SCRIPT_MODE,
                Bundle().apply { putBoolean("enabled", false) })
        }
        lastError = "IME_NOT_DEFAULT: 当前默认输入法不是 AutoJs 输入法，" +
            "脚本直输需把「${displayName(context)}」设为默认" +
            "（抽屉「输入法」里按引导开启并设为默认，只需一次）"
        return false
    }

    /** Script mode of whichever AutoJs IME is default (cross-package aware). */
    fun isScriptMode(context: Context): Boolean {
        val defaultPkg = defaultImeComponent(context)
            ?.takeIf { it.second == SERVICE_CLASS }?.first
            ?: return scriptMode
        val bundle = bridgeBundle(
            context, defaultPkg, ImeBridgeProvider.METHOD_IS_SCRIPT_MODE, null,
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
     * Whichever AutoJs package is default (own included), bridge to
     * its :ime process. Otherwise fail with a clear "switch to this
     * IME" message instead of silently doing nothing.
     */
    private fun dispatch(
        context: Context,
        method: String,
        extras: Bundle?,
        @Suppress("UNUSED_PARAMETER") action: (ImeInputTarget) -> Boolean,
    ): Boolean {
        val defaultPkg = defaultImeComponent(context)
            ?.takeIf { it.second == SERVICE_CLASS }?.first
        if (defaultPkg != null) return bridgeCall(context, defaultPkg, method, extras)
        lastError = "IME_NOT_DEFAULT: 当前默认输入法不是 AutoJs 输入法，" +
            "脚本直输需把「${displayName(context)}」设为默认" +
            "（抽屉「输入法」里按引导开启并设为默认，只需一次）"
        return false
    }

    /**
     * :ime-process side execution, called by [ImeBridgeProvider] only.
     * Runs directly on the service target; never bridges (that would
     * recurse back into the same provider).
     */
    fun executeLocal(context: Context, method: String, extras: Bundle?): Boolean =
        when (method) {
            ImeBridgeProvider.METHOD_INPUT_TEXT ->
                withTarget(context) { it.commitTextDirect(extras?.getString("text") ?: "") }
            ImeBridgeProvider.METHOD_PRESS_ENTER ->
                withTarget(context) { it.pressEnter() }
            ImeBridgeProvider.METHOD_PRESS_DELETE ->
                withTarget(context) { it.pressDelete() }
            ImeBridgeProvider.METHOD_PRESS_KEY ->
                withTarget(context) { it.pressKey(extras?.getInt("keyCode") ?: 0) }
            ImeBridgeProvider.METHOD_CLEAR_TEXT ->
                withTarget(context) { it.clearText() }
            else -> false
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
        // The :ime process may be mid-relaunch (HID keyboard state
        // change kills it); a null bundle means unreachable, so retry
        // twice with a short pause while the system relaunches it.
        // Business errors (no input focus etc.) return a bundle and
        // are never retried.
        var bundle = bridgeBundle(context, pkg, method, extras)
        var retries = 0
        while (bundle == null && retries < 2) {
            retries++
            runCatching { Thread.sleep(300) }
            bundle = bridgeBundle(context, pkg, method, extras)
        }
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
