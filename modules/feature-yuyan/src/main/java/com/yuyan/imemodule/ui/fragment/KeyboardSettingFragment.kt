package com.yuyan.imemodule.ui.fragment

import com.yuyan.imemodule.R
import com.yuyan.imemodule.keyboard.KeyboardManager
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.behavior.HalfWidthSymbolsMode
import com.yuyan.imemodule.singleton.EnvironmentSingleton
import com.yuyan.imemodule.ui.settings.CandidatePreviewView
import com.yuyan.imemodule.ui.settings.InputAssistPreviewView
import com.yuyan.imemodule.ui.settings.KeyPressPreviewView
import com.yuyan.imemodule.ui.settings.Lx17LayoutPreviewView
import com.yuyan.imemodule.ui.settings.PhysicalKeyboardPreviewView
import com.yuyan.imemodule.ui.settings.SettingsPage
import com.yuyan.imemodule.ui.settings.SettingsPageFragment
import com.yuyan.imemodule.utils.KeyboardLoaderUtil

class KeyboardSettingFragment : SettingsPageFragment() {

    private val prefs = AppPrefs.getInstance().keyboardSetting

    override fun onStop() {
        super.onStop()
        EnvironmentSingleton.instance.initData()
        KeyboardLoaderUtil.instance.clearKeyboardMap()
        KeyboardManager.instance.clearKeyboard()
    }

    override fun onBuildPage(page: SettingsPage) {
        val ctx = requireContext()

        val candidatePreview = CandidatePreviewView(ctx)
        page.sectionTitle(R.string.section_candidates)
        page.previewCard(candidatePreview) {
            listOf(
                chipsRow(
                    R.string.candidate_size_input_setting,
                    prefs.candidateTextSize,
                    listOf(18, 21, 24, 30, 40),
                    listOf(R.string.candidate_size_small, R.string.candidate_size_smaller, R.string.candidate_size_standard,
                        R.string.candidate_size_larger, R.string.candidate_size_large)
                )
            )
        }
        page.addBinding {
            candidatePreview.candidateSizeDp = prefs.candidateTextSize.getValue().toFloat()
        }

        val keyPreview = KeyPressPreviewView(ctx)
        page.sectionTitle(R.string.section_key)
        page.previewCard(keyPreview) {
            listOf(
                switchRow(
                    R.string.keypopup_input_settings,
                    prefs.keyboardBalloonShow,
                    onAfterChange = { keyPreview.showScenario(KeyPressPreviewView.Scenario.TAP) },
                    onReset = { keyPreview.showScenario(KeyPressPreviewView.Scenario.TAP) }
                ),
                sliderRow(
                    R.string.long_press_timeout,
                    prefs.longPressTimeout, 100, 700, step = 50, unit = "毫秒",
                    defaultLabel = ctx.getString(R.string.number_400_ms),
                    onPreviewStart = { keyPreview.showScenario(KeyPressPreviewView.Scenario.LONG_PRESS) },
                    onPreview = { keyPreview.longPressTimeout = it }
                ),
                switchRow(
                    R.string.engish_full_keyboard,
                    prefs.abcNumberLine,
                    summary = R.string.abc_number_line_summary,
                    onAfterChange = { keyPreview.showScenario(KeyPressPreviewView.Scenario.ALL) },
                    onReset = { keyPreview.showScenario(KeyPressPreviewView.Scenario.ALL) }
                )
            )
        }
        page.addBinding {
            keyPreview.balloonShow = prefs.keyboardBalloonShow.getValue()
            keyPreview.longPressTimeout = prefs.longPressTimeout.getValue()
            keyPreview.numberLineShow = prefs.abcNumberLine.getValue()
        }

        val assistPreview = InputAssistPreviewView(ctx)
        page.sectionTitle(R.string.section_input_assist)
        page.previewCard(assistPreview) {
            listOf(
                switchRow(R.string.space_swipe_move_cursor, prefs.spaceSwipeMoveCursor),
                sliderRow(
                    R.string.swipe_move_cursor_speed,
                    prefs.spaceSwipeMoveCursorSpeed, 1, 50, unit = "px",
                    enableWhen = { prefs.spaceSwipeMoveCursor.getValue() },
                    onPreview = { assistPreview.swipeSpeed = it }
                ),
                chipsRow(
                    R.string.half_width_symbols_tips,
                    prefs.halfWidthSymbolsMode,
                    listOf(HalfWidthSymbolsMode.All, HalfWidthSymbolsMode.OnlyUsed, HalfWidthSymbolsMode.None),
                    listOf(
                        R.string.half_width_symbols_tips_all,
                        R.string.half_width_symbols_tips_only_used,
                        R.string.half_width_symbols_tips_none
                    )
                ),
                switchRow(R.string.keyboard_menu_lock_english, prefs.keyboardLockEnglish)
            )
        }
        page.addBinding {
            assistPreview.spaceSwipeEnabled = prefs.spaceSwipeMoveCursor.getValue()
            assistPreview.swipeSpeed = prefs.spaceSwipeMoveCursorSpeed.getValue()
            assistPreview.halfWidthMode = prefs.halfWidthSymbolsMode.getValue()
            assistPreview.lockEnglish = prefs.keyboardLockEnglish.getValue()
        }

        val layoutPreview = Lx17LayoutPreviewView(ctx)
        page.sectionTitle(R.string.section_layout)
        page.previewCard(layoutPreview) {
            listOf(switchRow(R.string.lx17_with_left_prefix, prefs.lx17WithLeftPrefix))
        }
        page.addBinding {
            layoutPreview.leftPrefix = prefs.lx17WithLeftPrefix.getValue()
        }

        val physicalPreview = PhysicalKeyboardPreviewView(ctx)
        page.sectionTitle(R.string.section_external_keyboard)
        page.previewCard(physicalPreview) {
            listOf(
                switchRow(R.string.show_virtual_keyboard_with_external, prefs.showVirtualKeyboardOnPhysicalKeyboard)
            )
        }
        page.addBinding {
            physicalPreview.showVirtualKeyboard = prefs.showVirtualKeyboardOnPhysicalKeyboard.getValue()
        }
    }
}
