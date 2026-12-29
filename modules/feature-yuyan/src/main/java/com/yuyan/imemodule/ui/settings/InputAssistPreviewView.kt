package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.yuyan.imemodule.R
import com.yuyan.imemodule.prefs.behavior.HalfWidthSymbolsMode
import com.yuyan.imemodule.utils.StringUtils
import kotlin.math.max

class InputAssistPreviewView(context: Context) : AnimatedPreviewView(context) {

    var spaceSwipeEnabled = true
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var swipeSpeed = 24
        set(value) {
            val clamped = value.coerceIn(1, 50)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }
    var halfWidthMode = HalfWidthSymbolsMode.All
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var lockEnglish = false
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }

    override val cycleDurationMs: Long = 4000L

    override fun idleTimeMs(): Long = 900L

    private val accent = context.getColor(R.color.settings_accent)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val cardColor = context.getColor(R.color.settings_card)
    private val labelColor = context.getColor(R.color.settings_label)
    private val titleColor = context.getColor(R.color.settings_title)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fieldPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val keyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        color = accent
    }
    private val spaceTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = labelColor
    }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(168f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        val padding = dp(12f)
        rect.set(0f, 0f, width, height)
        bgPaint.color = fieldColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)

        val innerWidth = width - padding * 2f
        val fieldTop = padding
        val fieldHeight = dp(38f)
        val fieldBottom = fieldTop + fieldHeight
        rect.set(padding, fieldTop, width - padding, fieldBottom)
        fieldPaint.color = cardColor
        canvas.drawRoundRect(rect, dp(8f), dp(8f), fieldPaint)

        titlePaint.color = titleColor
        titlePaint.textSize = 14f * scaledDensity
        val text = context.getString(R.string.preview_assist_text)
        val textLeft = padding + dp(12f)
        val textBaseline = baselineForCenter(titlePaint, (fieldTop + fieldBottom) / 2f)
        canvas.drawText(text, textLeft, textBaseline, titlePaint)
        val textWidth = titlePaint.measureText(text)

        val sweep = progress(elapsed, 420L, 640L + swipeSpeed * 48L)
        val cursorX = if (spaceSwipeEnabled) {
            textLeft + textWidth * pingPong(sweep)
        } else {
            textLeft + textWidth
        }
        val cursorHeight = dp(18f)
        canvas.drawRect(
            cursorX + dp(1.5f),
            (fieldTop + fieldBottom) / 2f - cursorHeight / 2f,
            cursorX + dp(3.3f),
            (fieldTop + fieldBottom) / 2f + cursorHeight / 2f,
            cursorPaint
        )

        val spaceTop = fieldBottom + dp(6f)
        val spaceHeight = dp(26f)
        val spaceBottom = spaceTop + spaceHeight
        rect.set(padding, spaceTop, width - padding, spaceBottom)
        keyPaint.color = cardColor
        canvas.drawRoundRect(rect, dp(7f), dp(7f), keyPaint)
        spaceTextPaint.textSize = 11f * scaledDensity
        canvas.drawText(context.getString(R.string.preview_space_key), width / 2f, baselineForCenter(spaceTextPaint, (spaceTop + spaceBottom) / 2f), spaceTextPaint)
        if (spaceSwipeEnabled) {
            val dotRadius = dp(9f)
            val dotMinX = padding + dotRadius + dp(4f)
            val dotMaxX = width - padding - dotRadius - dp(4f)
            val dotX = dotMinX + (dotMaxX - dotMinX) * pingPong(sweep)
            dotPaint.alpha = 70
            canvas.drawCircle(dotX, (spaceTop + spaceBottom) / 2f, dotRadius, dotPaint)
            dotPaint.alpha = 255
            canvas.drawCircle(dotX, (spaceTop + spaceBottom) / 2f, dp(3.2f), dotPaint)
        }

        val symbolTop = spaceBottom + dp(6f)
        val symbolHeight = dp(32f)
        val symbols = listOf("," to true, "。" to true, "?" to false, "！" to false)
        val gap = dp(5f)
        val keyWidth = (innerWidth - gap * 3) / 4f
        keyTextPaint.textSize = 14f * scaledDensity
        hintPaint.textSize = 8f * scaledDensity
        val hintAppear = progress(elapsed, 180L, 220L)
        symbols.forEachIndexed { index, (symbol, common) ->
            val left = padding + index * (keyWidth + gap)
            rect.set(left, symbolTop, left + keyWidth, symbolTop + symbolHeight)
            keyPaint.color = cardColor
            canvas.drawRoundRect(rect, dp(6f), dp(6f), keyPaint)
            keyTextPaint.color = titleColor
            canvas.drawText(symbol, left + keyWidth / 2f, baselineForCenter(keyTextPaint, symbolTop + symbolHeight / 2f), keyTextPaint)
            val halfWidth = StringUtils.isDBCSymbol(symbol)
            val showHint = halfWidth && when (halfWidthMode) {
                HalfWidthSymbolsMode.All -> true
                HalfWidthSymbolsMode.OnlyUsed -> common
                HalfWidthSymbolsMode.None -> false
            }
            if (showHint) {
                hintPaint.alpha = (hintAppear * 255f).toInt().coerceIn(0, 255)
                canvas.drawText(context.getString(R.string.preview_assist_half_width), left + keyWidth - dp(5f), symbolTop + dp(11f), hintPaint)
                hintPaint.alpha = 255
            }
        }

        captionPaint.color = labelColor
        captionPaint.textSize = max(10f * scaledDensity, dp(9.5f))
        val line2Baseline = height - padding - dp(1f)
        val line1Baseline = line2Baseline - dp(14f)
        val on = context.getString(R.string.preview_on)
        val off = context.getString(R.string.preview_off)
        val line1 = if (spaceSwipeEnabled) {
            context.getString(R.string.preview_assist_swipe_on, swipeSpeed)
        } else {
            context.getString(R.string.preview_assist_swipe_off)
        }
        val modeLabel = context.getString(
            when (halfWidthMode) {
                HalfWidthSymbolsMode.All -> R.string.half_width_symbols_tips_all
                HalfWidthSymbolsMode.OnlyUsed -> R.string.half_width_symbols_tips_only_used
                HalfWidthSymbolsMode.None -> R.string.half_width_symbols_tips_none
            }
        )
        val line2 = context.getString(
            R.string.preview_assist_second_line,
            modeLabel,
            if (lockEnglish) on else off
        )
        drawFittedText(canvas, line1, padding, line1Baseline, innerWidth, captionPaint)
        drawFittedText(canvas, line2, padding, line2Baseline, innerWidth, captionPaint)
    }

    private fun pingPong(value: Float): Float {
        val v = value.coerceIn(0f, 1f)
        return if (v <= 0.5f) v * 2f else (1f - v) * 2f
    }

    private fun progress(elapsed: Long, start: Long, duration: Long): Float =
        ((elapsed - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
}
