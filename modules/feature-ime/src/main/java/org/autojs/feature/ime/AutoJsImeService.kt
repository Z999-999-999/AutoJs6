package org.autojs.feature.ime

import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import java.util.concurrent.Executors

/**
 * Built-in dual-mode input method.
 *
 * Normal mode: simple pinyin keyboard ([KeyboardView] + [PinyinEngine])
 * for everyday typing. Script mode ([ImeController.scriptMode]): the
 * input view is a 1px empty view and [onEvaluateInputViewShown] returns
 * false, so tapping an input field pops up nothing and never covers the
 * screen; scripts inject text through [ImeController] (commitText /
 * editor action / key events) on the same InputConnection.
 *
 * Mode switching needs no system-settings round trip: service and
 * scripts share the process-wide [ImeController] singleton. The user
 * enables this IME and sets it as default once; scripts then toggle
 * script mode on/off and script stop restores normal mode.
 */
class AutoJsImeService : InputMethodService(), ImeInputTarget, KeyboardView.Listener {

    private var keyboardView: KeyboardView? = null
    private var engine: PinyinEngine? = null
    private val composing = StringBuilder()
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        ImeController.registerTarget(this)
        // Load the dictionary off the main thread; typing before it is
        // ready simply shows no candidates for a moment.
        Executors.newSingleThreadExecutor().execute {
            val loaded = runCatching {
                assets.open(DICT_ASSET).use { PinyinEngine.load(it) }
            }.getOrNull()
            mainHandler.post {
                engine = loaded
                refreshCandidates()
            }
        }
    }

    override fun onDestroy() {
        ImeController.registerTarget(null)
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        if (ImeController.scriptMode) {
            // Script mode: no keyboard, no popup, nothing covering the UI.
            return View(this).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(1, 1)
            }
        }
        return keyboard().also { refreshCandidates() }
    }

    override fun onEvaluateInputViewShown(): Boolean =
        !ImeController.scriptMode && super.onEvaluateInputViewShown()

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        composing.clear()
        refreshCandidates()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        composing.clear()
        super.onFinishInputView(finishingInput)
    }

    override fun onScriptModeChanged(scriptMode: Boolean) {
        mainHandler.post {
            composing.clear()
            if (scriptMode) {
                requestHideSelf(0)
            }
            // Rebuild the input view so the next field tap uses the new
            // mode; setInputView also swaps a currently shown keyboard.
            runCatching { setInputView(onCreateInputView()) }
            if (!scriptMode) {
                runCatching { requestShowSelf(0) }
            }
        }
    }

    private fun keyboard(): KeyboardView =
        keyboardView ?: KeyboardView(this).also {
            it.listener = this
            keyboardView = it
        }

    // ---- normal-mode typing ------------------------------------------------

    override fun onKeyText(text: String, pinyin: Boolean) {
        val ic = currentInputConnection ?: return
        if (pinyin && text.length == 1 && text[0] in 'a'..'z') {
            composing.append(text)
            ic.setComposingText(composing.toString(), 1)
            refreshCandidates()
        } else {
            commitComposingAsIs()
            ic.commitText(text, 1)
        }
    }

    override fun onCandidate(word: String) {
        val ic = currentInputConnection ?: return
        composing.clear()
        ic.commitText(word, 1)
        refreshCandidates()
    }

    override fun onDelete() {
        val ic = currentInputConnection ?: return
        if (composing.isNotEmpty()) {
            composing.deleteCharAt(composing.length - 1)
            if (composing.isEmpty()) {
                ic.finishComposingText()
            } else {
                ic.setComposingText(composing.toString(), 1)
            }
            refreshCandidates()
        } else {
            sendKey(KeyEvent.KEYCODE_DEL)
        }
    }

    override fun onSpace() {
        val candidates = currentCandidates()
        if (composing.isNotEmpty() && candidates.isNotEmpty()) {
            onCandidate(candidates.first())
        } else {
            commitComposingAsIs()
            currentInputConnection?.commitText(" ", 1)
        }
    }

    override fun onEnter() {
        commitComposingAsIs()
        pressEnter()
    }

    private fun commitComposingAsIs() {
        if (composing.isEmpty()) return
        val ic = currentInputConnection ?: return
        ic.commitText(composing.toString(), 1)
        composing.clear()
        refreshCandidates()
    }

    private fun currentCandidates(): List<String> =
        if (composing.isEmpty()) {
            emptyList()
        } else {
            engine?.candidates(composing.toString()) ?: emptyList()
        }

    private fun refreshCandidates() {
        keyboardView?.let { view ->
            view.setComposing(composing.toString())
            view.setCandidates(currentCandidates())
        }
    }

    // ---- ImeInputTarget (script operations) --------------------------------

    override fun hasInputConnection(): Boolean = currentInputConnection != null

    override fun commitText(text: String): Boolean {
        val ic = currentInputConnection ?: return false
        composing.clear()
        ic.finishComposingText()
        return ic.commitText(text, 1)
    }

    override fun pressEnter(): Boolean {
        val ic = currentInputConnection ?: return false
        val action = currentInputEditorInfo?.imeOptions
            ?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
        // Prefer the editor action （发送/搜索/完成...); fall back to a
        // raw ENTER key event for plain multi-line fields.
        if (action != EditorInfo.IME_ACTION_NONE &&
            action != EditorInfo.IME_ACTION_UNSPECIFIED
        ) {
            if (ic.performEditorAction(action)) return true
        }
        return sendKey(KeyEvent.KEYCODE_ENTER)
    }

    override fun pressDelete(): Boolean {
        if (currentInputConnection == null) return false
        return sendKey(KeyEvent.KEYCODE_DEL)
    }

    override fun pressKey(keyCode: Int): Boolean {
        if (currentInputConnection == null) return false
        return sendKey(keyCode)
    }

    override fun clearText(): Boolean {
        val ic = currentInputConnection ?: return false
        composing.clear()
        ic.finishComposingText()
        // Delete generously in both directions; editors clamp to the
        // actual text length.
        val before = ic.deleteSurroundingText(CLEAR_LENGTH, 0)
        val after = ic.deleteSurroundingText(0, CLEAR_LENGTH)
        return before || after
    }

    private fun sendKey(keyCode: Int): Boolean {
        val ic = currentInputConnection ?: return false
        val now = android.os.SystemClock.uptimeMillis()
        val down = ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        val up = ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        return down && up
    }

    companion object {
        private const val DICT_ASSET = "pinyin_dict.txt"
        private const val CLEAR_LENGTH = 100_000
    }
}
