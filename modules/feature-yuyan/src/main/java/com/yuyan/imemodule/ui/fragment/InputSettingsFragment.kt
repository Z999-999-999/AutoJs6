package com.yuyan.imemodule.ui.fragment

import com.yuyan.imemodule.R
import com.yuyan.imemodule.application.CustomConstant
import com.yuyan.imemodule.keyboard.KeyboardManager
import com.yuyan.imemodule.manager.InputModeSwitcher
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.behavior.DoublePinyinSchemaMode
import com.yuyan.imemodule.service.InputDispatcher
import com.yuyan.imemodule.singleton.EnvironmentSingleton
import com.yuyan.imemodule.ui.settings.ChineseInputPreviewView
import com.yuyan.imemodule.ui.settings.DoublePinyinPreviewView
import com.yuyan.imemodule.ui.settings.EmojiInputPreviewView
import com.yuyan.imemodule.ui.settings.EnglishInputPreviewView
import com.yuyan.imemodule.ui.settings.SettingsPage
import com.yuyan.imemodule.ui.settings.SettingsPageFragment
import com.yuyan.imemodule.ui.settings.SymbolPairPreviewView
import com.yuyan.imemodule.utils.KeyboardLoaderUtil
import com.yuyan.imemodule.view.preference.ManagedPreference

class InputSettingsFragment : SettingsPageFragment() {

    private val chineseFanTi = AppPrefs.getInstance().input.chineseFanTi
    private val chinesePrediction = AppPrefs.getInstance().input.chinesePrediction
    private val chinesePredictionDate = AppPrefs.getInstance().input.chinesePredictionDate
    private val cnEnInput = AppPrefs.getInstance().input.cnEnInput
    private val abcSearchEnglishCell = AppPrefs.getInstance().input.abcSearchEnglishCell
    private val abcSpaceAuto = AppPrefs.getInstance().input.abcSpaceAuto
    private val emojiInput = AppPrefs.getInstance().input.emojiInput
    private val symbolPairInput = AppPrefs.getInstance().input.symbolPairInput
    private val doublePYSchemaMode = AppPrefs.getInstance().input.doublePYSchemaMode
    private val keyboardDoubleInputKey = AppPrefs.getInstance().keyboardSetting.keyboardDoubleInputKey
    private val keyboardMnemonic = AppPrefs.getInstance().keyboardSetting.keyboardMnemonic

    private val switchKeyListener = ManagedPreference.OnChangeListener<Boolean> { _, _ ->
        InputDispatcher.nativeUpdateImeOption()
    }
    private val schemaModeListener = ManagedPreference.OnChangeListener<DoublePinyinSchemaMode> { _, doublePYSchemaMode ->
        InputModeSwitcher.switchModeForSetting(Pair(InputModeSwitcher.MASK_SKB_LAYOUT_QWERTY_PINYIN, CustomConstant.SCHEMA_ZH_DOUBLE_FLYPY + doublePYSchemaMode))
    }

    override fun onStart() {
        super.onStart()
        chineseFanTi.registerOnChangeListener(switchKeyListener)
        cnEnInput.registerOnChangeListener(switchKeyListener)
        emojiInput.registerOnChangeListener(switchKeyListener)
        doublePYSchemaMode.registerOnChangeListener(schemaModeListener)
    }

    override fun onStop() {
        super.onStop()
        chineseFanTi.unregisterOnChangeListener(switchKeyListener)
        cnEnInput.unregisterOnChangeListener(switchKeyListener)
        emojiInput.unregisterOnChangeListener(switchKeyListener)
        doublePYSchemaMode.unregisterOnChangeListener(schemaModeListener)
        EnvironmentSingleton.instance.initData()
        KeyboardLoaderUtil.instance.clearKeyboardMap()
        KeyboardManager.instance.clearKeyboard()
    }

