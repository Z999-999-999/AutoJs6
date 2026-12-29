package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.yuyan.imemodule.R
import com.yuyan.imemodule.data.theme.ThemeManager
import com.yuyan.imemodule.keyboard.doubleAbcMnemonicPreset
import com.yuyan.imemodule.keyboard.doubleFlyMnemonicPreset
import com.yuyan.imemodule.keyboard.doubleMSMnemonicPreset
import com.yuyan.imemodule.keyboard.doubleNaturalMnemonicPreset
import com.yuyan.imemodule.keyboard.doubleSogouMnemonicPreset
import com.yuyan.imemodule.keyboard.doubleZiguangMnemonicPreset
import com.yuyan.imemodule.prefs.behavior.DoublePinyinSchemaMode
import kotlin.math.max

class DoublePinyinPreviewView(context: Context) : AnimatedPreviewView(context) {

    var schemaMode = DoublePinyinSchemaMode.flypy
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var showMnemonic = true
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var showFullPinyin = false
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }

    override val cycleDurationMs: Long = 4600L

    override fun idleTimeMs(): Long = 2300L

    private val accent = context.getColor(R.color.settings_accent)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val cardColor = context.getColor(R.color.settings_card)
    private val labelColor = context.getColor(R.color.settings_label)
    private val titleColor = context.getColor(R.color.settings_title)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val keyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT
    }
    private val mnemonicPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val candidatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val selectedCandidatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        color = android.graphics.Color.WHITE
    }
    private val composingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val modePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(198f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        val theme = ThemeManager.activeTheme
        val padding = dp(12f)
        rect.set(0f, 0f, width, height)
        bgPaint.color = fieldColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)

        val keyCodes = keysForSchema(schemaMode)
        val firstCode = keyCodes[0]
        val secondCode = keyCodes[1]
        val firstLetter = letterOf(firstCode)
        val secondLetter = letterOf(secondCode)
        val keyString = "${firstLetter.lowercase()}${secondLetter.lowercase()}"

        val composingTop = padding
        val composingBottom = composingTop + dp(22f)
        val candidateAt = 1620L
        if (elapsed >= candidateAt) {
            composingPaint.color = accent
            composingPaint.textSize = 13f * scaledDensity
            val composing = if (showFullPinyin) FULL_PINYIN else keyString
            val composingBaseline = baselineForCenter(composingPaint, (composingTop + composingBottom) / 2f)
            canvas.drawText(composing, padding + dp(2f), composingBaseline, composingPaint)
            modePaint.color = labelColor
            modePaint.textSize = 10f * scaledDensity
            val modeLabel = context.getString(
                if (showFullPinyin) R.string.preview_double_full_pinyin else R.string.preview_double_key_letters
            )
            drawFittedText(
                canvas,
                modeLabel,
                width - padding - dp(2f),
                baselineForCenter(modePaint, (composingTop + composingBottom) / 2f),
                (width - padding * 2f) * 0.5f,
                modePaint
            )
        }

        val barTop = composingBottom + dp(6f)
        val barBottom = barTop + dp(30f)
        val keysTop = barBottom + dp(6f)
        val keyHeight = dp(28f)
        val keyGap = dp(3f)
        val rowGap = dp(3f)
        val keyboardWidth = width - padding * 2f
        val rows = KEY_ROWS
        val maxColumns = 10
        val keyWidth = (keyboardWidth - keyGap * (maxColumns - 1)) / maxColumns
        val mnemonicMap = mnemonicFor(schemaMode)

        rect.set(padding, barTop, width - padding, barBottom)
        barPaint.color = theme.barColor
        canvas.drawRoundRect(rect, dp(8f), dp(8f), barPaint)

        val selectAt = 2080L
        candidatePaint.textSize = 15f * scaledDensity
        selectedCandidatePaint.textSize = 15f * scaledDensity
        val candidateBaseline = baselineForCenter(candidatePaint, (barTop + barBottom) / 2f)
        val candidates = listOf("双", "爽", "霜", "双十一")
        if (elapsed >= candidateAt) {
            val appear = progress(elapsed, candidateAt, 160L)
            val selectProgress = progress(elapsed, selectAt, 180L)
            var x = padding + dp(12f)
            val rightLimit = width - padding - dp(10f)
            for ((index, word) in candidates.withIndex()) {
                val selected = index == 0 && selectProgress > 0f
                val paint = if (selected) selectedCandidatePaint else candidatePaint
                val textWidth = paint.measureText(word)
                if (x + textWidth > rightLimit && index > 0) break
                if (selected) {
                    highlightPaint.alpha = (selectProgress * 235f).toInt()
                    val padH = dp(8f)
                    rect.set(
                        x - padH,
                        barTop + dp(4f),
                        minOf(x + textWidth + padH, rightLimit + padH),
                        barBottom - dp(4f)
                    )
                    canvas.drawRoundRect(rect, dp(6f), dp(6f), highlightPaint)
                    canvas.drawText(word, x, candidateBaseline, selectedCandidatePaint)
                } else {
                    candidatePaint.color = theme.keyTextColor
                    candidatePaint.alpha = if (index == 0) 255 else (appear * 255f).toInt().coerceIn(0, 255)
                    canvas.drawText(word, x, candidateBaseline, candidatePaint)
                }
                x += textWidth + dp(16f)
            }
        }

        val firstPress = if (elapsed in 260L..900L) progressInOut(elapsed, 260L, 900L) else 0f
        val secondPress = if (elapsed in 920L..1560L) progressInOut(elapsed, 920L, 1560L) else 0f

        keyTextPaint.textSize = 11.5f * scaledDensity
        mnemonicPaint.textSize = 6.2f * scaledDensity

        rows.forEachIndexed { rowIndex, rowCodes ->
            val rowWidth = keyWidth * rowCodes.size + keyGap * (rowCodes.size - 1)
            val rowLeft = padding + (keyboardWidth - rowWidth) / 2f
            val top = keysTop + rowIndex * (keyHeight + rowGap)
            rowCodes.forEachIndexed { colIndex, code ->
                val left = rowLeft + colIndex * (keyWidth + keyGap)
                val pressed = when (code) {
                    firstCode -> firstPress > 0f
                    secondCode -> secondPress > 0f
                    else -> false
                }
                val scale = 1f + when (code) {
                    firstCode -> 0.12f * firstPress
                    secondCode -> 0.12f * secondPress
                    else -> 0f
                }
                val cx = left + keyWidth / 2f
                val cy = top + keyHeight / 2f
                val halfW = keyWidth / 2f * scale
                val halfH = keyHeight / 2f * scale
                rect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                keyPaint.color = if (pressed) accent else cardColor
                canvas.drawRoundRect(rect, dp(4f), dp(4f), if (pressed) keyPressedPaint else keyPaint)

                keyTextPaint.color = if (pressed) android.graphics.Color.WHITE else titleColor
                val letter = letterOf(code)
                val mnemonicTokens = mnemonicMap[code]?.split(" ")?.filter { it.isNotBlank() } ?: emptyList()
                val hasMnemonic = showMnemonic && mnemonicTokens.isNotEmpty()
                val letterBaseline = if (hasMnemonic) {
                    top + keyHeight * 0.40f
                } else {
                    baselineForCenter(keyTextPaint, cy)
                }
                canvas.drawText(letter, cx, letterBaseline, keyTextPaint)
                if (hasMnemonic) {
                    mnemonicPaint.color = if (pressed) android.graphics.Color.WHITE else labelColor
                    mnemonicPaint.alpha = if (pressed) 235 else 255
                    val lineHeight = dp(6.8f)
                    val tokenCount = minOf(mnemonicTokens.size, 2)
                    val startBaseline = top + keyHeight * 0.40f + lineHeight
                    for (tokenIndex in 0 until tokenCount) {
                        drawFittedText(
                            canvas,
                            mnemonicTokens[tokenIndex],
                            cx,
                            startBaseline + tokenIndex * lineHeight,
                            keyWidth - dp(2f),
                            mnemonicPaint
                        )
                    }
                    mnemonicPaint.alpha = 255
                }
            }
        }

        captionPaint.color = labelColor
        captionPaint.textSize = max(10.5f * scaledDensity, dp(10f))
        val captionBaseline = height - padding - dp(1f)
        val caption = when {
            elapsed < 260L -> context.getString(R.string.preview_double_typing, FULL_PINYIN)
            elapsed < 920L -> context.getString(R.string.preview_double_first_key, firstLetter, "sh")
            elapsed < 1560L -> context.getString(R.string.preview_double_second_key, secondLetter, "uang")
            showFullPinyin -> context.getString(R.string.preview_double_full_hint, FULL_PINYIN)
            else -> context.getString(R.string.preview_double_key_hint, keyString)
        }
        drawFittedText(canvas, caption, padding, captionBaseline, width - padding * 2f, captionPaint)
    }

    private fun keysForSchema(schema: DoublePinyinSchemaMode): List<Int> {
        val mnemonicMap = mnemonicFor(schema)
        val shKey = findKey(mnemonicMap, "sh") ?: 49
        val uangKey = findKey(mnemonicMap, "uang") ?: 40
        return listOf(shKey, uangKey)
    }

    private fun findKey(mnemonicMap: Map<Int, String>, token: String): Int? {
        for ((code, mnemonic) in mnemonicMap) {
            if (mnemonic.split(" ").any { it.equals(token, ignoreCase = true) }) {
                return code
            }
        }
        return null
    }

    private fun mnemonicFor(schema: DoublePinyinSchemaMode): Map<Int, String> = when (schema) {
        DoublePinyinSchemaMode.flypy -> doubleFlyMnemonicPreset
        DoublePinyinSchemaMode.natural -> doubleNaturalMnemonicPreset
        DoublePinyinSchemaMode.abc -> doubleAbcMnemonicPreset
        DoublePinyinSchemaMode.ziguang -> doubleZiguangMnemonicPreset
        DoublePinyinSchemaMode.mspy -> doubleMSMnemonicPreset
        DoublePinyinSchemaMode.sogou -> doubleSogouMnemonicPreset
    }

    private fun letterOf(code: Int): String = ('A' + (code - 29)).toString()

    private fun progressInOut(elapsed: Long, start: Long, end: Long): Float {
        if (elapsed <= start || elapsed >= end) return 0f
        val mid = (start + end) / 2f
        return if (elapsed <= mid) {
            ((elapsed - start) / (mid - start)).coerceIn(0f, 1f)
        } else {
            (1f - (elapsed - mid) / (end - mid)).coerceIn(0f, 1f)
        }
    }

    private fun progress(elapsed: Long, start: Long, duration: Long): Float =
        ((elapsed - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    private companion object {
        const val FULL_PINYIN = "shuang"
        val KEY_ROWS: List<List<Int>> = listOf(
            listOf(45, 51, 33, 46, 48, 53, 49, 37, 43, 44),
            listOf(29, 47, 32, 34, 35, 36, 38, 39, 40),
            listOf(54, 52, 31, 50, 30, 42, 41)
        )
    }
}
