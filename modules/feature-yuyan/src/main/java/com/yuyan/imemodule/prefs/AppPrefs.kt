
package com.yuyan.imemodule.prefs

import android.content.SharedPreferences
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.yuyan.imemodule.R
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.application.CustomConstant
import com.yuyan.imemodule.data.flower.FlowerTypefaceMode
import com.yuyan.imemodule.manager.InputModeSwitcher
import com.yuyan.imemodule.prefs.behavior.ClipboardLayoutMode
import com.yuyan.imemodule.prefs.behavior.DoublePinyinSchemaMode
import com.yuyan.imemodule.prefs.behavior.FullDisplayCenterMode
import com.yuyan.imemodule.prefs.behavior.FullDisplayKeyMode
import com.yuyan.imemodule.prefs.behavior.HalfWidthSymbolsMode
import com.yuyan.imemodule.prefs.behavior.PrivacyMode
import com.yuyan.imemodule.utils.DevicesUtils
import com.yuyan.imemodule.view.preference.ManagedPreference
import kotlin.math.roundToInt


class AppPrefs(private val sharedPreferences: SharedPreferences) {

    inner class Internal : ManagedPreferenceInternal(sharedPreferences) {
        val pinyinModeRime = string("input_method_pinyin_mode_rime", CustomConstant.SCHEMA_ZH_T9) //拼音输入模式记录，记录引擎
        val inputDefaultMode = int("input_default_method_mode", InputModeSwitcher.MODE_T9_CHINESE)   //默认输入法类型
        val inputMethodPinyinMode = int("input_method_pinyin_mode", InputModeSwitcher.MODE_T9_CHINESE)  // 保存中文输入法类型
        val dataDictVersion = int("rime_dict_data_version", 0)  //缓存rime词库版本号,用于校验是否覆盖词库文件
        val keyboardHeightRatio = float("keyboard_height_ratio", AppPrefs.DEFAULT_KEYBOARD_HEIGHT_RATIO)     //键盘高度比例
        val keyboardHeightRatioLandscape = float("keyboard_height_ratio_landscape", AppPrefs.DEFAULT_KEYBOARD_HEIGHT_RATIO_LANDSCAPE)     //键盘高度比例:横屏
        val keyboardWidthRatio = float("keyboard_width_ratio", 1f)     //键盘宽度比例
        val keyboardWidthRatioLandscape = float("keyboard_width_ratio_landscape", 0.7f)     //键盘宽度比例:横屏
        val keyboardWidthRatioFloat = float("keyboard_width_ratio_float", 1f)     //悬浮模式键盘宽度比例
        val keyboardWidthRatioLandscapeFloat = float("keyboard_width_ratio_landscape_float", 1f)     //悬浮模式键盘宽度比例:横屏
        val keyboardOffsetXRatio = float("keyboard_offset_x_ratio", 0f)     //非悬浮键盘水平偏移（相对可移动范围）
        val keyboardOffsetXRatioLandscape = float("keyboard_offset_x_ratio_landscape", 0f)     //非悬浮键盘水平偏移:横屏
        val keyboardModeFloat = bool("keyboard_mode_float", false)     // 悬浮模式
        val keyboardModeFloatLandscape = bool("keyboard_mode_float_landscape", false)// 悬浮模式:横屏
        val keyboardBottomPaddingFloat = int("keyboard_padding_bottom", DevicesUtils.dip2px(100))     //竖屏悬浮模式底边距
        val keyboardRightPaddingFloat = int("keyboard_padding_right", DevicesUtils.dip2px(20))     //竖屏悬浮模式右边距
        val keyboardBottomPaddingLandscapeFloat = int("keyboard_padding_bottom_landscape", DevicesUtils.dip2px(50))     //横屏悬浮模式底边距
        val keyboardRightPaddingLandscapeFloat = int("keyboard_padding_right_landscape", DevicesUtils.dip2px(20))     //横屏悬浮模式右边距
        val keyboardBottomPadding = int("keyboard_padding_bottom_normal", DevicesUtils.dip2px(0))     //竖屏非悬浮底边距
        val keyboardRightPadding = int("keyboard_padding_right_normal", DevicesUtils.dip2px(0))     //竖屏非悬浮右边距
        val oneHandedModEnable = bool("keyboard_one_handed_mod_enable", false)     //单手模式开关
        val keyboardHeightRatioOneHanded = float("keyboard_height_ratio_one_handed", AppPrefs.DEFAULT_KEYBOARD_HEIGHT_RATIO)     //单手键盘高度比例
        val keyboardHeightRatioOneHandedLandscape = float("keyboard_height_ratio_one_handed_landscape", AppPrefs.DEFAULT_KEYBOARD_HEIGHT_RATIO_LANDSCAPE)     //单手键盘高度比例:横屏
        val keyboardWidthRatioOneHanded = float("keyboard_width_ratio_one_handed", AppPrefs.ONE_HANDED_DEFAULT_WIDTH_RATIO)     //单手键盘宽度比例
        val keyboardWidthRatioOneHandedLandscape = float("keyboard_width_ratio_one_handed_landscape", AppPrefs.ONE_HANDED_DEFAULT_WIDTH_RATIO)     //单手键盘宽度比例:横屏
        val keyboardOffsetXRatioOneHanded = float("keyboard_offset_x_ratio_one_handed", 1f)     //单手键盘水平偏移（默认右手）
        val keyboardOffsetXRatioOneHandedLandscape = float("keyboard_offset_x_ratio_one_handed_landscape", 1f)     //单手键盘水平偏移:横屏
        val clipboardSuggestShownTime = long("clipboard_suggest_shown_time", 0)     //剪切板联想已展示内容的复制时间水位
        val fullDisplayKeyboardEnable = bool("full_display_keyboard_enable", true)     //全面屏键盘优化
        val fullDisplayKeyModeLeft = string("full_display_key_mode_left", FullDisplayKeyMode.SwitchIme.name)     //全面屏键盘优化:左键盘
        val fullDisplayKeyModeRight = string("full_display_key_mode_right", FullDisplayKeyMode.Clipboard.name)     //全面屏键盘优化：右键盘
        val fullDisplayCenterMode = string("full_display_center_mode", FullDisplayCenterMode.MoveCursor.name)     //全面屏键盘优化：中间区域
        val fullDisplayBarHeightRatio = float("full_display_bar_height_ratio", 0.2f)     //全面屏键盘优化：优化条高度比例

        val keyPressSoundEnable = bool("key_press_sound_enable", true)     //按键音效开关
        val keyPressSoundLevel = int("key_press_sound_level", 50)     //按键音量 0-100
        val keyPressVibrationEnable = bool("key_press_vibration_enable", true)     //按键振动开关
        val keyPressVibrationLevel = int("key_press_vibration_level", 1)     //按键振动 1 跟随系统 / 2-6 由弱到强

        val privacyPolicySure = bool("privacy_policy_sure", false) //是否同意隐私政策
        val flowerTypefaceDefault = stringLike("flower_typeface_default", FlowerTypefaceMode, FlowerTypefaceMode.Mars) //上次选中的花漾字类型，重新开启时作为默认
    }

