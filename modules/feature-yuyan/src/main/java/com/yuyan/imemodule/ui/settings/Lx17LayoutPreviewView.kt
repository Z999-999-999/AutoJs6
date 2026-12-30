package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.KeyEvent
import com.yuyan.imemodule.R
import com.yuyan.imemodule.keyboard.KeyPreset
import kotlin.math.max

class Lx17LayoutPreviewView(context: Context) : AnimatedPreviewView(context) {

    var leftPrefix = false
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }

    override val cycleDurationMs: Long = 3600L

    override fun idleTimeMs(): Long = 1700L

    private val accent = context.getColor(R.color.settings_accent)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val cardColor = context.getColor(R.color.settings_card)
    private val labelColor = context.getColor(R.color.settings_label)
    private val titleColor = context.getColor(R.color.settings_title)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val prefixPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val keyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val prefixTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val rect = RectF()

    private val labels: List<String> by lazy {
        val codes = listOf(
            KeyEvent.KEYCODE_H, KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_Z,
            KeyEvent.KEYCODE_B, KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_M,
            KeyEvent.KEYCODE_L, KeyEvent.KEYCODE_D, KeyEvent.KEYCODE_Y,
            KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_J, KeyEvent.KEYCODE_N,
            KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_Q, KeyEvent.KEYCODE_G,
            KeyEvent.KEYCODE_F, KeyEvent.KEYCODE_T
        )
        codes.map { KeyPreset.lx17PYKeyPreset[it]?.firstOrNull() ?: "" }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(150f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        val padding = dp(12f)
        rect.set(0f, 0f, width, height)
        bgPaint.color = fieldColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)

        val innerWidth = width - padding * 2f
        val captionArea = dp(20f)
        val keyboardTop = padding
        val keyboardBottom = height - padding - captionArea
        val gap = dp(4f)
        val rowHeight = (keyboardBottom - keyboardTop - gap * 2f) / 3f

        val prefixAppear = if (leftPrefix) easeOut(progress(elapsed, 160L, 420L)) else 0f
        val prefixWidth = innerWidth * 0.1457f
        val prefixShift = -(1f - prefixAppear) * (prefixWidth + gap)
        val keysLeft = if (leftPrefix) padding + prefixWidth + gap else padding
        val keysAreaWidth = width - padding - keysLeft
        val cols = 6
        val keyGap = dp(3.5f)
        val keyWidth = (keysAreaWidth - keyGap * (cols - 1)) / cols

        if (leftPrefix && prefixAppear > 0f) {
            val left = padding + prefixShift
            rect.set(left, keyboardTop, left + prefixWidth, keyboardBottom)
            prefixPaint.alpha = (0.14f * prefixAppear * 255f).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, dp(7f), dp(7f), prefixPaint)
            prefixTextPaint.color = accent
            val centerX = left + prefixWidth / 2f
            val centerY = (keyboardTop + keyboardBottom) / 2f
            val combos = when {
                elapsed >= COMBO2_START -> listOf("hen", "pen", "pin")
                elapsed >= COMBO1_START -> listOf("h", "p")
                else -> emptyList()
            }
            if (combos.isEmpty()) {
                prefixTextPaint.alpha = (prefixAppear * 255f).toInt().coerceIn(0, 255)
                prefixTextPaint.textSize = 10f * scaledDensity
                val chars = listOf("拼", "音")
                val lineHeight = dp(14f)
                chars.forEachIndexed { index, char ->
                    val baseline = centerY + (index - (chars.size - 1) / 2f) * lineHeight +
                        (baselineForCenter(prefixTextPaint, 0f))
                    canvas.drawText(char, centerX, baseline, prefixTextPaint)
                }
            } else {
                val comboAlpha = progress(elapsed, if (elapsed >= COMBO2_START) COMBO2_START else COMBO1_START, COMBO_FADE)
                prefixTextPaint.alpha = (prefixAppear * comboAlpha * 255f).toInt().coerceIn(0, 255)
                prefixTextPaint.textSize = 9f * scaledDensity
                val rowStep = rowHeight + gap
                combos.forEachIndexed { index, combo ->
                    val baseline = baselineForCenter(prefixTextPaint, keyboardTop + index * rowStep + rowHeight / 2f)
                    drawFittedText(canvas, combo, centerX, baseline, prefixWidth - dp(6f), prefixTextPaint)
                }
            }
            prefixTextPaint.alpha = 255
        }

        keyTextPaint.textSize = 9.5f * scaledDensity
        var index = 0
        for (rowIndex in 0 until 3) {
            val count = if (rowIndex < 2) 6 else 5
            val top = keyboardTop + rowIndex * (rowHeight + gap)
            for (colIndex in 0 until count) {
                val left = keysLeft + colIndex * (keyWidth + keyGap)
                val pressed = (index == 0 && elapsed in KEY1_START..KEY1_END) ||
                    (index == 1 && elapsed in KEY2_START..KEY2_END)
                val scale = if (pressed) 0.94f else 1f
                val cx = left + keyWidth / 2f
                val cy = top + rowHeight / 2f
                val halfW = keyWidth / 2f * scale
                val halfH = rowHeight / 2f * scale
                rect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                keyPaint.color = cardColor
                canvas.drawRoundRect(rect, dp(5f), dp(5f), if (pressed) keyPressedPaint else keyPaint)
                keyTextPaint.color = if (pressed) android.graphics.Color.WHITE else titleColor
                val label = labels.getOrElse(index) { "" }
                drawFittedText(
                    canvas,
                    label,
                    cx,
                    baselineForCenter(keyTextPaint, cy),
                    keyWidth - dp(3f),
                    keyTextPaint
                )
                index++
            }
        }

        captionPaint.color = labelColor
        captionPaint.textSize = max(10.5f * scaledDensity, dp(10f))
        val captionBaseline = height - padding
        val caption = context.getString(
            if (leftPrefix) R.string.preview_lx17_prefix_on else R.string.preview_lx17_prefix_off
        )
        drawFittedText(canvas, caption, padding, captionBaseline, innerWidth, captionPaint)
    }

    private fun easeOut(value: Float): Float {
        val inv = 1f - value.coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }

    private fun progress(elapsed: Long, start: Long, duration: Long): Float =
        ((elapsed - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    private companion object {
        const val KEY1_START = 800L
        const val KEY1_END = 1120L
        const val KEY2_START = 1250L
        const val KEY2_END = 1570L
        const val COMBO1_START = 930L
        const val COMBO2_START = 1380L
        const val COMBO_FADE = 140L
    }
}
