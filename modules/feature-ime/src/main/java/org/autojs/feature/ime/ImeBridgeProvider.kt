package org.autojs.feature.ime

import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * IME bridge into the ":ime" process.
 *
 * The IME service runs in the ":ime" process of whichever AutoJs
 * package the user set as the system default (host app or a packaged
 * cloud client), while scripts and host UI run in a main process and
 * cannot reach that InputConnection directly. This provider, present
 * in every AutoJs package at authority "<package>.imebridge" and
 * running in the same ":ime" process as the service, lets any AutoJs
 * script commit text through the default IME: ime.inputText works
 * when ANY AutoJs IME is the default, own package included.
 *
 * Callers are verified: the calling package must itself declare the
 * AutoJs IME service (or be this package), and input operations only
 * run while this package's IME is the system default.
 */
class ImeBridgeProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        // Reload persisted script mode before answering any call, in
        // case this process was relaunched ahead of the IME service.
        context?.let { ImeController.restorePersistedScriptMode(it) }
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return result(false, "IME_BRIDGE_NO_CONTEXT")
        if (!callerIsAutoJs()) return result(false, "IME_BRIDGE_CALLER_REJECTED")
        return when (method) {
            METHOD_PING -> result(true, null).apply {
                putBoolean("isDefault", ImeController.isDefaultIme(ctx))
                putBoolean("scriptMode", ImeController.isScriptMode())
                putLong("updatedAt", ImeController.scriptModeUpdatedAt)
            }
            METHOD_IS_SCRIPT_MODE -> result(true, null).apply {
                putBoolean("scriptMode", ImeController.isScriptMode())
                putLong("updatedAt", ImeController.scriptModeUpdatedAt)
            }
            METHOD_SET_SCRIPT_MODE -> {
                val enabled = extras?.getBoolean("enabled") ?: false
                if (enabled && !ImeController.isDefaultIme(ctx)) {
                    result(false, "IME_NOT_DEFAULT: 本包输入法不是当前默认输入法")
                } else {
                    // Disabling is always allowed (restore path clears
                    // persisted state even when not default).
                    result(
                        ImeController.setScriptModeLocal(ctx, enabled),
                        ImeController.getErrorMsg(),
                    )
                }
            }
            METHOD_INPUT_TEXT, METHOD_PRESS_ENTER, METHOD_PRESS_DELETE,
            METHOD_PRESS_KEY, METHOD_CLEAR_TEXT -> {
                if (!ImeController.isDefaultIme(ctx)) {
                    result(false, "IME_NOT_DEFAULT: 本包输入法不是当前默认输入法")
                } else {
                    // Local execution on the service target; bridging
                    // from here would recurse into this same provider.
                    val ok = runOnMain { ImeController.executeLocal(ctx, method, extras) }
                    result(ok, ImeController.getErrorMsg())
                }
            }
            else -> result(false, "IME_BRIDGE_UNKNOWN_METHOD: $method")
        }
    }

    private fun callerIsAutoJs(): Boolean {
        val ctx = context ?: return false
        val packages = ctx.packageManager.getPackagesForUid(Binder.getCallingUid())
            ?: return false
        return packages.any { pkg ->
            pkg == ctx.packageName || runCatching {
                ctx.packageManager.getServiceInfo(
                    ComponentName(pkg, ImeController.SERVICE_CLASS), 0,
                )
            }.isSuccess
        }
    }

    private fun runOnMain(action: () -> Boolean): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return action()
        var ok = false
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            ok = runCatching { action() }.getOrDefault(false)
            latch.countDown()
        }
        latch.await(3, TimeUnit.SECONDS)
        return ok
    }

    private fun result(ok: Boolean, error: String?): Bundle = Bundle().apply {
        putBoolean("ok", ok)
        if (error != null) putString("error", error)
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY_SUFFIX = ".imebridge"
        const val METHOD_PING = "ping"
        const val METHOD_IS_SCRIPT_MODE = "isScriptMode"
        const val METHOD_SET_SCRIPT_MODE = "setScriptMode"
        const val METHOD_INPUT_TEXT = "inputText"
        const val METHOD_PRESS_ENTER = "pressEnter"
        const val METHOD_PRESS_DELETE = "pressDelete"
        const val METHOD_PRESS_KEY = "pressKey"
        const val METHOD_CLEAR_TEXT = "clearText"
    }
}
