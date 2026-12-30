package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.yuyan.imemodule.R
import com.yuyan.imemodule.prefs.behavior.ClipboardLayoutMode
import kotlin.math.max

class ClipboardLayoutPreviewView(context: Context) : AnimatedPreviewView(context) {

    var layoutMode = ClipboardLayoutMode.ListView
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var historyEnabled = true
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var historyLimit = 50
        set(value) {
            val clamped = value.coerceIn(10, 110)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }
    var suggestionEnabled = false
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var suggestionTimeout = 30
        set(value) {
            val clamped = value.coerceIn(10, 200)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    override val cycleDurationMs: Long = 4600L

    override fun idleTimeMs(): Long = 3000L

    private val accent = context.getColor(R.color.settings_accent)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val cardColor = context.getColor(R.color.settings_card)
    private val labelColor = context.getColor(R.color.settings_label)
    private val titleColor = context.getColor(R.color.settings_title)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val itemPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val pillBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * scaledDensity
        color = titleColor
    }
    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * scaledDensity
        color = accent
        textAlign = Paint.Align.LEFT
    }
    private val pillRightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10f * scaledDensity
        color = accent
        textAlign = Paint.Align.RIGHT
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * scaledDensity
        color = labelColor
        textAlign = Paint.Align.CENTER
    }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        color = labelColor
    }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(164f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        val padding = dp(12f)
        rect.set(0f, 0f, width, height)
        bgPaint.color = fieldColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)

        if (!historyEnabled) {
            val hint = context.getString(R.string.clipboard_preview_disabled)
            drawFittedText(canvas, hint, width / 2f, baselineForCenter(hintPaint, height / 2f), width - padding * 2f, hintPaint)
            return
        }

        val innerLeft = padding
        val innerRight = width - padding
        val innerTop = padding
        val captionArea = dp(18f)
        val innerBottom = height - padding - captionArea
        val gap = dp(6f)

        var itemsTop = innerTop
        if (suggestionEnabled) {
            val pillAppear = progress(elapsed, 80L, 240L)
            val pillHeight = dp(22f)
            val pillTop = innerTop
            val pillBottom = pillTop + pillHeight
            rect.set(innerLeft, pillTop, innerRight, pillBottom)
            pillPaint.alpha = (32f * pillAppear).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, dp(6f), dp(6f), pillPaint)
            val suggestion = context.getString(R.string.preview_clipboard_suggestion, baseItems()[0])
            pillTextPaint.alpha = (pillAppear * 255f).toInt().coerceIn(0, 255)
            drawFittedText(
                canvas,
                suggestion,
                innerLeft + dp(8f),
                baselineForCenter(pillTextPaint, (pillTop + pillBottom) / 2f),
                (innerRight - innerLeft) * 0.68f,
                pillTextPaint
            )
            val countdown = 1f - ((elapsed % cycleDurationMs).toFloat() / cycleDurationMs.toFloat()) * 0.85f
            rect.set(innerLeft + dp(4f), pillBottom - dp(2.5f), innerLeft + dp(4f) + (innerRight - innerLeft - dp(8f)) * countdown, pillBottom - dp(1f))
            pillBarPaint.alpha = (110f * pillAppear).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, dp(1f), dp(1f), pillBarPaint)
            pillTextPaint.alpha = 255
            pillRightPaint.alpha = (pillAppear * 255f).toInt().coerceIn(0, 255)
            val timeoutText = context.getString(R.string.preview_clipboard_seconds, suggestionTimeout)
            canvas.drawText(timeoutText, innerRight - dp(8f), baselineForCenter(pillRightPaint, (pillTop + pillBottom) / 2f), pillRightPaint)
            pillRightPaint.alpha = 255
            itemsTop = pillBottom + gap
        }

        canvas.save()
        canvas.clipRect(innerLeft, itemsTop, innerRight, innerBottom)
        val top = itemsTop
        val bottom = innerBottom
        val left = innerLeft
        val right = innerRight

        val limit = historyLimit
        when (layoutMode) {
            ClipboardLayoutMode.ListView -> {
                val rowHeight = dp(26f)
                val pitch = rowHeight + gap
                val newItemAt = 1900L
                val showNew = elapsed >= newItemAt
                val slide = if (showNew) easeOut(progress(elapsed, newItemAt, 320L)) else 0f
                val items = buildList {
                    addAll(baseItems())
                    if (showNew) add(0, context.getString(R.string.preview_clipboard_new_item))
                }.take(limit)
                val shiftY = if (showNew) -(1f - slide) * pitch else 0f
                items.forEachIndexed { index, item ->
                    val enter = progress(elapsed, index * 70L, 240L)
                    val y = top + index * pitch + shiftY + (1f - enter) * dp(4f)
                    if (enter <= 0f || y + rowHeight <= top) return@forEachIndexed
                    drawItem(canvas, left, y, right, y + rowHeight, item, enter, index == 0 && showNew)
                }
            }
            ClipboardLayoutMode.GridView -> {
                val columnWidth = (right - left - gap) / 2f
                val rowHeight = dp(30f)
                val items = baseItems().take(limit)
                var row = 0
                while (true) {
                    val y = top + row * (rowHeight + gap)
                    if (y + rowHeight > bottom + 0.5f) break
                    for (column in 0..1) {
                        val index = row * 2 + column
                        if (index >= items.size) break
                        val enter = progress(elapsed, index * 70L, 240L)
                        if (enter <= 0f) continue
                        val x = left + column * (columnWidth + gap)
                        drawItem(canvas, x, y + (1f - enter) * dp(4f), x + columnWidth, y + rowHeight + (1f - enter) * dp(4f), items[index], enter, false)
                    }
                    row++
                }
            }
            ClipboardLayoutMode.FlexboxView -> {
                val chipHeight = dp(24f)
                val items = baseItems().take(limit)
                var x = left
                var y = top
                items.forEachIndexed { index, item ->
                    val chipWidth = textPaint.measureText(item) + dp(16f)
                    if (x + chipWidth > right + 0.5f && x > left) {
                        x = left
                        y += chipHeight + gap
                    }
                    if (y + chipHeight > bottom + 0.5f) return@forEachIndexed
                    val enter = progress(elapsed, index * 70L, 240L)
                    if (enter > 0f) {
                        drawItem(canvas, x, y + (1f - enter) * dp(4f), x + chipWidth, y + chipHeight + (1f - enter) * dp(4f), item, enter, false)
                    }
                    x += chipWidth + gap
                }
            }
        }
        canvas.restore()

        captionPaint.color = labelColor
        captionPaint.textSize = max(10.5f * scaledDensity, dp(10f))
        val on = context.getString(R.string.preview_on)
        val off = context.getString(R.string.preview_off)
        val caption = context.getString(
            R.string.preview_clipboard_caption,
            historyLimit,
            if (suggestionEnabled) on else off
        )
        drawFittedText(canvas, caption, padding, height - padding, width - padding * 2f, captionPaint)
    }

    private fun baseItems(): List<String> = listOf(
        "https://example.com/...",
        "这是一段示例文本",
        "123456",
        "今天的天气不错",
        "剪贴板内容"
    )

    private fun drawItem(
        canvas: Canvas,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        text: String,
        alpha: Float,
        highlight: Boolean
    ) {
        if (r - l <= 0f || b - t <= 0f) return
        rect.set(l, t, r, b)
        val radius = dp(6f)
        itemPaint.color = if (highlight) accent else cardColor
        itemPaint.alpha = (alpha * (if (highlight) 46f else 255f)).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(rect, radius, radius, itemPaint)
        canvas.save()
        canvas.clipRect(rect)
        val fm = textPaint.fontMetrics
        val baseline = (t + b) / 2f - (fm.ascent + fm.descent) / 2f
        textPaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
        canvas.drawText(text, l + dp(8f), baseline, textPaint)
        canvas.restore()
    }

    private fun easeOut(value: Float): Float {
        val inv = 1f - value.coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }

    private fun progress(elapsed: Long, start: Long, duration: Long): Float =
        ((elapsed - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
}
