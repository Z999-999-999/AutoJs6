package com.yuyan.imemodule.view

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.yuyan.imemodule.R
import com.yuyan.imemodule.data.theme.Theme
import com.yuyan.imemodule.manager.PrivacyManager
import com.yuyan.imemodule.view.widget.ImeEditText
import com.yuyan.inputmethod.PhraseStore
import com.yuyan.inputmethod.core.Rime
import splitties.dimensions.dp
import java.text.BreakIterator

/**
 * 常用语编辑条，布局与 iOS 对齐。
 */
class EditPhrasesView(context: Context) : LinearLayout(context) {

    enum class SaveResult { SAVED, EMPTY_CONTENT, EMPTY_CODE, INCOGNITO, FAILED }

    var onCancel: (() -> Unit)? = null
    var onSave: (() -> Unit)? = null
    /** true = 快捷码框获得焦点，false = 内容框获得焦点 */
    var onFieldFocused: ((Boolean) -> Unit)? = null

    private val mTvTitle: TextView
    private val mTvCancel: TextView
    private val mTvSave: TextView
    private val mEtPhrases: ImeEditText
    private val mEtPhrasesQuickCode: ImeEditText

    private var originContent = ""
    private var codeEditedByUser = false
    private var suppressingCodeTracking = false

    init {
        orientation = VERTICAL
        setPadding(dp(12), dp(12), dp(12), dp(20))

        mTvTitle = TextView(context).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setText(R.string.add_phrases_title)
        }
        mTvCancel = TextView(context).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER
            textSize = 15f
            setText(R.string.cancel)
            setPadding(dp(8), 0, dp(8), 0)
            isClickable = true
            setOnClickListener { onCancel?.invoke() }
        }
        mTvSave = TextView(context).apply {
            includeFontPadding = false
            gravity = Gravity.CENTER
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setText(R.string.save)
            setPadding(dp(8), 0, dp(8), 0)
            isClickable = true
            setOnClickListener { onSave?.invoke() }
        }
        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(mTvTitle, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(mTvCancel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
            addView(mTvSave, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT).apply {
                marginEnd = -dp(8)
            })
        }
        addView(titleRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(28)))

        val newlineFilter = InputFilter { source, start, end, _, _, _ ->
            if (source.isEmpty()) return@InputFilter null
            val builder = StringBuilder(end - start)
            for (i in start until end) {
                val c = source[i]
                if (c != '\n' && c != '\r') builder.append(c)
            }
            val filtered = builder.toString()
            if (filtered.length == end - start) null else filtered
        }
        val letterFilter = InputFilter { source, start, end, _, _, _ ->
            val builder = StringBuilder(end - start)
            for (i in start until end) {
                val lower = source[i].lowercaseChar()
                if (lower in 'a'..'z') builder.append(lower)
            }
            val filtered = builder.toString()
            val original = source.subSequence(start, end).toString()
            if (filtered == original) null else filtered
        }

        mEtPhrasesQuickCode = ImeEditText(context).apply {
            setSingleLine(true)
            setHorizontallyScrolling(true)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            textSize = 14f
            includeFontPadding = false
            setPadding(dp(8), 0, dp(8), 0)
            setHint(R.string.add_phrases_input_tips)
            isCursorVisible = true
            isFocusable = true
            isFocusableInTouchMode = true
            filters = arrayOf<InputFilter>(letterFilter, InputFilter.LengthFilter(MAX_CODE_LENGTH))
        }
        mEtPhrases = ImeEditText(context).apply {
            setSingleLine(true)
            setHorizontallyScrolling(true)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            textSize = 14f
            includeFontPadding = false
            setPadding(dp(8), 0, dp(8), 0)
            setHint(R.string.add_phrases_input_hint)
            isCursorVisible = true
            isFocusable = true
            isFocusableInTouchMode = true
            filters = arrayOf(newlineFilter, InputFilter.LengthFilter(MAX_CONTENT_LENGTH))
        }
        val fieldRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(mEtPhrasesQuickCode, LayoutParams(dp(96), dp(40)))
            addView(mEtPhrases, LayoutParams(0, dp(40), 1f).apply { marginStart = dp(8) })
        }
        addView(fieldRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(8) })

        mEtPhrases.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(editable: Editable) {
                if (suppressingCodeTracking || codeEditedByUser) return
                val derived = Rime.derivePhraseCode(editable.toString())
                suppressingCodeTracking = true
                mEtPhrasesQuickCode.setText(derived)
                mEtPhrasesQuickCode.setSelection(derived.length)
                suppressingCodeTracking = false
                scrollCodeToEnd()
            }
        })
        mEtPhrasesQuickCode.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(editable: Editable) {
                if (!suppressingCodeTracking) codeEditedByUser = true
            }
        })
        mEtPhrases.setOnFocusChangeListener { _, hasFocus ->
            updateFieldBorders()
            if (hasFocus) onFieldFocused?.invoke(false)
        }
        mEtPhrasesQuickCode.setOnFocusChangeListener { _, hasFocus ->
            updateFieldBorders()
            if (hasFocus) onFieldFocused?.invoke(true)
        }
        updateTheme(com.yuyan.imemodule.data.theme.ThemeManager.activeTheme)
    }

    /** 填充编辑内容；null 表示新增，此时快捷码随内容自动派生。 */
    fun prepare(entry: PhraseStore.Entry?) {
        suppressingCodeTracking = true
        if (entry != null) {
            originContent = entry.content
            codeEditedByUser = true
            mTvTitle.setText(R.string.edit_phrases_title)
            mEtPhrases.setText(entry.content)
            mEtPhrases.setSelection(entry.content.length)
            mEtPhrasesQuickCode.setText(entry.qwerty)
            mEtPhrasesQuickCode.setSelection(entry.qwerty.length)
        } else {
            originContent = ""
            codeEditedByUser = false
            mTvTitle.setText(R.string.add_phrases_title)
            mEtPhrases.setText("")
            mEtPhrasesQuickCode.setText("")
        }
        suppressingCodeTracking = false
        updateFieldBorders()
        scrollCodeToEnd()
    }

    fun submit(): SaveResult {
        val content = mEtPhrases.text?.toString()?.trim().orEmpty()
        if (content.isEmpty()) return SaveResult.EMPTY_CONTENT
        val code = mEtPhrasesQuickCode.text?.toString()?.trim().orEmpty()
        if (code.isEmpty()) return SaveResult.EMPTY_CODE
        if (PrivacyManager.isIncognito()) return SaveResult.INCOGNITO
        if (!PhraseStore.add(listOf(code), content)) return SaveResult.FAILED
        // 引擎按内容定位条目：内容改了就先写入新条目，再删掉旧的
        if (originContent.isNotEmpty() && content != originContent) {
            PhraseStore.remove(originContent)
        }
        return SaveResult.SAVED
    }

    fun requestEditorFocus() {
        mEtPhrases.requestFocus()
        mEtPhrases.setSelection(mEtPhrases.text?.length ?: 0)
    }

    fun clearEditorFocus() {
        if (mEtPhrases.isFocused) mEtPhrases.clearFocus()
        if (mEtPhrasesQuickCode.isFocused) mEtPhrasesQuickCode.clearFocus()
    }

    fun isCodeFieldFocused(): Boolean = mEtPhrasesQuickCode.isFocused

    fun clearPhrasesContent() {
        suppressingCodeTracking = true
        mEtPhrases.setText("")
        mEtPhrasesQuickCode.setText("")
        suppressingCodeTracking = false
        updateFieldBorders()
    }

    private val focusedEditor: ImeEditText
        get() = if (mEtPhrasesQuickCode.isFocused) mEtPhrasesQuickCode else mEtPhrases

    // 快捷码框窄，超长时露出最近的尾部（对齐 iOS 的截头显示）
    private fun scrollCodeToEnd() {
        if (mEtPhrasesQuickCode.isFocused) return
        mEtPhrasesQuickCode.post {
            val layout = mEtPhrasesQuickCode.layout ?: return@post
            if (layout.lineCount == 0) return@post
            val viewWidth = mEtPhrasesQuickCode.width - mEtPhrasesQuickCode.paddingLeft - mEtPhrasesQuickCode.paddingRight
            val scroll = (layout.getLineWidth(0).toInt() - viewWidth).coerceAtLeast(0)
            mEtPhrasesQuickCode.scrollTo(scroll, 0)
        }
    }

    fun commitText(text: String) {
        val editor = focusedEditor
        val length = editor.text?.length ?: 0
        if (editor.selectionStart < 0 || editor.selectionEnd < 0) editor.setSelection(length)
        editor.commitText(text)
    }

    fun deleteBackward() {
        deleteBackward(1)
    }

    fun deleteBackward(count: Int) {
        val editor = focusedEditor
        val editable = editor.text ?: return
        val selStart = editor.selectionStart
        val selEnd = editor.selectionEnd
        if (selStart < 0 || selEnd < 0) return
        val from = minOf(selStart, selEnd)
        val to = maxOf(selStart, selEnd)
        if (from != to) {
            editable.delete(from, to)
            editor.setSelection(from)
            return
        }
        if (count <= 0) return
        var start = to
        // 按合成字符回退，避免把 emoji 等拆成半个
        val boundary = BreakIterator.getCharacterInstance()
        boundary.setText(editable.toString())
        for (i in 0 until count) {
            val prev = boundary.preceding(start)
            if (prev == BreakIterator.DONE || prev < 0) break
            start = prev
        }
        if (start < to) {
            editable.delete(start, to)
            editor.setSelection(start)
        }
    }

    fun moveCursor(delta: Int) {
        val editor = focusedEditor
        val length = editor.text?.length ?: 0
        val start = editor.selectionStart
        if (start < 0) {
            editor.setSelection(length)
            return
        }
        editor.setSelection((start + delta).coerceIn(0, length))
    }

    fun insertKeyChar(keyCode: Int) {
        val unicodeChar = KeyEvent(KeyEvent.ACTION_DOWN, keyCode).unicodeChar.toChar()
        if (unicodeChar != Character.MIN_VALUE) commitText(unicodeChar.toString())
    }

    fun updateTheme(theme: Theme) {
        val textColor = theme.keyTextColor
        setBackgroundColor(theme.barColor)
        mTvTitle.setTextColor(textColor)
        mTvCancel.setTextColor(ContextCompat.getColor(context, R.color.phrase_editor_cancel))
        mTvSave.setTextColor(ContextCompat.getColor(context, R.color.phrase_editor_accent))
        val placeholderColor = ContextCompat.getColor(context, R.color.phrase_editor_placeholder)
        val accentColor = ContextCompat.getColor(context, R.color.phrase_editor_accent)
        for (edit in listOf(mEtPhrases, mEtPhrasesQuickCode)) {
            edit.setTextColor(textColor)
            edit.setHintTextColor(placeholderColor)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                edit.textCursorDrawable = GradientDrawable().apply {
                    setColor(accentColor)
                    setSize(dp(2), dp(20))
                }
            }
        }
        updateFieldBorders()
    }

    private fun updateFieldBorders() {
        val accent = ContextCompat.getColor(context, R.color.phrase_editor_accent)
        val border = ContextCompat.getColor(context, R.color.phrase_editor_border)
        mEtPhrasesQuickCode.background = fieldBackground(if (mEtPhrasesQuickCode.isFocused) accent else border)
        mEtPhrases.background = fieldBackground(if (mEtPhrases.isFocused) accent else border)
    }

    private fun fieldBackground(strokeColor: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(6f)
        setColor(Color.TRANSPARENT)
        setStroke(dp(1), strokeColor)
    }

    private companion object {
        const val MAX_CONTENT_LENGTH = 300
        const val MAX_CODE_LENGTH = 30
    }
}
