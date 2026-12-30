package com.yuyan.imemodule.ui.fragment

import android.content.Intent
import android.view.View
import androidx.core.net.toUri
import androidx.navigation.fragment.findNavController
import com.yuyan.imemodule.R
import com.yuyan.imemodule.application.CustomConstant
import com.yuyan.imemodule.ui.settings.SettingsPage
import com.yuyan.imemodule.ui.settings.SettingsPageFragment
import com.yuyan.imemodule.ui.setup.SetupActivity

class ImeSettingsFragment : SettingsPageFragment() {

    override fun onBuildPage(page: SettingsPage) {
        val nav = findNavController()
        val guideSpacer = page.space(8)
        val guideCard = page.card(
            page.navRow(R.string.enable_ime, R.string.setup_summary) {
                nav.navigate(R.id.action_settingsFragment_to_setupActivity)
            }
        )
        page.addBinding {
            val visibility = if (SetupActivity.shouldShowUp()) View.VISIBLE else View.GONE
            guideSpacer.visibility = visibility
            guideCard.visibility = visibility
        }

        page.sectionTitle(R.string.settings_group_input)
        page.card(
            page.navRow(R.string.setting_ime_input, R.string.settings_input_summary) {
                nav.navigate(R.id.action_settingsFragment_to_inputSettingsFragment)
            }
            // 手写设置入口已移除（手写功能不再打包）
        )

        page.sectionTitle(R.string.keyboard)
        page.card(
            page.navRow(R.string.setting_ime_keyboard, R.string.settings_keyboard_summary) {
                nav.navigate(R.id.action_settingsFragment_to_keyboardSettingFragment)
            },
            page.navRow(R.string.theme, R.string.settings_theme_summary) {
                nav.navigate(R.id.action_settingsFragment_to_themeSettingsFragment)
            },
            page.navRow(R.string.keyboard_feedback, R.string.settings_feedback_summary) {
                nav.navigate(R.id.action_settingsFragment_to_keyboardFeedbackFragment)
            },
            page.navRow(R.string.full_display_keyboard, R.string.settings_full_display_summary) {
                nav.navigate(R.id.action_settingsFragment_to_fullDisplayKeyboardFragment)
            },
            page.navRow(R.string.setting_ime_prefixs, R.string.settings_sidebar_summary) {
                nav.navigate(R.id.action_settingsFragment_to_sidebarSymbolFragment)
            }
        )

        page.sectionTitle(R.string.settings_group_general)
        page.card(
            page.navRow(R.string.clipboard, R.string.settings_clipboard_summary) {
                nav.navigate(R.id.action_settingsFragment_to_clipboardSettingsFragment)
            },
            page.navRow(R.string.setting_ime_other, R.string.settings_other_summary) {
                nav.navigate(R.id.action_settingsFragment_to_otherSettingsFragment)
            }
        )

        page.sectionTitle(R.string.about)
        page.card(
            page.navRow(R.string.feedback, R.string.settings_feedback_entry_summary) {
                startActivity(Intent(Intent.ACTION_VIEW, CustomConstant.FEEDBACK_TXC_REPO.toUri()))
            },
            page.navRow(R.string.about, R.string.settings_about_summary) {
                nav.navigate(R.id.action_settingsFragment_to_aboutFragment)
            }
        )
    }
}
