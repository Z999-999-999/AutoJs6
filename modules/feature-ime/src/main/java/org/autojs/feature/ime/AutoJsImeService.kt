package org.autojs.feature.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import com.osfans.trime.TrimeApplication
import com.osfans.trime.ime.core.TrimeInputMethodService

/**
 * Built-in dual-mode IME: normal mode is vendored Trime (Rime, 26-key +
 * T9, tongwenfeng theme preset); script mode shows no keyboard and
 * scripts inject via [ImeController]. Single APK, no external IME.
 */
class AutoJsImeService : TrimeInputMethodService(), ImeInputTarget {
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun attachBaseContext(base: Context) {
        TrimeApplication.init(base)
        super.attachBaseContext(base)
    }

    override fun onCreate() {
        TrimeApplication.init(this)
        super.onCreate()
        setScriptMode(ImeController.scriptMode)
        ImeController.registerTarget(this)
    }

    override fun onDestroy() {
        ImeController.registerTarget(null)
        super.onDestroy()
    }

    override fun onScriptModeChanged(scriptMode: Boolean) {
        // Scripts call ime.setScriptMode from the script thread; all
        // View/window operations must run on the main thread.
        mainHandler.post {
            setScriptMode(scriptMode)
            if (scriptMode) requestHideSelf(0)
        }
    }

    override fun commitTextDirect(text: String): Boolean =
        currentInputConnection?.commitText(text, 1) == true

    override fun pressEnter(): Boolean {
        val ic = currentInputConnection ?: return false
        if (ic.performEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)) return true
        return sendKey(KeyEvent.KEYCODE_ENTER)
    }

    override fun pressDelete(): Boolean = sendKey(KeyEvent.KEYCODE_DEL)

    override fun pressKey(keyCode: Int): Boolean = sendKey(keyCode)

    override fun clearText(): Boolean {
        val ic = currentInputConnection ?: return false
        val before = ic.getTextBeforeCursor(100000, 0)?.length ?: 0
        val after = ic.getTextAfterCursor(100000, 0)?.length ?: 0
        return ic.deleteSurroundingText(before, after)
    }

    override fun hasInputConnection(): Boolean = currentInputConnection != null

    private fun sendKey(keyCode: Int): Boolean {
        val ic = currentInputConnection ?: return false
        val now = android.os.SystemClock.uptimeMillis()
        val down = ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        val up = ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        return down && up
    }

}
