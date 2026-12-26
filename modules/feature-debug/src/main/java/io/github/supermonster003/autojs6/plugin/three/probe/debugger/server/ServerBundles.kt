package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import android.os.Bundle
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract

/**
 * Bundle forms of the control plane (debug adapter protocol v1, "Bundle Keys"). A value of the wrong type is refused
 * with `invalid_config` instead of being read as a default, so a host bug never turns into a silently different
 * listener.
 * zh-CN: 控制面的 Bundle 形式 (调试适配器协议 v1, "Bundle Keys"). 类型不符的值以 `invalid_config` 拒绝, 而不是按默认值读取,
 * 宿主的缺陷不会悄悄变成另一种监听.
 */
internal object ServerBundles {

    /**
     * The host's partial configuration; unknown keys are ignored.
     * zh-CN: 宿主给出的部分配置; 未知键忽略.
     */
    fun overrides(bundle: Bundle?): ServerConfigOverrides {
        if (bundle == null) return ServerConfigOverrides()
        return ServerConfigOverrides(
            dapPort = bundle.typed<Int>(DebugAdapterContract.KEY_SERVER_CONFIG_DAP_PORT),
            relayPort = bundle.typed<Int>(DebugAdapterContract.KEY_SERVER_CONFIG_RELAY_PORT),
            bindScope = bundle.typed<String>(DebugAdapterContract.KEY_SERVER_CONFIG_BIND_SCOPE),
            tokenMode = bundle.typed<Boolean>(DebugAdapterContract.KEY_SERVER_CONFIG_TOKEN_MODE),
            hostLabel = bundle.typed<String>(DebugAdapterContract.KEY_SERVER_CONFIG_HOST_LABEL),
            startReason = bundle.typed<String>(DebugAdapterContract.KEY_SERVER_CONFIG_START_REASON),
        )
    }

    /**
     * The sender's `contractVersion`, or null when the key is missing.
     * zh-CN: 发送方的 `contractVersion`, 缺少该键时为 null.
     */
    fun contractVersion(bundle: Bundle?): Int? = bundle?.typedOrUnsupported(DebugAdapterContract.KEY_CONTRACT_VERSION)

    /**
     * The `REASON_*` code of a `stop` reason Bundle; a missing code counts as `host_shutdown` (decision T96).
     * zh-CN: `stop` 原因 Bundle 中的 `REASON_*` 码; 缺少时视为 `host_shutdown` (决策 T96).
     */
    fun reasonCode(bundle: Bundle?): Pair<String, String?> {
        @Suppress("DEPRECATION")
        val code = bundle?.get(DebugAdapterContract.KEY_ERROR_CODE) as? String
        @Suppress("DEPRECATION")
        val message = bundle?.get(DebugAdapterContract.KEY_ERROR_MESSAGE) as? String
        return (code?.takeIf { it.isNotBlank() } ?: DebugAdapterContract.REASON_HOST_SHUTDOWN) to message
    }

    fun ServerStatus.toBundle(): Bundle = Bundle().also { bundle ->
        bundle.putInt(DebugAdapterContract.KEY_CONTRACT_VERSION, DebugAdapterContract.CONTRACT_VERSION)
        bundle.putString(DebugAdapterContract.KEY_STATUS_STATE, state)
        bundle.putInt(DebugAdapterContract.KEY_STATUS_DAP_PORT, dapPort)
        bundle.putInt(DebugAdapterContract.KEY_STATUS_RELAY_PORT, relayPort)
        bundle.putString(DebugAdapterContract.KEY_STATUS_BIND_SCOPE, bindScope)
        bundle.putBoolean(DebugAdapterContract.KEY_STATUS_TOKEN_MODE, tokenMode)
        bundle.putStringArray(DebugAdapterContract.KEY_STATUS_ENDPOINTS, endpoints.toTypedArray())
        bundle.putInt(DebugAdapterContract.KEY_STATUS_PAIRED_CLIENT_COUNT, pairedClientCount)
        bundle.putInt(DebugAdapterContract.KEY_STATUS_ACTIVE_SESSION_COUNT, activeSessionCount)
        if (isRunning) bundle.putLong(DebugAdapterContract.KEY_STATUS_STARTED_AT, startedAt)
        bundle.putBoolean(DebugAdapterContract.KEY_STATUS_HOST_AVAILABLE, hostAvailable)
        lastErrorCode?.let { bundle.putString(DebugAdapterContract.KEY_STATUS_LAST_ERROR_CODE, it) }
        lastError?.let { bundle.putString(DebugAdapterContract.KEY_STATUS_LAST_ERROR, it) }
    }

