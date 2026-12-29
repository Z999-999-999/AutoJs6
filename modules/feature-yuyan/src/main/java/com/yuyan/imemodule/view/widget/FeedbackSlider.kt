package com.yuyan.imemodule.view.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.roundToInt

class FeedbackSlider(context: Context) : View(context) {

    var minValue = 0f
    var maxValue = 1f
    var step = 0f
    var value = 0f
        set(v) {
            val clamped = v.coerceIn(minValue, maxValue)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }
    var labels: Array<String>? = null
        set(v) {
            field = v
            requestLayout()
            invalidate()
        }
    var accentColor = Color.parseColor("#2891FF")
        set(v) {
            field = v
            invalidate()
        }
    var trackColor = Color.parseColor("#E8E8E8")
        set(v) {
            field = v
            invalidate()
        }
    var labelColor = Color.parseColor("#888888")
        set(v) {
            field = v
            invalidate()
        }
    var onValueChanged: ((value: Float, fromUser: Boolean, settled: Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity
    private val trackHeight = 8f * density
    private val thumbRadius = 12f * density
    private val trackAreaHeight = 36f * density
    private val labelAreaHeight = 20f * density
    private val thumbShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x14000000 }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val activeTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 13f * scaledDensity
    }
    private val trackRect = RectF()
    private val activeTrackRect = RectF()
    private var tracking = false

    init {
        isClickable = true
        isFocusable = true
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        alpha = if (enabled) 1f else 0.4f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val contentHeight = trackAreaHeight + if (labels.isNullOrEmpty()) 0f else labelAreaHeight
        val desiredHeight = (contentHeight + paddingTop + paddingBottom).roundToInt()
        val width = resolveSize(suggestedMinimumWidth, widthMeasureSpec)
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val start = paddingLeft + thumbRadius
        val trackEnd = width - paddingRight - thumbRadius
        if (trackEnd <= start) return
        val centerY = paddingTop + trackAreaHeight / 2f
        val radius = trackHeight / 2f

        trackPaint.color = trackColor
        trackRect.set(start, centerY - radius, trackEnd, centerY + radius)
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)

        val fraction = if (maxValue > minValue) {
            ((value - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)
        } else 0f
        val thumbX = start + (trackEnd - start) * fraction
        if (thumbX > start) {
            activeTrackPaint.color = accentColor
            activeTrackRect.set(start, centerY - radius, thumbX, centerY + radius)
            canvas.drawRoundRect(activeTrackRect, radius, radius, activeTrackPaint)
        }

        canvas.drawCircle(thumbX, centerY + density, thumbRadius + density, thumbShadowPaint)
        canvas.drawCircle(thumbX, centerY, thumbRadius, thumbPaint)

        val labels = labels
        if (!labels.isNullOrEmpty()) {
            labelPaint.color = labelColor
            val labelCenterY = paddingTop + trackAreaHeight + labelAreaHeight / 2f
            val baseline = labelCenterY - (labelPaint.fontMetrics.ascent + labelPaint.fontMetrics.descent) / 2f
            for (i in labels.indices) {
                val labelFraction = if (labels.size <= 1) 0f else i / (labels.size - 1f)
                val textWidth = labelPaint.measureText(labels[i])
                val minCenter = paddingLeft + textWidth / 2f
                val maxCenter = width - paddingRight - textWidth / 2f
                val textX = (start + (trackEnd - start) * labelFraction).coerceIn(minCenter, maxCenter)
                canvas.drawText(labels[i], textX, baseline, labelPaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                tracking = true
                updateFromTouch(event.x, false)
            }
            MotionEvent.ACTION_MOVE -> if (tracking) updateFromTouch(event.x, false)
            MotionEvent.ACTION_UP -> if (tracking) {
                tracking = false
                parent?.requestDisallowInterceptTouchEvent(false)
                updateFromTouch(event.x, true)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> if (tracking) {
                tracking = false
                parent?.requestDisallowInterceptTouchEvent(false)
                onValueChanged?.invoke(value, true, true)
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.SeekBar"
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT,
            minValue,
            maxValue,
            value
        )
    }

    private fun updateFromTouch(x: Float, settled: Boolean) {
        val start = paddingLeft + thumbRadius
        val end = width - paddingRight - thumbRadius
        val fraction = ((x - start) / (end - start).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val raw = minValue + fraction * (maxValue - minValue)
        val snapped = if (step > 0f) {
            minValue + ((raw - minValue) / step).roundToInt() * step
        } else raw
        val newValue = snapped.coerceIn(minValue, maxValue)
        if (newValue != value) {
            value = newValue
            onValueChanged?.invoke(value, true, false)
        }
        if (settled) {
            onValueChanged?.invoke(value, true, true)
        }
    }
}
