package io.github.supermonster003.autojs6.plugin.three.probe.debugger.service

import android.content.Context
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Bundle
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.R
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.ThreeProbeDebuggerContract
import org.autojs.plugin.common.api.PluginCapabilityKeys
import org.autojs.plugin.common.api.PluginInfo
import org.autojs.plugin.debug.adapter.api.DebugAdapterCapabilityKeys
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract

/**
 * The PluginInfo fields as plain values, so JVM tests can freeze the mapping without Android.
 * zh-CN: 以纯值表示的 PluginInfo 字段, 使 JVM 测试无需 Android 即可冻结映射.
 */
internal data class PluginRuntimeFields(
    val name: String,
    val description: String,
    val instruction: String,
    val author: String,
    val id: String,
    val engine: String,
    val variant: String,
    val versionName: String,
    val versionCode: Long,
    val versionDate: String,
    /**
     * Always empty: the only native library is the ABI split `libandroidx.graphics.path.so` of Compose, present for all
     * four ABIs, so the universal APK runs on every ABI (roadmap T15).
     * zh-CN: 恒为空: 唯一的原生库是 Compose 按 ABI 拆分的 `libandroidx.graphics.path.so`, 四个 ABI 齐全, 因此 universal APK
     * 可在所有 ABI 上运行 (路线图 T15).
     */
    val supportedAbis: List<String>,
    val requiredHostVersion: Long,
    /**
     * `debugAdapterEngines` / `debugAdapterFeatures`: only what this build can serve, growing item by item (decision T98).
     * zh-CN: `debugAdapterEngines` / `debugAdapterFeatures`: 只声明本构建能提供的内容, 随条目逐步增加 (决策 T98).
     */
    val engines: List<String> = ThreeProbeDebuggerContract.ENGINES,
    val features: List<String> = ThreeProbeDebuggerContract.FEATURES,
)

/**
 * Assembles the fields; [id], [engine] and [variant] come from the build resources, which the JVM tests keep equal to
 * [ThreeProbeDebuggerContract] and the README sources.
 * zh-CN: 组装字段; [id], [engine] 与 [variant] 来自构建资源, JVM 测试保证其与 [ThreeProbeDebuggerContract] 及 README 源一致.
 */
internal fun pluginRuntimeFields(
    name: String,
    description: String,
    author: String,
    id: String,
    engine: String,
    variant: String,
    versionName: String,
    versionCode: Long,
    versionDate: String,
): PluginRuntimeFields = PluginRuntimeFields(
    name = name,
    description = description,
    instruction = ThreeProbeDebuggerContract.INSTRUCTION_REFERENCE,
    author = author,
    id = id,
    engine = engine,
    variant = variant,
    versionName = versionName,
    versionCode = versionCode,
    versionDate = versionDate,
    supportedAbis = emptyList(),
    requiredHostVersion = ThreeProbeDebuggerContract.REQUIRED_HOST_VERSION,
)

/**
 * The capability bundle of PluginInfo and of `IDebugAdapterPlugin.getCapabilities` (roadmap T74, from P3.1 on): the
 * required host build, the contract version, the DAP specification version, the engines and features this build can
 * serve and the settings version. `getCapabilities` adds `debugAdapterUserStopped` on top.
 * zh-CN: PluginInfo 与 `IDebugAdapterPlugin.getCapabilities` 共用的能力 Bundle (路线图 T74, P3.1 起): 要求的宿主构建号, 契约版本,
 * DAP 规范版本, 本构建能提供的引擎与特性, 以及设置版本. `getCapabilities` 另外加上 `debugAdapterUserStopped`.
 */
internal fun PluginRuntimeFields.capabilities(): Bundle = Bundle().apply {
    putLong(PluginCapabilityKeys.REQUIRES_HOST_VERSION, requiredHostVersion)
    putInt(DebugAdapterCapabilityKeys.CONTRACT_VERSION, DebugAdapterContract.CONTRACT_VERSION)
    putString(DebugAdapterCapabilityKeys.DAP_SPEC_VERSION, ThreeProbeDebuggerContract.DAP_SPEC_VERSION)
    putStringArray(DebugAdapterCapabilityKeys.ENGINES, engines.toTypedArray())
    putStringArray(DebugAdapterCapabilityKeys.FEATURES, features.toTypedArray())
    putInt(DebugAdapterCapabilityKeys.SETTINGS_VERSION, ThreeProbeDebuggerContract.SETTINGS_VERSION)
}

/**
 * The identity answered by the INFO service and by `IDebugAdapterPlugin.getInfo`.
 * zh-CN: INFO 服务与 `IDebugAdapterPlugin.getInfo` 返回的身份.
 */
internal fun PluginRuntimeFields.toPluginInfo(): PluginInfo = PluginInfo().also { info ->
    info.name = name
    info.description = description
    info.instruction = instruction
    info.author = author
    info.id = id
    info.engine = engine
    info.variant = variant
    info.versionName = versionName
    info.versionCode = versionCode
    info.versionDate = versionDate
    // ABI independent: an explicit empty array, never null (new repository specification 5.5, roadmap T15).
    // zh-CN: 与 ABI 无关: 显式空数组, 不为 null (新仓库规范 5.5, 路线图 T15).
    info.supportedAbis = supportedAbis.toTypedArray()
    info.capabilities = capabilities()
}

/**
 * Reads the localized description, build resources and the installed package version.
 * zh-CN: 读取本地化描述, 构建资源与已安装包的版本.
 */
internal fun Context.pluginRuntimeFields(): PluginRuntimeFields {
    val appContext = applicationContext
    val packageInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
    return pluginRuntimeFields(
        name = appContext.getString(R.string.plugin_name),
        description = appContext.getString(R.string.plugin_description),
        author = appContext.getString(R.string.plugin_author),
        id = appContext.getString(R.string.plugin_id),
        engine = appContext.getString(R.string.plugin_engine),
        variant = appContext.getString(R.string.plugin_variant),
        versionName = packageInfo.versionName.orEmpty(),
        versionCode = packageInfo.versionCodeCompat(),
        versionDate = appContext.getString(R.string.plugin_version_date),
    )
}

private fun PackageInfo.versionCodeCompat(): Long {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return longVersionCode
    @Suppress("DEPRECATION")
    return versionCode.toLong()
}
