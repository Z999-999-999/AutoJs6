package com.yuyan.imemodule.manager

import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.behavior.PrivacyMode
import com.yuyan.imemodule.service.InputDispatcher
import com.yuyan.imemodule.utils.thread.ThreadPoolUtils
import com.yuyan.inputmethod.RimeEngine
import com.yuyan.inputmethod.core.Rime

/**
 * 隐私档位切换（温和版：只停学习与记录，永不清空已有数据）。
 *
 * - normal（正常）：学习用户词、记录剪贴板历史、可新增常用语。
 * - privacy（隐私，轻）：只停止用户词库学习（引擎切到 enable_user_dict:false 变体，
 *   见 setYuyanPrivacyMode）；剪贴板与常用语照常记录；已有用户词库保留不删。
 * - incognito（无痕，重）：在隐私基础上再停止新增记录——不记录新的剪贴板历史
 *   （ClipboardHelper 入口拦截）、不新增/修改常用语（PhraseStore.add 拦截）；
 *   已有剪贴板历史、常用语、用户词库全部保留，无痕期间仍可查看与使用，
 *   只是不再产生新记录。切回 normal/privacy 后恢复学习与记录。
 *
 * 切换到 privacy/incognito 时重启引擎使 enable_user_dict 变体立即生效，
 * 重启过程不删除任何用户数据。
 */
object PrivacyManager {

    fun mode(): PrivacyMode = AppPrefs.getInstance().other.privacyMode.getValue()

    /** 是否为无痕(重)档：停止新增剪贴板历史与常用语记录（已有记录保留可查看使用） */
    fun isIncognito(): Boolean = mode().isIncognito

    fun applyMode() {
        val mode = mode()
        ThreadPoolUtils.executeSingleton {
            when (mode) {
                // 切回正常：恢复用户词学习；剪贴板/常用语记录由各自入口按档位实时判断，自动恢复
                PrivacyMode.normal -> Rime.setPrivacyMode(false)
                PrivacyMode.privacy, PrivacyMode.incognito -> restartEngine()
            }
        }
    }

    /** 重启引擎并按保存方案恢复，syncPrivacyMode 会把新档位下发给引擎。不清理任何已有数据。 */
    private fun restartEngine() {
        RimeEngine.destroy()
        InputDispatcher.resetIme()
    }
}
