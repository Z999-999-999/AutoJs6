package org.autojs.autojs.ui.project

import org.autojs.feature.api.Feature
import org.autojs.feature.api.FeatureConfigIssue
import org.autojs.feature.api.FeatureScanner
import org.autojs.feature.api.ProjectFeatures
import org.autojs.feature.api.ProjectFeaturesJsonWriter
import org.autojs.feature.api.ProjectFeaturesParser
import org.autojs.feature.api.ScanEvidence
import java.io.File

/**
 * Feature-selection check the build page runs before a build
 * (docs/ocr-yolo-hid/PACKAGING.md section 8): the `features` selection in
 * `project.json` is compared with what the project scripts actually call
 * (`ocr.` / `yolov8Api.` / `hidEvent.` / `bleEvent.`, via [FeatureScanner]).
 * A script that calls a feature the selection does not tick would ship in a
 * template without that feature and fail at runtime with
 * FEATURE_NOT_INCLUDED, so the build page warns first — it ticks a feature
 * only on the user's explicit one-click action ([writeMerged]) and never
 * blocks a build the user confirms.
 * Config problems collected by [ProjectFeaturesParser] (unknown keys,
 * invalid enum values falling back to defaults) are surfaced the same way.
 * zh-CN: 打包页在打包前运行的功能勾选检查 (docs/ocr-yolo-hid/PACKAGING.md
 * 第 8 节): 把 project.json 的 features 勾选与项目脚本实际调用的接口
 * (ocr. / yolov8Api. / hidEvent. / bleEvent., 经 FeatureScanner 扫描) 对照.
 * 脚本调用了未勾选功能时, 打出的模板不含该功能, 运行时会抛
 * FEATURE_NOT_INCLUDED, 因此打包页先提示 — 从不代用户勾选, 也不阻止用户
 * 确认后继续打包. ProjectFeaturesParser 收集的配置问题 (未知键, 非法枚举
 * 回退默认值) 以同样方式提示.
 */
object FeaturePackagingPrecheck {

    data class Result(
        /** Selection parsed from `project.json` (all off when absent). */
        val configured: ProjectFeatures,
        /** Selection the script scan suggests turning on. */
        val suggested: ProjectFeatures,
        /** Suggested but not ticked, in OCR / YOLO / HID order. */
        val missing: List<Feature>,
        /** Scan evidence (file:line) for the suggested features. */
        val evidence: List<ScanEvidence>,
        /** Non-fatal `project.json` feature-config problems. */
        val issues: List<FeatureConfigIssue>,
        /** Non-fatal scan notes, e.g. dynamic code access. */
        val warnings: List<String>,
    ) {
        /** Configured selection unioned with the suggestion (only turns on). */
        val merged: ProjectFeatures get() = configured.mergedWithSuggestion(suggested)

        /** True when the build page should warn before building. */
        val needsAttention: Boolean get() = missing.isNotEmpty() || issues.isNotEmpty()

        /** First scan evidence for [feature], for the warning dialog. */
        fun firstEvidenceFor(feature: Feature): ScanEvidence? =
            evidence.firstOrNull { it.feature == feature }
    }

    private val SCRIPT_EXTENSIONS = setOf("js", "mjs", "cjs", "jsx", "ts", "mts", "cts", "tsx")
    private val SKIPPED_DIR_NAMES = setOf("node_modules", "build")
    private const val MAX_SCANNED_FILES = 4000
    private const val MAX_SCANNED_FILE_BYTES = 2L * 1024 * 1024
    private const val PROJECT_JSON = "project.json"

