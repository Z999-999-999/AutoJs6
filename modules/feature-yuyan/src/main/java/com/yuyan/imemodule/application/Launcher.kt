package com.yuyan.imemodule.application

import android.annotation.SuppressLint
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager
import com.yuyan.imemodule.data.emojicon.YuyanEmojiCompat
import com.yuyan.imemodule.data.theme.ThemeManager
import com.yuyan.imemodule.data.theme.ThemeManager.prefs
import com.yuyan.imemodule.database.DataBaseKT
import com.yuyan.imemodule.manager.InputModeSwitcher
import com.yuyan.imemodule.manager.PrivacyManager
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.service.ClipboardHelper
import com.yuyan.imemodule.service.InputDispatcher
import com.yuyan.imemodule.utils.thread.ThreadPoolUtils
import com.yuyan.inputmethod.PhraseStore

class Launcher {
    lateinit var context: Context
        private set

    fun initData(context: Context) {
        this.context = context
        currentInit()
        onInitDataChildThread()
    }

    private fun currentInit() {
        AppPrefs.init(PreferenceManager.getDefaultSharedPreferences(context))
        // 宿主 AutoJs6 内置形态：隐私同意状态由宿主预置，首次打开不再弹语燕
        // 隐私同意页、引擎直接工作（biao 已定）；隐私声明文本仍保留在设置/文档可查看。
        runCatching {
            val privacy = AppPrefs.getInstance().internal.privacyPolicySure
            if (!privacy.getValue()) privacy.setValue(true)
        }
        // 旧版本保存的已移除键盘模式与方案先回退，避免键盘恢复时切到不存在的布局/方案
        InputModeSwitcher.sanitizeSavedPrefs()
        // EmojiCompat must exist before any EmojiTextView is inflated.
        // The AndroidX startup provider only runs in the main process,
        // so in the ":ime" process initialize synchronously here instead
        // of on the child thread after dictionary warm-up (keyboard
        // views crashed with "EmojiCompat is not initialized").
        runCatching { YuyanEmojiCompat.init(context) }
        // DefaultEmojiCompatConfig.create() returns null on devices
        // without a downloadable-font provider, leaving EmojiCompat
        // uninitialized; EmojiTextView (candidate bar) then crashes on
        // inflate. Fall back to a no-op metadata loader so EmojiCompat
        // exists (load state never succeeds, system emoji font is used).
        runCatching { androidx.emoji2.text.EmojiCompat.get() }.onFailure {
            runCatching {
                androidx.emoji2.text.EmojiCompat.init(
                    object : androidx.emoji2.text.EmojiCompat.Config(
                        androidx.emoji2.text.EmojiCompat.MetadataRepoLoader { callback ->
                            callback.onFailed(IllegalStateException("no emoji font provider"))
                        }
                    ) {}
                )
            }
        }
        ThemeManager.init(context.resources.configuration)
        DataBaseKT.instance.sideSymbolDao().getAllSideSymbolPinyin()  //操作一次查询，提前创建数据库，避免使用时才创建数据库
        ClipboardHelper.init()
    }

    /**
     * 可以在子线程初始化的操作
     */
    private fun onInitDataChildThread() {
        ThreadPoolUtils.executeSingleton {
            // 预热复制/校验词库。引擎启动路径（Rime.startup）会再过同一道门控，
            // 键盘先于复制完成弹出时会在门控处等待，不再出现引擎加载半成品词库，
            // 也无需复制完后 resetIme() 在用户输入途中 destroy 引擎。
            if (RimeDataInstaller.ensureInstalled(context)) {
                // 预启动引擎并切到保存的方案（已规范化），让首次键盘弹出免等待；
                // 若用户已先开始输入，此调用与键盘侧启动串行化、幂等，不会重置输入状态。
                InputDispatcher.initImeSchema(
                    CustomConstant.normalizeSchema(
                        AppPrefs.getInstance().internal.pinyinModeRime.getValue()
                    )
                )
                migratePhrasesToEngine()
            }
            //初始化键盘主题
            val isFollowSystemDayNight = prefs.followSystemDayNightTheme.getValue()
            if (isFollowSystemDayNight) {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            }
        }
    }

    /**
     * 把旧版本保存在 Room 里的常用语迁移到引擎的用户目录，只执行一次。
     * 引擎未就绪时（列表为空）保留标记，下次启动重试。
     */
    private fun migratePhrasesToEngine() {
        // 无痕档禁止新增常用语，迁移推迟到切回正常/隐私后的下次启动，避免标记被提前置位丢失旧常用语
        if (PrivacyManager.isIncognito()) return
        val prefs = context.getSharedPreferences("yuyan_phrase_migration", Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_PHRASE_MIGRATED, false)) return
        val existing = PhraseStore.list().mapTo(mutableSetOf()) { it.content }
        if (existing.isEmpty()) return
        DataBaseKT.instance.phraseDao().getAll()
            .filterNot { it.content in existing }
            .forEach { phrase ->
                PhraseStore.add(listOf(phrase.qwerty), phrase.content, phrase.isKeep == 1)
            }
        prefs.edit().putBoolean(KEY_PHRASE_MIGRATED, true).apply()
    }

    companion object {
        private const val KEY_PHRASE_MIGRATED = "phrases_migrated"

        @SuppressLint("StaticFieldLeak")
        val instance = Launcher()
    }
}
