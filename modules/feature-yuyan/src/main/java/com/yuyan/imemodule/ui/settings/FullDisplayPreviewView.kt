package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import com.yuyan.imemodule.R
import com.yuyan.imemodule.prefs.behavior.FullDisplayCenterMode
import com.yuyan.imemodule.prefs.behavior.FullDisplayKeyMode
import kotlin.math.max

class FullDisplayPreviewView(context: Context) : AnimatedPreviewView(context) {

    var barHeightRatio = 0.2f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var leftMode = FullDisplayKeyMode.SwitchIme
        set(value) { if (field != value) { field = value; restart() } }
    var rightMode = FullDisplayKeyMode.Clipboard
        set(value) { if (field != value) { field = value; restart() } }
    var centerMode = FullDisplayCenterMode.MoveCursor
        set(value) { if (field != value) { field = value; restart() } }
    var fullDisplayEnabled = true
        set(value) { if (field != value) { field = value; restart() } }

    override val cycleDurationMs: Long = 3600L

    override fun idleTimeMs(): Long = 1150L

    private val accent = context.getColor(R.color.settings_accent)
    private val titleColor = context.getColor(R.color.settings_title)
    private val labelColor = context.getColor(R.color.settings_label)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val cardColor = context.getColor(R.color.settings_card)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val itemPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sliderTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sliderHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sliderThumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val leftTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        textSize = 11f * scaledDensity
        color = titleColor
    }
    private val centerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11f * scaledDensity
        color = titleColor
    }
    private val rightTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        textSize = 11f * scaledDensity
        color = titleColor
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 13f * scaledDensity
        color = labelColor
    }
    private val rect = RectF()

    private fun shortLabel(mode: FullDisplayKeyMode): String = context.getString(
        when (mode) {
            FullDisplayKeyMode.SwitchIme -> R.string.full_display_short_switch_ime
            FullDisplayKeyMode.SwitchLanguage -> R.string.full_display_short_switch_language
            FullDisplayKeyMode.Clipboard -> R.string.full_display_short_clipboard
            FullDisplayKeyMode.Phrases -> R.string.full_display_short_phrases
            FullDisplayKeyMode.None -> R.string.full_display_short_none
        }
    )

    private fun centerLabel(mode: FullDisplayCenterMode): String = context.getString(
        when (mode) {
            FullDisplayCenterMode.MoveCursor -> R.string.full_display_short_move_cursor
            FullDisplayCenterMode.None -> R.string.full_display_short_none
        }
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(168f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        rect.set(0f, 0f, width, height)
        bgPaint.color = fieldColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)

        val inset = dp(12f)
        val inner = RectF(inset, inset, width - inset, height - inset)
        if (!fullDisplayEnabled) {
            drawMockKeyboard(canvas, inner, elapsed, 0f)
            val fm = hintPaint.fontMetrics
            val baseline = inner.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(context.getString(R.string.full_display_normal_preview), inner.centerX(), baseline, hintPaint)
            return
        }

        val gap = dp(6f)
        val barHeight = max(dp(28f), inner.height() * barHeightRatio.coerceIn(0.15f, 0.35f))
        val keyboardRect = RectF(inner.left, inner.top, inner.right, inner.bottom - barHeight - gap)
        val barRect = RectF(inner.left, inner.bottom - barHeight, inner.right, inner.bottom)

        itemPaint.color = cardColor
        canvas.drawRoundRect(barRect, dp(8f), dp(8f), itemPaint)

        val slot = ((elapsed - 350L) / 650L).toInt()
        val slotPhase = ((elapsed - 350L) % 650L) / 650f
        val activeSlot = if (elapsed < 350L) -1 else ((slot % 3) + 3) % 3
        val pulse = if (activeSlot >= 0) {
            if (slotPhase < 0.25f) slotPhase / 0.25f else ((1f - slotPhase) / 0.75f).coerceIn(0f, 1f)
        } else {
            0f
        }
        val barFont = leftTextPaint.fontMetrics
        val baseline = barRect.centerY() - (barFont.ascent + barFont.descent) / 2f
        val leftLabel = shortLabel(leftMode)
        val rightLabel = shortLabel(rightMode)
        val leftLabelWidth = leftTextPaint.measureText(leftLabel)
        val rightLabelWidth = rightTextPaint.measureText(rightLabel)
        val pillPadH = dp(8f)
        val pillInset = dp(4f)
        val padding = pillInset + pillPadH
        val showLeftPulse = pulse > 0f && activeSlot == 0
        val showRightPulse = pulse > 0f && activeSlot == 2
        val showCenterSlider = centerMode == FullDisplayCenterMode.MoveCursor && activeSlot == 1

        if (showLeftPulse || showRightPulse) {
            pulsePaint.color = accent
            pulsePaint.alpha = (pulse * 46f).toInt().coerceIn(0, 255)
            if (showLeftPulse) {
                val pillLeft = barRect.left + pillInset
                val pillRight = minOf(pillLeft + leftLabelWidth + pillPadH * 2f, barRect.centerX() - dp(6f))
                canvas.drawRoundRect(
                    pillLeft, barRect.top + dp(3f), pillRight, barRect.bottom - dp(3f),
                    dp(6f), dp(6f), pulsePaint
                )
            }
            if (showRightPulse) {
                val pillRight = barRect.right - pillInset
                val pillLeft = maxOf(pillRight - rightLabelWidth - pillPadH * 2f, barRect.centerX() + dp(6f))
                canvas.drawRoundRect(
                    pillLeft, barRect.top + dp(3f), pillRight, barRect.bottom - dp(3f),
                    dp(6f), dp(6f), pulsePaint
                )
            }
        }

        canvas.drawText(leftLabel, barRect.left + padding, baseline, leftTextPaint)
        canvas.drawText(rightLabel, barRect.right - padding, baseline, rightTextPaint)

        if (centerMode == FullDisplayCenterMode.None) {
            centerTextPaint.color = titleColor
            canvas.drawText(centerLabel(centerMode), barRect.centerX(), baseline, centerTextPaint)
        } else if (showCenterSlider) {
            val trackLeft = barRect.left + padding + leftLabelWidth + dp(12f)
            val trackRight = barRect.right - padding - rightLabelWidth - dp(12f)
            if (trackRight - trackLeft > dp(36f)) {
                drawCursorSlider(canvas, trackLeft, trackRight, barRect.centerY(), slotPhase)
            }
        }

        drawMockKeyboard(canvas, keyboardRect, elapsed, pulse)
    }

    private fun drawCursorSlider(
        canvas: Canvas,
        left: Float,
        right: Float,
        centerY: Float,
        slotPhase: Float
    ) {
        val appear = progress(slotPhase, 0.02f, 0.18f)
        val disappear = 1f - progress(slotPhase, 0.82f, 0.18f)
        val visible = (appear * disappear).coerceIn(0f, 1f)
        if (visible <= 0f) return
        val sweep = progress(slotPhase, 0.12f, 0.72f)
        val thumbPos = pingPong(sweep)

        val trackHeight = dp(3f)
        sliderTrackPaint.color = accent
        sliderTrackPaint.alpha = (visible * 58f).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(
            left, centerY - trackHeight / 2f, right, centerY + trackHeight / 2f,
            trackHeight / 2f, trackHeight / 2f, sliderTrackPaint
        )

        val thumbWidth = minOf(dp(30f), (right - left) * 0.32f)
        val thumbHeight = dp(4f)
        val haloHeight = dp(12f)
        val thumbLeft = left + (right - left - thumbWidth) * thumbPos
        sliderHaloPaint.color = accent
        sliderHaloPaint.alpha = (visible * 38f).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(
            thumbLeft - dp(4f), centerY - haloHeight / 2f,
            thumbLeft + thumbWidth + dp(4f), centerY + haloHeight / 2f,
            haloHeight / 2f, haloHeight / 2f, sliderHaloPaint
        )
        sliderThumbPaint.color = accent
        sliderThumbPaint.alpha = (visible * 220f).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(
            thumbLeft, centerY - thumbHeight / 2f,
            thumbLeft + thumbWidth, centerY + thumbHeight / 2f,
            thumbHeight / 2f, thumbHeight / 2f, sliderThumbPaint
        )
    }

    private fun pingPong(value: Float): Float {
        val v = value.coerceIn(0f, 1f)
        return if (v <= 0.5f) v * 2f else (1f - v) * 2f
    }

    private fun progress(value: Float, start: Float, duration: Float): Float =
        ((value - start) / duration).coerceIn(0f, 1f)

    private fun drawMockKeyboard(canvas: Canvas, area: RectF, elapsed: Long, pulse: Float) {
        if (area.width() <= 0f || area.height() <= 0f) return
        val gap = dp(4f)
        val rowHeight = (area.height() - gap) / 2f
        val keyCount = 4
        itemPaint.color = cardColor
        accentPaint.color = accent
        for (row in 0..1) {
            val top = area.top + row * (rowHeight + gap)
            val keyWidth = (area.width() - gap * (keyCount - 1)) / keyCount
            for (column in 0 until keyCount) {
                val left = area.left + column * (keyWidth + gap)
                rect.set(left, top, left + keyWidth, top + rowHeight)
                val isAccentKey = row == 1 && column == keyCount - 1
                if (isAccentKey) {
                    accentPaint.alpha = (200 + 55 * pulse).toInt().coerceIn(0, 255)
                    canvas.drawRoundRect(rect, dp(5f), dp(5f), accentPaint)
                } else {
                    val keyPulse = if (pulse > 0f) {
                        val target = (elapsed / 650L).toInt() % (keyCount * 2 - 1)
                        val index = row * keyCount + column
                        if (index == target) (pulse * 40f).toInt() else 0
                    } else {
                        0
                    }
                    itemPaint.color = cardColor
                    canvas.drawRoundRect(rect, dp(5f), dp(5f), itemPaint)
                    if (keyPulse > 0) {
                        pulsePaint.color = accent
                        pulsePaint.alpha = keyPulse.coerceIn(0, 255)
                        canvas.drawRoundRect(rect, dp(5f), dp(5f), pulsePaint)
                    }
                }
            }
        }
    }
}
