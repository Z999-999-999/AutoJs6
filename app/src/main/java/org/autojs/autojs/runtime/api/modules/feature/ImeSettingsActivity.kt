package org.autojs.autojs.runtime.api.modules.feature

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.autojs.feature.ime.ImeController

/**
 * 输入法设置页（搜狗式概念重排，借鉴布局不照搬资产/图标/皮肤；
 * 低饱和青绿 Material3，与本体新设计一致）。
 *
 * 首页一屏：紧凑状态卡（已启用/默认/脚本模式，红绿点）+ 常用功能
 * 宫格（键盘布局 26/9 键、主题皮肤、剪贴板、候选与联想、声音振动、
 * 用户词库，深链直达 Trime 二级页）+ 分类列表（键盘/输入/外观/
 * 剪贴板/声音与振动/词库/高级/关于）+ 脚本模式开关；底部常驻
 * 测试输入框，点开即弹键盘试打。开关即时生效，无保存按钮。
 * 逻辑不变：启用+设默认只需一次，脚本 ime.setScriptMode 控制脚本
 * 模式，脚本停止自动恢复正常模式。
 */
class ImeSettingsActivity : AppCompatActivity() {

    private lateinit var statusTitle: TextView
    private lateinit var statusLine: TextView
    private lateinit var enableButton: Button
    private lateinit var defaultButton: Button
    private lateinit var scriptModeSwitch: Switch
    private lateinit var testInput: EditText

    private val night: Boolean
        get() = (resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun c(light: String, dark: String): Int =
        Color.parseColor(if (night) dark else light)

    private val colBg get() = c("#F1F5F2", "#101714")
    private val colCard get() = c("#FFFFFF", "#18211D")
    private val colPrimary get() = c("#17211E", "#E6EFEB")
    private val colSecondary get() = c("#5D6D67", "#9DB0A8")
    private val colHint get() = c("#7A877F", "#7E9189")
    private val colInput get() = c("#E3EAE6", "#22302A")
    private val colAccent get() = c("#14746A", "#5FB8AA")
    private val colAccentDark get() = c("#0D5C54", "#5FB8AA")
    private val colSelected get() = c("#D7EBE5", "#1E3833")
    private val colGreen get() = c("#2E7D4F", "#7BC796")
    private val colRed get() = c("#B3403A", "#E08A84")
    private val colAmber get() = c("#B7791F", "#E0B45C")
    private val colDivider get() = c("#E1E9E4", "#26332D")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "输入法设置"

        fun card(tint: Boolean = false): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(if (tint) colSelected else colCard, 18)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }

