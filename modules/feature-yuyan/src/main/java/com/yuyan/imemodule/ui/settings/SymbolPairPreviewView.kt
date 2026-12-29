package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.yuyan.imemodule.R
import kotlin.math.max

class SymbolPairPreviewView(context: Context) : AnimatedPreviewView(context) {

    var symbolPair = true
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }

    override val cycleDurationMs: Long = 3000L

    override fun idleTimeMs(): Long = 1800L

    private val accent = context.getColor(R.color.settings_accent)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val cardColor = context.getColor(R.color.settings_card)
    private val labelColor = context.getColor(R.color.settings_label)
    private val titleColor = context.getColor(R.color.settings_title)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fieldPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val keyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val symbolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val pairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        color = accent
    }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(112f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        val padding = dp(12f)
        rect.set(0f, 0f, width, height)
        bgPaint.color = fieldColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)

        val fieldTop = padding
        val fieldBottom = fieldTop + dp(44f)
        rect.set(padding, fieldTop, width - padding, fieldBottom)
        fieldPaint.color = cardColor
        canvas.drawRoundRect(rect, dp(8f), dp(8f), fieldPaint)

        val textSize = 20f * scaledDensity
        symbolPaint.textSize = textSize
        pairPaint.textSize = textSize
        val baseline = baselineForCenter(symbolPaint, (fieldTop + fieldBottom) / 2f)
        val textLeft = padding + dp(14f)
        val showInput = elapsed >= INPUT_AT
        val showPair = symbolPair && elapsed >= PAIR_AT

        if (showInput) {
            symbolPaint.color = titleColor
            canvas.drawText("(", textLeft, baseline, symbolPaint)
        }
        val leftWidth = symbolPaint.measureText("(")
        if (showPair) {
            val pairProgress = progress(elapsed, PAIR_AT, 180L)
            pairPaint.alpha = (pairProgress * 255f).toInt().coerceIn(0, 255)
            canvas.drawText(")", textLeft + leftWidth, baseline, pairPaint)
        }

        val cursorHeight = dp(24f)
        val cursorY = (fieldTop + fieldBottom) / 2f
        val cursorOn = (elapsed / 480L) % 2L == 0L
        if (showInput && cursorOn) {
            val cursorX = if (showPair) {
                val move = progress(elapsed, PAIR_AT + 160L, 180L)
                val from = textLeft + leftWidth + pairPaint.measureText(")")
                val to = textLeft + leftWidth
                from + (to - from) * move + dp(1.5f)
            } else {
                textLeft + leftWidth + dp(1.5f)
            }
            canvas.drawRect(cursorX, cursorY - cursorHeight / 2f, cursorX + dp(1.8f), cursorY + cursorHeight / 2f, cursorPaint)
        }

        val keyWidth = dp(52f)
        val keyHeight = dp(34f)
        val keyLeft = padding
        val keyTop = fieldBottom + dp(8f)
        val pressStart = INPUT_AT - 260L
        val pressEnd = INPUT_AT + 240L
        val press = if (elapsed in pressStart..pressEnd) {
            val mid = (pressStart + pressEnd) / 2f
            if (elapsed <= mid) {
                ((elapsed - pressStart) / (mid - pressStart)).coerceIn(0f, 1f)
            } else {
                (1f - (elapsed - mid) / (pressEnd - mid)).coerceIn(0f, 1f)
            }
        } else {
            0f
        }
        val scale = 1f - 0.08f * press
        val cx = keyLeft + keyWidth / 2f
        val cy = keyTop + keyHeight / 2f
        val halfW = keyWidth / 2f * scale
        val halfH = keyHeight / 2f * scale
        rect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
        keyPaint.color = cardColor
        canvas.drawRoundRect(rect, dp(6f), dp(6f), if (press > 0.05f) keyPressedPaint else keyPaint)
        keyTextPaint.textSize = 16f * scaledDensity
        keyTextPaint.color = if (press > 0.05f) android.graphics.Color.WHITE else titleColor
        canvas.drawText("(", cx, baselineForCenter(keyTextPaint, cy), keyTextPaint)

        captionPaint.color = labelColor
        captionPaint.textSize = max(10.5f * scaledDensity, dp(10f))
        val caption = context.getString(
            if (symbolPair) R.string.preview_symbol_pair_on else R.string.preview_symbol_pair_off
        )
        drawFittedText(
            canvas,
            caption,
            keyLeft + keyWidth + dp(12f),
            baselineForCenter(captionPaint, cy),
            width - padding * 2f - keyWidth - dp(12f),
            captionPaint
        )
    }

    private fun progress(elapsed: Long, start: Long, duration: Long): Float =
        ((elapsed - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    private companion object {
        const val INPUT_AT = 520L
        const val PAIR_AT = 760L
    }
}
