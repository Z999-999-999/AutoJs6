package com.yuyan.imemodule.ui.settings

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import com.yuyan.imemodule.R
import com.yuyan.imemodule.view.preference.ManagedPreference
import com.yuyan.imemodule.view.widget.FeedbackSlider
import splitties.resources.styledDrawable
import kotlin.math.roundToInt

internal fun Context.sdp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

private fun Context.sdpF(value: Float): Int = (value * resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

class SettingsPage(val context: Context, val root: LinearLayout) {

    val accent: Int = context.getColor(R.color.settings_accent)
    val track: Int = context.getColor(R.color.settings_track)
    val trackOff: Int = context.getColor(R.color.settings_track_off)
    val field: Int = context.getColor(R.color.settings_field)
    val cardColor: Int = context.getColor(R.color.settings_card)
    val label: Int = context.getColor(R.color.settings_label)
    val titleColor: Int = context.getColor(R.color.settings_title)
    val separator: Int = context.getColor(R.color.settings_separator)

    private val bindings = mutableListOf<() -> Unit>()
    private val previews = mutableListOf<AnimatedPreviewView>()
    private var currentPreview: AnimatedPreviewView? = null

    fun addBinding(block: () -> Unit) {
        bindings.add(block)
        block()
    }

    fun refreshBindings() {
        bindings.forEach { it() }
    }

    /** 只播放当前条目对应的预览，其他预览停止并回到静止帧。 */
    fun activatePreview(preview: AnimatedPreviewView?) {
        previews.forEach { other ->
            if (other !== preview && other.isPlaying) other.stop()
        }
        if (preview != null && !preview.isPlaying) preview.play()
    }

    fun stopPreviews() {
        previews.forEach { it.stop() }
    }

    fun space(heightDp: Int = 8): View {
        val spacer = View(context)
        root.addView(spacer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.sdp(heightDp)))
        return spacer
    }

    fun appHeader(iconRes: Int, name: CharSequence, version: CharSequence) {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, context.sdp(28), 0, context.sdp(6))
        }
        val iconSize = context.sdp(76)
        column.addView(
            ImageView(context).apply {
                setImageResource(iconRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
            },
            LinearLayout.LayoutParams(iconSize, iconSize)
        )
        column.addView(
            TextView(context).apply {
                text = name
                textSize = 18f
                setTextColor(titleColor)
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(0, context.sdp(8), 0, 0)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        column.addView(
            TextView(context).apply {
                text = version
                textSize = 13f
                setTextColor(label)
                gravity = Gravity.CENTER
                setPadding(0, context.sdp(4), 0, 0)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        root.addView(column, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    fun footnote(@StringRes text: Int) {
        root.addView(
            TextView(context).apply {
                this.text = context.getString(text)
                textSize = 12f
                setTextColor(label)
                setLineSpacing(0f, 1.3f)
                setPadding(context.sdp(28), context.sdp(10), context.sdp(28), 0)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
    }

    fun sectionTitle(
        @StringRes title: Int,
        @StringRes action: Int? = null,
        onAction: (() -> Unit)? = null
    ) {
        if (action == null) {
            root.addView(
                TextView(context).apply {
                    text = context.getString(title)
                    textSize = 13f
                    setTextColor(label)
                    setPadding(context.sdp(28), context.sdp(18), context.sdp(28), context.sdp(8))
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            return
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.sdp(28), context.sdp(18), context.sdp(20), context.sdp(8))
        }
        row.addView(
            TextView(context).apply {
                text = context.getString(title)
                textSize = 13f
                setTextColor(label)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        row.addView(
            TextView(context).apply {
                text = context.getString(action)
                textSize = 13f
                setTextColor(accent)
                setPadding(context.sdp(8), context.sdp(4), context.sdp(8), context.sdp(4))
                background = context.styledDrawable(android.R.attr.selectableItemBackgroundBorderless)
                setOnClickListener { onAction?.invoke() }
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        root.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun createCard(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.settings_card_bg)
        clipToOutline = true
    }

    private fun addCardView(card: View) {
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = context.sdp(12)
            rightMargin = context.sdp(12)
        }
        root.addView(card, lp)
    }

    fun card(vararg rows: View): View {
        val card = createCard()
        rows.forEachIndexed { index, row ->
            if (index > 0) card.addView(divider())
            card.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        addCardView(card)
        return card
    }

    fun previewCard(
        content: View,
        paddingDp: Int = 12,
        rows: SettingsPage.() -> List<View> = { emptyList() }
    ): View {
        val animated = content as? AnimatedPreviewView
        if (animated != null) {
            if (animated !in previews) previews.add(animated)
            animated.onRequestActivate = { activatePreview(animated) }
        }
        currentPreview = animated
        val card = createCard()
        val previewContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.sdp(paddingDp), context.sdp(paddingDp), context.sdp(paddingDp), context.sdp(paddingDp))
        }
        previewContainer.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(previewContainer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val rowViews = rows()
        rowViews.forEach { row ->
            card.addView(divider())
            card.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = context.sdp(12)
            rightMargin = context.sdp(12)
        }
        root.addView(card, lp)
        return card
    }

    private fun divider(): View = View(context).apply {
        setBackgroundColor(separator)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.sdpF(0.5f)).apply {
            leftMargin = context.sdp(16)
            rightMargin = context.sdp(16)
        }
    }

    private fun rowContainer(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.sdp(16), context.sdp(12), context.sdp(16), context.sdp(12))
        minimumHeight = context.sdp(56)
    }

    private fun titleBlock(@StringRes title: Int, @StringRes subtitle: Int? = null): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(context).apply {
                text = context.getString(title)
                textSize = 16f
                setTextColor(titleColor)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (subtitle != null) {
                addView(TextView(context).apply {
                    text = context.getString(subtitle)
                    textSize = 13f
                    setTextColor(label)
                    setPadding(0, context.sdp(2), 0, 0)
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
        }

    private fun chevron(): ImageView = ImageView(context).apply {
        setImageResource(R.drawable.ic_settings_chevron_right)
        setColorFilter(label)
        layoutParams = LinearLayout.LayoutParams(context.sdp(18), context.sdp(18)).apply {
            leftMargin = context.sdp(4)
        }
    }

    private fun rippleBackground(): android.graphics.drawable.Drawable? =
        context.styledDrawable(android.R.attr.selectableItemBackground)

    private fun styleSwitch(switch: SwitchCompat) {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        switch.trackTintList = ColorStateList(states, intArrayOf(accent, trackOff))
        switch.thumbTintList = ColorStateList(states, intArrayOf(Color.WHITE, Color.WHITE))
    }

    fun switchRow(
        @StringRes title: Int,
        pref: ManagedPreference.PBool,
        @StringRes summary: Int? = null,
        resetDefault: Boolean = true,
        enableWhen: (() -> Boolean)? = null,
        onAfterChange: ((Boolean) -> Unit)? = null,
        onReset: (() -> Unit)? = null
    ): View {
        val preview = currentPreview
        val row = rowContainer().apply { background = rippleBackground() }
        val titles = titleBlock(title, summary)
        row.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val switch = SwitchCompat(context).apply {
            styleSwitch(this)
        }
        row.addView(switch, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = context.sdp(8)
        })

        fun sync() {
            val enabled = enableWhen?.invoke() ?: true
            row.alpha = if (enabled) 1f else 0.45f
            row.isEnabled = enabled
            switch.isEnabled = enabled
            val checked = pref.getValue()
            switch.setOnCheckedChangeListener(null)
            switch.isChecked = checked
            switch.setOnCheckedChangeListener { _, isChecked ->
                if (!row.isEnabled) return@setOnCheckedChangeListener
                if (isChecked != pref.getValue()) {
                    pref.setValue(isChecked)
                    onAfterChange?.invoke(isChecked)
                    activatePreview(preview)
                }
            }
        }

        if (resetDefault) {
            row.setOnLongClickListener {
                AlertDialog.Builder(context)
                    .setTitle(title)
                    .setMessage(R.string.whether_reset_switch_preference)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.reset) { _, _ ->
                        pref.setValue(pref.defaultValue)
                        sync()
                        onReset?.invoke()
                        activatePreview(preview)
                    }
                    .show()
                true
            }
        }
        addBinding { sync() }
        return row
    }

    fun <T : Any> choiceRow(@StringRes title: Int, pref: ManagedPreference.PStringLike<T>, options: List<T>, @StringRes labels: List<Int>, @StringRes optionSummaries: List<Int>? = null,
        @StringRes subtitle: Int? = null, enableWhen: (() -> Boolean)? = null
    ): View = choiceRowInternal(title = title, getValue = { pref.getValue() }, setValue = { pref.setValue(it) }, options = options,
        labelTexts = labels.map { context.getString(it) }, summaryTexts = optionSummaries?.map { context.getString(it) }, subtitle = subtitle, enableWhen = enableWhen)

    fun stringChoiceRow(@StringRes title: Int, getValue: () -> String, setValue: (String) -> Unit, optionValues: List<String>, labelTexts: List<String>, @StringRes subtitle: Int? = null, enableWhen: (() -> Boolean)? = null
    ): View = choiceRowInternal(title = title, getValue = getValue, setValue = setValue, options = optionValues, labelTexts = labelTexts, summaryTexts = null, subtitle = subtitle, enableWhen = enableWhen)

    private fun <T : Any> choiceRowInternal(@StringRes title: Int, getValue: () -> T, setValue: (T) -> Unit, options: List<T>, labelTexts: List<String>, summaryTexts: List<String>?, @StringRes subtitle: Int?, enableWhen: (() -> Boolean)?): View {
        val preview = currentPreview
        val row = rowContainer().apply { background = rippleBackground() }
        val titles = titleBlock(title, subtitle)
        row.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val valueView = TextView(context).apply {
            textSize = 14f
            setTextColor(label)
            maxLines = 1
        }
        row.addView(valueView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = context.sdp(8)
        })
        row.addView(chevron())

        fun sync() {
            val enabled = enableWhen?.invoke() ?: true
            row.alpha = if (enabled) 1f else 0.45f
            row.isEnabled = enabled
            val index = options.indexOf(getValue())
            valueView.text = if (index >= 0) labelTexts[index] else ""
        }

        row.setOnClickListener {
            if (!row.isEnabled) return@setOnClickListener
            val entries = Array<CharSequence>(options.size) { index ->
                val labelText = labelTexts[index]
                val summaryText = summaryTexts?.getOrNull(index)
                if (summaryText == null) {
                    labelText
                } else {
                    SpannableStringBuilder().apply {
                        append(labelText)
                        setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        append('\n')
                        val start = length
                        append(summaryText)
                        setSpan(RelativeSizeSpan(0.8f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        setSpan(ForegroundColorSpan(label), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
            val selected = options.indexOf(getValue())
            AlertDialog.Builder(context)
                .setTitle(title)
                .setSingleChoiceItems(entries, selected) { dialog, which ->
                    setValue(options[which])
                    dialog.dismiss()
                    sync()
                    activatePreview(preview)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        addBinding { sync() }
        return row
    }

    fun <T : Any> chipsRow(@StringRes title: Int, pref: ManagedPreference.PStringLike<T>, options: List<T>, @StringRes labels: List<Int>, @StringRes subtitle: Int? = null,
                           enableWhen: (() -> Boolean)? = null, onChanged: ((T) -> Unit)? = null): View = chipsRowInternal(title = title, getValue = { pref.getValue() }, setValue = { pref.setValue(it) },
        options = options, labels = labels, subtitle = subtitle, enableWhen = enableWhen, onChanged = onChanged)

    fun <T : Any> selectionChipsRow(@StringRes title: Int, getValue: () -> T, setValue: (T) -> Unit, options: List<T>, @StringRes labels: List<Int>, @StringRes subtitle: Int? = null,
                                    enableWhen: (() -> Boolean)? = null, onChanged: ((T) -> Unit)? = null): View = chipsRowInternal(
        title = title, getValue = getValue, setValue = setValue, options = options, labels = labels, subtitle = subtitle, enableWhen = enableWhen, onChanged = onChanged)

    private fun <T : Any> chipsRowInternal(@StringRes title: Int, getValue: () -> T, setValue: (T) -> Unit, options: List<T>, @StringRes labels: List<Int>, @StringRes subtitle: Int?, enableWhen: (() -> Boolean)?, onChanged: ((T) -> Unit)?): View {
        val preview = currentPreview
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.sdp(16), context.sdp(12), context.sdp(16), context.sdp(12))
        }
        row.addView(titleBlock(title, subtitle), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val chipRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val chips = options.mapIndexed { index, option ->
            TextView(context).apply {
                text = context.getString(labels[index])
                gravity = Gravity.CENTER
                textSize = 13f
                maxLines = 1
                setPadding(context.sdp(4), context.sdp(8), context.sdp(4), context.sdp(8))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) leftMargin = context.sdp(5)
                }
            }
        }
        chips.forEach { chipRow.addView(it) }
        row.addView(chipRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.sdp(10)
        })

        fun sync() {
            val enabled = enableWhen?.invoke() ?: true
            row.alpha = if (enabled) 1f else 0.45f
            val current = getValue()
            options.forEachIndexed { index, option ->
                val chip = chips[index]
                val selected = option == current
                chip.isEnabled = enabled
                chip.isSelected = selected
                chip.setBackgroundResource(if (selected) R.drawable.settings_chip_selected_bg else R.drawable.settings_chip_bg)
                chip.setTextColor(if (selected) Color.WHITE else titleColor)
            }
        }

        options.forEachIndexed { index, option ->
            chips[index].setOnClickListener {
                if ((enableWhen?.invoke() ?: true) && getValue() != option) {
                    setValue(option)
                    onChanged?.invoke(option)
                    sync()
                    activatePreview(preview)
                }
            }
        }
        addBinding { sync() }
        return row
    }

    fun sliderRow(@StringRes title: Int, pref: ManagedPreference.PInt, min: Int, max: Int, step: Int = 1, unit: String = "",
        tickLabels: Array<String>? = null, defaultLabel: String? = null, enableWhen: (() -> Boolean)? = null, onPreviewStart: (() -> Unit)? = null, onPreview: ((Int) -> Unit)? = null, onCommit: ((Int) -> Unit)? = null): View = valueSliderRow(
        title = title,
        getValue = { pref.getValue() },
        defaultValue = pref.defaultValue,
        min = min,
        max = max,
        step = step,
        unit = unit,
        tickLabels = tickLabels,
        defaultLabel = defaultLabel,
        enableWhen = enableWhen,
        onPreviewStart = onPreviewStart,
        onPreview = onPreview,
        onCommit = onCommit,
        setValue = { pref.setValue(it) }
    )

    fun valueSliderRow(@StringRes title: Int, getValue: () -> Int, defaultValue: Int?, min: Int, max: Int, step: Int = 1, unit: String = "", tickLabels: Array<String>? = null, defaultLabel: String? = null,
                       enableWhen: (() -> Boolean)? = null, onPreviewStart: (() -> Unit)? = null, onPreview: ((Int) -> Unit)? = null, onCommit: ((Int) -> Unit)? = null, setValue: (Int) -> Unit): View {
        val preview = currentPreview
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.sdp(16), context.sdp(12), context.sdp(16), context.sdp(10))
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = context.getString(title)
            textSize = 16f
            setTextColor(titleColor)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val valueView = TextView(context).apply {
            textSize = 14f
            setTextColor(label)
        }
        header.addView(valueView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = context.sdp(8)
        })
        row.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val slider = FeedbackSlider(context).apply {
            minValue = min.toFloat()
            maxValue = max.toFloat()
            this.step = step.toFloat()
            accentColor = this@SettingsPage.accent
            trackColor = this@SettingsPage.track
            labelColor = this@SettingsPage.label
            if (!tickLabels.isNullOrEmpty()) {
                labels = tickLabels
            }
        }
        row.addView(slider, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.sdp(6)
        })

        fun updateValueText(value: Int) {
            valueView.text = "$value$unit"
        }

        val resetView = TextView(context).apply {
            text = defaultLabel ?: context.getString(R.string.reset)
            textSize = 12f
            setTextColor(accent)
            setPadding(context.sdp(8), context.sdp(2), context.sdp(2), context.sdp(2))
        }
        header.addView(resetView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = context.sdp(6)
        })

        fun applyFromValue() {
            val current = getValue().coerceIn(min, max)
            slider.value = current.toFloat()
            updateValueText(current)
            resetView.visibility = if (defaultValue != null && current != defaultValue) View.VISIBLE else View.GONE
            onPreview?.invoke(current)
        }
        resetView.setOnClickListener {
            defaultValue?.let {
                setValue(it)
                applyFromValue()
                onPreviewStart?.invoke()
                activatePreview(preview)
            }
        }

        slider.onValueChanged = onValueChanged@{ value, fromUser, settled ->
            if (!fromUser) return@onValueChanged
            val current = value.roundToInt().coerceIn(min, max)
            updateValueText(current)
            onPreviewStart?.invoke()
            onPreview?.invoke(current)
            activatePreview(preview)
            if (settled) {
                if (getValue() != current) setValue(current)
                resetView.visibility = if (defaultValue != null && current != defaultValue) View.VISIBLE else View.GONE
                onCommit?.invoke(current)
            }
        }

        fun sync() {
            val enabled = enableWhen?.invoke() ?: true
            row.alpha = if (enabled) 1f else 0.45f
            slider.isEnabled = enabled
            // 行级透明度已表达禁用态，避免滑块自身再乘一次透明度
            slider.alpha = 1f
            resetView.isEnabled = enabled
            applyFromValue()
        }
        addBinding { sync() }
        return row
    }

    fun navRow(
        @StringRes title: Int,
        @StringRes summary: Int? = null,
        summaryText: String? = null,
        onClick: () -> Unit
    ): View {
        val row = rowContainer().apply { background = rippleBackground() }
        val titles = titleBlock(title, summary)
        if (summary == null && !summaryText.isNullOrEmpty()) {
            titles.addView(TextView(context).apply {
                text = summaryText
                textSize = 13f
                setTextColor(label)
                setPadding(0, context.sdp(2), 0, 0)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        row.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(chevron())
        row.setOnClickListener { onClick() }
        return row
    }

    fun valueRow(@StringRes title: Int, value: () -> CharSequence, @StringRes subtitle: Int? = null, enableWhen: (() -> Boolean)? = null, onClick: () -> Unit): View {
        val preview = currentPreview
        val row = rowContainer().apply { background = rippleBackground() }
        row.addView(titleBlock(title, subtitle), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val valueView = TextView(context).apply {
            textSize = 14f
            setTextColor(label)
            maxLines = 1
        }
        row.addView(valueView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = context.sdp(8)
        })
        row.addView(chevron())

        fun sync() {
            val enabled = enableWhen?.invoke() ?: true
            row.alpha = if (enabled) 1f else 0.45f
            row.isEnabled = enabled
            valueView.text = value()
        }
        row.setOnClickListener {
            if (row.isEnabled) {
                onClick()
                activatePreview(preview)
            }
        }
        addBinding { sync() }
        return row
    }

    fun infoRow(title: CharSequence, value: CharSequence, onClick: (() -> Unit)? = null): View {
        val row = rowContainer()
        if (onClick != null) {
            row.background = rippleBackground()
            row.setOnClickListener { onClick() }
        }
        row.addView(TextView(context).apply {
            text = title
            textSize = 16f
            setTextColor(titleColor)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(context).apply {
            text = value
            textSize = 14f
            setTextColor(label)
            gravity = Gravity.END
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = context.sdp(8)
        })
        if (onClick != null) row.addView(chevron())
        return row
    }
}