    /**
     * Reads `project.json` next to [source] (or inside it when it is a
     * directory) and scans the project scripts, with the same bounds as
     * [BuildPrecheck.findRuntimeDexLoads]: script files only, skipping
     * [excludedDirs], `node_modules`, `build` and hidden directories, files
     * over 2 MiB and everything after 4000 files. Unreadable files are
     * skipped, never fatal.
     * zh-CN: 读取 source 旁 (或其内部, 当 source 是目录时) 的 project.json
     * 并扫描项目脚本, 界限与 BuildPrecheck.findRuntimeDexLoads 相同: 只看
     * 脚本文件, 跳过 excludedDirs, node_modules, build 与隐藏目录, 超过
     * 2 MiB 的文件, 以及第 4000 个文件之后的部分. 读不了的文件跳过, 不报错.
     */
    @JvmStatic
    @JvmOverloads
    fun check(source: File, excludedDirs: List<File> = emptyList()): Result {
        if (!source.exists()) {
            return evaluate(null, emptyMap())
        }
        val root = if (source.isDirectory) source else source.parentFile ?: source
        val projectJson = File(root, PROJECT_JSON)
            .takeIf { it.isFile }
            ?.let { runCatching { it.readText() }.getOrNull() }
        val excluded = excludedDirs.mapNotNull { runCatching { it.canonicalFile }.getOrNull() }.toSet()
        val sources = LinkedHashMap<String, String>()
        val files = source.walkTopDown()
            .onEnter { dir ->
                dir == source || (!dir.name.startsWith(".") && dir.name !in SKIPPED_DIR_NAMES &&
                        runCatching { dir.canonicalFile }.getOrNull() !in excluded)
            }
            .filter { it.isFile && it.extension.lowercase() in SCRIPT_EXTENSIONS && it.length() <= MAX_SCANNED_FILE_BYTES }
        for (file in files) {
            if (sources.size >= MAX_SCANNED_FILES) break
            val text = runCatching { file.readText() }.getOrNull() ?: continue
            val relative = file.relativeToOrNull(root)?.invariantSeparatorsPath ?: file.name
            sources[relative] = text
        }
        return evaluate(projectJson, sources)
    }

    /**
     * One-click tick: writes [merged] back into the `project.json` next to
     * [source] (creating it when absent), preserving every other byte via
     * [ProjectFeaturesJsonWriter]. False when the existing document is
     * malformed or unwritable; the build may still continue as-is.
     * zh-CN: 一键补勾: 把 merged 写回 source 旁的 project.json (不存在则
     * 新建), 经 ProjectFeaturesJsonWriter 保留其余字节. 现有文档非法或
     * 不可写时返回 false; 打包仍可按现状继续.
     */
    /**
     * Tick controls: writes the user's explicit [selection] (built from
     * the dialog checkboxes via [ProjectFeatures.withEnabled]) back the
     * same surgical way as [writeMerged].
     */
    @JvmStatic
    fun writeSelection(source: File, selection: ProjectFeatures): Boolean =
        writeMerged(source, selection)

    @JvmStatic
    fun writeMerged(source: File, merged: ProjectFeatures): Boolean {
        val root = if (source.isDirectory) source else source.parentFile ?: return false
        val file = File(root, PROJECT_JSON)
        val existing = if (file.isFile) {
            runCatching { file.readText() }.getOrNull() ?: return false
        } else {
            null
        }
        val updated = ProjectFeaturesJsonWriter.mergeIntoProjectJson(existing, merged)
            ?: return false
        return runCatching { file.writeText(updated) }.isSuccess
    }

    /** Pure for the JVM tests. zh-CN: 纯函数, 供 JVM 测试. */
    @JvmStatic
    fun evaluate(projectJson: String?, sources: Map<String, String>): Result {
        val parsed = projectJson?.let { ProjectFeaturesParser.parseProjectJson(it) }
        val configured = parsed?.features ?: ProjectFeatures.NONE
        val scan = FeatureScanner.scanAll(sources)
        val missing = Feature.entries.filter {
            scan.suggested.isEnabled(it) && !configured.isEnabled(it)
        }
        return Result(
            configured = configured,
            suggested = scan.suggested,
            missing = missing,
            evidence = scan.evidence,
            issues = parsed?.issues ?: emptyList(),
            warnings = scan.warnings,
        )
    }
}
