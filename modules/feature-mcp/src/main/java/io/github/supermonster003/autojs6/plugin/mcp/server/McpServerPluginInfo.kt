package io.github.supermonster003.autojs6.plugin.mcp.server

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import org.autojs.plugin.common.api.PluginCapabilityKeys
import org.autojs.plugin.common.api.PluginInfo
import org.autojs.plugin.mcp.server.api.McpServerCapabilityKeys

/** Collects the installed package version and the localized metadata of this plugin. */
internal fun Context.mcpServerPluginRuntimeInfo(): McpServerPluginRuntimeInfo {
    // Built in: this package is the host, so its version is the host's, not
    // the MCP server's. Report the vendored plugin version instead
    // (AutoJs6-Plugin-MCP-Server v1.4.0, versionCode = its VERSION_BUILD).
    // zh-CN: 内置时本包即本体, 包版本是本体版本而非 MCP 服务版本; 改报
    // vendor 的插件版本 (AutoJs6-Plugin-MCP-Server v1.4.0, versionCode
    // 取其 VERSION_BUILD).
    return McpServerPluginRuntimeInfo(
        name = getString(R.string.mcp_app_name),
        description = getString(R.string.mcp_plugin_description),
        instruction = resources.openRawResource(R.raw.mcp_plugin_instruction)
            .bufferedReader()
            .use { it.readText() },
        versionName = "1.4.0 (built-in)",
        versionCode = 279L,
        versionDate = getString(R.string.mcp_plugin_version_date),
        hostVersionCode = hostVersionCode(),
    )
}

/** `versionCode` of the installed AutoJs6 host, or null when it is not installed. */
internal fun Context.hostVersionCode(): Long? = try {
    packageManager.getPackageInfo(McpServerPlugin.HOST_PACKAGE_NAME, 0).versionCodeCompat
} catch (_: PackageManager.NameNotFoundException) {
    null
}

private val PackageInfo.versionCodeCompat: Long
    get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        longVersionCode
    } else {
        @Suppress("DEPRECATION")
        versionCode.toLong()
    }

/** Maps the pure-data view onto the host contract parcelable. */
internal fun McpServerPluginRuntimeInfo.toPluginInfo(): PluginInfo {
    val runtimeInfo = this
    return PluginInfo().apply {
        name = runtimeInfo.name
        description = runtimeInfo.description
        instruction = runtimeInfo.instruction
        author = runtimeInfo.author
        collaborators = null
        versionName = runtimeInfo.versionName
        versionCode = runtimeInfo.versionCode
        versionDate = runtimeInfo.versionDate
        id = runtimeInfo.id
        engine = runtimeInfo.engine
        variant = runtimeInfo.variant
        supportedAbis = runtimeInfo.supportedAbis
        capabilities = runtimeInfo.capabilitiesBundle()
    }
}

/**
 * The capabilities the host reads before it opens a server (roadmap P2.3): the required host
 * version, the contract version, the tool groups, the protocol versions, and the SDK version.
 */
internal fun McpServerPluginRuntimeInfo.capabilitiesBundle(): Bundle = Bundle().apply {
    putLong(PluginCapabilityKeys.REQUIRES_HOST_VERSION, requiresHostVersion)
    putInt(McpServerCapabilityKeys.CONTRACT_VERSION, contractVersion)
    putStringArray(McpServerCapabilityKeys.TOOL_GROUPS, toolGroups.toTypedArray())
    putStringArray(McpServerCapabilityKeys.PROTOCOL_VERSIONS, protocolVersions.toTypedArray())
    putString(McpServerCapabilityKeys.SDK_VERSION, sdkVersion)
    putInt(McpServerCapabilityKeys.SETTINGS_VERSION, settingsVersion)
}
