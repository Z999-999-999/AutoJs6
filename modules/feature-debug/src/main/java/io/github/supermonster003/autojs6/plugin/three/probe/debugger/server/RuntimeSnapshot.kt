package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract

/**
 * What the plugin's own screens and the pause notification show of the runtime (roadmap P4.1 - P4.3, decision T145):
 * the listener status, the open DAP sessions with the script they debug and where it is paused, and the paired
 * computers. It never carries the token, a pairing key or a key digest. The `:debug_adapter` process publishes it; the
 * screens in the default process receive it as JSON through `service.UiBridgeService`.
 * zh-CN: 插件自己的界面与暂停通知所显示的运行时内容 (路线图 P4.1 - P4.3, 决策 T145): 监听状态, 打开的 DAP 会话及其调试的脚本与暂停位置,
 * 已配对的电脑. 从不包含令牌, 配对密钥或密钥摘要. 由 `:debug_adapter` 进程发布; 默认进程里的界面经 `service.UiBridgeService` 以 JSON 收到.
 */
@Serializable
internal data class RuntimeSnapshot(
    val state: String = DebugAdapterContract.STATE_STOPPED,
    val dapPort: Int = 0,
    val relayPort: Int = 0,
    val bindScope: String = DebugAdapterContract.BIND_SCOPE_LOOPBACK,
    val tokenMode: Boolean = false,
    val endpoints: List<String> = emptyList(),
    val hostAvailable: Boolean = true,
    /** True once AutoJs6 opened a session with the plugin (the service switch was turned on). zh-CN: AutoJs6 已与插件建立会话 (调试服务开关已打开). */
    val hostConnected: Boolean = false,
    val lastErrorCode: String? = null,
    val lastError: String? = null,
    val startedAt: Long = 0L,
    val sessions: List<SessionSnapshot> = emptyList(),
    val paired: List<PairedSnapshot> = emptyList(),
    /**
     * Q160 A (decision T174): the pairing request the phone is asked now; the home page shows it with the three answers.
     * zh-CN: Q160 A (决策 T174): 手机当前被询问的配对请求; 首页显示它与三个回答.
     */
    val pairing: PairingRequest? = null,
) {

    val isRunning: Boolean get() = state == DebugAdapterContract.STATE_RUNNING

    fun encode(): String = JSON.encodeToString(serializer(), this)

    companion object {

        private val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun decode(text: String): RuntimeSnapshot? = runCatching { JSON.decodeFromString(serializer(), text) }.getOrNull()

        fun of(status: ServerStatus, hostConnected: Boolean, sessions: List<SessionSnapshot>, paired: List<PairedClient>, pairing: PairingRequest? = null) = RuntimeSnapshot(
            state = status.state,
            dapPort = status.dapPort,
            relayPort = status.relayPort,
            bindScope = status.bindScope,
            tokenMode = status.tokenMode,
            endpoints = status.endpoints,
            hostAvailable = status.hostAvailable,
            hostConnected = hostConnected,
            lastErrorCode = status.lastErrorCode,
            lastError = status.lastError,
            startedAt = status.startedAt,
            sessions = sessions,
            paired = paired.map(PairedSnapshot::of),
            pairing = pairing,
        )

    }

}

/**
 * One open DAP session (roadmap P4.1). [transport] is [TRANSPORT_TUNNEL] (the development connection),
 * [TRANSPORT_LOOPBACK] (this device, `adb forward` included), [TRANSPORT_LAN] or [TRANSPORT_TOKEN]; [address] is the
 * computer's address of the last two, shown on the phone only and never logged.
 * zh-CN: 一个打开的 DAP 会话 (路线图 P4.1). [transport] 为 [TRANSPORT_TUNNEL] (开发连接), [TRANSPORT_LOOPBACK] (本机, 含 `adb forward`),
 * [TRANSPORT_LAN] 或 [TRANSPORT_TOKEN]; 后两者的 [address] 是电脑的地址, 只在手机上显示, 从不写入日志.
 */
@Serializable
internal data class SessionSnapshot(
    val id: Int,
    val transport: String,
    val address: String? = null,
    val clientName: String? = null,
    val phase: String = PHASE_CONNECTING,
    val scriptName: String? = null,
    val engine: String? = null,
    val pauses: List<PauseSnapshot> = emptyList(),
) {

    companion object {

        const val TRANSPORT_TUNNEL = "tunnel"

        const val TRANSPORT_LOOPBACK = "loopback"

        const val TRANSPORT_LAN = "lan"

        const val TRANSPORT_TOKEN = "token"

        /** Before `initialize`. zh-CN: `initialize` 之前. */
        const val PHASE_CONNECTING = "connecting"

        /** A LAN client waits for the phone (roadmap P3.5). zh-CN: 局域网客户端在等手机确认 (路线图 P3.5). */
        const val PHASE_PAIRING = "pairing"

        /** Initialized, no script yet. zh-CN: 已初始化, 还没有脚本. */
        const val PHASE_IDLE = "idle"

        /** A script is attached or launched. zh-CN: 已附加或启动脚本. */
        const val PHASE_DEBUGGING = "debugging"

        /** The session is ending. zh-CN: 会话正在结束. */
        const val PHASE_ENDING = "ending"

    }

}

/**
 * A paused thread of a session (roadmap P4.3, decision T149). [sourceName] and [line] (1-based) come from the top frame
 * once the plugin asked for it; [autoContinueAt] is the wall-clock time a paused UI thread continues by itself (decision
 * T83), null when it never does. [serial] tells two pauses of the same thread apart.
 * zh-CN: 会话里一个暂停的线程 (路线图 P4.3, 决策 T149). [sourceName] 与 [line] (从 1 起) 在插件取得栈顶帧后填入; [autoContinueAt] 是暂停的
 * 界面线程自动继续的挂钟时间 (决策 T83), 不会自动继续时为 null. [serial] 用于区分同一线程的两次暂停.
 */
@Serializable
internal data class PauseSnapshot(
    val threadId: Int,
    val serial: Long,
    val reason: String? = null,
    val sourceName: String? = null,
    val line: Int? = null,
    val uiThread: Boolean = false,
    val autoContinueAt: Long? = null,
)

/**
 * A paired computer without its key digest (roadmap P4.2, decision T148).
 * zh-CN: 不含密钥摘要的已配对电脑 (路线图 P4.2, 决策 T148).
 */
@Serializable
internal data class PairedSnapshot(
    val id: String,
    val name: String,
    val address: String,
    val firstPairedAt: Long,
    val lastSeenAt: Long,
) {

    companion object {

        fun of(client: PairedClient) = PairedSnapshot(client.id, client.displayName, client.address, client.firstPairedAt, client.lastSeenAt)

    }

}
