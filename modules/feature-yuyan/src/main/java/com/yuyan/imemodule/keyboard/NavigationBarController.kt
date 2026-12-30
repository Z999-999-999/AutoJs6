package com.yuyan.imemodule.keyboard

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.yuyan.imemodule.data.theme.ThemeManager
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.service.ImeService
import com.yuyan.imemodule.singleton.EnvironmentSingleton

/**
 * 输入法窗口的沉浸式导航栏控制：窗口边到边属性、导航栏 insets、底部占位高度与系统栏外观。
 */
class NavigationBarController(
    private val service: ImeService,
    private val inputView: View
) {
    private val appPrefs = AppPrefs.getInstance()
    private var bottomHolder: LinearLayout? = null

    init {
        applyWindowEdgeToEdge()
        ViewCompat.setOnApplyWindowInsetsListener(inputView) { _, insets ->
            updateFromInsets(insets)
            insets
        }
    }

    fun bindBottomHolder(holder: LinearLayout) {
        bottomHolder = holder
        applyBottomHolderHeight()
    }

    /** 窗口每次显示时系统可能重置窗口属性，需要重新应用。 */
    fun onWindowShown() {
        applyWindowEdgeToEdge()
        applyAppearance()
        refresh()
    }

    /** 导航栏图标明暗跟随键盘主题。 */
    fun applyAppearance() {
        service.window.window?.let { win ->
            WindowCompat.getInsetsController(win, inputView).isAppearanceLightNavigationBars =
                !ThemeManager.activeTheme.isDark
        }
    }

    fun refresh() {
        applyBottomHolderHeight()
        ViewCompat.getRootWindowInsets(inputView)?.let(::updateFromInsets)
        if (EnvironmentSingleton.instance.systemNavbarWindowsBottom <= 0) {
            setNavbarBottom(navbarBottomFromWindowMetrics())
        }
        ViewCompat.requestApplyInsets(inputView)
        inputView.post {
            ViewCompat.getRootWindowInsets(inputView)?.let(::updateFromInsets)
            if (EnvironmentSingleton.instance.systemNavbarWindowsBottom <= 0) {
                setNavbarBottom(navbarBottomFromWindowMetrics())
            }
        }
    }

    fun onKeyboardGeometryChanged() {
        applyBottomHolderHeight()
    }

    private fun applyWindowEdgeToEdge() {
        val win = service.window.window ?: return
        WindowCompat.setDecorFitsSystemWindows(win, false)
        // Android 15+ 由系统接管导航栏背景（targetSdk 35+ 时该调用被忽略），低版本必须显式设为透明才能沉浸
        @Suppress("DEPRECATION")
        win.navigationBarColor = Color.TRANSPARENT
        // 三键导航下取消系统在透明导航栏上加的半透明蒙层
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) win.isNavigationBarContrastEnforced = false
    }

    private fun updateFromInsets(insets: WindowInsetsCompat?) {
        insets ?: return
        val fromInsets = maxOf(
            insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom,
            insets.getInsets(WindowInsetsCompat.Type.tappableElement()).bottom,
            insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars()).bottom
        )
        // 窗口首次显示或部分 ROM 可能收不到导航栏 insets，此时从 WindowMetrics 兜底
        setNavbarBottom(if (fromInsets > 0) fromInsets else navbarBottomFromWindowMetrics())
    }

    private fun navbarBottomFromWindowMetrics(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 0
        val wm = inputView.context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return 0
        val insets = wm.currentWindowMetrics.windowInsets
        val types = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        return maxOf(
            insets.getInsets(types).bottom,
            insets.getInsetsIgnoringVisibility(types).bottom
        )
    }

    private fun setNavbarBottom(bottom: Int) {
        val resolved = bottom.takeIf { it > 0 } ?: navBarHeightFromResources()
        if (resolved == EnvironmentSingleton.instance.systemNavbarWindowsBottom) return
        EnvironmentSingleton.instance.systemNavbarWindowsBottom = resolved
        applyBottomHolderHeight()
    }

    @Suppress("DEPRECATION")
    private fun navBarHeightFromResources(): Int {
        val res = inputView.resources
        val showId = res.getIdentifier("config_showNavigationBar", "bool", "android")
        if (showId == 0 || !res.getBoolean(showId)) return 0
        val id = res.getIdentifier(
            if (EnvironmentSingleton.instance.isLandscape) "navigation_bar_height_landscape" else "navigation_bar_height",
            "dimen", "android"
        )
        return if (id > 0) res.getDimensionPixelSize(id) else 0
    }

    private fun applyBottomHolderHeight() {
        val holder = bottomHolder ?: return
        val env = EnvironmentSingleton.instance
        holder.minimumHeight = when {
            env.keyboardModeFloat -> 0
            !env.isLandscape && appPrefs.internal.fullDisplayKeyboardEnable.getValue() ->
                env.heightForFullDisplayBar + env.systemNavbarWindowsBottom
            else -> env.systemNavbarWindowsBottom
        }
    }
}
