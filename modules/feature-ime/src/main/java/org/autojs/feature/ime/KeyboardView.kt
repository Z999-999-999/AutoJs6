package org.autojs.feature.ime

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Programmatic keyboard for the IME's normal mode: simple pinyin with a
 * candidate bar, plus English / number / symbol pages. No layout XML and
 * no third-party keyboard code; keys are plain buttons so the whole IME
 * stays a few hundred KB (dictionary asset included).
 *
 * The view only reports key events through [Listener]; composing text and
 * committing live in [AutoJsImeService].
 */
class KeyboardView(context: Context) : LinearLayout(context) {

    interface Listener {
        /** A letter/digit/symbol key; [text] is what the key shows. */
        fun onKeyText(text: String, pinyin: Boolean)
        fun onDelete()
        fun onSpace()
        fun onEnter()

        /** Collapse the keyboard (candidate-bar ⌄, Sogou-style). */
        fun onHideKeyboard()
        fun onCandidate(word: String)

        /** Clipboard panel: tap an entry to commit it. */
        fun onClipboardCommit(text: String)
        fun onClipboardPin(text: String, pinned: Boolean)
        fun onClipboardDelete(text: String)
        fun onClipboardClear()
    }

    var listener: Listener? = null

    private val candidateBar: LinearLayout
    private val composingLabel: TextView
    private val keyRows: LinearLayout
    private val clipboardPanel: LinearLayout
    private val clipboardList: LinearLayout
    private val clipboardToggle: Button

    var clipboardShown: Boolean = false
        private set

    private enum class Page { PINYIN, ENGLISH, SYMBOLS }

