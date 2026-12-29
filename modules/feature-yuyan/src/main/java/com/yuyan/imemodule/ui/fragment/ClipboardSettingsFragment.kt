package com.yuyan.imemodule.ui.fragment

import com.yuyan.imemodule.R
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.behavior.ClipboardLayoutMode
import com.yuyan.imemodule.ui.settings.ClipboardLayoutPreviewView
import com.yuyan.imemodule.ui.settings.SettingsPage
import com.yuyan.imemodule.ui.settings.SettingsPageFragment

class ClipboardSettingsFragment : SettingsPageFragment() {

    private val prefs = AppPrefs.getInstance().clipboard

    override fun onBuildPage(page: SettingsPage) {
        val preview = ClipboardLayoutPreviewView(requireContext())
        page.sectionTitle(R.string.clipboard)
        page.previewCard(preview) {
            listOf(
                switchRow(R.string.clipboard_listening, prefs.clipboardListening),
                sliderRow(
                    R.string.clipboard_limit,
                    prefs.clipboardHistoryLimit, 10, 110, step = 10, unit = "条",
                    defaultLabel = getString(R.string.num_50),
                    enableWhen = { prefs.clipboardListening.getValue() },
                    onPreview = { preview.historyLimit = it }
                ),
                switchRow(
                    R.string.clipboard_suggestion, prefs.clipboardSuggestion,
                    enableWhen = { prefs.clipboardListening.getValue() }
                ),
                sliderRow(
                    R.string.clipboard_suggestion_timeout,
                    prefs.clipboardItemTimeout, 10, 200, step = 10, unit = "秒",
                    enableWhen = { prefs.clipboardListening.getValue() && prefs.clipboardSuggestion.getValue() },
                    onPreview = { preview.suggestionTimeout = it }
                ),
                chipsRow(
                    R.string.clipboard_layout_compact_mode, prefs.clipboardLayoutCompact,
                    listOf(ClipboardLayoutMode.ListView, ClipboardLayoutMode.GridView, ClipboardLayoutMode.FlexboxView),
                    listOf(
                        R.string.clipboard_layout_mode_list,
                        R.string.clipboard_layout_mode_grid,
                        R.string.clipboard_layout_mode_flexbox
                    ),
                    enableWhen = { prefs.clipboardListening.getValue() }
                )
            )
        }
        page.addBinding {
            preview.layoutMode = prefs.clipboardLayoutCompact.getValue()
            preview.historyEnabled = prefs.clipboardListening.getValue()
            preview.historyLimit = prefs.clipboardHistoryLimit.getValue()
            preview.suggestionEnabled = prefs.clipboardSuggestion.getValue()
            preview.suggestionTimeout = prefs.clipboardItemTimeout.getValue()
        }
    }
}
