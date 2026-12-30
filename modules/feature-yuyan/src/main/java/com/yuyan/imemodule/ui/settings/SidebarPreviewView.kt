package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.yuyan.imemodule.R
import kotlin.math.max
import kotlin.math.min

class SidebarPreviewView(context: Context) : AnimatedPreviewView(context) {

    init {
        isClickable = false
        contentDescription = null
    }

    override val tapEnabled: Boolean = false

    var entries: List<Pair<String, String>> = emptyList()
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isNumberType: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }

    override val cycleDurationMs: Long = SLOT_MS * MAX_VISIBLE

    override fun idleTimeMs(): Long = 160L

    private val accent = context.getColor(R.color.settings_accent)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val cardColor = context.getColor(R.color.settings_card)
    private val labelColor = context.getColor(R.color.settings_label)
    private val titleColor = context.getColor(R.color.settings_title)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val itemPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val inputPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val inputTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val keyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = labelColor
    }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = labelColor
    }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(156f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        val padding = dp(12f)
        rect.set(0f, 0f, width, height)
        bgPaint.color = fieldColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)

        val captionArea = dp(18f)
        val contentTop = padding
        val contentBottom = height - padding - captionArea
        val sidebarWidth = dp(54f)
        val columnGap = dp(10f)
        val sidebarLeft = padding
        val sidebarRight = sidebarLeft + sidebarWidth
        val inputHeight = dp(22f)
        val rowGap = dp(3f)
        val colGap = dp(4f)
        val keyboardTop = contentTop + inputHeight + dp(4f)
        val maxPillHeight = (contentBottom - contentTop - rowGap * (MAX_VISIBLE - 1)) / MAX_VISIBLE
        val rowHeight = min(
            dp(26f),
            min(
                (contentBottom - keyboardTop - rowGap * 2f) / 3f,
                maxPillHeight
            )
        )
        val pillHeight = rowHeight
        val pillGap = rowGap

        var pressedIndex = -1
        var press = 0f
        val visible = entries.take(MAX_VISIBLE)
        if (visible.isEmpty()) {
            rect.set(sidebarLeft, contentTop, sidebarRight, contentTop + pillHeight)
            itemPaint.color = cardColor
            canvas.drawRoundRect(rect, dp(4f), dp(4f), itemPaint)
            pillTextPaint.textSize = 10.5f * scaledDensity
            pillTextPaint.color = labelColor
            drawFittedText(
                canvas,
                context.getString(R.string.sidebar_symbol_empty_short),
                sidebarLeft + sidebarWidth / 2f,
                baselineForCenter(pillTextPaint, contentTop + pillHeight / 2f),
                sidebarWidth - dp(8f),
                pillTextPaint
            )
        } else {
            val slot = (elapsed / SLOT_MS).toInt() % visible.size
            val phase = elapsed % SLOT_MS
            pressedIndex = slot
            press = when {
                phase < 70L -> 0f
                phase < 130L -> progress(phase, 70L, 60L)
                phase < 250L -> 1f
                phase < 370L -> 1f - progress(phase, 250L, 120L)
                else -> 0f
            }
            pillTextPaint.textSize = 11.5f * scaledDensity
            visible.forEachIndexed { index, entry ->
                val top = contentTop + index * (pillHeight + pillGap)
                val pressed = index == pressedIndex && press > 0.01f
                rect.set(sidebarLeft, top, sidebarRight, top + pillHeight)
                itemPaint.color = cardColor
                canvas.drawRoundRect(rect, dp(4f), dp(4f), if (pressed) pressedPaint else itemPaint)
                pillTextPaint.color = if (pressed) Color.WHITE else titleColor
                drawFittedText(
                    canvas,
                    entry.first.ifEmpty { "·" },
                    sidebarLeft + sidebarWidth / 2f,
                    baselineForCenter(pillTextPaint, top + pillHeight / 2f),
                    sidebarWidth - dp(8f),
                    pillTextPaint
                )
            }
        }

        val rightLeft = sidebarRight + columnGap
        val rightRight = width - padding
        rect.set(rightLeft, contentTop, rightRight, contentTop + inputHeight)
        inputPaint.color = cardColor
        canvas.drawRoundRect(rect, dp(6f), dp(6f), inputPaint)
        if (pressedIndex in visible.indices && press > 0.05f) {
            val active = visible[pressedIndex]
            val committed = active.second.ifBlank { active.first }
            inputTextPaint.textSize = 11.5f * scaledDensity
            inputTextPaint.color = titleColor
            inputTextPaint.alpha = (press * 255f).toInt().coerceIn(0, 255)
            drawFittedText(
                canvas,
                committed,
                rightLeft + dp(8f),
                baselineForCenter(inputTextPaint, contentTop + inputHeight / 2f),
                rightRight - rightLeft - dp(16f),
                inputTextPaint
            )
            inputTextPaint.alpha = 255
        }

        val keyWidth = (rightRight - rightLeft - colGap * 2f) / 3f
        val rows = if (isNumberType) T9_NUMBER_ROWS else T9_PINYIN_ROWS
        keyTextPaint.textSize = (if (isNumberType) 12f else 9.5f) * scaledDensity
        rows.forEachIndexed { rowIndex, keys ->
            val top = keyboardTop + rowIndex * (rowHeight + rowGap)
            keys.forEachIndexed { colIndex, key ->
                val left = rightLeft + colIndex * (keyWidth + colGap)
                rect.set(left, top, left + keyWidth, top + rowHeight)
                keyPaint.color = cardColor
                canvas.drawRoundRect(rect, dp(4f), dp(4f), keyPaint)
                drawFittedText(
                    canvas,
                    key,
                    left + keyWidth / 2f,
                    baselineForCenter(keyTextPaint, top + rowHeight / 2f),
                    keyWidth - dp(6f),
                    keyTextPaint
                )
            }
        }

        captionPaint.textSize = max(10f * scaledDensity, dp(9.5f))
        val caption = if (entries.isEmpty()) {
            context.getString(R.string.sidebar_symbol_empty)
        } else {
            context.getString(R.string.sidebar_symbol_preview_caption)
        }
        drawFittedText(
            canvas,
            caption,
            width / 2f,
            baselineForCenter(captionPaint, (contentBottom + (height - padding)) / 2f),
            width - padding * 2f,
            captionPaint
        )
    }

    private fun progress(elapsed: Long, start: Long, duration: Long): Float =
        ((elapsed - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    private companion object {
        const val SLOT_MS = 820L
        const val MAX_VISIBLE = 4

        val T9_PINYIN_ROWS = listOf(
            listOf("分词", "ABC", "DEF"),
            listOf("GHI", "JKL", "MNO"),
            listOf("PQRS", "TUV", "WXYZ")
        )

        val T9_NUMBER_ROWS = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9")
        )
    }
}