    inner class Input : ManagedPreferenceCategory(R.string.setting_ime_input, sharedPreferences) {

        val titleChinese = category(R.string.chinese_input_setting)

        val chineseFanTi = switch(
            R.string.setting_jian_fan, "chinese_jian_fan_enable", false
        )

        val doublePYSchemaMode =
            list(
                R.string.double_pinyin_schema_mode,
                "double_pinyin_schema_mode",
                DoublePinyinSchemaMode.flypy,
                DoublePinyinSchemaMode,
                listOf(
                    DoublePinyinSchemaMode.flypy,
                    DoublePinyinSchemaMode.natural,
                    DoublePinyinSchemaMode.abc,
                    DoublePinyinSchemaMode.mspy,
                    DoublePinyinSchemaMode.sogou,
                    DoublePinyinSchemaMode.ziguang,
                ),
                listOf(
                    R.string.double_pinyin_flypy_plus,
                    R.string.double_pinyin_natural,
                    R.string.double_pinyin_abc,
                    R.string.double_pinyin_mspy,
                    R.string.double_pinyin_sougou,
                    R.string.double_pinyin_ziguang,
                )
            )

        val chinesePrediction = switch(
            R.string.chinese_association, "chinese_association_enable", true
        )

        val chinesePredictionDate = switch(
            R.string.chinese_association_date, "chinese_association_date_enable", true
        )

        val cnEnInput = switch(R.string.cn_en_input, "cn_en_input_enable", true)

        val titleEnglish = category(R.string.EnglishInput)

        //输出英文单词:英文补全
        val abcSearchEnglishCell = switch(
            R.string.search_english_cell, "search_english_cell_enable", true
        )

        val abcSpaceAuto = switch(
            R.string.space_auto, "abc_space_auto_enable", false
        ){
            abcSearchEnglishCell.getValue()
        }

        val titleEmoji = category(R.string.emoji_setting)
        val emojiInput = switch(
            R.string.emoji_input, "emoji_input_enable", true
        )

        val titleSymbol = category(R.string.symbol_setting)
        val symbolPairInput = switch(
            R.string.symbol_pair_input, "symbol_pair_input_enable", true
        )
    }

