package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.yuyan.imemodule.data.theme.ThemeManager
import kotlin.math.max

class CandidatePreviewView(context: Context) : AnimatedPreviewView(context) {

    var candidateSizeDp = 24f
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
                invalidate()
            }
        }

    override val cycleDurationMs: Long = 3800L

    override fun idleTimeMs(): Long = 1000L

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accent = context.getColor(com.yuyan.imemodule.R.color.settings_accent)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
        textAlign = Paint.Align.LEFT
    }
    private val selectedTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
        textAlign = Paint.Align.LEFT
        color = android.graphics.Color.WHITE
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val desiredHeight = dp((candidateSizeDp * 2.2f + 10f).coerceIn(50f, 96f)).toInt()
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        val theme = ThemeManager.activeTheme
        rect.set(0f, 0f, width, height)
        bgPaint.color = theme.barColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)

        val padding = dp(12f)
        val composingArea = height * 0.34f
        val candidatesArea = height - composingArea

        textPaint.color = theme.keyTextColor
        textPaint.alpha = 200
        textPaint.textSize = max(dp(candidateSizeDp * 0.53f), dp(10f))
        val composingText = "zhong'guo"
        val composingBaseline = baselineForCenter(textPaint, composingArea / 2f)
        drawFittedText(canvas, composingText, padding, composingBaseline, width - padding * 2f, textPaint)

        val candidates = listOf("中国", "中国人", "中等", "中")
        val selectedIndex = ((elapsed - 600L) / 900L).toInt().coerceIn(0, candidates.size - 1)
        val selectPulse = when {
            elapsed < 600L -> 0f
            else -> {
                val phase = (elapsed - 600L) % 900L
                if (phase < 160L) (phase / 160f).coerceIn(0f, 1f) else 1f
            }
        }

        textPaint.alpha = 255
        textPaint.textSize = dp(candidateSizeDp)
        selectedTextPaint.textSize = dp(candidateSizeDp)
        val candidateBaseline = baselineForCenter(textPaint, composingArea + candidatesArea / 2f)
        var x = padding
        val rightLimit = width - padding
        for ((index, candidate) in candidates.withIndex()) {
            val selected = index == selectedIndex && selectPulse > 0f
            val paint = if (selected) selectedTextPaint else textPaint
            val textWidth = paint.measureText(candidate)
            if (x + textWidth > rightLimit && index > 0) break
            if (selected) {
                highlightPaint.color = accent
                highlightPaint.alpha = (selectPulse * 235f).toInt().coerceIn(0, 255)
                val padH = dp(7f)
                rect.set(
                    x - padH,
                    composingArea + dp(4f),
                    minOf(x + textWidth + padH, rightLimit),
                    height - dp(4f)
                )
                canvas.drawRoundRect(rect, dp(6f), dp(6f), highlightPaint)
                canvas.drawText(candidate, x, candidateBaseline, selectedTextPaint)
            } else {
                textPaint.alpha = 255
                canvas.drawText(candidate, x, candidateBaseline, textPaint)
            }
            x += textWidth + dp(14f)
        }
    }
}
