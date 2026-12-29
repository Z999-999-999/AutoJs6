package com.yuyan.imemodule.manager

import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import com.yuyan.imemodule.application.CustomConstant
import com.yuyan.imemodule.prefs.AppPrefs.Companion.getInstance
import com.yuyan.imemodule.keyboard.KeyboardManager
import com.yuyan.imemodule.keyboard.container.InputBaseContainer
import com.yuyan.imemodule.service.InputDispatcher
import com.yuyan.imemodule.utils.KeyboardLoaderUtil

/**
 * 输入法模式转换器。设置输入法的软键盘。
 */
object InputModeSwitcher {
    /**
     * User defined key code, used by soft keyboard. 选择候选词按键。
     */
    const val USER_KEYCODE_SELECTED = -1

    /**
     * User defined key code, used by soft keyboard. 语言键的code,语言切换键。
     */
    const val USER_KEYCODE_LANG = -2

    /**
     * User defined key code, used by soft keyboard. 语言键的code,符号键盘切换键。
     */
    const val USER_KEYCODE_SYMBOL = -3

    /**
     * User defined key code, used by soft keyboard. 语言键的code,表情键盘切换键。
     */
    const val USER_KEYCODE_EMOJI = -4

    /**
     * User defined key code, used by soft keyboard. 语言键的code,数字键盘切换键。
     */
    const val USER_KEYCODE_NUMBER = -5

    /**
     * User defined key code, used by soft keyboard. 语言键的code,数字键盘返回按键。
     */
    const val USER_KEYCODE_RETURN = -6

    /**
     * User defined key code, used by soft keyboard. 语言键的code,编辑键盘。
     */
    const val USER_KEYCODE_TEXTEDIT = -7

    /**
     * User defined key code, used by soft keyboard. 逗号按钮，长按选择表情。
     */
    const val USER_KEYCODE_COMMA_EMOJI = -8

    /**
     * User defined key code, used by soft keyboard. 方向控制。或谷歌键盘的重输按钮
     */
    const val USER_KEYCODE_CURSOR_DIRECTION = -9

    /**
     * User defined key code, used by soft keyboard. 语言键的code,九宫格符号侧栏占位符。
     */
    const val USER_KEYCODE_LEFT_SYMBOL = -12

    /**
     * User defined key code, used by soft keyboard. 语言键的code,逗号（中文：，;英文：,）。
     */
    const val USER_KEYCODE_LEFT_COMMA = -13
    /**
     * User defined key code, used by soft keyboard. 语言键的code,句号（中文：。;英文：.）。
     */
    const val USER_KEYCODE_LEFT_PERIOD = -14
    /**
     * User defined key code, used by soft keyboard. 语言键的code,星号（*）。
     */
    const val USER_KEYCODE_STAR = -17

    /**
     * User defined key code, used by soft keyboard. 编辑键盘方向
     */
    const val USER_KEYCODE_SELECT_MODE = -18
    const val USER_KEYCODE_SELECT_ALL = -19
    const val USER_KEYCODE_CUT = -20
    const val USER_KEYCODE_COPY = -21
    const val USER_KEYCODE_PASTE = -22
    const val USER_KEYCODE_MOVE_START = -23
    const val USER_KEYCODE_MOVE_END = -24


    /**
     * Bits used to indicate soft keyboard layout. If none bit is set, the
     * current input mode does not require a soft keyboard.
     * 第8位指明软键盘的布局。如果最8位为0，那么就表明当前输入法模式不需要软键盘。
     */
    const val MASK_SKB_LAYOUT = 0xff00 //不同位代表意义:布局（2位）/语言/大小写/0/0/0/0

    /**
     * A kind of soft keyboard layout. An input mode should be anded with
     * [.MASK_SKB_LAYOUT] to get its soft keyboard layout. 指明标准的传统键盘,拼音
     */
    const val MASK_SKB_LAYOUT_QWERTY_PINYIN = 0x1000

    /**
     * A kind of soft keyboard layout. An input mode should be anded with
     * [.MASK_SKB_LAYOUT] to get its soft keyboard layout. 指明九宫格软键盘，拼音
     */
    const val MASK_SKB_LAYOUT_T9_PINYIN = 0x2000

    /**
     * A kind of soft keyboard layout. An input mode should be anded with
     * [.MASK_SKB_LAYOUT] to get its soft keyboard layout. 指明标准的传统键盘
     */
    const val MASK_SKB_LAYOUT_QWERTY_ABC = 0x4000

