package com.yuyan.imemodule.ui.fragment.theme

import androidx.appcompat.app.AlertDialog
import com.yuyan.imemodule.R
import com.yuyan.imemodule.data.theme.ManagedThemePreference
import com.yuyan.imemodule.data.theme.ThemeManager
import com.yuyan.imemodule.keyboard.KeyboardManager
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.behavior.KeyboardSymbolSlideUpMod
import com.yuyan.imemodule.prefs.behavior.SkbStyleMode
import com.yuyan.imemodule.singleton.EnvironmentSingleton
import com.yuyan.imemodule.ui.settings.SettingsPage
import com.yuyan.imemodule.ui.settings.SettingsPageFragment
import com.yuyan.imemodule.utils.KeyboardLoaderUtil
import com.yuyan.imemodule.view.preference.ManagedPreference

private val skbStyleMode = ThemeManager.prefs.skbStyleMode

private val skbStyleModeListener = ManagedPreference.OnChangeListener<SkbStyleMode> { _, value ->
    when (value) {
        SkbStyleMode.Samsung -> {
            AppPrefs.getInstance().keyboardSetting.abcNumberLine.setValue(true)
        }
        else -> {
            AppPrefs.getInstance().keyboardSetting.abcNumberLine.setValue(false)
        }
    }
    EnvironmentSingleton.instance.initData()
    KeyboardLoaderUtil.instance.clearKeyboardMap()
    KeyboardManager.instance.clearKeyboard()
}

class ThemeSettingsFragment : SettingsPageFragment() {

    override fun onBuildPage(page: SettingsPage) {
        val prefs = ThemeManager.prefs

        page.sectionTitle(R.string.section_theme)
        page.card(
            page.switchRow(title = R.string.follow_system_day_night_theme, pref = prefs.followSystemDayNightTheme, summary = R.string.follow_system_day_night_theme_summary),
            page.valueRow(title = R.string.light_mode_theme, value = { prefs.lightModeTheme.getValue().name }, enableWhen = { prefs.followSystemDayNightTheme.getValue() }) {
                showThemeDialog(R.string.light_mode_theme, prefs.lightModeTheme)
            },
            page.valueRow(title = R.string.dark_mode_theme, value = { prefs.darkModeTheme.getValue().name }, enableWhen = { prefs.followSystemDayNightTheme.getValue() }) {
                showThemeDialog(R.string.dark_mode_theme, prefs.darkModeTheme)
            }
        )

        page.sectionTitle(R.string.section_keyboard_style)
        page.card(
            page.chipsRow(
                title = R.string.keyboard_style_mod, pref = prefs.skbStyleMode,
                options = listOf(SkbStyleMode.Yuyan, SkbStyleMode.Google, SkbStyleMode.Samsung),
                labels = listOf(R.string.keyboard_style_mod_yuyan, R.string.keyboard_style_mod_google, R.string.keyboard_style_mod_samsung)
            ),
            page.switchRow(
                title = R.string.keyboard_font_bold,
                pref = prefs.keyboardFontBold
            ),
            page.sliderRow(
                title = R.string.keyboard_font_size,
                pref = prefs.keyboardFontSize, min = 70, max = 170, unit = "%"
            ),
            page.switchRow(
                title = R.string.keyboard_symbol_show,
                pref = prefs.keyboardSymbol
            ),
            page.chipsRow(
                title = R.string.keyboard_symbol_slide_up_mod, pref = prefs.symbolSlideUpMod,
                options = listOf(KeyboardSymbolSlideUpMod.SHORT, KeyboardSymbolSlideUpMod.MEDIUM, KeyboardSymbolSlideUpMod.LONG),
                labels = listOf(R.string.keyboard_symbol_slide_up_short, R.string.keyboard_symbol_slide_up_medium, R.string.keyboard_symbol_slide_up_long),
                enableWhen = { prefs.keyboardSymbol.getValue() }
            ),
            page.switchRow(
                title = R.string.key_border,
                pref = prefs.keyBorder
            ),
            page.sliderRow(
                title = R.string.key_horizontal_margin,
                pref = prefs.keyXMargin, min = 0, max = 100,
                defaultLabel = getString(R.string.system_default),
                enableWhen = { prefs.keyBorder.getValue() }
            ),
            page.sliderRow(
                title = R.string.key_vertical_margin,
                pref = prefs.keyYMargin, min = 0, max = 100,
                defaultLabel = getString(R.string.system_default),
                enableWhen = { prefs.keyBorder.getValue() }
            ),
            page.sliderRow(
                title = R.string.key_radius,
                pref = prefs.keyRadius, min = 0, max = 60, unit = "dp",
                enableWhen = { prefs.keyBorder.getValue() }
            )
        )
    }

    private fun showThemeDialog(titleRes: Int, pref: ManagedThemePreference) {
        val ctx = requireContext()
        val view = ResponsiveThemeListView(ctx).apply {
            minimumHeight = Int.MAX_VALUE
        }
        val allThemes = ThemeManager.getAllThemes()
        val adapter = SimpleThemeListAdapter(allThemes).apply {
            selected = allThemes.indexOfFirst { it.name == pref.getValue().name }
        }
        view.adapter = adapter
        AlertDialog.Builder(ctx)
            .setTitle(titleRes)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                adapter.selectedTheme?.let {
                    if (pref.getValue().name != it.name) {
                        pref.setValue(it)
                        page.refreshBindings()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setView(view)
            .show()
    }

    override fun onStart() {
        super.onStart()
        skbStyleMode.registerOnChangeListener(skbStyleModeListener)
    }

    override fun onStop() {
        super.onStop()
        skbStyleMode.unregisterOnChangeListener(skbStyleModeListener)
    }
}