    override fun onBuildPage(page: SettingsPage) {
        val ctx = requireContext()

        val chinesePreview = ChineseInputPreviewView(ctx)
        page.sectionTitle(R.string.chinese_input_setting)
        page.previewCard(chinesePreview) {
            listOf(
                switchRow(
                    R.string.setting_jian_fan,
                    chineseFanTi,
                    onAfterChange = { chinesePreview.showScenario(ChineseInputPreviewView.Scenario.SHIJIAN) },
                    onReset = { chinesePreview.showScenario(ChineseInputPreviewView.Scenario.SHIJIAN) }
                ),
                switchRow(
                    R.string.chinese_association,
                    chinesePrediction,
                    onAfterChange = { chinesePreview.showScenario(ChineseInputPreviewView.Scenario.SHIJIAN) },
                    onReset = { chinesePreview.showScenario(ChineseInputPreviewView.Scenario.SHIJIAN) }
                ),
                switchRow(
                    R.string.chinese_association_date,
                    chinesePredictionDate,
                    onAfterChange = { chinesePreview.showScenario(ChineseInputPreviewView.Scenario.SHIJIAN) },
                    onReset = { chinesePreview.showScenario(ChineseInputPreviewView.Scenario.SHIJIAN) }
                ),
                switchRow(
                    R.string.cn_en_input,
                    cnEnInput,
                    onAfterChange = { chinesePreview.showScenario(ChineseInputPreviewView.Scenario.HELL) },
                    onReset = { chinesePreview.showScenario(ChineseInputPreviewView.Scenario.HELL) }
                )
            )
        }
        page.addBinding {
            chinesePreview.traditional = chineseFanTi.getValue()
            chinesePreview.association = chinesePrediction.getValue()
            chinesePreview.associationDate = chinesePredictionDate.getValue()
            chinesePreview.cnEnInput = cnEnInput.getValue()
        }

        val doublePinyinPreview = DoublePinyinPreviewView(ctx)
        page.sectionTitle(R.string.section_double_pinyin)
        page.previewCard(doublePinyinPreview) {
            listOf(
                choiceRow(
                    R.string.double_pinyin_schema_mode,
                    doublePYSchemaMode,
                    listOf(DoublePinyinSchemaMode.flypy, DoublePinyinSchemaMode.natural,
                        DoublePinyinSchemaMode.abc, DoublePinyinSchemaMode.mspy,
                        DoublePinyinSchemaMode.sogou, DoublePinyinSchemaMode.ziguang,),
                    listOf(
                        R.string.double_pinyin_flypy_plus, R.string.double_pinyin_natural,
                        R.string.double_pinyin_abc, R.string.double_pinyin_mspy,
                        R.string.double_pinyin_sougou, R.string.double_pinyin_ziguang,)
                ),
                switchRow(R.string.keyboard_mnemonic_show, keyboardMnemonic),
                switchRow(R.string.keyboard_double_input_key, keyboardDoubleInputKey)
            )
        }
        page.addBinding {
            doublePinyinPreview.schemaMode = doublePYSchemaMode.getValue()
            doublePinyinPreview.showMnemonic = keyboardMnemonic.getValue()
            doublePinyinPreview.showFullPinyin = keyboardDoubleInputKey.getValue()
        }

        val englishPreview = EnglishInputPreviewView(ctx)
        page.sectionTitle(R.string.EnglishInput)
        page.previewCard(englishPreview) {
            listOf(
                switchRow(R.string.search_english_cell, abcSearchEnglishCell),
                switchRow(
                    R.string.space_auto,
                    abcSpaceAuto,
                    enableWhen = { abcSearchEnglishCell.getValue() }
                )
            )
        }
        page.addBinding {
            englishPreview.completionEnabled = abcSearchEnglishCell.getValue()
            englishPreview.spaceAuto = abcSpaceAuto.getValue()
        }

        val emojiPreview = EmojiInputPreviewView(ctx)
        page.sectionTitle(R.string.emoji_setting)
        page.previewCard(emojiPreview) {
            listOf(switchRow(R.string.emoji_input, emojiInput))
        }
        page.addBinding {
            emojiPreview.showEmoji = emojiInput.getValue()
        }

        val symbolPreview = SymbolPairPreviewView(ctx)
        page.sectionTitle(R.string.symbol_setting)
        page.previewCard(symbolPreview) {
            listOf(switchRow(R.string.symbol_pair_input, symbolPairInput))
        }
        page.addBinding {
            symbolPreview.symbolPair = symbolPairInput.getValue()
        }
    }
}
