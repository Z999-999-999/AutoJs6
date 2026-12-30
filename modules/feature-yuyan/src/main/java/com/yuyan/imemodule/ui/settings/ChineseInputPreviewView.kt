package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.yuyan.imemodule.R
import com.yuyan.imemodule.data.theme.ThemeManager
import java.util.Calendar
import kotlin.math.max

class ChineseInputPreviewView(context: Context) : AnimatedPreviewView(context) {

    enum class Scenario { SHIJIAN, HELL }

    private var scenario = Scenario.SHIJIAN

    /** 由页面在对应开关变化时调用：预览只演示当前调整项相关的输入场景。 */
    fun showScenario(value: Scenario) {
        if (scenario != value) {
            scenario = value
            restart()
        }
    }

    var traditional = false
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var association = true
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var associationDate = true
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }
    var cnEnInput = false
        set(value) {
            if (field != value) {
                field = value
                restart()
            }
        }

    override val cycleDurationMs: Long = CYCLE_MS

    override fun idleTimeMs(): Long = when {
        scenario == Scenario.SHIJIAN && associationDate -> SELECT_AT + 120L
        association -> COMMIT_AT + 520L
        else -> COMMIT_AT + 260L
    }

    private val accent = context.getColor(R.color.settings_accent)
    private val fieldColor = context.getColor(R.color.settings_field)
    private val labelColor = context.getColor(R.color.settings_label)

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val candidatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
    }
    private val selectedCandidatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
        color = 0xFFFFFFFF.toInt()
    }
    private val composingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
    }
    private val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
    }
    private val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = android.graphics.Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
    }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
    }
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

        // 真实键盘中 composing 拼音位于候选栏上方，直接浮在键盘背景上，不在输入框里。
        val composingTop = padding
        val composingBottom = composingTop + dp(22f)
        val barTop = composingBottom + dp(2f)
        val barBottom = barTop + dp(42f)
        rect.set(padding, barTop, width - padding, barBottom)
        barPaint.color = theme.barColor
        canvas.drawRoundRect(rect, dp(8f), dp(8f), barPaint)

        val composing = composingText(elapsed)
        composingPaint.color = accent
        composingPaint.textSize = 13f * scaledDensity
        val composingStart = padding + dp(10f)
        val composingBaseline = baselineForCenter(composingPaint, (composingTop + composingBottom) / 2f)
        if (composing.isNotEmpty()) {
            canvas.drawText(composing, composingStart, composingBaseline, composingPaint)
        }
        if (elapsed in TYPING_START until COMMIT_AT && (elapsed / 480L) % 2L == 0L) {
            val cursorX = composingStart + composingPaint.measureText(composing) + dp(2f)
            val cursorHeight = dp(16f)
            val composingCenter = (composingTop + composingBottom) / 2f
            canvas.drawRect(
                cursorX,
                composingCenter - cursorHeight / 2f,
                cursorX + dp(1.6f),
                composingCenter + cursorHeight / 2f,
                cursorPaint
            )
        }

        candidatePaint.textSize = 17f * scaledDensity
        selectedCandidatePaint.textSize = 17f * scaledDensity
        tagTextPaint.textSize = 10f * scaledDensity
        val candidateBaseline = baselineForCenter(candidatePaint, (barTop + barBottom) / 2f)

        val tagText = if (elapsed >= COMMIT_AT && association) context.getString(R.string.preview_association_tag) else null
        val tagHorizontalPadding = dp(7f)
        val tagHeight = dp(18f)
        val tagWidth = if (tagText != null) tagTextPaint.measureText(tagText) + tagHorizontalPadding * 2f else 0f
        val tagLeft = width - padding - dp(8f) - tagWidth
        val rightLimit = if (tagText != null) tagLeft - dp(8f) else width - padding - dp(8f)

        var x = padding + dp(10f)
        when {
            elapsed < CANDIDATES_AT -> Unit
            elapsed < COMMIT_AT -> {
                val candidates = selectionCandidates()
                val primaryIndex = candidates.indexOf(primaryWord()).coerceAtLeast(0)
                val timeIndex = if (scenario == Scenario.SHIJIAN && associationDate) candidates.lastIndex else -1
                val appear = progress(elapsed, CANDIDATES_AT, 160L)
                val selectProgress = progress(elapsed, SELECT_AT, 180L)
                for ((index, word) in candidates.withIndex()) {
                    val selected = index == primaryIndex && selectProgress > 0f
                    val textWidth = (if (selected) selectedCandidatePaint else candidatePaint).measureText(word)
                    if (x + textWidth > rightLimit && index > 0) break
                    if (selected) {
                        highlightPaint.color = accent
                        highlightPaint.alpha = (selectProgress * 235f).toInt()
                        val padH = dp(8f)
                        rect.set(
                            x - padH,
                            barTop + dp(6f),
                            minOf(x + textWidth + padH, rightLimit + padH),
                            barBottom - dp(6f)
                        )
                        canvas.drawRoundRect(rect, dp(6f), dp(6f), highlightPaint)
                        selectedCandidatePaint.color = 0xFFFFFFFF.toInt()
                        canvas.drawText(word, x, candidateBaseline, selectedCandidatePaint)
                    } else {
                        candidatePaint.color = if (index == timeIndex) accent else theme.keyTextColor
                        candidatePaint.alpha = if (index == primaryIndex) 255 else (appear * 255f).toInt().coerceIn(0, 255)
                        canvas.drawText(word, x, candidateBaseline, candidatePaint)
                    }
                    x += textWidth + dp(14f)
                }
            }
            association -> {
                val words = associationWords()
                val tagAlpha = progress(elapsed, COMMIT_AT, 160L)
                for ((index, word) in words.withIndex()) {
                    val alpha = progress(elapsed, COMMIT_AT + index * ASSOC_STAGGER, 200L)
                    if (alpha <= 0f) continue
                    val textWidth = candidatePaint.measureText(word)
                    if (x + textWidth > rightLimit && index > 0) break
                    candidatePaint.color = theme.keyTextColor
                    candidatePaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
                    canvas.drawText(word, x, candidateBaseline + (1f - alpha) * dp(4f), candidatePaint)
                    x += textWidth + dp(16f)
                }
                if (tagText != null) {
                    val tagTop = (barTop + barBottom) / 2f - tagHeight / 2f
                    tagBgPaint.alpha = (tagAlpha * 255f).toInt().coerceIn(0, 255)
                    rect.set(tagLeft, tagTop, tagLeft + tagWidth, tagTop + tagHeight)
                    canvas.drawRoundRect(rect, tagHeight / 2f, tagHeight / 2f, tagBgPaint)
                    tagTextPaint.alpha = tagBgPaint.alpha
                    val tagBaseline = baselineForCenter(tagTextPaint, (barTop + barBottom) / 2f)
                    canvas.drawText(tagText, tagLeft + tagWidth / 2f, tagBaseline, tagTextPaint)
                }
            }
            else -> Unit
        }

        captionPaint.color = labelColor
        captionPaint.textSize = max(10.5f * scaledDensity, dp(10f))
        val captionBaseline = height - padding - dp(2f)
        val caption = captionText(elapsed)
        drawFittedText(canvas, caption, padding, captionBaseline, width - padding * 2f, captionPaint)
    }

    private fun inputPinyin(): String = if (scenario == Scenario.HELL) "hell" else "shijian"

    private fun splitIndex(): Int = if (scenario == Scenario.HELL) 2 else 3

    private fun composingText(elapsed: Long): String {
        if (elapsed < TYPING_START || elapsed >= COMMIT_AT) return ""
        val full = inputPinyin()
        val typed = (((elapsed - TYPING_START) / CHAR_INTERVAL_MS).toInt() + 1).coerceIn(0, full.length)
        return displayPinyin(typed)
    }

    private fun displayPinyin(typed: Int): String {
        if (typed <= 0) return ""
        val pinyin = inputPinyin()
        val split = splitIndex()
        if (typed <= split) return pinyin.substring(0, typed)
        return pinyin.substring(0, split) + "'" + pinyin.substring(split, typed)
    }

    private fun selectionCandidates(): List<String> {
        if (scenario == Scenario.HELL) {
            return buildList {
                if (cnEnInput) add("hell")
                add("合理了")
                add("喝了")
                add(if (traditional) "和樂" else "和乐")
            }
        }
        val words = if (traditional) listOf("時間", "實踐", "事件") else listOf("时间", "实践", "事件")
        return if (associationDate) words + currentTimeText() else words
    }

    private fun primaryWord(): String = when {
        scenario == Scenario.HELL -> "合理了"
        traditional -> "時間"
        else -> "时间"
    }

    private fun associationWords(): List<String> = when {
        scenario == Scenario.HELL && traditional -> listOf("嗎", "啊", "吧", "呢")
        scenario == Scenario.HELL -> listOf("吗", "啊", "吧", "呢")
        traditional -> listOf("長", "短", "緊", "段")
        else -> listOf("长", "短", "紧", "段")
    }

    private fun currentTimeText(): String {
        val calendar = Calendar.getInstance()
        return "${calendar.get(Calendar.HOUR_OF_DAY)}:${calendar.get(Calendar.MINUTE)}"
    }

    private fun currentDateText(): String {
        val calendar = Calendar.getInstance()
        return "${calendar.get(Calendar.MONTH) + 1}月${calendar.get(Calendar.DAY_OF_MONTH)}日"
    }

    private fun captionText(elapsed: Long): String = when {
        elapsed < CANDIDATES_AT -> context.getString(R.string.preview_typing_pinyin, inputPinyin())
        elapsed < COMMIT_AT -> context.getString(R.string.preview_choose_candidate, primaryWord())
        scenario == Scenario.SHIJIAN && associationDate && elapsed >= DATE_NOTE_AT ->
            context.getString(R.string.preview_datetime_shortcut, currentTimeText(), currentDateText())
        !association -> context.getString(R.string.preview_association_disabled)
        else -> context.getString(R.string.preview_association_enabled)
    }

    override fun onPreviewClick(x: Float, y: Float, elapsed: Long): Boolean = when {
        elapsed < CANDIDATES_AT -> {
            seekTo(CANDIDATES_AT + 120L)
            true
        }
        elapsed < COMMIT_AT -> {
            seekTo(COMMIT_AT + 80L)
            true
        }
        else -> false
    }

    private fun progress(elapsed: Long, start: Long, duration: Long): Float =
        ((elapsed - start).toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    private companion object {
        const val TYPING_START = 100L
        const val CHAR_INTERVAL_MS = 95L
        const val CANDIDATES_AT = 850L
        const val SELECT_AT = 1200L
        const val COMMIT_AT = 1600L
        const val ASSOC_STAGGER = 100L
        const val DATE_NOTE_AT = 2500L
        const val CYCLE_MS = 4600L
    }
}
