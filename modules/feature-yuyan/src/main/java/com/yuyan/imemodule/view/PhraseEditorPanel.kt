package com.yuyan.imemodule.view

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.view.doOnLayout
import com.yuyan.imemodule.R
import com.yuyan.imemodule.data.theme.Theme
import com.yuyan.imemodule.data.theme.ThemeManager
import com.yuyan.imemodule.keyboard.KeyboardManager
import com.yuyan.imemodule.keyboard.target.PhraseEditTarget
import com.yuyan.imemodule.keyboard.target.TextTarget
import com.yuyan.imemodule.manager.InputModeSwitcher
import com.yuyan.imemodule.manager.PrivacyManager
import com.yuyan.imemodule.prefs.AppPrefs.Companion.getInstance
import com.yuyan.inputmethod.PhraseStore
import splitties.dimensions.dp

/**
 * 常用语编辑器面板：编辑条的挂载与显隐、会话生命周期、模式快照与键盘切换、校验提示。
 */
class PhraseEditorPanel(
    private val container: RelativeLayout,
    private val anchor: View,
    private val host: Host
) {
    interface Host {
        fun resetInputState()
        fun refreshKeyboard()
        fun returnToPhrasesList()
    }

    var isShowing = false
        private set

    private var editView: EditPhrasesView? = null
    private var editTarget: PhraseEditTarget? = null
    private var modeBeforeEdit: Int? = null
    private var tipView: TextView? = null
    private var tipTimeout: Runnable? = null

    val visibleView: EditPhrasesView?
        get() = editView?.takeIf { isShowing }

    val target: TextTarget?
        get() = editTarget?.takeIf { isShowing }

    /** 无痕档拦截新增/修改（已有常用语仍可在列表查看使用），否则进入编辑并填充内容。 */
    fun open(entry: PhraseStore.Entry?) {
        if (PrivacyManager.isIncognito()) {
            showTip(container.context.getString(R.string.add_phrases_incognito))
            return
        }
        InputModeSwitcher.isPhrasesEditing = true
        modeBeforeEdit = InputModeSwitcher.currentInputMode
        host.resetInputState()
        // 内容框使用用户配置的中文键盘
        val contentMode = getInstance().internal.inputMethodPinyinMode.getValue()
        if (InputModeSwitcher.currentInputMode != contentMode) {
            InputModeSwitcher.saveInputMode(contentMode)
        }
        val view = show(entry)
        host.refreshKeyboard()
        switchFieldKeyboard(codeField = false)
        view.requestEditorFocus()
    }

    /** 取消编辑并回到常用语列表 */
    fun cancel() = exit(returnToPhrases = true)

    /** 关闭编辑器（窗口隐藏等场景，不回常用语列表） */
    fun close() = exit(returnToPhrases = false)

    /** 候选栏返回键：编辑中时取消并消费事件 */
    fun handleBack(): Boolean {
        if (!isShowing) return false
        cancel()
        return true
    }

    /** 编辑态按键：回车保存、快捷码框直写字母，其余交回宿主引擎 */
    fun handleKeyEvent(event: KeyEvent): Boolean {
        val view = visibleView ?: return false
        if (event.keyCode == KeyEvent.KEYCODE_ENTER) {
            save()
            return true
        }
        if (!view.isCodeFieldFocused()) return false
        when (event.keyCode) {
            KeyEvent.KEYCODE_DEL -> view.deleteBackward()
            KeyEvent.KEYCODE_DPAD_LEFT -> view.moveCursor(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> view.moveCursor(1)
            in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> {
                val letter = ('a'.code + (event.keyCode - KeyEvent.KEYCODE_A)).toChar().toString()
                view.commitText(letter)
            }
        }
        return true
    }

    /** 快捷码框聚焦时屏蔽语言 / 数字 / 符号等功能键 */
    fun isCodeFieldFocused(): Boolean = visibleView?.isCodeFieldFocused() == true

    private fun show(entry: PhraseStore.Entry?): EditPhrasesView {
        val view = ensureView()
        isShowing = true
        view.visibility = View.VISIBLE
        view.prepare(entry)
        return view
    }

    /** 隐藏编辑器并丢弃未保存内容 */
    private fun hide() {
        val view = editView ?: return
        isShowing = false
        view.clearEditorFocus()
        view.visibility = View.GONE
    }

    private fun save() {
        val view = visibleView ?: return
        when (view.submit()) {
            EditPhrasesView.SaveResult.SAVED -> exit(returnToPhrases = true)
            EditPhrasesView.SaveResult.EMPTY_CONTENT -> showTip(container.context.getString(R.string.add_phrases_empty_content))
            EditPhrasesView.SaveResult.EMPTY_CODE -> showTip(container.context.getString(R.string.add_phrases_empty_code))
            EditPhrasesView.SaveResult.INCOGNITO -> showTip(container.context.getString(R.string.add_phrases_incognito))
            EditPhrasesView.SaveResult.FAILED -> showTip(container.context.getString(R.string.add_phrases_save_failed))
        }
    }

    private fun exit(returnToPhrases: Boolean) {
        if (!isShowing) return
        clearTip()
        hide()
        InputModeSwitcher.isPhrasesEditing = false
        host.resetInputState()
        modeBeforeEdit?.let { InputModeSwitcher.restoreInputMode(it) }
        modeBeforeEdit = null
        host.refreshKeyboard()
        if (returnToPhrases) host.returnToPhrasesList()
    }

    // 快捷码用英文全键盘，内容用中文键盘；编码框按键由 handleKeyEvent 直接写入字母
    private fun switchFieldKeyboard(codeField: Boolean) {
        if (!isShowing) return
        host.resetInputState()
        if (codeField) {
            KeyboardManager.instance.switchKeyboard(InputModeSwitcher.MASK_SKB_LAYOUT_QWERTY_ABC)
        } else {
            val contentMode = getInstance().internal.inputMethodPinyinMode.getValue()
            if (InputModeSwitcher.currentInputMode != contentMode) InputModeSwitcher.saveInputMode(contentMode)
            KeyboardManager.instance.switchKeyboard(InputModeSwitcher.sanitizeInputMode(contentMode) and InputModeSwitcher.MASK_SKB_LAYOUT)
        }
    }

    private fun showTip(message: String) {
        clearTip()
        val context = container.context
        val target: View = visibleView
            ?: (KeyboardManager.instance.currentContainer as? View)
            ?: anchor
        val tip = TextView(context).apply {
            text = message
            setTextColor(Color.WHITE)
            textSize = 13f
            includeFontPadding = false
            gravity = Gravity.CENTER
            val hPad = dp(12)
            val vPad = dp(8)
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(6f)
                setColor(0xCC000000.toInt())
            }
        }
        container.addView(tip, RelativeLayout.LayoutParams(
            RelativeLayout.LayoutParams.WRAP_CONTENT,
            RelativeLayout.LayoutParams.WRAP_CONTENT
        ))
        tip.doOnLayout {
            if (tip.parent == null) return@doOnLayout
            val targetLocation = IntArray(2)
            target.getLocationInWindow(targetLocation)
            val rootLocation = IntArray(2)
            container.getLocationInWindow(rootLocation)
            tip.x = (targetLocation[0] - rootLocation[0]) + (target.width - tip.width) / 2f
            tip.y = (targetLocation[1] - rootLocation[1]) + (target.height - tip.height) / 2f
        }
        val timeout = Runnable {
            if (tip.parent != null) container.removeView(tip)
            if (tipView === tip) tipView = null
            tipTimeout = null
        }
        tipView = tip
        tipTimeout = timeout
        container.postDelayed(timeout, TIP_DURATION)
    }

    private fun clearTip() {
        tipTimeout?.let { container.removeCallbacks(it) }
        tipTimeout = null
        tipView?.let { if (it.parent != null) container.removeView(it) }
        tipView = null
    }

    /** 跟随键盘重排同步显隐 */
    fun syncVisibility() {
        editView?.visibility = if (isShowing) View.VISIBLE else View.GONE
    }

    fun updateTheme(theme: Theme) {
        editView?.updateTheme(theme)
    }

    private fun ensureView(): EditPhrasesView {
        editView?.let { return it }
        val view = EditPhrasesView(container.context).apply {
            visibility = View.GONE
            updateTheme(ThemeManager.activeTheme)
        }
        view.onCancel = { exit(returnToPhrases = true) }
        view.onSave = { save() }
        view.onFieldFocused = { codeField -> switchFieldKeyboard(codeField) }
        container.addView(view, RelativeLayout.LayoutParams(
            RelativeLayout.LayoutParams.MATCH_PARENT,
            RelativeLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            addRule(RelativeLayout.ABOVE, anchor.id)
            addRule(RelativeLayout.ALIGN_LEFT, anchor.id)
        })
        editView = view
        editTarget = PhraseEditTarget(view) { save() }
        return view
    }

    private companion object {
        const val TIP_DURATION = 1200L
    }
}