    /**
     * A kind of soft keyboard layout. An input mode should be anded with
     * [.MASK_SKB_LAYOUT] to get its soft keyboard layout. 指明数字键
     */
    const val MASK_SKB_LAYOUT_NUMBER = 0x5000

    /**
     * A kind of soft keyboard layout. An input mode should be anded with
     * [.MASK_SKB_LAYOUT] to get its soft keyboard layout. 指明乱序17
     */
    const val MASK_SKB_LAYOUT_LX17 = 0x6000

    /**
     * A kind of soft keyboard layout. An input mode should be anded with
     * [.MASK_SKB_LAYOUT] to get its soft keyboard layout. 指明文本编辑键盘
     */
    const val MASK_SKB_LAYOUT_TEXTEDIT= 0x8000

    /**
     * 第6位指明语言。
     */
    private const val MASK_LANGUAGE = 0x00f0

    /**
     * Used to indicate the current language. An input mode should be anded with
     * [.MASK_LANGUAGE] to get this information. 指明中文语言。
     */
    const val MASK_LANGUAGE_CN = 0x0010

    /**
     * Used to indicate the current language. An input mode should be anded with
     * [.MASK_LANGUAGE] to get this information. 指明英文语言。
     */
    private const val MASK_LANGUAGE_EN = 0x0020

    /**
     * 指明软键盘状态为低（小写）。
     */
    private const val MASK_CASE_LOWER = 0x0000

    /**
     * Mode for inputing Chinese with soft keyboard. 九宫格软键盘、中文模式
     */
    const val MODE_T9_CHINESE = MASK_SKB_LAYOUT_T9_PINYIN or MASK_LANGUAGE_CN

    /**
     * Mode for inputing English lower characters with soft keyboard. 标准软键盘、英文、小写模式
     */
    private const val MODE_SKB_ENGLISH_LOWER = MASK_SKB_LAYOUT_QWERTY_ABC or MASK_LANGUAGE_EN

    /**
     * Unset mode. 未设置输入法模式。
     */
    private const val MODE_UNSET = 0
    /**
     * The input mode for the current edit box. 当前输入法的模式
     */
    private var mInputMode = MODE_UNSET

    /**
     * Used to remember recent mode to input language. 最近的语言输入法模式
     */
    private var mRecentLauageInputMode = MODE_UNSET

	@JvmField
	val mToggleStates = ToggleStates()

    @JvmField
    var isPhrasesEditing = false

    class ToggleStates {
        @JvmField
        var modifiers = MASK_CASE_LOWER
        @JvmField
		var imeAction = 0
    }

    // 语言键盘
    val skbImeLayout: Int
        get() = mRecentLauageInputMode and MASK_SKB_LAYOUT

    val currentInputMode: Int
        get() = mInputMode

    // 已移除键盘布局的旧值（0x3000/0x7000），仅用于识别旧版本保存的偏好并回退，
    // 不再对应任何实际键盘，禁止作为可选布局使用。
    private const val REMOVED_SKB_LAYOUT_A = 0x3000
    private const val REMOVED_SKB_LAYOUT_B = 0x7000

    /**
     * 已移除键盘的旧模式回退九键中文，其余模式原样返回。
     * 所有从偏好恢复模式的入口都必须先过这里。
     */
    fun sanitizeInputMode(mode: Int): Int = when (mode and MASK_SKB_LAYOUT) {
        REMOVED_SKB_LAYOUT_A, REMOVED_SKB_LAYOUT_B -> MODE_T9_CHINESE
        else -> mode
    }

    /** 启动时修正已保存偏好：方案与键盘模式若指向已移除的键盘，写回回退值。 */
    fun sanitizeSavedPrefs() {
        val internal = getInstance().internal
        val schema = internal.pinyinModeRime.getValue()
        if (!CustomConstant.isSupportedSchema(schema)) {
            internal.pinyinModeRime.setValue(CustomConstant.normalizeSchema(schema))
        }
        val pinyinMode = internal.inputMethodPinyinMode.getValue()
        if (sanitizeInputMode(pinyinMode) != pinyinMode) {
            internal.inputMethodPinyinMode.setValue(sanitizeInputMode(pinyinMode))
        }
        val defaultMode = internal.inputDefaultMode.getValue()
        if (sanitizeInputMode(defaultMode) != defaultMode) {
            internal.inputDefaultMode.setValue(sanitizeInputMode(defaultMode))
        }
    }