    /**
     * An adapter event (`IDebugAdapterCallback.onEvent`); text and client name are cut to the contract ceilings.
     * zh-CN: 适配器事件 (`IDebugAdapterCallback.onEvent`); 文本与客户端名称截到契约上限.
     */
    fun adapterEvent(type: String, text: String, clientName: String? = null, targetId: String? = null, timestamp: Long = System.currentTimeMillis()): Bundle =
        Bundle().also { bundle ->
            bundle.putString(DebugAdapterContract.KEY_EVENT_TYPE, type)
            bundle.putString(DebugAdapterContract.KEY_EVENT_TEXT, truncateUtf8(text, DebugAdapterContract.MAX_EVENT_TEXT_BYTES))
            bundle.putLong(DebugAdapterContract.KEY_EVENT_TIMESTAMP, timestamp)
            clientName?.let { bundle.putString(DebugAdapterContract.KEY_EVENT_CLIENT_NAME, truncateUtf8(it, DebugAdapterContract.MAX_CLIENT_NAME_BYTES)) }
            targetId?.let { bundle.putString(DebugAdapterContract.KEY_EVENT_TARGET_ID, it) }
        }

    /**
     * Parses a tunnel frame of the host; null when the tunnel id or the kind is missing or has the wrong type.
     * zh-CN: 解析宿主发来的隧道帧; 隧道 id 或类型缺失或类型不对时返回 null.
     */
    fun tunnelFrame(bundle: Bundle?): TunnelFrame? {
        if (bundle == null) return null
        @Suppress("DEPRECATION")
        val id = (bundle.get(DebugAdapterContract.KEY_TUNNEL_ID) as? Number)?.toLong() ?: return null
        @Suppress("DEPRECATION")
        val kind = bundle.get(DebugAdapterContract.KEY_TUNNEL_FRAME_KIND) as? String ?: return null
        @Suppress("DEPRECATION")
        fun text(key: String) = bundle.get(key) as? String
        @Suppress("DEPRECATION")
        val more = bundle.get(DebugAdapterContract.KEY_TUNNEL_MORE) as? Boolean ?: false
        return TunnelFrame(
            tunnelId = id,
            kind = kind,
            payload = text(DebugAdapterContract.KEY_TUNNEL_PAYLOAD),
            more = more,
            clientName = text(DebugAdapterContract.KEY_TUNNEL_CLIENT_NAME),
            errorCode = text(DebugAdapterContract.KEY_ERROR_CODE),
            errorMessage = text(DebugAdapterContract.KEY_ERROR_MESSAGE),
            peerAddress = text(DebugAdapterContract.KEY_TUNNEL_PEER_ADDRESS),
        )
    }

    fun tunnelMessage(tunnelId: Long, payload: String, more: Boolean): Bundle = Bundle().also { bundle ->
        bundle.putLong(DebugAdapterContract.KEY_TUNNEL_ID, tunnelId)
        bundle.putString(DebugAdapterContract.KEY_TUNNEL_FRAME_KIND, DebugAdapterContract.TUNNEL_FRAME_MESSAGE)
        bundle.putString(DebugAdapterContract.KEY_TUNNEL_PAYLOAD, payload)
        if (more) bundle.putBoolean(DebugAdapterContract.KEY_TUNNEL_MORE, true)
    }

    /**
     * A `close` frame; [errorMessage] is cut to the contract ceiling.
     * zh-CN: `close` 帧; [errorMessage] 截到契约上限.
     */
    fun tunnelClose(tunnelId: Long, errorCode: String? = null, errorMessage: String? = null): Bundle = Bundle().also { bundle ->
        bundle.putLong(DebugAdapterContract.KEY_TUNNEL_ID, tunnelId)
        bundle.putString(DebugAdapterContract.KEY_TUNNEL_FRAME_KIND, DebugAdapterContract.TUNNEL_FRAME_CLOSE)
        errorCode?.let { bundle.putString(DebugAdapterContract.KEY_ERROR_CODE, it) }
        errorMessage?.let { bundle.putString(DebugAdapterContract.KEY_ERROR_MESSAGE, truncateUtf8(it, DebugAdapterContract.MAX_ERROR_MESSAGE_BYTES)) }
    }

    private inline fun <reified T> Bundle.typed(key: String): T? {
        if (!containsKey(key)) return null
        @Suppress("DEPRECATION")
        val value = get(key)
        return value as? T ?: throw ControlPlaneException(
            DebugAdapterContract.ERROR_INVALID_CONFIG,
            "$key must be a ${T::class.java.simpleName}, got ${value?.javaClass?.simpleName ?: "null"}",
        )
    }

    private inline fun <reified T> Bundle.typedOrUnsupported(key: String): T? {
        if (!containsKey(key)) return null
        @Suppress("DEPRECATION")
        val value = get(key)
        return value as? T ?: throw ControlPlaneException(
            DebugAdapterContract.ERROR_UNSUPPORTED_CONTRACT,
            "$key must be a ${T::class.java.simpleName}, got ${value?.javaClass?.simpleName ?: "null"}",
        )
    }

}
