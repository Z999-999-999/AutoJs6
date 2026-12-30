package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import org.autojs.plugin.debug.adapter.api.DebugAdapterContract

/**
 * The listener configuration in effect for a host session: the saved settings with the host's `openServer` /
 * `updateConfig` values on top (debug adapter protocol v1, "Server config").
 * zh-CN: 宿主会话生效的监听配置: 已保存的设置叠加宿主 `openServer` / `updateConfig` 给出的值 (调试适配器协议 v1, "Server config").
 */
internal data class ServerConfig(
    val dapPort: Int = DebugAdapterContract.DEFAULT_DAP_PORT,
    val relayPort: Int = DebugAdapterContract.DEFAULT_RELAY_PORT,
    val bindScope: String = DebugAdapterContract.BIND_SCOPE_LOOPBACK,
    val tokenMode: Boolean = false,
    val hostLabel: String? = null,
    val startReason: String? = null,
) {

    /**
     * True when [other] can keep the sockets of this configuration: a port, the bind scope or the token mode change
     * restarts the listener (`config_changed`), a label or a start reason does not.
     * zh-CN: [other] 能否沿用本配置的套接字: 端口, 监听范围或令牌模式改变时重启监听 (`config_changed`), 标签与启动原因不会.
     */
    fun sameListener(other: ServerConfig): Boolean =
        dapPort == other.dapPort && relayPort == other.relayPort && bindScope == other.bindScope && tokenMode == other.tokenMode

}

/**
 * A partial configuration as the host sends it; a null field keeps the value of the configuration it is applied to.
 * zh-CN: 宿主发来的部分配置; 字段为 null 时沿用被叠加配置的值.
 */
internal data class ServerConfigOverrides(
    val dapPort: Int? = null,
    val relayPort: Int? = null,
    val bindScope: String? = null,
    val tokenMode: Boolean? = null,
    val hostLabel: String? = null,
    val startReason: String? = null,
) {

    /** [later] on top of these values. zh-CN: 在这些值之上叠加 [later]. */
    fun then(later: ServerConfigOverrides) = ServerConfigOverrides(
        dapPort = later.dapPort ?: dapPort,
        relayPort = later.relayPort ?: relayPort,
        bindScope = later.bindScope ?: bindScope,
        tokenMode = later.tokenMode ?: tokenMode,
        hostLabel = later.hostLabel ?: hostLabel,
        startReason = later.startReason ?: startReason,
    )

    fun applyTo(base: ServerConfig): ServerConfig = ServerConfig(
        dapPort = dapPort ?: base.dapPort,
        relayPort = relayPort ?: base.relayPort,
        bindScope = bindScope ?: base.bindScope,
        tokenMode = tokenMode ?: base.tokenMode,
        hostLabel = hostLabel ?: base.hostLabel,
        startReason = startReason ?: base.startReason,
    )

}

/**
 * A control-plane failure with its contract error code (`invalid_config`, `unsupported_contract`, ...). Thrown across
 * Binder its message starts with the code, the form the host's other plugin controllers already parse.
 * zh-CN: 带契约错误码 (`invalid_config`, `unsupported_contract` 等) 的控制面失败. 经 Binder 抛出时消息以错误码开头,
 * 与宿主其他插件控制器已在解析的形式相同.
 */
internal class ControlPlaneException(val code: String, val detail: String) : IllegalArgumentException("$code: $detail")

/**
 * The rules a configuration must satisfy before the plugin binds anything (debug adapter protocol v1 and the security
 * floor of roadmap T24 / P3.5).
 * zh-CN: 插件绑定任何端口之前配置必须满足的规则 (调试适配器协议 v1, 以及路线图 T24 / P3.5 的安全底线).
 */
internal object ServerConfigRules {

    /**
     * Returns the `invalid_config` detail of [config], or null when it may be used.
     * zh-CN: 返回 [config] 的 `invalid_config` 详情, 可以使用时返回 null.
     */
    fun problem(config: ServerConfig): String? {
        val range = DebugAdapterContract.MIN_PORT..DebugAdapterContract.MAX_PORT
        return when {
            config.dapPort !in range -> "the DAP port ${config.dapPort} is outside ${range.first} - ${range.last}"
            config.relayPort !in range -> "the relay port ${config.relayPort} is outside ${range.first} - ${range.last}"
            config.dapPort == config.relayPort -> "the DAP port and the relay port are both ${config.dapPort}"
            config.bindScope != DebugAdapterContract.BIND_SCOPE_LOOPBACK && config.bindScope != DebugAdapterContract.BIND_SCOPE_LAN ->
                "unknown bind scope \"${config.bindScope.take(64)}\""
            (config.hostLabel?.let { it.codePointCount(0, it.length) } ?: 0) > DebugAdapterContract.MAX_HOST_LABEL_CHARS ->
                "the host label is longer than ${DebugAdapterContract.MAX_HOST_LABEL_CHARS} characters"
            else -> null
        }
    }

    /**
     * Throws `invalid_config` when [config] breaks a rule.
     * zh-CN: [config] 违反规则时抛出 `invalid_config`.
     */
    fun requireValid(config: ServerConfig): ServerConfig {
        problem(config)?.let { throw ControlPlaneException(DebugAdapterContract.ERROR_INVALID_CONFIG, it) }
        return config
    }

    /**
     * True when [version] (a missing key counts as version 1, decision T95) is inside the supported contract range.
     * zh-CN: [version] (缺少该键视为版本 1, 决策 T95) 是否在支持的契约版本范围内.
     */
    fun contractSupported(version: Int?): Boolean =
        (version ?: DebugAdapterContract.CONTRACT_VERSION) in DebugAdapterContract.MIN_CONTRACT_VERSION..DebugAdapterContract.MAX_CONTRACT_VERSION

}

/**
 * Cuts [text] to at most [maxBytes] UTF-8 bytes without splitting a code point (status errors, event texts).
 * zh-CN: 把 [text] 截到至多 [maxBytes] 个 UTF-8 字节, 不切断码点 (状态错误, 事件文本).
 */
internal fun truncateUtf8(text: String, maxBytes: Int): String {
    if (text.length * 3 <= maxBytes) return text
    var bytes = 0
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        val size = when {
            codePoint < 0x80 -> 1
            codePoint < 0x800 -> 2
            codePoint < 0x10000 -> 3
            else -> 4
        }
        if (bytes + size > maxBytes) break
        bytes += size
        index += Character.charCount(codePoint)
    }
    return text.substring(0, index)
}
