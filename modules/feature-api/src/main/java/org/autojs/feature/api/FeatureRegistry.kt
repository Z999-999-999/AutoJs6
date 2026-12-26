package org.autojs.feature.api

/**
 * Built-in feature packs that can be selected for the host app and for
 * packaged single-APK apps. The script API surface (ocr / yolov8Api /
 * hidEvent / bleEvent / cloud) always exists; when a feature is not packaged,
 * calls fail with [FeatureNotIncludedException] instead of a missing
 * symbol error.
 */
enum class Feature(val id: String, val displayName: String) {
    OCR("ocr", "OCR"),
    YOLO("yolo", "YOLO"),
    HID("hid", "HID"),
    CLOUD("cloud", "云控"),
}

class FeatureNotIncludedException(val feature: Feature) :
    IllegalStateException(
        "FEATURE_NOT_INCLUDED: ${feature.displayName} is not included in this build. " +
            "Enable it in the feature selection when developing or packaging the app."
    )

object FeatureRegistry {
    private val available = mutableSetOf<Feature>()

    fun register(feature: Feature) {
        available += feature
    }

    fun isAvailable(feature: Feature): Boolean = feature in available

    fun isAvailable(id: String): Boolean =
        Feature.entries.firstOrNull { it.id == id }?.let { isAvailable(it) } ?: false

    fun require(feature: Feature) {
        if (!isAvailable(feature)) throw FeatureNotIncludedException(feature)
    }
}

/**
 * Runtime gate for packaged apps built from a superset template
 * (docs/ocr-yolo-hid/PACKAGING.md section 9): the template dex has
 * every BuildConfig.FEATURE_* on, so availability is the intersection
 * of what the template was built with and what the project ticked
 * (the `features` selection the builder wrote into the packaged
 * assets/project/project.json). Unticked features are never
 * registered, so calls fail with [FeatureNotIncludedException]
 * instead of crashing on the pruned native library / model assets.
 *
 * A null [packagedSelection] means no selection was recorded — the
 * host app in development (本体开发全开, no packaged project.json)
 * or a legacy packaged app from an exact-match template — and the
 * BuildConfig selection stands as-is.
 *
 * zh-CN: 超集模板打包应用的运行时门控 (PACKAGING.md 第 9 节): 模板
 * dex 里 BuildConfig.FEATURE_* 全开, 可用性 = 模板构建选择 ∩ 项目
 * 勾选 (builder 写入打包 project.json 的 features). 未勾选功能不
 * 注册, 调用抛 FeatureNotIncludedException, 而不是因裁掉的 so/模型
 * 崩溃. packagedSelection 为 null 表示没有记录勾选 (本体开发模式,
 * 或旧 builder 用精确模板打的包), 按 BuildConfig 原样全开.
 */
object FeatureGate {

    fun effectiveFeatures(
        buildIncluded: Set<Feature>,
        packagedSelection: ProjectFeatures?,
    ): Set<Feature> = packagedSelection
        ?.let { selection -> buildIncluded.filter { selection.isEnabled(it) }.toSet() }
        ?: buildIncluded

    /**
     * The selection recorded in a packaged project.json, or null when
     * the document carries no `features` key at all. A present but
     * malformed selection parses to defaults (everything off) and
     * gates closed, matching what the builder pruned to.
     */
    fun packagedSelection(parseResult: ProjectFeaturesParseResult): ProjectFeatures? =
        if (parseResult.hasFeaturesKey) parseResult.features else null

    /**
     * HID transports that survive the gate: the template's built-in
     * transports intersected with the ticked ones (empty when HID
     * itself is gated off). Null selection = template transports.
     */
    fun effectiveHidTransports(
        buildTransports: Set<String>,
        packagedSelection: ProjectFeatures?,
        hidEffective: Boolean,
    ): Set<String> = when {
        !hidEffective -> emptySet()
        packagedSelection == null -> buildTransports
        else -> buildTransports.filter { transport ->
            packagedSelection.hid.transports.any { it.id == transport }
        }.toSet()
    }
}

/**
 * App-layer status providers for feature pages that cannot depend on
 * the app module (e.g. the cloud page showing HID connection state).
 * The app layer registers providers at startup; pages read them
 * null-safely (null = feature not packaged / not wired yet).
 */
object FeatureStatusProviders {
    /** HID bridge status map: connected / reconnecting / transport / peer. */
    @Volatile
    var hidStatus: (() -> Map<String, Any?>)? = null

    /**
     * Accessibility status map: enabled (in system settings) /
     * running (bound) / operational (enabled and workable) /
     * malfunctioning. Green = operational, yellow = enabled but not
     * operational, red = not enabled.
     * zh-CN: 无障碍状态: enabled 已启用 / running 已绑定 /
     * operational 可用 / malfunctioning 异常. 绿=可用, 黄=已启用未运行,
     * 红=未开启.
     */
    @Volatile
    var accessibilityStatus: (() -> Map<String, Any?>)? = null

    /**
     * Opens the system accessibility settings page (app layer owns
     * the Context and the guide toast). The user still has to flip
     * the switch themselves; nothing auto-taps system dialogs.
     * zh-CN: 打开系统无障碍设置页; 开关仍需用户手动打开,
     * 不自动点击系统弹窗.
     */
    @Volatile
    var openAccessibilitySettings: (() -> Unit)? = null
}
