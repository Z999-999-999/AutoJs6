package com.yuyan.imemodule.keyboard

import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RelativeLayout
import androidx.core.view.updateLayoutParams
import com.yuyan.imemodule.R
import com.yuyan.imemodule.data.theme.ThemeManager
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.singleton.EnvironmentSingleton
import com.yuyan.imemodule.utils.KeyboardLoaderUtil

class OneHandedController(root: View, private val onGeometryRefresh: () -> Unit) {
    private val container: LinearLayout = root.findViewById(R.id.ll_one_handed_controls)
    private val dotsBtn: ImageButton = container.findViewById(R.id.ib_one_handed_dots)
    private val switchBtn: ImageButton = container.findViewById(R.id.ib_one_handed_switch)
    private val adjustBtn: ImageButton = container.findViewById(R.id.ib_one_handed_adjust)
    private val fullBtn: ImageButton = container.findViewById(R.id.ib_one_handed_full)
    private var expanded = false

    init {
        dotsBtn.setOnClickListener { expand() }
        switchBtn.setOnClickListener { switchSide() }
        adjustBtn.setOnClickListener {
            expanded = false
            KeyboardManager.instance.switchKeyboard()
            KeyboardManager.instance.currentContainer?.setKeyboardHeight()
        }
        fullBtn.setOnClickListener { setEnabled(false) }
    }

    fun setEnabled(enabled: Boolean) {
        expanded = false
        AppPrefs.getInstance().internal.oneHandedModEnable.setValue(enabled)
        KeyboardManager.instance.currentContainer?.dismissKeyboardHeight()
        EnvironmentSingleton.instance.initData()
        expanded = enabled
        KeyboardLoaderUtil.instance.clearKeyboardMap()
        KeyboardManager.instance.apply {
            clearKeyboard()
            switchKeyboard()
        }
    }

    fun expand() {
        if (expanded) return
        expanded = true
        update()
    }

    fun collapse() {
        if (!expanded) return
        expanded = false
        update()
    }

    private fun switchSide() {
        expanded = false
        val env = EnvironmentSingleton.instance
        val targetOffsetRatio = if (env.keyboardOffsetRatio > 0f) -1f else 1f
        KeyboardManager.instance.currentContainer?.dismissKeyboardHeight()
        env.updateGeometry(offsetRatio = targetOffsetRatio, persist = true, persistLandscape = env.isLandscape)
        onGeometryRefresh()
    }

    fun update() {
        val env = EnvironmentSingleton.instance
        val adjusting = KeyboardManager.instance.currentContainer?.isAdjustingKeyboardHeight == true
        if (!env.isOneHandedEnabled || env.keyboardModeFloat || adjusting) {
            expanded = false
            container.visibility = View.GONE
            return
        }
        val context = container.context
        val density = context.resources.displayMetrics.density
        val buttonSize = (BUTTON_SIZE_DP * density).toInt()
        val edge = (BUTTON_EDGE_DP * density).toInt()
        val keyboardLeft = env.leftMarginWidth + env.keyboardOffsetX
        val keyboardRight = keyboardLeft + env.skbWidth
        val keyboardAtRight = env.keyboardOffsetRatio > 0f
        val blankLeft: Int
        val blankWidth: Int
        if (keyboardAtRight) {
            blankLeft = 0
            blankWidth = keyboardLeft
        } else {
            blankLeft = keyboardRight
            blankWidth = env.inputAreaWidth - keyboardRight
        }
        if (blankWidth < buttonSize + edge * 2) {
            expanded = false
            container.visibility = View.GONE
            return
        }
        dotsBtn.visibility = if (expanded) View.GONE else View.VISIBLE
        switchBtn.visibility = if (expanded) View.VISIBLE else View.GONE
        adjustBtn.visibility = if (expanded) View.VISIBLE else View.GONE
        fullBtn.visibility = if (expanded) View.VISIBLE else View.GONE
        val controlsTop = env.heightForCandidatesArea
        val controlsHeight = if (expanded) env.skbHeight else buttonSize
        container.updateLayoutParams<RelativeLayout.LayoutParams> {
            width = buttonSize
            height = controlsHeight
        }
        val x = blankLeft + (blankWidth - buttonSize) / 2f
        container.translationX = x
        container.translationY = if (expanded) {
            controlsTop.toFloat()
        } else {
            controlsTop + (env.skbHeight - buttonSize) / 2f
        }
        val targetLeft = keyboardAtRight
        switchBtn.setImageResource(
            if (targetLeft) R.drawable.ic_menu_one_hand else R.drawable.ic_menu_one_hand_right
        )
        val keyTextColor = ThemeManager.activeTheme.keyTextColor
        dotsBtn.drawable?.setTint(keyTextColor)
        switchBtn.drawable?.setTint(keyTextColor)
        adjustBtn.drawable?.setTint(keyTextColor)
        fullBtn.drawable?.setTint(keyTextColor)
        container.visibility = View.VISIBLE
    }

    private companion object {
        const val BUTTON_SIZE_DP = 40
        const val BUTTON_EDGE_DP = 4
    }
}
