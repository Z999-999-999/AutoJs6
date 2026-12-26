package org.autojs.autojs.core.plugin.mcp

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest
import org.autojs.autojs.core.plugin.center.PluginCapabilityResolver
import org.autojs.autojs.core.plugin.center.PluginDefaultEnabledPolicy
import org.autojs.autojs.core.plugin.center.PluginEnableStore
import org.autojs.autojs.core.plugin.center.PluginTrustManager
import org.autojs.autojs.core.pref.keys.CredentialKeys
import org.autojs.autojs6.BuildConfig
import org.autojs.plugin.mcp.server.api.McpServerActions
import org.autojs.plugin.mcp.server.api.McpServerIds

data class McpServerInspection(
    val state: McpServerUiState,
    val requiredHostVersion: Long = McpServerIds.REQUIRED_HOST_VERSION_CODE,
    val signer: String = "",
)

/** Package metadata is inspected before any Binder call or activation side effect. */
object McpServerPluginInspector {

    @Suppress("DEPRECATION")
    fun inspect(context: Context): McpServerInspection {
        val pm = context.packageManager
        val pkg = try {
            pm.getPackageInfo(McpServerIds.DEFAULT_PACKAGE_NAME, PackageManager.GET_SERVICES or PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS)
        } catch (_: PackageManager.NameNotFoundException) {
            // No external plugin: the built-in MCP Server serves instead.
            // zh-CN: 无外置插件: 由内置 MCP Server 提供服务.
            return builtInInspection()
        }
        if (!sameSignerAsHost(context)) {
            // An external plugin signed by another certificate can never bind
            // to this host (signature permission + same-signer check), so the
            // built-in server serves instead of reporting it unavailable.
            // zh-CN: 外置插件签名与本体不同则永远绑不上 (签名权限 + 同签名
            // 校验), 改由内置服务提供, 不再报不可用.
            return builtInInspection()
        }
        val app = pkg.applicationInfo ?: return McpServerInspection(McpServerUiState.FAILED)
        val enabled = when (pm.getApplicationEnabledSetting(McpServerIds.DEFAULT_PACKAGE_NAME)) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> false
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            else -> app.enabled
        }
        val serviceNames = pm.queryIntentServices(
            Intent(McpServerActions.SERVICE_ACTION).addCategory(McpServerActions.SERVICE_CATEGORY).setPackage(McpServerIds.DEFAULT_PACKAGE_NAME),
            PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS,
        ).mapNotNull { it.serviceInfo?.name }.toSet()
        val services = pkg.services.orEmpty().filter { it.name in serviceNames && it.permission == McpServerActions.PLUGIN_PERMISSION && it.exported }
        val required = services.mapNotNull { service ->
            service.metaData?.get("requiresHostVersion")?.let(PluginCapabilityResolver::coerceLong)
        }.maxOrNull() ?: McpServerIds.REQUIRED_HOST_VERSION_CODE
        val trust = PluginTrustManager.resolveTrustInfo(context, McpServerIds.DEFAULT_PACKAGE_NAME)
        val signer = trust.fingerprintsSha256.sorted().joinToString(",")
        // The confirmed signers are the named store mcp_server_trust_confirmation (CredentialKeys, P3.4).
        val confirmed = signer.isNotEmpty() && CredentialKeys.MCP_SERVER_TRUST_CONFIRMATION.key(signer).get()
        val facts = McpServerPluginFacts(
            installed = true,
            applicationEnabled = enabled,
            stopped = app.flags and ApplicationInfo.FLAG_STOPPED != 0,
            pluginEnabled = PluginEnableStore.isEnabled(
                context,
                McpServerIds.DEFAULT_PACKAGE_NAME,
                defaultEnabled = PluginDefaultEnabledPolicy.isEnabledByDefault(McpServerIds.ENGINE, trust.authorizedState),
            ),
            authorized = PluginTrustManager.isAuthorized(context, McpServerIds.DEFAULT_PACKAGE_NAME),
            trustedSigner = trust.isOfficial || trust.isTrusted,
            signerConfirmed = confirmed,
            compatible = required <= BuildConfig.VERSION_CODE && services.isNotEmpty(),
        )
        return McpServerInspection(McpServerUiPolicy.availability(facts), required, signer)
    }

    /** True when the built-in server should serve: no external plugin, or one signed by another certificate. */
    fun usesBuiltIn(context: Context): Boolean {
        val pm = context.packageManager
        try {
            pm.getPackageInfo(McpServerIds.DEFAULT_PACKAGE_NAME, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return true
        }
        return !sameSignerAsHost(context)
    }

    private fun builtInInspection(): McpServerInspection = McpServerInspection(
        state = McpServerUiState.AVAILABLE,
    )

    private fun sameSignerAsHost(context: Context): Boolean {
        val host = signerDigests(context, context.packageName)
        val plugin = signerDigests(context, McpServerIds.DEFAULT_PACKAGE_NAME)
        return host.isNotEmpty() && host == plugin
    }

    private fun signerDigests(context: Context, packageName: String): Set<String> {
        val pm = context.packageManager
        val info = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
            }
        } catch (_: PackageManager.NameNotFoundException) {
            return emptySet()
        }
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            info.signatures.orEmpty()
        }
        return signatures.map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }
}
