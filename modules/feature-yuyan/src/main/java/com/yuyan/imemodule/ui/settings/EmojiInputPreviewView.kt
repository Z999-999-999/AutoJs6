package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.yuyan.imemodule.R
import com.yuyan.imemodule.data.theme.ThemeManager
import kotlin.math.max

class EmojiInputPreviewView(context: Context) : AnimatedPreviewView(context) {

    var showEmoji = true
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }

    override val cycleDurationMs: Long = 4200L

    override fun idleTimeMs(): Long = 2000L

    private val accent = context.getColor(R.color.settings_accent)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val labelColor = context.getColor(R.color.settings_label)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val composingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val candidatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(112f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        val theme = ThemeManager.activeTheme
        val padding = dp(12f)
        rect.set(0f, 0f, width, height)
        bgPaint.color = fieldColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)
        val composingTop = padding
        val composingBottom = composingTop + dp(22f)
        val barTop = composingBottom + dp(2f)
        val barBottom = barTop + dp(42f)
        rect.set(padding, barTop, width - padding, barBottom)
        barPaint.color = theme.barColor
        canvas.drawRoundRect(rect, dp(8f), dp(8f), barPaint)

        composingPaint.color = accent
        composingPaint.textSize = 13f * scaledDensity
        val typed = when {
            elapsed < 220L -> 0
            elapsed < 460L -> 1
            else -> 2
        }
        val composing = "ai".substring(0, typed)
        val composingCenter = (composingTop + composingBottom) / 2f
        val baseline = baselineForCenter(composingPaint, composingCenter)
        val textLeft = padding + dp(10f)
        canvas.drawText(composing, textLeft, baseline, composingPaint)
        if ((elapsed / 480L) % 2L == 0L) {
            val cursorX = textLeft + composingPaint.measureText(composing) + dp(2f)
            val cursorHeight = dp(16f)
            canvas.drawRect(
                cursorX,
                composingCenter - cursorHeight / 2f,
                cursorX + dp(1.6f),
                composingCenter + cursorHeight / 2f,
                cursorPaint
            )
        }

        candidatePaint.textSize = 17f * scaledDensity
        emojiPaint.textSize = 18f * scaledDensity
        val candidateBaseline = baselineForCenter(candidatePaint, (barTop + barBottom) / 2f)
        val candidates = listOf("爱", "哎", "埃")
        val appear = progress(elapsed, 700L, 160L)
        var x = padding + dp(12f)
        val rightLimit = width - padding - dp(10f)
        if (elapsed >= 700L) {
            for ((index, word) in candidates.withIndex()) {
                candidatePaint.color = theme.keyTextColor
                candidatePaint.alpha = (appear * 255f).toInt().coerceIn(0, 255)
                val textWidth = candidatePaint.measureText(word)
                if (x + textWidth > rightLimit) break
                canvas.drawText(word, x, candidateBaseline, candidatePaint)
                x += textWidth + dp(16f)
            }
            if (showEmoji) {
                val emojis = listOf("😀", "😍")
                emojis.forEachIndexed { index, emoji ->
                    val pop = progress(elapsed, 1250L + index * 220L, 200L)
                    if (pop <= 0f) return@forEachIndexed
                    emojiPaint.alpha = (pop * 255f).toInt().coerceIn(0, 255)
                    val scaledSize = 18f * scaledDensity * (0.75f + 0.25f * pop)
                    emojiPaint.textSize = scaledSize
                    val textWidth = emojiPaint.measureText(emoji)
                    if (x + textWidth > rightLimit) return@forEachIndexed
                    canvas.drawText(emoji, x, candidateBaseline + (1f - pop) * dp(4f), emojiPaint)
                    x += textWidth + dp(12f)
                }
            }
        }

        captionPaint.color = labelColor
        captionPaint.textSize = max(10.5f * scaledDensity, dp(10f))
        val captionBaseline = height - padding - dp(1f)
        val caption = context.getString(
            if (showEmoji) R.string.preview_emoji_enabled else R.string.preview_emoji_disabled
        )
        drawFittedText(canvas, caption, padding, captionBaseline, width - padding * 2f, captionPaint)
    }

    private fun progress(elapsed: Long, start: Long, duration: Long): Float =
        ((elapsed - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
}