    private var page = Page.PINYIN
    private var shifted = false

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.rgb(0xE8, 0xEA, 0xED))
        val pad = dp(4)
        setPadding(pad, pad, pad, pad)

        // Candidate bar: composing pinyin on the left, candidates scroll.
        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        composingLabel = TextView(context).apply {
            textSize = 15f
            setTextColor(Color.rgb(0x1A, 0x73, 0xE8))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), 0, dp(4), 0)
        }
        bar.addView(composingLabel)
        candidateBar = LinearLayout(context).apply { orientation = HORIZONTAL }
        bar.addView(
            HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(candidateBar)
            },
            LayoutParams(0, dp(44), 1f),
        )
        // Toolbar entry for the clipboard panel (Sogou-style).
        clipboardToggle = Button(context).apply {
            text = "剪贴板"
            textSize = 14f
            isAllCaps = false
            background = null
            setTextColor(Color.rgb(0x1A, 0x73, 0xE8))
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { showClipboard(!clipboardShown) }
        }
        bar.addView(clipboardToggle)
        // Collapse button: hide the keyboard after typing; tapping the
        // input field again brings it back (system behaviour).
        bar.addView(
            Button(context).apply {
                text = "⌄"
                textSize = 20f
                isAllCaps = false
                background = null
                contentDescription = "收起键盘"
                setTextColor(Color.rgb(0x5F, 0x63, 0x68))
                setPadding(dp(10), 0, dp(10), 0)
                setOnClickListener { listener?.onHideKeyboard() }
            },
        )
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, dp(44)))

        keyRows = LinearLayout(context).apply { orientation = VERTICAL }
        addView(keyRows)

        // Clipboard panel replaces the key rows while shown.
        clipboardList = LinearLayout(context).apply { orientation = VERTICAL }
        clipboardPanel = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = GONE
            val header = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(panelButton("⌨ 键盘") { showClipboard(false) })
            header.addView(
                TextView(context).apply {
                    text = "剪贴板（点选上屏，置顶为常用短语）"
                    textSize = 13f
                    setTextColor(Color.rgb(0x5F, 0x63, 0x68))
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            header.addView(panelButton("清空历史") { listener?.onClipboardClear() })
            addView(header, LayoutParams(LayoutParams.MATCH_PARENT, dp(40)))
            addView(
                ScrollView(context).apply { addView(clipboardList) },
                LayoutParams(LayoutParams.MATCH_PARENT, dp(216)),
            )
        }
        addView(clipboardPanel)
        rebuildKeys()
    }

    private fun panelButton(label: String, onClick: () -> Unit): Button =
        Button(context).apply {
            text = label
            textSize = 14f
            isAllCaps = false
            background = null
            setTextColor(Color.rgb(0x1A, 0x73, 0xE8))
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { onClick() }
        }

    fun showClipboard(show: Boolean) {
        clipboardShown = show
        clipboardPanel.visibility = if (show) VISIBLE else GONE
        keyRows.visibility = if (show) GONE else VISIBLE
        clipboardToggle.text = if (show) "键盘" else "剪贴板"
    }

    /** Renders clipboard entries; pinned entries carry a 📌 marker. */
    fun setClipboardEntries(entries: List<ClipboardEntry>) {
        clipboardList.removeAllViews()
        if (entries.isEmpty()) {
            clipboardList.addView(
                TextView(context).apply {
                    text = "暂无剪贴板记录，复制文字后会出现在这里"
                    textSize = 14f
                    setTextColor(Color.rgb(0x5F, 0x63, 0x68))
                    setPadding(dp(12), dp(16), dp(12), dp(16))
                },
            )
            return
        }
        for (entry in entries) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.WHITE)
                val m = dp(4)
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(48))
                    .apply { setMargins(m, m, m, 0) }
            }
            row.addView(
                TextView(context).apply {
                    text = (if (entry.pinned) "📌 " else "") + entry.text
                    textSize = 15f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(Color.rgb(0x20, 0x21, 0x24))
                    setPadding(dp(10), 0, dp(6), 0)
                    setOnClickListener { listener?.onClipboardCommit(entry.text) }
                },
                LayoutParams(0, LayoutParams.MATCH_PARENT, 1f),
            )
            row.addView(panelButton(if (entry.pinned) "取消置顶" else "置顶") {
                listener?.onClipboardPin(entry.text, !entry.pinned)
            })
            row.addView(panelButton("删除") {
                listener?.onClipboardDelete(entry.text)
            })
            clipboardList.addView(row)
        }
    }

    fun setComposing(text: String) {
        composingLabel.text = text
    }

    fun setCandidates(words: List<String>) {
        candidateBar.removeAllViews()
        for (word in words) {
            candidateBar.addView(
                Button(context).apply {
                    text = word
                    textSize = 17f
                    isAllCaps = false
                    background = null
                    setTextColor(Color.rgb(0x20, 0x21, 0x24))
                    setPadding(dp(10), 0, dp(10), 0)
                    setOnClickListener { listener?.onCandidate(word) }
                },
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT),
            )
        }
    }

    private fun rebuildKeys() {
        keyRows.removeAllViews()
        when (page) {
            Page.PINYIN, Page.ENGLISH -> {
                addRow("qwertyuiop".map { it.toString() })
                addRow("asdfghjkl".map { it.toString() }, sidePadding = true)
                addRow(
                    listOf("⇧") + "zxcvbnm".map { it.toString() } + listOf("⌫"),
                    weights = listOf(1.5f) + List(7) { 1f } + listOf(1.5f),
                )
            }
            Page.SYMBOLS -> {
                addRow("1234567890".map { it.toString() })
                addRow(listOf("，", "。", "？", "！", "、", "：", "；", "（", "）", "《"))
                addRow(
                    listOf("》", "@", "#", "¥", "%", "&", "*", "-", "+", "⌫"),
                    weights = List(9) { 1f } + listOf(1.5f),
                )
            }
        }
        // Bottom row: page switch / language / space / enter.
        val bottom = LinearLayout(context).apply { orientation = HORIZONTAL }
        bottom.addView(keyButton(if (page == Page.SYMBOLS) "拼音" else "123", 1.4f) {
            page = if (page == Page.SYMBOLS) Page.PINYIN else Page.SYMBOLS
            rebuildKeys()
        })
        bottom.addView(keyButton(if (page == Page.ENGLISH) "中" else "英", 1.2f) {
            page = if (page == Page.ENGLISH) Page.PINYIN else Page.ENGLISH
            rebuildKeys()
        })
        bottom.addView(keyButton(",", 1f) { listener?.onKeyText(",", false) })
        bottom.addView(keyButton("空格", 4f) { listener?.onSpace() })
        bottom.addView(keyButton(".", 1f) { listener?.onKeyText(".", false) })
        bottom.addView(keyButton("↵", 1.6f) { listener?.onEnter() })
        keyRows.addView(bottom)
    }

    private fun addRow(
        keys: List<String>,
        weights: List<Float> = List(keys.size) { 1f },
        sidePadding: Boolean = false,
    ) {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            if (sidePadding) {
                val p = dp(18)
                setPadding(p, 0, p, 0)
            }
        }
        keys.forEachIndexed { index, key ->
            row.addView(keyButton(display(key), weights.getOrElse(index) { 1f }) {
                when (key) {
                    "⌫" -> listener?.onDelete()
                    "⇧" -> {
                        shifted = !shifted
                        rebuildKeys()
                    }
                    else -> listener?.onKeyText(
                        if (shifted && key.length == 1 && key[0].isLetter()) {
                            key.uppercase()
                        } else {
                            key
                        },
                        page == Page.PINYIN && !shifted,
                    )
                }
                if (shifted && key != "⇧") {
                    shifted = false
                    rebuildKeys()
                }
            })
        }
        keyRows.addView(row)
    }

    private fun display(key: String): String =
        if (shifted && key.length == 1 && key[0].isLetter()) key.uppercase() else key

    private fun keyButton(label: String, weight: Float, onClick: () -> Unit): View =
        Button(context).apply {
            text = label
            textSize = if (label.length > 1) 14f else 18f
            isAllCaps = false
            setTextColor(Color.rgb(0x20, 0x21, 0x24))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(6).toFloat()
            }
            val m = dp(2)
            layoutParams = LayoutParams(0, dp(52), weight).apply {
                setMargins(m, m, m, m)
            }
            setPadding(0, 0, 0, 0)
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