    inner class KeyboardSetting : ManagedPreferenceCategory(R.string.setting_ime_keyboard, sharedPreferences) {

        val candidateTextSize = list(
            R.string.candidate_size_input_setting,
            "candidate_size",
            24,
            IntStringCodec,
            listOf(18, 21, 24, 30, 40),
            listOf(
                R.string.candidate_size_small,
                R.string.candidate_size_smaller,
                R.string.candidate_size_standard,
                R.string.candidate_size_larger,
                R.string.candidate_size_large
            )
        )

        val keyboardBalloonShow = switch(R.string.keypopup_input_settings, "keyboard_balloon_show_enable", false)

        val longPressTimeout = int(
            R.string.long_press_timeout,
            "long_press_timeout",
            400,
            100,
            700,
            "毫秒",
            50,
            defaultLabel = R.string.number_400_ms
        )


        val abcNumberLine = switch(R.string.engish_full_keyboard, "keyboard_abc_number_line_enable", false)

        val lx17WithLeftPrefix = switch(R.string.lx17_with_left_prefix, "lx17_with_left_prefix_enable", true)

        val keyboardDoubleInputKey = switch(R.string.keyboard_double_input_key, "keyboard_double_input_pinyin_enable", true)

        val keyboardMnemonic = switch(R.string.keyboard_mnemonic_show, "keyboard_mnemonic_show_enable", false)

        val spaceSwipeMoveCursor = switch(R.string.space_swipe_move_cursor, "space_swipe_move_cursor", true)

        val spaceSwipeMoveCursorSpeed = int(
            R.string.swipe_move_cursor_speed,
            "swipe_move_cursor_speed",
            10,
            1,
            50,
            "px"
        )

        // 锁定英语键盘:锁定后，切换到英语键盘，下次弹出键盘使用英语模式
        val keyboardLockEnglish = switch(R.string.keyboard_menu_lock_english, "keyboard_menu_lock_english_enable", false)

        val halfWidthSymbolsMode = list(
            R.string.half_width_symbols_tips,
            "half_width_symbols_tips",
            HalfWidthSymbolsMode.All,
            HalfWidthSymbolsMode,
            listOf(
                HalfWidthSymbolsMode.All,
                HalfWidthSymbolsMode.OnlyUsed,
                HalfWidthSymbolsMode.None
            ),
            listOf(
                R.string.half_width_symbols_tips_all,
                R.string.half_width_symbols_tips_only_used,
                R.string.half_width_symbols_tips_none
            )
        )

        // 默认开启：有外接物理键盘时也弹出软键盘（用户可在此开关关闭，关闭后只显示候选栏）。
        // 此前默认关闭，且 ImeService.onEvaluateInputViewShown 会覆盖系统
        // show_ime_with_hard_keyboard 设置，导致系统开关打开也只显示候选栏。
        val showVirtualKeyboardOnPhysicalKeyboard = switch(R.string.show_virtual_keyboard_with_external, "show_virtual_keyboard_with_external", true)
    }

    inner class Voice : ManagedPreferenceCategory(R.string.setting_ime_input, sharedPreferences) {
//        val titleChinese = category(R.string.chinese_input_setting)
    }

    inner class Other : ManagedPreferenceCategory(R.string.setting_ime_other, sharedPreferences) {
        val imeHideIcon = switch(R.string.ime_hide_icon, "ime_hide_icon_enable", false, R.string.ime_hide_icon_tips)

        val privacyMode = list(
            R.string.setting_privacy_mode,
            "privacy_mode",
            PrivacyMode.normal,
            PrivacyMode,
            listOf(PrivacyMode.normal, PrivacyMode.privacy, PrivacyMode.incognito),
            listOf(
                R.string.setting_privacy_mode_normal,
                R.string.setting_privacy_mode_privacy,
                R.string.setting_privacy_mode_incognito,
            ),
            entrySummaries = listOf(
                R.string.setting_privacy_mode_summary_normal,
                R.string.setting_privacy_mode_summary_privacy,
                R.string.setting_privacy_mode_summary_incognito,
            ),
        )
    }


