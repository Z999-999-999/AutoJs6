package com.yuyan.imemodule.application

/**
 * 用户自定义常量类
 */
object CustomConstant {
    var RIME_DICT_PATH = Launcher.instance.context.getExternalFilesDir("rime").toString()
    const val SCHEMA_ZH_T9 = "t9_pinyin" // 拼音九键
    const val SCHEMA_ZH_QWERTY = "pinyin" // 拼音全键
    const val SCHEMA_EN = "english"         // 英语方案
    const val SCHEMA_ZH_DOUBLE_FLYPY = "double_pinyin_" // 小鹤双拼
    const val SCHEMA_ZH_DOUBLE_LX17 = "double_pinyin_ls17" // 乱序17双拼
    const val CURRENT_RIME_DICT_DATA_VERSIOM = 20261229
    const val YUYAN_IME_REPO = "https://github.com/gurecn/YuyanIme-android"
    const val FEEDBACK_TXC_REPO = "https://github.com/gurecn/YuyanIme-android/issues"

    /** 当前打包词库实际包含的全部方案（与 assets/rime/build/default.yaml 一致）。 */
    val SUPPORTED_SCHEMAS: Set<String> = setOf(
        SCHEMA_ZH_T9,
        SCHEMA_ZH_QWERTY,
        SCHEMA_EN,
        SCHEMA_ZH_DOUBLE_LX17,
        SCHEMA_ZH_DOUBLE_FLYPY + "flypy",
        SCHEMA_ZH_DOUBLE_FLYPY + "natural",
        SCHEMA_ZH_DOUBLE_FLYPY + "abc",
        SCHEMA_ZH_DOUBLE_FLYPY + "mspy",
        SCHEMA_ZH_DOUBLE_FLYPY + "sogou",
        SCHEMA_ZH_DOUBLE_FLYPY + "ziguang",
    )

    fun isSupportedSchema(schema: String?): Boolean = schema in SUPPORTED_SCHEMAS

    /**
     * 把旧偏好/外部传入的方案归一化到实际存在的方案：
     * 已移除/未知方案一律回退全键拼音，避免引擎 selectSchema 到不存在的方案。
     */
    fun normalizeSchema(schema: String?): String =
        if (isSupportedSchema(schema)) schema!! else SCHEMA_ZH_QWERTY
}
