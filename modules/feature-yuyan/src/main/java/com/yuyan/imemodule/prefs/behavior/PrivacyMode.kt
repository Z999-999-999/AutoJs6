package com.yuyan.imemodule.prefs.behavior

import com.yuyan.imemodule.view.preference.ManagedPreference

/**
 * 隐私档位（温和版，只停学习与记录，不清空已有数据）：
 * normal 正常学习与记录；privacy 只停用户词学习；
 * incognito 再停新增剪贴板历史与常用语记录，已有记录保留可查看使用。
 */
enum class PrivacyMode {
    normal,
    privacy,
    incognito;

    /** 是否停止用户词库学习（privacy 与 incognito 均为 true），下发给引擎 setYuyanPrivacyMode */
    val disablesUserDictLearning: Boolean
        get() = this != normal

    val isIncognito: Boolean
        get() = this == incognito

    companion object : ManagedPreference.StringLikeCodec<PrivacyMode> {
        override fun decode(raw: String) = PrivacyMode.valueOf(raw)
    }
}