    inner class Clipboard : ManagedPreferenceCategory(R.string.clipboard, sharedPreferences) {
        val clipboardListening = switch(R.string.clipboard_listening, "clipboard_enable", true)
        val clipboardHistoryLimit = int(
            R.string.clipboard_limit,
            "clipboard_limit",
            50,
            10,
            110,
            "条",
            10,
            defaultLabel = R.string.num_50
        ) { clipboardListening.getValue() }
        val clipboardSuggestion = switch(
            R.string.clipboard_suggestion, "clipboard_suggestion", true
        ) { clipboardListening.getValue() }
        val clipboardItemTimeout = int(
            R.string.clipboard_suggestion_timeout,
            "clipboard_item_timeout",
            30,
            10,
            200,
            "秒"
        ) { clipboardListening.getValue() && clipboardSuggestion.getValue() }

        val clipboardLayoutCompact = list(
            R.string.clipboard_layout_compact_mode,
            "clipboard_layout_mode",
            ClipboardLayoutMode.ListView,
            ClipboardLayoutMode,
            listOf(
                ClipboardLayoutMode.ListView,
                ClipboardLayoutMode.GridView,
                ClipboardLayoutMode.FlexboxView
            ),
            listOf(
                R.string.clipboard_layout_mode_list,
                R.string.clipboard_layout_mode_grid,
                R.string.clipboard_layout_mode_flexbox
            )
        ) {
            clipboardListening.getValue()
        }
    }

    private val providers = mutableListOf<ManagedPreferenceProvider>()

    fun <T : ManagedPreferenceProvider> registerProvider(
        providerF: (SharedPreferences) -> T
    ): T {
        val provider = providerF(sharedPreferences)
        providers.add(provider)
        return provider
    }

    private fun <T : ManagedPreferenceProvider> T.register() = this.apply {
        registerProvider { this }
    }


    val internal = Internal().register()
    val voice = Voice().register()
    val input = Input().register()
    val clipboard = Clipboard().register()
    val keyboardSetting = KeyboardSetting().register()
    val other = Other().register()

    private val onSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            providers.forEach {
                it.managedPreferences[key]?.fireChange()
            }
        }

    @RequiresApi(Build.VERSION_CODES.N)
    fun syncToDeviceEncryptedStorage() {
        val ctx = Launcher.instance.context.createDeviceProtectedStorageContext()
        val sp = PreferenceManager.getDefaultSharedPreferences(ctx)
        sp.edit {
            internal.managedPreferences.forEach {
                it.value.putValueTo(this@edit)
            }

            input.managedPreferences.forEach {
                it.value.putValueTo(this@edit)
            }
            voice.managedPreferences.forEach {
                it.value.putValueTo(this@edit)
            }
            clipboard.managedPreferences.forEach {
                it.value.putValueTo(this@edit)
            }
            keyboardSetting.managedPreferences.forEach {
                it.value.putValueTo(this@edit)
            }
            other.managedPreferences.forEach {
                it.value.putValueTo(this@edit)
            }
        }
    }
    companion object {
        const val DEFAULT_KEYBOARD_HEIGHT_RATIO = 0.25f
        const val DEFAULT_KEYBOARD_HEIGHT_RATIO_LANDSCAPE = 0.45f
        const val ONE_HANDED_DEFAULT_WIDTH_RATIO = 0.8f
        private var instance: AppPrefs? = null

        private const val candidateTextSizeMigrated = "candidate_text_size_migrated_v2"

        // 候选词字号从 25~100% 改为五档 dp 值（20/22/24/26/28），默认档保持改造前的观感
        private fun migrateCandidateTextSize(sharedPreferences: SharedPreferences) {
            if (sharedPreferences.getBoolean(candidateTextSizeMigrated, false)) {
                return
            }
            val raw = sharedPreferences.all["candidate_size"]
            val migrated = when (raw) {
                is Int -> 20 + ((raw - 25) / 18.75f).roundToInt().coerceIn(0, 4) * 2
                is String -> {
                    val n = raw.toIntOrNull()
                    when {
                        n == null -> 24
                        // 上一版曾存过 17~21 的五档序号
                        n in 17..21 -> 20 + (n - 17) * 2
                        n in 20..28 -> n
                        else -> 24
                    }
                }
                else -> null
            }
            sharedPreferences.edit {
                if (migrated != null) putString("candidate_size", migrated.toString())
                putBoolean(candidateTextSizeMigrated, true)
            }
        }

        /**
         * MUST call before use
         */
        fun init(sharedPreferences: SharedPreferences) {
            if (instance != null)
                return
            migrateCandidateTextSize(sharedPreferences)
            instance = AppPrefs(sharedPreferences)
            sharedPreferences.registerOnSharedPreferenceChangeListener(getInstance().onSharedPreferenceChangeListener)
        }

        fun getInstance() = instance!!
    }
}

private object IntStringCodec : ManagedPreference.StringLikeCodec<Int> {
    override fun decode(raw: String): Int? = raw.toIntOrNull()
}