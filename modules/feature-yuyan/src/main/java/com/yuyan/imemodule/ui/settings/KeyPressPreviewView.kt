package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.yuyan.imemodule.R
import com.yuyan.imemodule.utils.StringUtils
import kotlin.math.max
import kotlin.math.roundToInt

class KeyPressPreviewView(context: Context) : AnimatedPreviewView(context) {

    enum class Scenario { ALL, TAP, LONG_PRESS }

    private var scenario = Scenario.ALL

    /** 由页面在对应条目被调整时调用：只演示当前调整项相关的按键行为。 */
    fun showScenario(value: Scenario) {
        if (scenario != value) {
            scenario = value
            restart()
        }
    }

    var balloonShow = true
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var longPressTimeout = 400
        set(value) {
            val clamped = value.coerceIn(100, 700)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }
    var numberLineShow = false
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }

    private val longPressStart: Long
        get() = if (scenario == Scenario.LONG_PRESS) LONG_PRESS_START_QUICK else LONG_PRESS_START

    override val cycleDurationMs: Long
        get() = when (scenario) {
            Scenario.TAP -> TAP_END + 440L
            Scenario.LONG_PRESS -> LONG_PRESS_START_QUICK + longPressTimeout + SLIDE2_END + 600L
            Scenario.ALL -> 3800L
        }

    override fun idleTimeMs(): Long = when (scenario) {
        Scenario.TAP -> TAP_MID
        Scenario.LONG_PRESS -> longPressStart + longPressTimeout + POPUP_APPEAR + 80L
        Scenario.ALL -> TAP_MID
    }

    private val accent = context.getColor(R.color.settings_accent)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val cardColor = context.getColor(R.color.settings_card)
    private val labelColor = context.getColor(R.color.settings_label)
    private val titleColor = context.getColor(R.color.settings_title)
    private val popupColor = blend(cardColor, titleColor, 0.14f)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val numberKeyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cardColor }
    private val popupBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val popupFocusPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val smallTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val numberTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = labelColor
    }
    private val balloonTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val popupTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val popupBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.LEFT }
    private val rect = RectF()
    private val tapKeyRect = RectF()
    private val longKeyRect = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(dp(300f).toInt(), widthMeasureSpec)
        val height = resolveSize(dp(160f).toInt(), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onPreviewDraw(canvas: Canvas, width: Float, height: Float, elapsed: Long) {
        val padding = dp(12f)
        rect.set(0f, 0f, width, height)
        bgPaint.color = fieldColor
        canvas.drawRoundRect(rect, dp(10f), dp(10f), bgPaint)

        val innerWidth = width - padding * 2f
        val numberTop = padding
        val numberHeight = dp(18f)
        val appear = if (numberLineShow) progress(elapsed, 120L, 260L) else 0f
        if (appear > 0f) {
            val slide = (1f - appear) * dp(6f)
            val gap = dp(3f)
            val keyWidth = (innerWidth - gap * 9) / 10f
            numberTextPaint.textSize = 9f * scaledDensity
            numberTextPaint.alpha = (appear * 255f).toInt().coerceIn(0, 255)
            val baseline = baselineForCenter(numberTextPaint, numberTop + numberHeight / 2f + slide)
            for (index in 0 until 10) {
                val left = padding + index * (keyWidth + gap)
                rect.set(left, numberTop + slide, left + keyWidth, numberTop + slide + numberHeight)
                numberKeyPaint.alpha = numberTextPaint.alpha
                canvas.drawRoundRect(rect, dp(3f), dp(3f), numberKeyPaint)
                val digit = if (index == 9) "0" else (index + 1).toString()
                canvas.drawText(digit, left + keyWidth / 2f, baseline, numberTextPaint)
            }
        }

        val keyHeight = dp(30f)
        val keyGap = dp(4f)
        val rowGap = dp(4f)
        val rows = listOf(listOf("Q", "W", "E", "R", "T"), listOf("A", "S", "D", "F", "G"))
        val keyboardTop = numberTop + numberHeight + dp(4f)
        val keyWidth = (innerWidth - keyGap * 4) / 5f

        keyTextPaint.textSize = 13f * scaledDensity
        smallTextPaint.textSize = 8.5f * scaledDensity

        val showTap = scenario != Scenario.LONG_PRESS
        val showLongPress = scenario != Scenario.TAP
        val tapPress = if (showTap && elapsed in TAP_START..TAP_END) {
            if (elapsed <= TAP_MID) {
                progress(elapsed, TAP_START, TAP_MID - TAP_START)
            } else {
                1f - progress(elapsed, TAP_MID, TAP_END - TAP_MID)
            }
        } else {
            0f
        }

        val longPressEnd = longPressStart + longPressTimeout
        val longPressRelease = longPressEnd + POPUP_HOLD
        val longPressHolding = showLongPress && elapsed >= longPressStart && elapsed < longPressEnd
        val longPressPressed = showLongPress && elapsed >= longPressStart && elapsed < longPressRelease
        val longPressDepth = if (longPressPressed) progress(elapsed, longPressStart, 100L) else 0f

        rows.forEachIndexed { rowIndex, row ->
            val top = keyboardTop + rowIndex * (keyHeight + rowGap)
            row.forEachIndexed { colIndex, letter ->
                val left = padding + colIndex * (keyWidth + keyGap)
                val isTapKey = letter == "A"
                val isLongKey = letter == "E"
                val pressed = (isTapKey && tapPress > 0.15f) || (isLongKey && longPressPressed)
                val scale = when {
                    isTapKey -> 1f - 0.06f * tapPress
                    isLongKey -> 1f - 0.05f * longPressDepth
                    else -> 1f
                }
                val cx = left + keyWidth / 2f
                val cy = top + keyHeight / 2f
                val halfW = keyWidth / 2f * scale
                val halfH = keyHeight / 2f * scale
                rect.set(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
                keyPaint.color = cardColor
                canvas.drawRoundRect(rect, dp(5f), dp(5f), if (pressed) keyPressedPaint else keyPaint)

                val smallLabel = smallLabelFor(letter, numberLineShow)
                keyTextPaint.color = if (pressed) Color.WHITE else titleColor
                val mainCenterY = if (smallLabel.isNotEmpty()) cy + dp(2.5f) else cy
                canvas.drawText(letter, cx, baselineForCenter(keyTextPaint, mainCenterY), keyTextPaint)
                if (smallLabel.isNotEmpty()) {
                    smallTextPaint.color = if (pressed) Color.WHITE else labelColor
                    canvas.drawText(
                        smallLabel,
                        cx,
                        baselineForCenter(smallTextPaint, top + keyHeight * 0.24f),
                        smallTextPaint
                    )
                }

                if (isTapKey) tapKeyRect.set(left, top, left + keyWidth, top + keyHeight)
                if (isLongKey) longKeyRect.set(left, top, left + keyWidth, top + keyHeight)
            }
        }

        if (balloonShow) {
            if (showTap && elapsed in TAP_START..TAP_END) {
                val anim = progress(elapsed, TAP_START, 90L)
                drawBalloon(canvas, "A", tapKeyRect, keyHeight, anim)
            }
            if (scenario == Scenario.ALL && longPressHolding) {
                val anim = progress(elapsed, longPressStart, 90L)
                drawBalloon(canvas, "E", longKeyRect, keyHeight, anim)
            }
        }

        if (showLongPress && longPressPressed && elapsed >= longPressEnd) {
            val popupKeys = arrayOf(smallLabelFor("E", numberLineShow), "e", "E")
            drawSelectionPopup(
                canvas = canvas,
                keyRect = longKeyRect,
                cellWidth = keyWidth * POPUP_CELL_WIDTH_RATIO,
                cellHeight = keyHeight,
                keyboardWidth = innerWidth,
                keyboardLeft = padding,
                keys = popupKeys,
                appear = progress(elapsed, longPressEnd, POPUP_APPEAR),
                popupElapsed = elapsed - longPressEnd
            )
        }

        captionPaint.color = labelColor
        captionPaint.textSize = max(10.5f * scaledDensity, dp(10f))
        val captionBaseline = height - padding - dp(1f)
        val on = context.getString(R.string.preview_on)
        val off = context.getString(R.string.preview_off)
        val caption = context.getString(
            R.string.preview_key_caption,
            if (balloonShow) on else off,
            longPressTimeout,
            if (numberLineShow) on else off
        )
        drawFittedText(canvas, caption, padding, captionBaseline, width - padding * 2f, captionPaint)
    }

    /**
     * 短按气泡：与真实键盘一致尺寸等于按键，整体位于按键上方、不与按键重叠。
     */
    private fun drawBalloon(canvas: Canvas, text: String, keyRect: RectF, keyHeight: Float, anim: Float) {
        if (keyRect.isEmpty) return
        val alpha = anim.coerceIn(0f, 1f)
        if (alpha <= 0f) return
        val scale = 0.92f + 0.08f * alpha
        val left = keyRect.left
        val right = keyRect.right
        val bottom = keyRect.top - dp(1f)
        val top = bottom - keyHeight
        val cx = keyRect.centerX()
        val cy = (top + bottom) / 2f
        canvas.save()
        canvas.translate(cx, bottom)
        canvas.scale(scale, scale)
        canvas.translate(-cx, -bottom)
        popupBgPaint.color = withAlpha(popupColor, alpha)
        rect.set(left, top, right, bottom)
        canvas.drawRoundRect(rect, dp(5f), dp(5f), popupBgPaint)
        balloonTextPaint.textSize = 13f * 1.2f * scaledDensity
        balloonTextPaint.color = withAlpha(titleColor, alpha)
        canvas.drawText(text, cx, baselineForCenter(balloonTextPaint, cy), balloonTextPaint)
        canvas.restore()
    }

    /**
     * 长按字符选择弹窗：复刻 PopupKeyboardUi 的列顺序、初始焦点列与底边对齐规则。
     */
    private fun drawSelectionPopup(canvas: Canvas, keyRect: RectF, cellWidth: Float, cellHeight: Float, keyboardWidth: Float, keyboardLeft: Float, keys: Array<String>, appear: Float, popupElapsed: Long) {
        if (keyRect.isEmpty || keys.isEmpty()) return
        val alpha = appear.coerceIn(0f, 1f)
        if (alpha <= 0f) return
        val columnCount = keys.size
        val leftSpace = keyRect.left - keyboardLeft
        val rightSpace = max(keyboardWidth - (keyRect.right - keyboardLeft), 0f)
        var focusColumn = (columnCount - 1) / 2
        while (cellWidth * focusColumn > leftSpace) focusColumn--
        while (cellWidth * (columnCount - focusColumn - 1) > rightSpace) focusColumn++
        val offsetX = (keyRect.width() - cellWidth) / 2f - cellWidth * focusColumn
        val popupLeft = keyRect.left + offsetX
        val popupBottom = keyRect.top - dp(1f)
        val popupTop = popupBottom - cellHeight
        val popupRight = popupLeft + columnCount * cellWidth

        val columnOrder = createColumnOrder(columnCount, focusColumn)
        val rightTarget = (focusColumn + 1).coerceAtMost(columnCount - 1)
        val leftTarget = (focusColumn - 1).coerceAtLeast(0)
        val focusPos = focusPositionAt(popupElapsed, focusColumn, rightTarget, leftTarget)
        val focusedColumn = focusPos.roundToInt().coerceIn(0, columnCount - 1)

        val scale = 0.88f + 0.12f * easeOut(alpha)
        val anchorX = keyRect.centerX()
        val anchorY = popupBottom
        canvas.save()
        canvas.translate(anchorX, anchorY)
        canvas.scale(scale, scale)
        canvas.translate(-anchorX, -anchorY)

        popupBgPaint.color = withAlpha(popupColor, alpha)
        rect.set(popupLeft, popupTop, popupRight, popupBottom)
        canvas.drawRoundRect(rect, dp(5f), dp(5f), popupBgPaint)

        popupTextPaint.textSize = 13f * 1.2f * scaledDensity
        popupBadgePaint.textSize = 7f * scaledDensity
        for (visualColumn in 0 until columnCount) {
            val label = keys[columnOrder[visualColumn]]
            val cellLeft = popupLeft + visualColumn * cellWidth
            val cellRight = cellLeft + cellWidth
            val focused = visualColumn == focusedColumn
            if (focused) {
                popupFocusPaint.color = withAlpha(accent, alpha)
                rect.set(cellLeft, popupTop, cellRight, popupBottom)
                canvas.drawRoundRect(rect, dp(5f), dp(5f), popupFocusPaint)
            }
            val textColor = if (focused) Color.WHITE else titleColor
            popupTextPaint.color = withAlpha(textColor, alpha)
            canvas.drawText(
                label,
                (cellLeft + cellRight) / 2f,
                baselineForCenter(popupTextPaint, (popupTop + popupBottom) / 2f),
                popupTextPaint
            )
            if (StringUtils.isDBCSymbol(label)) {
                popupBadgePaint.color = withAlpha(textColor, alpha * 0.85f)
                val fm = popupBadgePaint.fontMetrics
                canvas.drawText("半", cellRight - dp(3f), popupTop + dp(3f) - fm.ascent, popupBadgePaint)
            }
        }
        canvas.restore()
    }

    private fun focusPositionAt(t: Long, initial: Int, rightTarget: Int, leftTarget: Int): Float {
        return when {
            t < SLIDE1_START -> initial.toFloat()
            t < SLIDE1_END -> lerp(initial.toFloat(), rightTarget.toFloat(), easeInOut(progress(t, SLIDE1_START, SLIDE1_END - SLIDE1_START)))
            t < SLIDE2_START -> rightTarget.toFloat()
            t < SLIDE2_END -> lerp(rightTarget.toFloat(), leftTarget.toFloat(), easeInOut(progress(t, SLIDE2_START, SLIDE2_END - SLIDE2_START)))
            else -> leftTarget.toFloat()
        }
    }

    /**
     * 与 PopupContainerUi.createColumnOrder 相同的列分配：初始焦点列最优先，随后左右交替展开。
     */
    private fun createColumnOrder(columnCount: Int, initialFocus: Int): IntArray =
        IntArray(columnCount).also {
            var order = 0
            it[initialFocus] = order++
            for (i in 1 until columnCount * 2) {
                val sign = if (i % 2 == 0) -1 else 1
                val delta = (i / 2f).roundToInt()
                val nextColumn = initialFocus + sign * delta
                if (nextColumn !in 0..<columnCount) continue
                it[nextColumn] = order++
            }
        }

    /**
     * 与真实键盘的 KeyPreset / PopupSmallPreset 对齐：
     * 数字行开启时小字符为符号，关闭时为数字或符号（英文全键键盘）。
     */
    private fun smallLabelFor(letter: String, numberLine: Boolean): String = when (letter) {
        "Q" -> if (numberLine) "[" else "1"
        "W" -> if (numberLine) "]" else "2"
        "E" -> if (numberLine) "<" else "3"
        "R" -> if (numberLine) ">" else "4"
        "T" -> if (numberLine) "(" else "5"
        "A" -> if (numberLine) "､" else "-"
        "S" -> "/"
        "D" -> if (numberLine) "\\" else ":"
        "F" -> ";"
        "G" -> if (numberLine) "_" else "("
        else -> ""
    }

    private fun progress(elapsed: Long, start: Long, duration: Long): Float =
        if (duration <= 0L) 1f else ((elapsed - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    private fun easeInOut(value: Float): Float = value * value * (3f - 2f * value)

    private fun easeOut(value: Float): Float = 1f - (1f - value) * (1f - value)

    private fun lerp(start: Float, end: Float, fraction: Float): Float = start + (end - start) * fraction

    private fun blend(from: Int, to: Int, ratio: Float): Int {
        val r = (Color.red(from) * (1f - ratio) + Color.red(to) * ratio).toInt()
        val g = (Color.green(from) * (1f - ratio) + Color.green(to) * ratio).toInt()
        val b = (Color.blue(from) * (1f - ratio) + Color.blue(to) * ratio).toInt()
        return Color.rgb(r, g, b)
    }

    private fun withAlpha(color: Int, alpha: Float): Int =
        (color and 0x00FFFFFF) or (((alpha.coerceIn(0f, 1f) * 255f).toInt()) shl 24)

    private companion object {
        const val TAP_START = 160L
        const val TAP_END = 760L
        const val TAP_MID = (TAP_START + TAP_END) / 2L
        const val LONG_PRESS_START = 1080L
        const val LONG_PRESS_START_QUICK = 280L
        const val POPUP_APPEAR = 140L
        const val POPUP_HOLD = 1640L
        const val POPUP_CELL_WIDTH_RATIO = 0.68f
        const val SLIDE1_START = 380L
        const val SLIDE1_END = 660L
        const val SLIDE2_START = 860L
        const val SLIDE2_END = 1240L
    }
}
