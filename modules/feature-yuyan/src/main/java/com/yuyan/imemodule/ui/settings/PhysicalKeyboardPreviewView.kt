package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.yuyan.imemodule.R
import kotlin.math.max

class PhysicalKeyboardPreviewView(context: Context) : AnimatedPreviewView(context) {
    var showVirtualKeyboard = false
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }

    override val cycleDurationMs: Long = 3600L

    override fun idleTimeMs(): Long = 1600L

    private val accent = context.getColor(R.color.settings_accent)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val cardColor = context.getColor(R.color.settings_card)
    private val trackColor = context.getColor(R.color.settings_track)
    private val labelColor = context.getColor(R.color.settings_label)
    private val titleColor = context.getColor(R.color.settings_title)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val smallKeyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accentKeyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val rect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(166f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        val padding = dp(12f)
        rect.set(0f, 0f, width, height)
        bgPaint.color = fieldColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)

        val innerWidth = width - padding * 2f
        val physicalWidth = innerWidth * 0.72f
        val physicalLeft = padding + (innerWidth - physicalWidth) / 2f
        val physicalTop = padding
        val physicalHeight = dp(40f)
        val physicalBottom = physicalTop + physicalHeight

        rect.set(physicalLeft, physicalTop, physicalLeft + physicalWidth, physicalBottom)
        cardPaint.color = cardColor
        canvas.drawRoundRect(rect, dp(7f), dp(7f), cardPaint)
        drawMiniKeys(canvas, physicalLeft + dp(6f), physicalTop + dp(6f),
            physicalLeft + physicalWidth - dp(6f), physicalBottom - dp(6f), rows = 3, keyColor = trackColor, accentLast = false)

        labelPaint.color = accent
        labelPaint.textSize = 10f * scaledDensity
        val badge = context.getString(R.string.preview_physical_keyboard)
        val badgeWidth = labelPaint.measureText(badge) + dp(12f)
        val badgeHeight = dp(18f)
        val badgeLeft = physicalLeft + physicalWidth / 2f - badgeWidth / 2f
        val badgeTop = physicalBottom + dp(5f)
        rect.set(badgeLeft, badgeTop, badgeLeft + badgeWidth, badgeTop + badgeHeight)
        accentKeyPaint.alpha = 36
        canvas.drawRoundRect(rect, badgeHeight / 2f, badgeHeight / 2f, accentKeyPaint)
        accentKeyPaint.alpha = 255
        labelPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(badge, physicalLeft + physicalWidth / 2f, baselineForCenter(labelPaint, badgeTop + badgeHeight / 2f), labelPaint)
        labelPaint.textAlign = Paint.Align.LEFT

        val softAreaTop = badgeTop + badgeHeight + dp(6f)
        val softAreaBottom = height - padding - dp(20f)
        val softAreaHeight = (softAreaBottom - softAreaTop).coerceAtLeast(dp(40f))
        if (showVirtualKeyboard) {
            val slide = easeOut(progress(elapsed, 900L, 480L))
            val offset = (1f - slide) * (softAreaHeight + dp(4f))
            val softTop = softAreaTop + offset
            val softBottom = softAreaBottom + offset
            rect.set(padding, softTop, width - padding, softBottom)
            cardPaint.color = cardColor
            canvas.drawRoundRect(rect, dp(8f), dp(8f), cardPaint)
            drawMiniKeys(canvas, padding + dp(6f), softTop + dp(6f), width - padding - dp(6f),
                softBottom - dp(6f), rows = 2, keyColor = trackColor, accentLast = true)
        } else {
            hintPaint.color = labelColor
            hintPaint.textSize = 11f * scaledDensity
            val hidden = context.getString(R.string.preview_soft_keyboard_hidden)
            canvas.drawText(hidden, width / 2f,
                baselineForCenter(hintPaint, (softAreaTop + softAreaBottom) / 2f), hintPaint)
        }

        captionPaint.color = labelColor
        captionPaint.textSize = max(10.5f * scaledDensity, dp(10f))
        val caption = context.getString(
            if (showVirtualKeyboard) R.string.preview_external_show else R.string.preview_external_hide
        )
        drawFittedText(canvas, caption, padding, height - padding, innerWidth, captionPaint)
    }

    private fun drawMiniKeys(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, rows: Int, keyColor: Int, accentLast: Boolean) {
        val gap = dp(3f)
        val rowHeight = (bottom - top - gap * (rows - 1)) / rows
        for (row in 0 until rows) {
            val rowTop = top + row * (rowHeight + gap)
            val columns = if (rows == 2) 5 else 10
            val keyWidth = (right - left - gap * (columns - 1)) / columns
            val isSpaceRow = rows == 3 && row == 2
            if (isSpaceRow) {
                val spaceLeft = left + keyWidth * 2.5f
                val spaceRight = right - keyWidth * 2.5f
                rect.set(spaceLeft, rowTop, spaceRight, rowTop + rowHeight)
                keyPaint.color = keyColor
                canvas.drawRoundRect(rect, dp(2.5f), dp(2.5f), keyPaint)
            } else {
                for (column in 0 until columns) {
                    val keyLeft = left + column * (keyWidth + gap)
                    rect.set(keyLeft, rowTop, keyLeft + keyWidth, rowTop + rowHeight)
                    val paint = if (accentLast && row == rows - 1 && column == columns - 1) accentKeyPaint else keyPaint
                    keyPaint.color = keyColor
                    canvas.drawRoundRect(rect, dp(2.5f), dp(2.5f), paint)
                }
            }
        }
    }

    private fun easeOut(value: Float): Float {
        val inv = 1f - value.coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }

    private fun progress(elapsed: Long, start: Long, duration: Long): Float =
        ((elapsed - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
}
