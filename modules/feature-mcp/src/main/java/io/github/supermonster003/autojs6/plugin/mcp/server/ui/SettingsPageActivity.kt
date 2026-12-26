package io.github.supermonster003.autojs6.plugin.mcp.server.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.AbsListView
import android.widget.ActionMenuView
import android.widget.Button
import android.widget.CheckedTextView
import android.widget.EditText
import android.widget.Switch
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toolbar
import android.graphics.drawable.StateListDrawable
import io.github.supermonster003.autojs6.plugin.mcp.server.R

/** Native widgets keep API 24 support and inherit Android accessibility/keyboard behavior. */
abstract class SettingsPageActivity : Activity() {
    private lateinit var pageAppearance: PageAppearance
    protected val appearance: HostAppearance get() = pageAppearance.current
    protected lateinit var content: LinearLayout
    protected lateinit var toolbar: Toolbar
    /** Persistent bottom action bar (save / copy config / stop); hidden until [bottomButton] adds to it. */
    protected lateinit var bottomBar: LinearLayout
    private var backButton: ImageButton? = null
    private var firstContentFocusable: View? = null
    private val colors get() = PageColors(appearance)
    protected val textColor get() = colors.text
    protected val secondary get() = colors.secondary
    protected val surface get() = colors.surface
    // Inside GradientDrawable.apply{} the drawable's own `colors` property
    // shadows this activity's palette, so stroke color goes through here.
    protected val outlineColor get() = colors.outline
    private val pageBackground get() = colors.pageBackground
    protected val controlColor get() = colors.control
    protected val dangerColor get() = colors.danger
    protected val statusRunningColor get() = colors.statusRunning
    protected val statusStoppedColor get() = colors.statusStopped
    protected val statusTransientColor get() = colors.statusTransient
    /** Text and icons on the app bar. */
    protected val toolbarForeground get() = colors.onPrimary
    private val controlStates get() = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_checked), intArrayOf())
    private val selectionTint get() = ColorStateList(controlStates, intArrayOf(blend(surface, secondary, .3f), controlColor, secondary))

    override fun attachBaseContext(newBase: Context) {
        pageAppearance = PageAppearance(this, newBase)
        super.attachBaseContext(appearance.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(appearance.themeResource)
        super.onCreate(savedInstanceState)
        pageAppearance.created()
    }

    override fun onDestroy() {
        pageAppearance.destroyed()
        super.onDestroy()
    }

    protected fun appearanceChanged(): Boolean = pageAppearance.changed()

    protected fun page(titleText: String) {
        title = titleText
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageBackground)
        }
        toolbar = Toolbar(this).apply {
            title = titleText
            val foreground = toolbarForeground
            setTitleTextColor(foreground)
            setBackgroundColor(appearance.primary)
            navigationIcon = getDrawable(R.drawable.mcp_ic_settings_back)?.mutate()?.apply { setTint(foreground) }
            navigationContentDescription = getString(R.string.mcp_settings_back)
            setNavigationOnClickListener { finish() }
            // The Material toolbar style blocks keyboard focus on touch screens and forms its own
            // navigation cluster; one plain Tab cycle should reach the back button and the page.
            touchscreenBlocksFocus = false
            if (Build.VERSION.SDK_INT >= 26) isKeyboardNavigationCluster = false
        }
        backButton = (0 until toolbar.childCount).map(toolbar::getChildAt).filterIsInstance<ImageButton>().firstOrNull()?.apply { id = View.generateViewId() }
        // Edge-to-edge windows (enforced from target SDK 35) ignore statusBarColor; the app bar
        // takes the status bar inset itself so the theme color reaches under the status bar.
        val appBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(appearance.primary)
            addView(toolbar, LinearLayout.LayoutParams(-1, -2))
        }
        root.addView(appBar, LinearLayout.LayoutParams(-1, -2))
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(24)) }
        root.addView(ScrollView(this).apply { isFillViewport = true; addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        // Persistent bottom action bar: save-class actions stay reachable at
        // phone width without scrolling back (design: bottom bar always
        // visible). zh-CN: 底部常驻操作栏: 保存类操作在手机宽度下无需
        // 滚回顶部即可点到 (设计稿: 底部栏常驻可见).
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(dp(12), dp(8), dp(12), dp(12))
            background = GradientDrawable().apply {
                setColor(surface)
                setStroke(dp(1), outlineColor)
            }
        }
        root.addView(bottomBar, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        @Suppress("DEPRECATION")
        window.statusBarColor = appearance.primary
        @Suppress("DEPRECATION")
        window.navigationBarColor = if (Build.VERSION.SDK_INT < 26) 0xff141414.toInt() else pageBackground
        val lightStatus = colors.lightPrimary
        if (Build.VERSION.SDK_INT >= 30) {
            val flags = (if (lightStatus) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0) or
                (if (!appearance.dark) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0)
            window.insetsController?.setSystemBarsAppearance(flags,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (if (lightStatus) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0) or
                (if (Build.VERSION.SDK_INT >= 26 && !appearance.dark) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            val (left, top, right, bottom) = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).let { listOf(it.left, it.top, it.right, it.bottom) }
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            view.setPadding(left, 0, right, if (bottomBar.visibility == View.VISIBLE) 0 else bottom)
            bottomBar.setPadding(dp(12) + left, dp(8), dp(12) + right, dp(12) + bottom)
            appBar.setPadding(0, top, 0, 0)
            insets
        }
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        // Close the Tab cycle explicitly: Android 7 sorts focusables by screen position, so content
        // scrolled above the toolbar would otherwise win the wrap-around and hide the back button.
        val back = backButton ?: return
        val focusables = ArrayList<View>().also { content.addFocusables(it, View.FOCUS_FORWARD, View.FOCUSABLES_ALL) }
        val first = focusables.firstOrNull() ?: return
        val last = focusables.last()
        if (first.id == View.NO_ID) first.id = View.generateViewId()
        firstContentFocusable = first
        last.nextFocusForwardId = back.id
        linkToolbarFocus()
    }

    /**
     * Tab goes from the back button to the overflow button when the toolbar shows one, then to the page. Call it again
     * after a menu item turns visible or hidden, since the toolbar adds or removes its overflow button then.
     */
    protected fun linkToolbarFocus() {
        val back = backButton ?: return
        val first = firstContentFocusable ?: return
        val overflow = (0 until toolbar.childCount).map(toolbar::getChildAt).filterIsInstance<ActionMenuView>()
            .flatMap { menu -> (0 until menu.childCount).map(menu::getChildAt) }
            .firstOrNull { it is ImageButton && it.visibility == View.VISIBLE }
        if (overflow == null) {
            back.nextFocusForwardId = first.id
            return
        }
        if (overflow.id == View.NO_ID) overflow.id = View.generateViewId()
        back.nextFocusForwardId = overflow.id
        overflow.nextFocusForwardId = first.id
    }

    protected fun card(titleId: Int): LinearLayout {
        val box = cardBox()
        label(getString(titleId), box, 17f).apply {
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(controlColor)
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        return box
    }

    /**
     * A settings category card whose body folds away; categories start
     * collapsed (except the status / connection card) so the page opens on
     * status + endpoint, not a wall of switches.
     * zh-CN: 可折叠的设置分类卡片; 分类默认收起 (状态 / 连接卡除外), 页面
     * 打开先看到状态与连接地址, 而不是一整墙开关.
     */
    protected fun collapsibleCard(titleId: Int, expanded: Boolean = false): LinearLayout {
        val box = cardBox()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val chevron = TextView(this).apply {
            textSize = 18f; setTextColor(secondary); gravity = Gravity.CENTER
            minWidth = dp(48); minHeight = dp(48)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            addView(TextView(this@SettingsPageActivity).apply {
                text = getString(titleId); textSize = 17f
                setTypeface(typeface, Typeface.BOLD); setTextColor(controlColor)
                if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(chevron)
        }
        fun applyState(open: Boolean) {
            body.visibility = if (open) View.VISIBLE else View.GONE
            chevron.text = if (open) "\u25be" else "\u25b8"
            header.contentDescription = getString(titleId) + " " +
                getString(if (open) R.string.mcp_settings_collapse else R.string.mcp_settings_expand)
        }
        var open = expanded
        applyState(open)
        header.setOnClickListener { open = !open; applyState(open) }
        box.addView(header, LinearLayout.LayoutParams(-1, -2))
        box.addView(body, LinearLayout.LayoutParams(-1, -2))
        return body
    }

    private fun cardBox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(16))
        background = GradientDrawable().apply {
            setColor(surface); cornerRadius = dp(20).toFloat()
            setStroke(dp(1), outlineColor)
        }
        elevation = dp(1).toFloat()
        content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }

    /** One persistent bottom-bar action; equal width so three fit a 360dp phone. */
    protected fun bottomButton(
        titleId: Int, primary: Boolean = false, danger: Boolean = false,
        weight: Float = 1f, action: () -> Unit,
    ): Button {
        bottomBar.visibility = View.VISIBLE
        return Button(this).apply {
            setText(titleId); isAllCaps = false; textSize = 14f; minHeight = dp(52)
            // Single line: the middle "copy client config" label wrapped
            // to two lines at equal weights on phone width.
            maxLines = 1
            setSingleLine(true)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(2), 0, dp(2), 0)
            styleButton(this, primary, danger)
            setOnClickListener { action() }
            bottomBar.addView(this, LinearLayout.LayoutParams(0, -2, weight).apply {
                if (bottomBar.childCount > 0) marginStart = dp(8)
            })
        }
    }

    /** The red / green status dot next to the server state. */
    protected fun statusDot(): View = View(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(statusStoppedColor) }
        layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(10) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    protected fun setStatusDot(dot: View, color: Int) {
        (dot.background as? GradientDrawable)?.setColor(color)
    }

    protected fun styleButton(view: Button, primary: Boolean, danger: Boolean = false) {
        val fill = when {
            primary -> controlColor
            danger -> surface
            else -> colors.controlContainer
        }
        val fg = when {
            primary -> colors.onControl
            danger -> dangerColor
            else -> controlColor
        }
        view.setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(secondary, fg),
        ))
        view.background = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), GradientDrawable().apply {
                setColor(blend(surface, secondary, .18f)); cornerRadius = dp(14).toFloat()
            })
            addState(intArrayOf(), GradientDrawable().apply {
                setColor(fill); cornerRadius = dp(14).toFloat()
                if (danger) setStroke(dp(1), dangerColor)
            })
        }
        view.stateListAnimator = null
    }

    protected fun label(value: CharSequence, parent: LinearLayout, size: Float = 15f): TextView = TextView(this).apply {
        text = value; textSize = size; setTextColor(textColor)
        gravity = Gravity.START
        setPadding(0, dp(6), 0, dp(6))
        parent.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    protected fun button(titleId: Int, parent: LinearLayout, action: () -> Unit): Button = Button(this).apply {
        setText(titleId); isAllCaps = false; textSize = 15f; minHeight = dp(52)
        styleButton(this, primary = false)
        setOnClickListener { action() }
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    protected fun tintSwitch(view: Switch) {
        view.thumbTintList = selectionTint
        view.trackTintList = ColorStateList(controlStates, intArrayOf(blend(surface, secondary, .12f),
            blend(surface, controlColor, .4f), blend(surface, secondary, .25f)))
    }

    protected fun AlertDialog.Builder.showThemed(): AlertDialog = create().also { it.show(); applyDialogTheme(it) }

    protected fun applyDialogTheme(dialog: AlertDialog) {
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
            setColor(surface); cornerRadius = dp(24).toFloat()
            setStroke(dp(1), outlineColor)
        })
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL).forEach { id ->
            dialog.getButton(id)?.setTextColor(controlColor)
        }
        val decor = dialog.window?.decorView ?: return
        fun tint(view: View) {
            when (view) {
                is CheckedTextView -> view.checkMarkTintList = selectionTint
                is EditText -> {
                    view.setTextColor(textColor)
                    view.setHintTextColor(secondary)
                    view.highlightColor = (controlColor and 0x00ffffff) or 0x55000000
                    view.backgroundTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(controlColor, secondary))
                    if (Build.VERSION.SDK_INT >= 29) {
                        view.textCursorDrawable = view.textCursorDrawable?.mutate()?.apply { setTint(controlColor) }
                        view.textSelectHandle?.mutate()?.setTint(controlColor)
                        view.textSelectHandleLeft?.mutate()?.setTint(controlColor)
                        view.textSelectHandleRight?.mutate()?.setTint(controlColor)
                    }
                }
            }
            if (view is ViewGroup) (0 until view.childCount).forEach { tint(view.getChildAt(it)) }
        }
        decor.post { tint(decor) }
        dialog.listView?.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, state: Int) = Unit
            override fun onScroll(view: AbsListView?, first: Int, count: Int, total: Int) { view?.let(::tint) }
        })
    }

    private fun blend(background: Int, foreground: Int, amount: Float): Int = PageColors.blend(background, foreground, amount)

    protected fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()
}
