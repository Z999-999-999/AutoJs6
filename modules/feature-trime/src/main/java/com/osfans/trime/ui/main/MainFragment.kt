/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ui.main

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import com.osfans.trime.R
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.theme.ThemeManager
import com.osfans.trime.util.navigateWithAnim

/**
 * 输入法设置首页（搜狗式概念重排，借鉴布局不照搬资产）：
 * 顶部紧凑状态卡（已启用/默认/当前主题，红绿点）+ 常用功能宫格
 * （键盘布局 26/9 键、主题皮肤、剪贴板、候选与联想、声音振动、
 * 用户词库）一屏可见 + 分类列表（每行标题+当前值摘要，点进才改）
 * + 底部常驻测试输入框。低频/开发者项收进「高级设置」。
 * 引擎、方案、主题 yaml 与脚本模式均未改动。
 */
class MainFragment : Fragment() {
    private val viewModel: MainViewModel by activityViewModels()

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
    private val colGreen get() = c("#2E7D4F", "#7BC796")
    private val colRed get() = c("#B3403A", "#E08A84")
    private val colDivider get() = c("#E1E9E4", "#26332D")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    /** Summary/status refreshers re-run onResume so values never go stale. */
    private val refreshers = mutableListOf<() -> Unit>()

    override fun onStart() {
        super.onStart()
        viewModel.enableTopOptionsMenu()
    }

    override fun onStop() {
        viewModel.disableTopOptionsMenu()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshers.forEach { runCatching { it() } }
    }

