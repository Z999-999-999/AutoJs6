package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import org.autojs.plugin.debug.adapter.api.DebugAdapterContract

/**
 * One full status snapshot of the listener (debug adapter protocol v1, "Status"); `onStatus` always carries all of it.
 * Ports, endpoints and the start time are present only while `running`; [lastErrorCode] holds the last failure or stop
 * reason and is cleared when the listener reaches `running` (decision T96).
 * zh-CN: 监听器的一份完整状态快照 (调试适配器协议 v1, "Status"); `onStatus` 总是带全部字段. 端口, 端点与启动时间只在 `running`
 * 时出现; [lastErrorCode] 记录最近一次失败或停止原因, 监听进入 `running` 时清除 (决策 T96).
 */
internal data class ServerStatus(
    val state: String = DebugAdapterContract.STATE_STOPPED,
    val dapPort: Int = 0,
    val relayPort: Int = 0,
    val bindScope: String = DebugAdapterContract.BIND_SCOPE_LOOPBACK,
    val tokenMode: Boolean = false,
    val endpoints: List<String> = emptyList(),
    val pairedClientCount: Int = 0,
    val activeSessionCount: Int = 0,
    val startedAt: Long = 0L,
    val hostAvailable: Boolean = true,
    val lastErrorCode: String? = null,
    val lastError: String? = null,
) {

    val isRunning: Boolean get() = state == DebugAdapterContract.STATE_RUNNING

    /**
     * The same snapshot with [code] and [detail] recorded as the last failure or reason; the detail is cut to the
     * contract's 4096 UTF-8 bytes.
     * zh-CN: 把 [code] 与 [detail] 记为最近一次失败或原因的同一快照; 详情截到契约规定的 4096 个 UTF-8 字节.
     */
    fun withError(code: String, detail: String?): ServerStatus =
        copy(lastErrorCode = code, lastError = detail?.let { truncateUtf8(it, DebugAdapterContract.MAX_ERROR_MESSAGE_BYTES) })

    companion object {

        /**
         * The loopback endpoint of [port] in the `host:port` form of `statusEndpoints`.
         * zh-CN: [port] 的回环端点, 即 `statusEndpoints` 的 `host:port` 形式.
         */
        fun loopbackEndpoint(port: Int): String = "127.0.0.1:$port"

        /**
         * The addresses a client reaches [port] at: 127.0.0.1, and with the LAN scope (roadmap P3.5) every IPv4 address of
         * an interface that is up and not a loopback, as they were when the listener started.
         * zh-CN: 客户端到达 [port] 的地址: 127.0.0.1, 局域网范围 (路线图 P3.5) 时另加每个已启用的非回环接口的 IPv4 地址 (以监听启动时为准).
         */
        fun endpointsOf(scope: String, port: Int): List<String> {
            val loopback = loopbackEndpoint(port)
            if (scope != DebugAdapterContract.BIND_SCOPE_LAN) return listOf(loopback)
            val lan = runCatching {
                java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.toList() }
                    .filterIsInstance<java.net.Inet4Address>()
                    .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                    .mapNotNull { it.hostAddress?.let { address -> "$address:$port" } }
                    .distinct()
            }.getOrDefault(emptyList())
            return listOf(loopback) + lan
        }

    }

}