    /** 恢复进入内部编辑前的输入法模式 */
    fun restoreInputMode(mode: Int) {
        val sanitized = sanitizeInputMode(mode)
        if (sanitized != MODE_UNSET && sanitized != mInputMode) saveInputMode(sanitized)
    }

    // 键盘
    val skbLayout: Int
        get() = mInputMode and MASK_SKB_LAYOUT

    /**
     * 根据编辑框的 EditorInfo 信息获取软键盘的输入法模式。
     */
    fun requestInputWithSkb(editorInfo: EditorInfo) {
        var newInputMode: Int
        when (editorInfo.inputType and EditorInfo.TYPE_MASK_CLASS) {
            EditorInfo.TYPE_CLASS_NUMBER, EditorInfo.TYPE_CLASS_PHONE, EditorInfo.TYPE_CLASS_DATETIME -> newInputMode = MASK_SKB_LAYOUT_NUMBER
            else -> {
                val v = editorInfo.inputType and EditorInfo.TYPE_MASK_VARIATION
                newInputMode = if (v == EditorInfo.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || v == EditorInfo.TYPE_TEXT_VARIATION_PASSWORD
                    || v == EditorInfo.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || v == EditorInfo.TYPE_TEXT_VARIATION_WEB_PASSWORD) {
                    MODE_SKB_ENGLISH_LOWER
                } else if (isChinese || isEnglish) {
                    // 保留用户当前中英模式：清空搜索框、输入连接重建等会重新走
                    // onStartInput，不能因此把英文重置回中文默认。仅数字/密码等
                    // 输入框类型明确要求的场景才覆盖（见上与 TYPE_CLASS_NUMBER）。
                    mInputMode
                } else if (mRecentLauageInputMode != MODE_UNSET) {
                    // 从数字/编辑键盘回到文本框：恢复最近的语言模式
                    mRecentLauageInputMode
                } else if(getInstance().keyboardSetting.keyboardLockEnglish.getValue()){
                    getInstance().internal.inputDefaultMode.getValue()
                } else{
                    getInstance().internal.inputMethodPinyinMode.getValue()
                }
            }
        }
        val hasNoEnterAction = (editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        mToggleStates.imeAction = if(hasNoEnterAction) 0 else editorInfo.imeOptions and EditorInfo.IME_MASK_ACTION
        if (newInputMode != mInputMode && MODE_UNSET != newInputMode) {
            saveInputMode(newInputMode)
            KeyboardManager.instance.switchKeyboard()
        }
        (KeyboardManager.instance.currentContainer as? InputBaseContainer)?.updateStates()
    }

    /**
     * 通过我们定义的软键盘的按键，切换输入法模式。
     */
    fun switchModeForUserKey(userKey: Int) {
        var newInputMode = MODE_UNSET
        if (USER_KEYCODE_LANG == userKey) {
            newInputMode = if (isChinese) MODE_SKB_ENGLISH_LOWER else getInstance().internal.inputMethodPinyinMode.getValue()
        } else if (USER_KEYCODE_NUMBER == userKey) {
            newInputMode = MASK_SKB_LAYOUT_NUMBER
        } else if (USER_KEYCODE_TEXTEDIT == userKey) {
            newInputMode = MASK_SKB_LAYOUT_TEXTEDIT
        } else if (USER_KEYCODE_RETURN == userKey) {
            newInputMode = if (mRecentLauageInputMode != 0) mRecentLauageInputMode else getInstance().internal.inputMethodPinyinMode.getValue()
        }
        saveInputMode(newInputMode)
        KeyboardManager.instance.switchKeyboard()
    }

    /**
     * 通过应用内设置，切换输入法模式。
     */
    fun switchModeForSetting(value: Pair<Int, String>) {
        // 已移除的布局与方案在此统一回退，调用方传什么都不会切到不存在的键盘/方案
        val layout = value.first and MASK_SKB_LAYOUT
        val safeValue = if (layout == REMOVED_SKB_LAYOUT_A || layout == REMOVED_SKB_LAYOUT_B) {
            Pair(MASK_SKB_LAYOUT_T9_PINYIN, CustomConstant.SCHEMA_ZH_T9)
        } else {
            Pair(value.first, CustomConstant.normalizeSchema(value.second))
        }
        val inputMode = safeValue.first or MASK_LANGUAGE_CN
        getInstance().internal.inputMethodPinyinMode.setValue(inputMode)
        getInstance().internal.pinyinModeRime.setValue(safeValue.second)
        saveInputMode(inputMode)
        KeyboardLoaderUtil.instance.clearKeyboardMap()
        KeyboardManager.instance.clearKeyboard()
        KeyboardManager.instance.switchKeyboard(inputMode and MASK_SKB_LAYOUT)
    }

    // 记录SHIFT点击时间，作为双击判断
    private var lsatClickTime = 0L

    fun processShiftKey(userKey: Int) {
        mToggleStates.modifiers = if(System.currentTimeMillis() - lsatClickTime < 300){
            KeyEvent.META_CAPS_LOCK_ON
        } else if (MASK_CASE_LOWER == mToggleStates.modifiers) {
            KeyEvent.META_SHIFT_ON
        } else {
            MASK_CASE_LOWER
        }
        InputDispatcher.setCharCase(mToggleStates.modifiers)
        lsatClickTime = System.currentTimeMillis()
        (KeyboardManager.instance.currentContainer as? InputBaseContainer)?.updateStates()
    }

    val isNumberSkb: Boolean
        /**
         * 是否是数字盘输入法模式
         */
        get() = mInputMode and MASK_SKB_LAYOUT == MASK_SKB_LAYOUT_NUMBER

    val isTextEditSkb: Boolean
        get() = mInputMode and MASK_SKB_LAYOUT == MASK_SKB_LAYOUT_TEXTEDIT

    val isChinese: Boolean
        /**
         * 是否是中文语言。
         */
        get() = mInputMode and MASK_LANGUAGE == MASK_LANGUAGE_CN
    val isChineseT9: Boolean
        /**
         * 是否的9宫格中文语言
         */
        get() = mInputMode and (MASK_SKB_LAYOUT or MASK_LANGUAGE) == MODE_T9_CHINESE

    val isQwert: Boolean
        /**
         * 是否的全键中文语言
         */
        get() = mInputMode and MASK_SKB_LAYOUT == MASK_SKB_LAYOUT_QWERTY_PINYIN || mInputMode and MASK_SKB_LAYOUT == MASK_SKB_LAYOUT_QWERTY_ABC

    val isEnglish: Boolean
        /**
         * 是否是软件盘英语模式
         */
        get() = mInputMode and MASK_LANGUAGE == MASK_LANGUAGE_EN
    val isLower: Boolean
        get() = mToggleStates.modifiers == MASK_CASE_LOWER

    /**
     * 保存新的输入法模式
     */
    fun saveInputMode(newInputMode: Int) {
        val oldInputMode = mInputMode
        mInputMode = sanitizeInputMode(newInputMode) // 设置新的输入法模式为当前的输入法模式
        if (mInputMode != oldInputMode && mInputMode != MODE_UNSET) {
            // 模式切换（中英互切、进出数字/编辑键盘、设置里换布局）时清空上一
            // 模式的候选/联想与引擎组词，否则候选栏会残留旧候选，按第一个键才刷新。
            // DictDecoder.reset 经 LiveData 通知候选栏立即重绘为空。
            InputDispatcher.reset()
        }
        if (isEnglish) {
            InputDispatcher.initImeSchema(CustomConstant.SCHEMA_EN)
        } else {
            InputDispatcher.initImeSchema(
                CustomConstant.normalizeSchema(getInstance().internal.pinyinModeRime.getValue())
            )
        }
        if (isChinese || isEnglish) {
            mRecentLauageInputMode = mInputMode
            getInstance().internal.inputDefaultMode.setValue(mInputMode)
        }
        mToggleStates.modifiers = when(InputDispatcher.getCurrentRimeSchema()) {
            CustomConstant.SCHEMA_ZH_T9, CustomConstant.SCHEMA_ZH_DOUBLE_LX17 -> KeyEvent.META_CAPS_LOCK_ON
            else -> MASK_CASE_LOWER
        }
    }

    /**
     * 大写模式下输入任何按键后，Shift按键状态重置一下
     */
    fun resetCharCase() {
        if(mToggleStates.modifiers == KeyEvent.META_SHIFT_ON){
            mToggleStates.modifiers = MASK_CASE_LOWER
            (KeyboardManager.instance.currentContainer as? InputBaseContainer)?.updateStates()
        }
    }

//    /**
//     * 重置输入法模式
//     */
//    fun reset( ) {
//        mInputMode = MODE_UNSET
//        mRecentLauageInputMode = MODE_UNSET
//    }

}