    private fun isEnabledIme(ctx: Context): Boolean {
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE)
            as? InputMethodManager ?: return false
        return imm.enabledInputMethodList.any {
            it.packageName == ctx.packageName && it.serviceName == IME_SERVICE_CLASS
        }
    }

    private fun isDefaultIme(ctx: Context): Boolean {
        val current = Settings.Secure.getString(
            ctx.contentResolver,
            Settings.Secure.DEFAULT_INPUT_METHOD,
        ) ?: return false
        val slash = current.indexOf('/')
        if (slash < 0) return false
        val pkg = current.substring(0, slash)
        var cls = current.substring(slash + 1)
        if (cls.startsWith(".")) cls = pkg + cls
        return pkg == ctx.packageName && cls == IME_SERVICE_CLASS
    }

    private fun themeDisplayName(): String =
        when (val id = ThemeManager.prefs.selectedTheme.getValue()) {
            "tongwenfeng" -> "标准（同文风）"
            "trime" -> "默认"
            else -> id
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val ctx = requireContext()
        refreshers.clear()
        val prefs = AppPrefs.defaultInstance()

        fun card(): LinearLayout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(colCard, 18)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }

        fun section(text: String) = TextView(ctx).apply {
            this.text = text
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colPrimary)
            setPadding(dp(4), dp(6), 0, dp(8))
        }

        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
        }

        // ---- 状态卡：已启用 / 默认 / 当前主题，红绿点 ----
        val statusCard = card()
        val statusTitle = TextView(ctx).apply {
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(colPrimary)
            setPadding(0, dp(4), 0, dp(2))
        }
        val statusLine = TextView(ctx).apply {
            textSize = 13f
            setLineSpacing(0f, 1.4f)
            setPadding(0, dp(2), 0, dp(4))
        }
        statusCard.addView(statusTitle)
        statusCard.addView(statusLine)
        refreshers += {
            val enabled = isEnabledIme(ctx)
            val isDefault = isDefaultIme(ctx)
            statusTitle.text = when {
                !enabled -> "输入法未开启"
                !isDefault -> "输入法未设为默认"
                else -> "输入法已就绪"
            }
            // Per-item dot colors (whole-line color painted ready
            // items red when another item was not ready).
            statusLine.text = SpannableStringBuilder().apply {
                fun item(label: String, dotColor: Int) {
                    val start = length
                    append("●")
                    setSpan(ForegroundColorSpan(dotColor), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    append(" $label")
                }
                item(if (enabled) "已开启" else "未开启（去系统设置开启）", if (enabled) colGreen else colRed)
                append("　")
                item(if (isDefault) "已设为默认" else "未设为默认", if (isDefault) colGreen else colRed)
                append("\n当前主题：${themeDisplayName()}　26 / 9 键见「键盘布局」")
            }
            statusLine.setTextColor(colSecondary)
        }
        content.addView(statusCard)

        // ---- 常用功能宫格（搜狗式，一屏可见） ----
        content.addView(section("常用功能"))
        val gridCard = card()
        data class GridItem(
            val label: String,
            @DrawableRes val icon: Int,
            val route: NavigationRoute,
        )
        val gridItems = listOf(
            GridItem("键盘布局", R.drawable.ic_baseline_keyboard_24, NavigationRoute.SchemaList),
            GridItem("主题皮肤", R.drawable.ic_baseline_color_lens_24, NavigationRoute.Theme),
            GridItem("剪贴板", R.drawable.ic_clipboard_24, NavigationRoute.Clipboard),
            GridItem("候选与联想", R.drawable.ic_baseline_list_alt_24, NavigationRoute.CandidatesWindow),
            GridItem("声音振动", R.drawable.ic_baseline_tune_24, NavigationRoute.VirtualKeyboard),
            GridItem("用户词库", R.drawable.ic_baseline_book_24, NavigationRoute.UserDict),
        )
        gridItems.chunked(3).forEach { rowItems ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            rowItems.forEach { item ->
                val cell = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    minimumHeight = dp(72)
                    setPadding(dp(4), dp(10), dp(4), dp(10))
                    isClickable = true
                    isFocusable = true
                    contentDescription = item.label
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f,
                    )
                    setOnClickListener {
                        findNavController().navigateWithAnim(item.route)
                    }
                }
                cell.addView(ImageView(ctx).apply {
                    setImageResource(item.icon)
                    setColorFilter(colAccent)
                    layoutParams = LinearLayout.LayoutParams(dp(26), dp(26))
                })
                cell.addView(TextView(ctx).apply {
                    text = item.label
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

        // ---- 分类列表：标题 + 当前值摘要 ----
        content.addView(section("设置分类"))
        val listCard = card().apply { setPadding(dp(6), dp(4), dp(6), dp(4)) }

        fun onOff(v: Boolean) = if (v) "开" else "关"

        data class Category(
            val title: String,
            val summary: () -> String,
            val route: NavigationRoute,
        )
        val categories = listOf(
            Category(
                "键盘设置",
                {
                    "按键声音${onOff(prefs.keyboard.soundOnKeyPress.getValue())}" +
                        " · 振动${onOff(prefs.keyboard.vibrateOnKeyPress.getValue())}" +
                        " · 横屏${ctx.getString(prefs.keyboard.landscapeMode.getValue().stringRes)}"
                },
                NavigationRoute.VirtualKeyboard,
            ),
            Category(
                "输入设置",
                {
                    "方案（26 / 9 键）· 中英切换提示" +
                        onOff(prefs.general.asciiSwitchTips.getValue()) +
                        " · 内嵌建议" + onOff(prefs.general.inlineSuggestions.getValue())
                },
                NavigationRoute.General,
            ),
            Category(
                "外观与主题",
                { "当前主题：${themeDisplayName()} · 深色跟随系统" },
                NavigationRoute.Theme,
            ),
            Category(
                "剪贴板",
                {
                    "记录历史" + onOff(prefs.clipboard.clipboardListening.getValue()) +
                        " · 上限 ${prefs.clipboard.clipboardLimit.getValue()} 条" +
                        " · 粘贴后返回" +
                        onOff(prefs.clipboard.clipboardReturnAfterPaste.getValue())
                },
                NavigationRoute.Clipboard,
            ),
            Category(
                "词库与用户词",
                { "用户词典 · 方案词库随方案切换" },
                NavigationRoute.UserDict,
            ),
            Category(
                "配置与同步",
                { "数据目录 · 同步 · 导入导出与重置" },
                NavigationRoute.Profile,
            ),
            Category(
                "高级设置",
                {
                    "界面模式：" +
                        ctx.getString(prefs.advanced.uiMode.getValue().stringRes) +
                        " · 开发者与日志在右上角菜单"
                },
                NavigationRoute.Advanced,
            ),
            Category(
                "关于",
                { "版本与开源许可" },
                NavigationRoute.About,
            ),
        )
        categories.forEachIndexed { index, cat ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(10), dp(8), dp(6), dp(8))
                isClickable = true
                isFocusable = true
                contentDescription = cat.title
                setOnClickListener {
                    findNavController().navigateWithAnim(cat.route)
                }
            }
            val texts = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                )
            }
            texts.addView(TextView(ctx).apply {
                text = cat.title
                textSize = 15f
                setTextColor(colPrimary)
            })
            val summaryView = TextView(ctx).apply {
                textSize = 12.5f
                setTextColor(colSecondary)
                setPadding(0, dp(2), 0, 0)
            }
            refreshers += { summaryView.text = cat.summary() }
            texts.addView(summaryView)
            row.addView(texts)
            row.addView(TextView(ctx).apply {
                text = "›"
                textSize = 20f
                setTextColor(colHint)
                setPadding(dp(6), 0, dp(4), 0)
            })
            listCard.addView(row)
            if (index < categories.lastIndex) {
                listCard.addView(View(ctx).apply {
                    setBackgroundColor(colDivider)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(1),
                    ).apply { leftMargin = dp(10); rightMargin = dp(10) }
                })
            }
        }
        content.addView(listCard)

        content.addView(TextView(ctx).apply {
            text = "开关类设置点进去即时生效，无需保存；部署方案用右上角刷新图标。"
            textSize = 12f
            setTextColor(colHint)
            setPadding(dp(4), dp(2), dp(4), dp(4))
        })

        // ---- 底部常驻测试输入框 ----
        val testBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colCard)
            setPadding(dp(16), dp(10), dp(16), dp(12))
        }
        testBar.addView(EditText(ctx).apply {
            hint = "点这里试打键盘（工具栏有「剪贴板」）"
            textSize = 15f
            setTextColor(colPrimary)
            setHintTextColor(colHint)
            background = rounded(colInput, 14)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            minimumHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        })

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colBg)
        }
        root.addView(
            ScrollView(ctx).apply {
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
        refreshers.forEach { runCatching { it() } }
        return root
    }

    companion object {
        /** Host IME service (feature-ime); kept as a name to avoid a module cycle. */
        private const val IME_SERVICE_CLASS = "org.autojs.feature.ime.AutoJsImeService"
    }
}
