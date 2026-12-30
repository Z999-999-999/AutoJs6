package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.yuyan.imemodule.R
import com.yuyan.imemodule.data.theme.ThemeManager
import kotlin.math.max

class EnglishInputPreviewView(context: Context) : AnimatedPreviewView(context) {

    var completionEnabled = true
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var spaceAuto = false
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }

    override val cycleDurationMs: Long = 4800L

    override fun idleTimeMs(): Long = 1800L

    private val accent = context.getColor(R.color.settings_accent)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val cardColor = context.getColor(R.color.settings_card)
    private val labelColor = context.getColor(R.color.settings_label)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fieldPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val candidatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val selectedCandidatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        color = android.graphics.Color.WHITE
    }
    private val composingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val committedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val spacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = android.graphics.Color.WHITE
    }
    private val modePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(132f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        val theme = ThemeManager.activeTheme
        val padding = dp(12f)
        rect.set(0f, 0f, width, height)
        bgPaint.color = fieldColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)

        val fieldTop = padding
        val fieldBottom = fieldTop + dp(34f)
        rect.set(padding, fieldTop, width - padding, fieldBottom)
        fieldPaint.color = cardColor
        canvas.drawRoundRect(rect, dp(8f), dp(8f), fieldPaint)

        val barTop = fieldBottom + dp(8f)
        val barBottom = barTop + dp(42f)
        rect.set(padding, barTop, width - padding, barBottom)
        barPaint.color = theme.barColor
        canvas.drawRoundRect(rect, dp(8f), dp(8f), barPaint)

        val committed: String
        val composing: String
        if (completionEnabled) {
            if (elapsed >= COMMIT_AT) {
                committed = WORD
                composing = ""
            } else {
                committed = ""
                composing = WORD.substring(0, typedCount(elapsed, PREFIX.length))
            }
        } else {
            committed = WORD.substring(0, typedCount(elapsed, WORD.length))
            composing = ""
        }

        committedPaint.color = theme.keyTextColor
        committedPaint.textSize = 15f * scaledDensity
        val textCenterY = (fieldTop + fieldBottom) / 2f
        val committedBaseline = baselineForCenter(committedPaint, textCenterY)
        var cursorX = padding + dp(10f)
        if (committed.isNotEmpty()) {
            canvas.drawText(committed, cursorX, committedBaseline, committedPaint)
            cursorX += committedPaint.measureText(committed)
        }

        if (completionEnabled && elapsed >= COMMIT_AT && spaceAuto) {
            spacePaint.alpha = (progress(elapsed, COMMIT_AT, 220L) * 70f).toInt().coerceIn(0, 255)
            val spaceWidth = committedPaint.measureText(" ")
            rect.set(cursorX, textCenterY - dp(9f), cursorX + spaceWidth, textCenterY + dp(9f))
            canvas.drawRoundRect(rect, dp(3f), dp(3f), spacePaint)
            cursorX += spaceWidth
        }

        composingPaint.color = accent
        composingPaint.textSize = 13f * scaledDensity
        if (composing.isNotEmpty()) {
            canvas.drawText(composing, cursorX, baselineForCenter(composingPaint, textCenterY), composingPaint)
            cursorX += composingPaint.measureText(composing)
        }
        if ((elapsed / 480L) % 2L == 0L) {
            val cursorHeight = dp(16f)
            canvas.drawRect(
                cursorX + dp(1.5f),
                textCenterY - cursorHeight / 2f,
                cursorX + dp(3.1f),
                textCenterY + cursorHeight / 2f,
                cursorPaint
            )
        }

        candidatePaint.textSize = 17f * scaledDensity
        selectedCandidatePaint.textSize = 17f * scaledDensity
        tagTextPaint.textSize = 10f * scaledDensity
        val candidateBaseline = baselineForCenter(candidatePaint, (barTop + barBottom) / 2f)

        if (!completionEnabled) {
            modePaint.color = theme.keyTextColor
            modePaint.alpha = 150
            modePaint.textSize = 13f * scaledDensity
            val modeText = context.getString(R.string.preview_direct_mode)
            drawFittedText(
                canvas,
                modeText,
                padding + dp(12f),
                baselineForCenter(modePaint, (barTop + barBottom) / 2f),
                width - padding * 2f - dp(24f),
                modePaint
            )
        } else if (elapsed >= CANDIDATES_AT) {
            val candidates = COMPLETIONS
            val appear = progress(elapsed, CANDIDATES_AT, 160L)
            val selectProgress = progress(elapsed, SELECT_AT, 180L)
            val committedNow = elapsed >= COMMIT_AT
            val tagText = if (!committedNow) context.getString(R.string.preview_complete_tag) else null
            val tagPad = dp(7f)
            val tagHeight = dp(18f)
            val tagWidth = if (tagText != null) tagTextPaint.measureText(tagText) + tagPad * 2f else 0f
            val tagLeft = width - padding - dp(8f) - tagWidth
            val rightLimit = if (tagText != null) tagLeft - dp(8f) else width - padding - dp(8f)

            var x = padding + dp(12f)
            for ((index, word) in candidates.withIndex()) {
                val selected = index == 0 && selectProgress > 0f && !committedNow
                val paint = if (selected) selectedCandidatePaint else candidatePaint
                val textWidth = paint.measureText(word)
                if (x + textWidth > rightLimit && index > 0) break
                if (selected) {
                    highlightPaint.alpha = (selectProgress * 235f).toInt()
                    val padH = dp(8f)
                    rect.set(
                        x - padH,
                        barTop + dp(6f),
                        minOf(x + textWidth + padH, rightLimit + padH),
                        barBottom - dp(6f)
                    )
                    canvas.drawRoundRect(rect, dp(6f), dp(6f), highlightPaint)
                    canvas.drawText(word, x, candidateBaseline, selectedCandidatePaint)
                } else {
                    candidatePaint.color = theme.keyTextColor
                    val fadeOut = if (committedNow) 1f - progress(elapsed, COMMIT_AT, 260L) else 1f
                    candidatePaint.alpha = ((if (index == 0) 1f else appear) * fadeOut * 255f).toInt().coerceIn(0, 255)
                    canvas.drawText(word, x, candidateBaseline, candidatePaint)
                }
                x += textWidth + dp(14f)
            }
            if (tagText != null) {
                val alpha = progress(elapsed, CANDIDATES_AT, 160L)
                val tagTop = (barTop + barBottom) / 2f - tagHeight / 2f
                tagBgPaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
                rect.set(tagLeft, tagTop, tagLeft + tagWidth, tagTop + tagHeight)
                canvas.drawRoundRect(rect, tagHeight / 2f, tagHeight / 2f, tagBgPaint)
                tagTextPaint.alpha = tagBgPaint.alpha
                canvas.drawText(tagText, tagLeft + tagWidth / 2f, baselineForCenter(tagTextPaint, (barTop + barBottom) / 2f), tagTextPaint)
            }
        }

        captionPaint.color = labelColor
        captionPaint.textSize = max(10.5f * scaledDensity, dp(10f))
        val captionBaseline = height - padding - dp(1f)
        val caption = when {
            !completionEnabled -> context.getString(R.string.preview_english_direct)
            elapsed < CANDIDATES_AT -> context.getString(R.string.preview_english_typing, PREFIX)
            elapsed < COMMIT_AT -> context.getString(R.string.preview_english_choosing, WORD)
            spaceAuto -> context.getString(R.string.preview_english_space_on)
            else -> context.getString(R.string.preview_english_space_off)
        }
        drawFittedText(canvas, caption, padding, captionBaseline, width - padding * 2f, captionPaint)
    }

    private fun typedCount(elapsed: Long, total: Int): Int {
        if (elapsed < TYPING_START) return 0
        return (((elapsed - TYPING_START) / CHAR_INTERVAL_MS).toInt() + 1).coerceIn(0, total)
    }

    private fun progress(elapsed: Long, start: Long, duration: Long): Float =
        ((elapsed - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    override fun onPreviewClick(x: Float, y: Float, elapsed: Long): Boolean {
        if (completionEnabled && elapsed < COMMIT_AT) {
            seekTo(COMMIT_AT + 60L)
            return true
        }
        return false
    }

    private companion object {
        const val WORD = "hello"
        const val PREFIX = "hel"
        const val TYPING_START = 200L
        const val CHAR_INTERVAL_MS = 240L
        const val CANDIDATES_AT = 1000L
        const val SELECT_AT = 1600L
        const val COMMIT_AT = 2100L
        val COMPLETIONS = listOf("hello", "help", "hell", "helmet")
    }
}
