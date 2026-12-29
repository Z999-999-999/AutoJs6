package com.yuyan.inputmethod.core

import android.content.Context
import com.yuyan.imemodule.application.CustomConstant
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.application.RimeDataInstaller
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.system.measureTimeMillis

class Rime(fullCheck: Boolean) {

    init {
        startup(Launcher.instance.context, fullCheck)
    }

    companion object {
        private var instance: Rime? = null
        private var mContext: RimeContext? = null
        private var mStatus: RimeStatus? = null

        /**
         * native 引擎是否已成功启动。词库未完整落盘时 startup 不调用 native，
         * 所有包装方法在此状态下返回安全默认值，避免未初始化引擎被调用崩溃。
         */
        @Volatile
        var isStarted: Boolean = false
            private set

        private val notificationFlow_ = MutableSharedFlow<RimeNotification>(
            extraBufferCapacity = 8,
            onBufferOverflow = BufferOverflow.DROP_OLDEST
        )

        /** 部署进度等引擎通知，UI 层通过该 Flow 观察 */
        val notificationFlow = notificationFlow_.asSharedFlow()

        @JvmStatic
        fun getInstance(fullCheck: Boolean = false): Rime {
            if (instance == null) instance = Rime(fullCheck)
            return instance!!
        }

        init {
            System.loadLibrary("yuyanime")
        }

        /**
         * 启动引擎（幂等、串行化）。先过词库门控：数据未完整落盘时同步等待复制完成，
         * 复制失败则不启动 native 并保持 isStarted=false，下次调用重试。
         */
        @Synchronized
        fun startup(context: Context, fullCheck: Boolean) {
            if (isStarted) return
            if (!RimeDataInstaller.ensureInstalled(context)) return
            startupRime(context, CustomConstant.RIME_DICT_PATH, CustomConstant.RIME_DICT_PATH, fullCheck)
            isStarted = true
            updateStatus()
        }

        /** 未启动时尝试启动一次（词库已就绪时只是 native 初始化），返回是否可用。 */
        private fun ensureStarted(): Boolean {
            if (isStarted) return true
            startup(Launcher.instance.context, false)
            return isStarted
        }

        /** 当前方案；引擎未启动时返回空串，调用方按未知方案处理。 */
        @Synchronized
        fun currentSchema(): String = if (ensureStarted()) getCurrentRimeSchema() else ""

        @Synchronized
        fun commit(): RimeCommit? = if (isStarted) getRimeCommit() else null

        @Synchronized
        fun context(): RimeContext? = if (isStarted) getRimeContext() else null

        /** 无痕模式下发（包装 external，引擎未启动时跳过，启动后由 syncPrivacyMode 补发）。 */
        @Synchronized
        fun setPrivacyMode(enabled: Boolean) {
            if (isStarted) setYuyanPrivacyMode(enabled)
        }

        @JvmStatic
        @Synchronized
        fun destroy() {
            if (isStarted) exitRime()
            isStarted = false
            instance = null
            mContext = null
            mStatus = null
        }

        fun updateStatus() {
            if (!isStarted) {
                mStatus = RimeStatus()
                return
            }
            measureTimeMillis {
                mStatus = getRimeStatus() ?: RimeStatus()
            }
        }

        fun updateContext() {
            if (!isStarted) {
                mContext = RimeContext()
                mStatus = RimeStatus()
                return
            }
            measureTimeMillis {
                mContext = getRimeContext() ?: RimeContext()
            }
            updateStatus()
        }

        @JvmStatic
        val isComposing get() = mStatus?.isComposing == true

        @JvmStatic
        fun hasMenu(): Boolean {
            return isComposing && mContext?.menu?.numCandidates != 0
        }

        @JvmStatic
        fun hasRight(): Boolean {
            return hasMenu() && mContext?.menu?.isLastPage == false
        }

        @JvmStatic
        val composition: RimeComposition?
            get() = mContext?.composition

        @JvmStatic
        val compositionText: String
            get() = composition?.preedit ?: ""

        @JvmStatic
        @Synchronized
        fun processKey(keycode: Int, mask: Int): Boolean {
            if (keycode <= 0 || keycode == 0xffffff) return false
            if (!ensureStarted()) return false
            setRimePageSize(100)
            return processRimeKey(keycode, mask).also {
                updateContext()
            }
        }

        @JvmStatic
        @Synchronized
        fun selectPinyin(index: Int): Boolean {
            if (!isStarted) return false
            return selectRimePinyin(index).also {
                updateContext()
            }
        }

        @Synchronized
        fun pinyins(): Array<String> {
            if (!isStarted) return emptyArray()
            val result = getRimePinyins()
            return if (result.isEmpty()) emptyArray() else result.split("\n").toTypedArray()
        }

        @JvmStatic
        @Synchronized
        fun clearComposition() {
            if (!isStarted) return
            clearRimeComposition()
            updateContext()
        }

        @JvmStatic
        @Synchronized
        fun selectCandidate(index: Int): Boolean {
            if (!isStarted) return false
            return selectRimeCandidate(index).also {
                updateContext()
            }
        }

        /**
         * 删除候选词。仅对用户学习词生效，系统词库词在引擎侧会被忽略。
         * 删除后候选列表可能重排，需要刷新上下文。
         */
        @JvmStatic
        @Synchronized
        fun deleteCandidate(index: Int): Boolean {
            if (!isStarted) return false
            return deleteRimeCandidate(index).also {
                updateContext()
            }
        }

        /**
         * 判断候选词是否来自用户词典（用户自造 / 自动学习词），供 UI 决定是否允许删除。
         */
        @JvmStatic
        @Synchronized
        fun isUserDictCandidate(index: Int): Boolean {
            if (!isStarted) return false
            return isYuyanUserDictCandidate(index)
        }

        @JvmStatic
        @Synchronized
        fun setOption(option: String, value: Boolean) {
            if (isStarted) setRimeOption(option, value)
        }

        @JvmStatic
        @Synchronized
        fun selectSchema(schemaId: String): Boolean {
            if (!ensureStarted()) return false
            // 已移除/未知方案回退全键拼音，不下发给引擎
            return selectRimeSchema(CustomConstant.normalizeSchema(schemaId)).also {
                updateContext()
            }
        }

        @Synchronized
        fun getAssociateList(key: String?): Array<String?> {
            if (!isStarted) return emptyArray()
            return getRimeAssociateList(key)
        }

        @Synchronized
        fun chooseAssociate(index: Int): Boolean {
            if (!isStarted) return false
            return selectRimeAssociate(index)
        }

        /**
         * 扫描文本尾部的算式并求值。返回 "0" 表示没有算式，"2" 表示需要更大窗口，
         * "1\n<候选>" 表示表达式候选（首行后每行一个候选）。
         */
        @Synchronized
        fun getExpressionCandidates(text: String, window: Int): String {
            if (!isStarted) return "1"
            return getYuyanExpressionCandidates(text, window)
        }

        @Synchronized
        fun getPhrases(): String = if (ensureStarted()) getYuyanPhrases() else ""

        @Synchronized
        fun derivePhraseCode(content: String): String =
            if (ensureStarted()) deriveYuyanPhraseCode(content) else ""

        @Synchronized
        fun addPhrase(codes: String, content: String, keep: Boolean): Boolean =
            ensureStarted() && addYuyanPhrase(codes, content, keep)

        @Synchronized
        fun removePhrase(content: String): Boolean =
            ensureStarted() && removeYuyanPhrase(content)

        @Synchronized
        fun clearPhrases(): Boolean = isStarted && clearYuyanPhrases()

        @JvmStatic
        external fun startupRime(context: Context, sharedDir: String, userDir: String, fullCheck: Boolean, )

        @JvmStatic
        external fun exitRime()

        @JvmStatic
        external fun setRimePageSize(pageSize:Int)

        @JvmStatic
        external fun processRimeKey(keycode: Int, mask: Int): Boolean

        @JvmStatic
        external fun clearRimeComposition()

        @JvmStatic
        external fun getRimeCommit(): RimeCommit?

        @JvmStatic
        external fun getRimeContext(): RimeContext?

        @JvmStatic
        external fun getRimeStatus(): RimeStatus?

        @JvmStatic
        external fun setRimeOption(option: String, value: Boolean, )

        @JvmStatic
        external fun getCurrentRimeSchema(): String

        @JvmStatic
        external fun selectRimeSchema(schemaId: String): Boolean

        @JvmStatic
        external fun selectRimeCandidate(index: Int): Boolean

        @JvmStatic
        external fun deleteRimeCandidate(index: Int): Boolean

        @JvmStatic
        external fun isYuyanUserDictCandidate(index: Int): Boolean

        @JvmStatic
        external fun getRimeKeycodeByName(name: String): Int

        @JvmStatic
        external fun getRimeAssociateList(key: String?): Array<String?>

        @JvmStatic
        external fun selectRimeAssociate(index: Int): Boolean

        @JvmStatic
        external fun getRimePinyins(): String

        @JvmStatic
        external fun selectRimePinyin(index: Int): Boolean

        @JvmStatic
        external fun getYuyanExpressionCandidates(text: String, window: Int): String

        @JvmStatic
        external fun getYuyanPhrases(): String

        @JvmStatic
        external fun deriveYuyanPhraseCode(content: String): String

        @JvmStatic
        external fun addYuyanPhrase(codes: String, content: String, keep: Boolean): Boolean

        @JvmStatic
        external fun removeYuyanPhrase(content: String): Boolean

        @JvmStatic
        external fun clearYuyanPhrases(): Boolean

        @JvmStatic
        external fun setYuyanPrivacyMode(enabled: Boolean)

        /** 由 native 维护线程回调，只做分发，禁止在此操作 UI */
        @JvmStatic
        fun handleRimeNotification(messageType: String, messageValue: String) {
            notificationFlow_.tryEmit(RimeNotification.create(messageType, messageValue))
        }
    }
}
