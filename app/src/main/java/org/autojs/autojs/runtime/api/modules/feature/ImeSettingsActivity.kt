package org.autojs.autojs.runtime.api.modules.feature

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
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
 * 输入法设置页 (设计稿 p6, 低饱和青绿 Material3): drawer + packaged-app
 * settings share this page. 状态卡(启用/默认/脚本模式) + 26/9键切换
 * 说明 + 剪贴板明显入口 + Trime 键盘设置中文入口. Keyboard itself is
 * Trime (toolbar 剪贴板/设置中文, b472c76/13caf5f) — not rebuilt here.
 * Logic preserved: enable + set default once, scripts toggle script
 * mode (ime.setScriptMode), script stop restores normal mode.
 */
class ImeSettingsActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var enableRow: TextView
    private lateinit var defaultRow: TextView
    private lateinit var scriptModeSwitch: Switch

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
    private val colTintCard get() = c("#EEF6F2", "#1E3833")
    private val colGreen get() = c("#2E7D4F", "#7BC796")
    private val colRed get() = c("#B3403A", "#E08A84")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, radiusPx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = radiusPx.toFloat()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "输入法"

        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(colBg)
        }
        fun card(tint: Boolean = false): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(if (tint) colTintCard else colCard, dp(18))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }
        fun section(text: String) = TextView(this).apply {
            this.text = text; textSize = 15f
            typeface = Typeface.DEFAULT_BOLD; setTextColor(colPrimary)
            setPadding(dp(4), dp(8), 0, dp(8))
        }
        fun body(text: String, size: Float = 13f) = TextView(this).apply {
            this.text = text; textSize = size; setTextColor(colSecondary)
            setLineSpacing(0f, 1.35f); setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        fun primaryButton(text: String) = Button(this).apply {
            this.text = text; textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE); background = rounded(colAccent, dp(999))
            setPadding(0, dp(12), 0, dp(12)); minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        fun ghostButton(text: String) = Button(this).apply {
            this.text = text; textSize = 15f
            setTextColor(colAccentDark); background = rounded(colSelected, dp(999))
            setPadding(0, dp(12), 0, dp(12)); minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        root.addView(TextView(this).apply {
            text = "输入法"; textSize = 20f
            typeface = Typeface.DEFAULT_BOLD; setTextColor(colPrimary)
            setPadding(dp(4), 0, 0, dp(2))
        })
        root.addView(body("${ImeController.displayName(this)} · 26 / 9 键拼音 + 脚本模式"))

        // ---- 状态卡 ----
        val statusCard = card()
        statusView = TextView(this).apply {
            textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(colPrimary)
        }
        statusCard.addView(statusView)
        enableRow = body("")
        defaultRow = body("")
        statusCard.addView(enableRow)
        statusCard.addView(defaultRow)
        root.addView(statusCard)

        // ---- 启用 / 设默认 ----
        root.addView(section("启用输入法（只需一次）"))
        val enableCard = card()
        enableCard.addView(body(
            "首次使用只需在系统设置里开启并设为默认输入法一次，" +
                "之后跑脚本不用再切换，也不会忘记切回来。"))
        enableCard.addView(primaryButton("① 去系统设置开启输入法").apply {
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        })
        enableCard.addView(ghostButton("② 选择默认输入法").apply {
            setOnClickListener {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        })
        root.addView(enableCard)

        // ---- 26/9 键 + 剪贴板 + Trime 设置 ----
        root.addView(section("键盘与剪贴板"))
        val kbCard = card()
        kbCard.addView(body(
            "26 键全拼 / 9 键拼音在键盘设置里切换（方案：全拼 / 九键），" +
                "键盘工具栏有「剪贴板」「设置」「符号」「表情」中文入口；" +
                "剪贴板历史/置顶各 50 条，点选上屏。"))
        kbCard.addView(primaryButton("剪贴板 · 键盘工具栏入口").apply {
            contentDescription = "打开键盘试用剪贴板入口"
            setOnClickListener {
                Toast.makeText(
                    this@ImeSettingsActivity,
                    "点下方输入框弹出键盘，再点工具栏「剪贴板」",
                    Toast.LENGTH_LONG,
                ).show()
            }
        })
        kbCard.addView(EditText(this).apply {
            hint = "点这里弹出键盘，工具栏点「剪贴板」/「设置」"
            textSize = 15f; setTextColor(colPrimary); setHintTextColor(colHint)
            background = rounded(colInput, dp(14))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        })
        kbCard.addView(ghostButton("键盘设置（26 / 9 键 · 主题 · 剪贴板）").apply {
            contentDescription = "打开 Trime 键盘设置"
            setOnClickListener { openTrimeSettings() }
        })
        root.addView(kbCard)

        // ---- 脚本模式 ----
        root.addView(section("脚本模式（不弹键盘）"))
        val scriptCard = card(tint = true)
        scriptModeSwitch = Switch(this).apply {
            text = "脚本模式"
            textSize = 15f; setTextColor(colPrimary)
            setPadding(dp(4), dp(6), 0, dp(6))
            setOnCheckedChangeListener { _, checked ->
                if (checked != ImeController.isScriptMode()) {
                    ImeController.setScriptMode(checked)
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
        root.addView(scriptCard)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(colBg); addView(root)
        })
    }

    private fun openTrimeSettings() {
        runCatching {
            startActivity(Intent().setClassName(
                packageName, "com.osfans.trime.ui.main.MainActivity"))
        }.onFailure {
            Toast.makeText(this, "无法打开键盘设置（此应用未包含输入法模块）",
                Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        if (!::statusView.isInitialized) return
        statusView.text = "当前状态：${ImeController.statusText(this)}"
        val enabled = ImeController.isEnabledIme(this)
        val isDefault = ImeController.isDefaultIme(this)
        enableRow.text = if (enabled) "● 已开启输入法" else "● 未开启：点下方 ① 去系统设置开启"
        enableRow.setTextColor(if (enabled) colGreen else colRed)
        defaultRow.text = when {
            isDefault && ImeController.isScriptMode() ->
                "● 已设为默认 · 脚本模式（不弹键盘，脚本直输）"
            isDefault -> "● 已设为默认输入法 · 正常模式（拼音键盘）"
            else -> "● 未设为默认：点下方 ② 选择默认输入法（脚本直输需要）"
        }
        defaultRow.setTextColor(if (isDefault) colGreen else colRed)
        if (::scriptModeSwitch.isInitialized &&
            scriptModeSwitch.isChecked != ImeController.isScriptMode()) {
            scriptModeSwitch.isChecked = ImeController.isScriptMode()
        }
    }
}