        fun section(text: String) = TextView(this).apply {
            this.text = text
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colPrimary)
            setPadding(dp(4), dp(6), 0, dp(8))
        }

        fun body(text: String, size: Float = 13f) = TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(colSecondary)
            setLineSpacing(0f, 1.35f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        fun primaryButton(text: String) = Button(this).apply {
            this.text = text
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = rounded(colAccent, 999)
            setPadding(0, dp(12), 0, dp(12))
            minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        fun ghostButton(text: String) = Button(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(colAccentDark)
            background = rounded(colSelected, 999)
            setPadding(0, dp(12), 0, dp(12))
            minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }

        content.addView(TextView(this).apply {
            text = "输入法设置"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colPrimary)
            setPadding(dp(4), 0, 0, dp(2))
        })
        content.addView(body("${ImeController.displayName(this)} · 26 / 9 键拼音 + 脚本模式"))

        // ---- 状态卡（紧凑，红绿点；未就绪才显示引导按钮） ----
        val statusCard = card()
        statusTitle = TextView(this).apply {
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colPrimary)
            setPadding(dp(4), dp(4), 0, dp(2))
        }
        statusLine = TextView(this).apply {
            textSize = 13f
            setLineSpacing(0f, 1.4f)
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        statusCard.addView(statusTitle)
        statusCard.addView(statusLine)
        enableButton = primaryButton("① 去系统设置开启输入法").apply {
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        }
        defaultButton = ghostButton("② 选择默认输入法").apply {
            setOnClickListener {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        }
        statusCard.addView(enableButton)
        statusCard.addView(defaultButton)
        content.addView(statusCard)

        // ---- 常用功能宫格（搜狗式，深链直达二级页） ----
        content.addView(section("常用功能"))
        val gridCard = card()
        val gridItems = listOf(
            "键盘布局" to "schema",
            "主题皮肤" to "theme",
            "剪贴板" to "clipboard",
            "候选与联想" to "candidates",
            "声音振动" to "keyboard",
            "用户词库" to "userdict",
        )
        gridItems.chunked(3).forEach { rowItems ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            rowItems.forEach { (label, route) ->
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    minimumHeight = dp(64)
                    setPadding(dp(4), dp(10), dp(4), dp(10))
                    isClickable = true
                    isFocusable = true
                    contentDescription = label
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f,
                    )
                    setOnClickListener { openTrimeSettings(route) }
                }
                cell.addView(TextView(this).apply {
                    text = label.take(1)
                    textSize = 18f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(colAccentDark)
                    gravity = Gravity.CENTER
                    background = rounded(colSelected, 999)
                    val size = dp(40)
                    layoutParams = LinearLayout.LayoutParams(size, size)
                    setPadding(0, dp(7), 0, 0)
                })
                cell.addView(TextView(this).apply {
                    text = label
                    textSize = 13f
                    setTextColor(colPrimary)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, 0)
                })
                row.addView(cell)
            }
            gridCard.addView(row)
        }
        content.addView(gridCard)

        // ---- 分类列表 ----
        content.addView(section("设置分类"))
        val listCard = card().apply { setPadding(dp(6), dp(4), dp(6), dp(4)) }
        val categories = listOf(
            Triple("键盘设置", "布局高度 · 按键 · 声音与振动", "keyboard"),
            Triple("输入设置", "26 / 9 键方案 · 中英切换 · 联想建议", "general"),
            Triple("外观与主题", "主题皮肤 · 深色模式 · 字体", "theme"),
            Triple("剪贴板", "历史记录 · 置顶 · 粘贴后返回", "clipboard"),
            Triple("词库与用户词", "用户词典 · 方案词库", "userdict"),
            Triple("配置与同步", "数据目录 · 同步 · 导入导出", "profile"),
            Triple("高级设置", "界面模式 · 开发者与日志", "advanced"),
            Triple("关于", "版本与开源许可", "about"),
        )
        categories.forEachIndexed { index, (titleText, summary, route) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(10), dp(8), dp(6), dp(8))
                isClickable = true
                isFocusable = true
                contentDescription = titleText
                setOnClickListener { openTrimeSettings(route) }
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                )
            }
            texts.addView(TextView(this).apply {
                text = titleText
                textSize = 15f
                setTextColor(colPrimary)
            })
            texts.addView(TextView(this).apply {
                text = summary
                textSize = 12.5f
                setTextColor(colSecondary)
                setPadding(0, dp(2), 0, 0)
            })
            row.addView(texts)
            row.addView(TextView(this).apply {
                text = "›"
                textSize = 20f
                setTextColor(colHint)
                setPadding(dp(6), 0, dp(4), 0)
            })
            listCard.addView(row)
            if (index < categories.lastIndex) {
                listCard.addView(View(this).apply {
                    setBackgroundColor(colDivider)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(1),
                    ).apply { leftMargin = dp(10); rightMargin = dp(10) }
                })
            }
        }
        content.addView(listCard)

        // ---- 脚本模式（开关即时生效） ----
        content.addView(section("脚本模式（不弹键盘）"))
        val scriptCard = card(tint = true)
        scriptModeSwitch = Switch(this).apply {
            text = "脚本模式"
            textSize = 15f
            setTextColor(colPrimary)
            minHeight = dp(48)
            setPadding(dp(4), dp(6), 0, dp(6))
            // Solid teal track (platform tint renders washed out).
            thumbTintList = null
            trackTintList = null
            fun pill(fill: Int) = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(fill)
                cornerRadius = dp(999).toFloat()
                setSize(dp(52), dp(32))
            }
            trackDrawable = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), pill(c("#14746A", "#2F8A7D")))
                addState(intArrayOf(), pill(c("#C3CFC9", "#3A4A44")))
            }
            fun knob() = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(dp(1), c("#B9C8C0", "#54665E"))
                setSize(dp(26), dp(26))
            }
            thumbDrawable = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), knob())
                addState(intArrayOf(), knob())
            }
            switchMinWidth = dp(52)
            showText = false
            setOnCheckedChangeListener { _, checked ->
                if (checked != ImeController.isScriptMode(this@ImeSettingsActivity)) {
                    val ok = ImeController.setScriptMode(this@ImeSettingsActivity, checked)
                    if (!ok) {
                        Toast.makeText(
                            this@ImeSettingsActivity,
                            ImeController.getErrorMsg() ?: "切换脚本模式失败",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    refresh()
                }
            }
        }
        scriptCard.addView(scriptModeSwitch)
        scriptCard.addView(body(
            "云控任务运行期间自动开启：键盘不弹出，脚本用 " +
                "ime.inputText() 直接输入文字；任务结束自动恢复正常键盘。\n" +
                "脚本里用 ime.setScriptMode(true) 开启、" +
                "ime.inputText(\"哈哈哈\") 输入、ime.pressEnter() 发送；" +
                "脚本停止或异常时自动恢复正常模式。"))
        content.addView(scriptCard)

        // ---- 底部常驻测试输入框 ----
        val testBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colCard)
            setPadding(dp(16), dp(10), dp(16), dp(12))
        }
        testInput = EditText(this).apply {
            hint = "点这里试打键盘（工具栏有「剪贴板」）"
            textSize = 15f
            setTextColor(colPrimary)
            setHintTextColor(colHint)
            background = rounded(colInput, 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        testBar.addView(testInput)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colBg)
        }
        root.addView(
            ScrollView(this).apply {
                isFillViewport = true
                addView(content)
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )
        root.addView(testBar)
        setContentView(root)
    }

    private fun openTrimeSettings(route: String? = null) {
        runCatching {
            startActivity(
                Intent().setClassName(
                    packageName,
                    "com.osfans.trime.ui.main.MainActivity",
                ).apply {
                    if (route != null) {
                        putExtra("org.autojs.trime.EXTRA_ROUTE_NAME", route)
                    }
                },
            )
        }.onFailure {
            Toast.makeText(
                this,
                "无法打开键盘设置（此应用未包含输入法模块）",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        if (!::statusTitle.isInitialized) return
        val enabled = ImeController.isEnabledIme(this)
        val isDefault = ImeController.isDefaultIme(this)
        val anyDefault = ImeController.isAnyAutoJsDefaultIme(this)
        val script = ImeController.isScriptMode(this)
        statusTitle.text = when {
            script && anyDefault -> "脚本模式（不弹键盘）"
            isDefault -> "输入法已就绪"
            anyDefault -> "其他 AutoJs 输入法为默认（跨包直输可用）"
            !enabled -> "输入法未开启"
            else -> "输入法未设为默认"
        }
        // Per-item dot colors: one whole-line color painted every dot
        // red whenever any single item was not ready (e.g. enabled +
        // normal mode showed red just because this app was not the
        // default IME). Ready = green, not ready = red, script mode =
        // amber (active but keyboard intentionally hidden).
        statusLine.text = SpannableStringBuilder().apply {
            fun item(label: String, dotColor: Int) {
                val start = length
                append("●")
                setSpan(ForegroundColorSpan(dotColor), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append(" $label")
            }
            item(if (enabled) "已开启" else "未开启", if (enabled) colGreen else colRed)
            append("　")
            item(
                when {
                    isDefault -> "已设为默认"
                    anyDefault -> "跨包直输可用"
                    else -> "未设为默认"
                },
                if (anyDefault) colGreen else colRed,
            )
            append("　")
            item(if (script) "脚本模式" else "正常模式", if (script) colAmber else colGreen)
            if (!anyDefault) {
                append("\n首次使用只需开启并设为默认一次，之后跑脚本不用再切换。")
            } else if (!isDefault) {
                append("\n当前默认是其他 AutoJs 应用的输入法，脚本直输跨包可用，无需切换。")
            }
        }
        statusLine.setTextColor(colSecondary)
        enableButton.visibility = if (enabled) View.GONE else View.VISIBLE
        defaultButton.visibility = if (anyDefault) View.GONE else View.VISIBLE
        if (::scriptModeSwitch.isInitialized &&
            scriptModeSwitch.isChecked != script) {
            scriptModeSwitch.isChecked = script
        }
    }
}
