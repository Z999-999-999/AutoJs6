package com.yuyan.imemodule.application

import android.content.Context
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.utils.AssetUtils
import java.io.File

/**
 * Rime 词库数据安装器：引擎启动前的唯一门控。
 *
 * 背景竞态：旧逻辑在子线程异步复制 assets/rime，键盘若先弹出会直接 startupRime，
 * 引擎加载到不存在/截断的 .bin 时 native 层 Table::Load 可 SIGSEGV；
 * 复制完成后的 resetIme() 又会在用户输入途中 destroy 引擎。
 *
 * 修复：所有引擎启动路径先调用 [ensureInstalled]（同步、串行化）：
 * 1. 版本标记文件 + 必需文件长度与 asset 逐一比对，齐全才算就绪；
 * 2. 不齐全则同步复制（单文件临时文件 + rename，见 AssetUtils），
 *    全部成功后才写标记文件与版本偏好，失败不写，下次启动重试；
 * 3. 返回 false 时调用方禁止启动 native 引擎（键盘降级为无候选，不崩溃）。
 *
 * Launcher 仍会在子线程预调用本方法做预热，正常冷启动时键盘弹出前已复制完；
 * 即使没复制完，键盘侧的 ensureInstalled 也会等同一把锁，不会并发写同一目录。
 */
object RimeDataInstaller {

    private const val MARKER_FILE = ".yuyan_rime_data_version"

    /** 引擎运行必需文件（相对 rime 数据目录）；user.yaml 会被引擎改写，不校验。 */
    private val REQUIRED_FILES = listOf(
        "installation.yaml",
        "build/default.yaml",
        "build/pinyin.schema.yaml",
        "build/pinyin.prism.bin",
        "build/pinyin.table.bin",
        "build/t9_pinyin.schema.yaml",
        "build/t9_pinyin.prism.bin",
        "build/english.schema.yaml",
        "build/english.prism.bin",
        "build/english.table.bin",
        "build/double_pinyin_flypy.schema.yaml",
        "build/double_pinyin_flypy.prism.bin",
        "build/double_pinyin_natural.schema.yaml",
        "build/double_pinyin_natural.prism.bin",
        "build/double_pinyin_abc.schema.yaml",
        "build/double_pinyin_abc.prism.bin",
        "build/double_pinyin_mspy.schema.yaml",
        "build/double_pinyin_mspy.prism.bin",
        "build/double_pinyin_sogou.schema.yaml",
        "build/double_pinyin_sogou.prism.bin",
        "build/double_pinyin_ziguang.schema.yaml",
        "build/double_pinyin_ziguang.prism.bin",
        "build/double_pinyin_ls17.schema.yaml",
        "build/double_pinyin_ls17.prism.bin",
        "opencc/s2t.json",
        "opencc/STCharacters.txt",
        "opencc/STPhrases.txt",
        "opencc/emoji.json",
        "opencc/emoji.txt",
        "opencc/others.txt",
    )

    /**
     * 以 .xz 打包的文件解压后的期望长度（构建时压缩，见 imesdk/build.gradle
     * compressRimeAssets）。校验以此为准，不与 asset 的压缩长度比对；
     * 词库更新时必须同步更新此表。
     */
    private val EXPECTED_LENGTHS = mapOf(
        "build/pinyin.prism.bin" to 22552L,
        "build/pinyin.table.bin" to 20556660L,
        "build/t9_pinyin.prism.bin" to 131408L,
        "build/english.prism.bin" to 3694048L,
        "build/english.table.bin" to 740196L,
        "build/double_pinyin_flypy.prism.bin" to 22352L,
        "build/double_pinyin_natural.prism.bin" to 22352L,
        "build/double_pinyin_abc.prism.bin" to 22112L,
        "build/double_pinyin_mspy.prism.bin" to 22784L,
        "build/double_pinyin_sogou.prism.bin" to 22640L,
        "build/double_pinyin_ziguang.prism.bin" to 22208L,
        "build/double_pinyin_ls17.prism.bin" to 48616L,
        "opencc/STCharacters.txt" to 24552L,
        "opencc/STPhrases.txt" to 1006013L,
        "opencc/emoji.txt" to 128967L,
        "opencc/others.txt" to 24943L,
    )

    @Volatile
    private var readyVersion: Int = 0

    fun isReady(): Boolean = readyVersion == CustomConstant.CURRENT_RIME_DICT_DATA_VERSIOM

    /**
     * 确保词库完整落盘。可能阻塞调用线程做首次复制（约 72MB），
     * 因此 Launcher 子线程预热是主路径，这里是键盘先于复制完成时的兜底等待。
     */
    @Synchronized
    fun ensureInstalled(context: Context): Boolean {
        if (isReady()) return true
        val destDir = File(CustomConstant.RIME_DICT_PATH)
        // 快速路径：版本已是当前值且文件完整，不必重拷。
        // 版本判定与文件完整性判定必须拆开：首次安装时标记与偏好版本都不存在，
        // 若把版本判定混进复制后的校验，复制完仍会被判未就绪、标记永远写不上，
        // 引擎永远不启动（真机已复现）。
        if (isVersionCurrent(destDir) && verifyFiles(context, destDir)) {
            markReady(destDir)
            return true
        }
        // 数据不完整/版本过期：先删标记，避免复制中途被杀后误判就绪
        File(destDir, MARKER_FILE).delete()
        val copied = AssetUtils.copyFileOrDir(context, "rime", "", CustomConstant.RIME_DICT_PATH, true)
        // 复制后只校验文件完整性，通过后才写标记与偏好版本
        if (!copied || !verifyFiles(context, destDir)) {
            return false
        }
        markReady(destDir)
        return true
    }

    /** 标记文件或偏好版本任一为当前值即视为版本已更新（旧版本无标记靠偏好兜底）。 */
    private fun isVersionCurrent(destDir: File): Boolean {
        val marker = File(destDir, MARKER_FILE)
        val markerVersion = runCatching { marker.readText().trim().toIntOrNull() }.getOrNull()
        if (markerVersion == CustomConstant.CURRENT_RIME_DICT_DATA_VERSIOM) return true
        val prefVersion = runCatching {
            AppPrefs.getInstance().internal.dataDictVersion.getValue()
        }.getOrDefault(0)
        return prefVersion >= CustomConstant.CURRENT_RIME_DICT_DATA_VERSIOM
    }

    /** 只校验必需文件存在且长度与期望一致，不看版本标记/偏好。 */
    private fun verifyFiles(context: Context, destDir: File): Boolean {
        for (relative in REQUIRED_FILES) {
            val file = File(destDir, relative)
            if (!file.isFile || file.length() <= 0L) return false
            val expected = EXPECTED_LENGTHS[relative]
                ?: AssetUtils.assetLength(context, "rime/$relative")
            if (expected >= 0 && file.length() != expected) return false
        }
        return true
    }

    private fun markReady(destDir: File) {
        runCatching {
            if (!destDir.exists()) destDir.mkdirs()
            val tmp = File(destDir, "$MARKER_FILE.tmp")
            tmp.writeText(CustomConstant.CURRENT_RIME_DICT_DATA_VERSIOM.toString())
            val marker = File(destDir, MARKER_FILE)
            if (marker.exists()) marker.delete()
            tmp.renameTo(marker)
        }
        runCatching {
            AppPrefs.getInstance().internal.dataDictVersion
                .setValue(CustomConstant.CURRENT_RIME_DICT_DATA_VERSIOM)
        }
        readyVersion = CustomConstant.CURRENT_RIME_DICT_DATA_VERSIOM
    }
}
