package com.yuyan.imemodule.ui.fragment

import com.yuyan.imemodule.R
import com.yuyan.imemodule.keyboard.KeyboardManager
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.behavior.FullDisplayCenterMode
import com.yuyan.imemodule.prefs.behavior.FullDisplayKeyMode
import com.yuyan.imemodule.singleton.EnvironmentSingleton
import com.yuyan.imemodule.ui.settings.FullDisplayPreviewView
import com.yuyan.imemodule.ui.settings.SettingsPage
import com.yuyan.imemodule.ui.settings.SettingsPageFragment
import kotlin.math.roundToInt

class FullDisplayKeyboardFragment : SettingsPageFragment() {

    override fun onBuildPage(page: SettingsPage) {
        val prefs = AppPrefs.getInstance().internal
        val ctx = requireContext()
        val keyModes = listOf(FullDisplayKeyMode.SwitchIme, FullDisplayKeyMode.SwitchLanguage,
            FullDisplayKeyMode.Clipboard, FullDisplayKeyMode.Phrases, FullDisplayKeyMode.None)
        val keyModeLabels = resources.getStringArray(R.array.FullDisplayKeyMode).toList()
        val centerModes = listOf(FullDisplayCenterMode.MoveCursor, FullDisplayCenterMode.None)
        val centerModeLabels = resources.getStringArray(R.array.FullDisplayCenterKeyMode).toList()

        val preview = FullDisplayPreviewView(ctx)
        page.previewCard(preview) {
            listOf(
                switchRow(title = R.string.keyboard_full_display_advanced_tip, summary = R.string.keyboard_full_display_mode_summary, pref = prefs.fullDisplayKeyboardEnable)
            )
        }

        page.sectionTitle(R.string.section_full_display_options)
        page.card(
            page.stringChoiceRow(
                title = R.string.keyboard_full_display_key_left,
                getValue = { prefs.fullDisplayKeyModeLeft.getValue() },
                setValue = { prefs.fullDisplayKeyModeLeft.setValue(it) },
                optionValues = keyModes.map { it.name },
                labelTexts = keyModeLabels,
                enableWhen = { prefs.fullDisplayKeyboardEnable.getValue() }
            ),
            page.stringChoiceRow(
                title = R.string.keyboard_full_display_key_right,
                getValue = { prefs.fullDisplayKeyModeRight.getValue() },
                setValue = { prefs.fullDisplayKeyModeRight.setValue(it) },
                optionValues = keyModes.map { it.name },
                labelTexts = keyModeLabels,
                enableWhen = { prefs.fullDisplayKeyboardEnable.getValue() }
            ),
            page.stringChoiceRow(
                title = R.string.keyboard_full_display_key_center,
                getValue = { prefs.fullDisplayCenterMode.getValue() },
                setValue = { prefs.fullDisplayCenterMode.setValue(it) },
                optionValues = centerModes.map { it.name },
                labelTexts = centerModeLabels,
                enableWhen = { prefs.fullDisplayKeyboardEnable.getValue() }
            ),
            page.valueSliderRow(
                title = R.string.keyboard_full_display_bar_height,
                getValue = { (prefs.fullDisplayBarHeightRatio.getValue() * 100f).roundToInt() },
                defaultValue = 20, min = 15, max = 35, step = 5, unit = "%",
                tickLabels = resources.getStringArray(R.array.full_display_bar_height_labels),
                enableWhen = { prefs.fullDisplayKeyboardEnable.getValue() },
                onPreview = { preview.barHeightRatio = it / 100f },
                setValue = { prefs.fullDisplayBarHeightRatio.setValue(it / 100f) }
            )
        )

        page.addBinding {
            val enabled = prefs.fullDisplayKeyboardEnable.getValue()
            preview.fullDisplayEnabled = enabled
            preview.barHeightRatio = prefs.fullDisplayBarHeightRatio.getValue()
            preview.leftMode = runCatching { FullDisplayKeyMode.decode(prefs.fullDisplayKeyModeLeft.getValue()) }
                .getOrDefault(FullDisplayKeyMode.SwitchIme)
            preview.rightMode = runCatching { FullDisplayKeyMode.decode(prefs.fullDisplayKeyModeRight.getValue()) }
                .getOrDefault(FullDisplayKeyMode.Clipboard)
            preview.centerMode = runCatching { FullDisplayCenterMode.decode(prefs.fullDisplayCenterMode.getValue()) }
                .getOrDefault(FullDisplayCenterMode.MoveCursor)
        }
    }

    override fun onStop() {
        super.onStop()
        EnvironmentSingleton.instance.initData()
        KeyboardManager.instance.clearKeyboard()
    }
}
