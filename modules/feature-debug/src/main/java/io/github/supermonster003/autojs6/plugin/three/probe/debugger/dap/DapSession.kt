package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import android.os.Build
import android.os.Environment
import android.util.Log
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.NewPairing
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.PauseSnapshot
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.SessionSnapshot
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract as C
import org.autojs.plugin.debug.adapter.api.DebugAdapterFields as F

/**
 * The errors and notices the adapter sends to DAP clients. Texts are English (pending item Q84) and hold no braces,
 * since DAP reads `{name}` in an error format as a variable.
 * zh-CN: 适配器发给 DAP 客户端的错误与提示. 文案为英文 (待决事项 Q84), 不含花括号, 因为 DAP 把错误格式里的 `{name}` 当作变量.
 */
internal object DapTexts {

    const val PREFIX = "3-Probe Debugger:"

    /** `close` frame detail for a `message` frame of a tunnel that is not open. zh-CN: 发给未打开隧道的 `message` 帧所得 `close` 帧的说明. */
    const val TUNNEL_NOT_OPEN = "$PREFIX this development connection tunnel is not open"

    val NOT_INITIALIZED = DapError(
        DapError.ID_NOT_INITIALIZED,
        DapError.CODE_NOT_INITIALIZED,
        "$PREFIX send the initialize request first",
    )

    val UNSUPPORTED_REQUEST = DapError(
        DapError.ID_UNSUPPORTED_REQUEST,
        DapError.CODE_UNSUPPORTED_REQUEST,
        "$PREFIX this DAP request is not supported",
        showUser = false,
    )

    val TOO_MANY_SESSIONS = DapError(
        DapError.ID_TOO_MANY_SESSIONS,
        DapError.CODE_TOO_MANY_SESSIONS,
        "$PREFIX the device already serves the maximum number of DAP sessions; end one and connect again",
    )

    val HOST_UNAVAILABLE = DapError(
        DapError.ID_HOST_UNAVAILABLE,
        DapError.CODE_HOST_UNAVAILABLE,
        "$PREFIX AutoJs6 is not connected; open the debug server in AutoJs6 and connect again",
    )

    val ALREADY_INITIALIZED = DapError(
        DapError.ID_ALREADY_INITIALIZED,
        DapError.CODE_ALREADY_INITIALIZED,
        "$PREFIX this session is already initialized",
        showUser = false,
    )

    /**
     * Roadmap P3.5: the phone refused the LAN client, or nobody answered within 90 s (the answer to `initialize`).
     * zh-CN: 路线图 P3.5: 手机拒绝了局域网客户端, 或 90 s 内无人应答 (对 `initialize` 的回复).
     */
    val PAIRING_REFUSED = DapError(
        DapError.ID_PAIRING_REFUSED,
        DapError.CODE_PAIRING_REFUSED,
        "$PREFIX the phone did not allow this computer to connect (refused, or not confirmed within 90 s)",
    )

    /** Roadmap P3.5: a request while the phone has not confirmed yet. zh-CN: 路线图 P3.5: 手机尚未确认时的请求. */
    val PAIRING_PENDING = DapError(
        DapError.ID_PAIRING_PENDING,
        DapError.CODE_PAIRING_PENDING,
        "$PREFIX waiting for the confirmation on the phone; no request is handled before it",
    )

    /** Roadmap P3.5: the token mode lets nothing through before launch or attach with the token. zh-CN: 路线图 P3.5: 令牌模式下, 带令牌的 launch 或 attach 之前不放行任何请求. */
    val TOKEN_REQUIRED = DapError(
        DapError.ID_TOKEN_REQUIRED,
        DapError.CODE_TOKEN_REQUIRED,
        "$PREFIX the token mode is on: launch or attach with the pairing token (\"token\") first",
    )

    /** Roadmap P3.5: a missing or wrong token; the connection closes. zh-CN: 路线图 P3.5: 令牌缺失或错误; 连接随即关闭. */
    val TOKEN_REJECTED = DapError(
        DapError.ID_TOKEN_REJECTED,
        DapError.CODE_TOKEN_REJECTED,
        "$PREFIX the pairing token is missing or wrong",
    )

    /** Roadmap P3.5: told to a client the phone revoked. zh-CN: 路线图 P3.5: 告知被手机撤销的客户端. */
    const val CLIENT_REVOKED_NOTICE = "$PREFIX this computer was removed from the paired computers on the phone; connect again to ask for confirmation"

    /** Roadmap P3.5: event texts for the host (client name and address only). zh-CN: 路线图 P3.5: 给宿主的事件文字 (只含客户端名称与地址). */
    fun pairingRequested(client: String, address: String) = "$client at $address asks to connect; confirm on the phone within 90 s"

    fun clientPaired(client: String, address: String) = "$client at $address is paired"

    fun clientRevoked(client: String, address: String) = "$client at $address is no longer paired"

    fun addressBlocked(address: String, blockMs: Long) = "$address is blocked for ${blockMs / 1000} s after repeated failed attempts"

    /**
     * Decision T144: a LAN client's request before its `launch` / `attach` let it in.
     * zh-CN: 决策 T144: 局域网客户端在其 `launch` / `attach` 放行之前的请求.
     */
    val PAIRING_REQUIRED = DapError(
        DapError.ID_PAIRING_REQUIRED,
        DapError.CODE_PAIRING_REQUIRED,
        "$PREFIX this computer is not let in yet: launch or attach first (with \"pairingKey\" when the phone remembered it)",
    )

    /**
     * Decision T144, Q131: told once, after "allow and remember", to a client that does not save the key itself.
     * zh-CN: 决策 T144, Q131: "允许并记住" 之后告知一次不自行保存密钥的客户端.
     */
    fun pairingKeyToCopy(key: String) =
        "$PREFIX the phone remembered this computer. Add \"pairingKey\": \"$key\" to this launch / attach configuration; " +
            "with it the phone lets this computer in without asking, also from another address. Keep it like a password."

    /** Decision T144: the client showed a key the phone does not know. zh-CN: 决策 T144: 客户端出示了手机不认识的密钥. */
    const val PAIRING_KEY_UNKNOWN_NOTICE =
        "$PREFIX the phone does not know this pairing key (removed from the paired computers, or wrong); the phone asks for this computer again"

    fun startTimeout(timeoutMs: Long) =
        "$PREFIX this computer was not let in by launch or attach within ${timeoutMs / 1000} s; the connection closes"

    /** Roadmap P3.5: told to a LAN client that waits for the phone. zh-CN: 路线图 P3.5: 告知等待手机确认的局域网客户端. */
    const val PAIRING_WAIT_NOTICE = "$PREFIX confirm this computer on the phone (notification of 3-Probe Debugger) within 90 s"

    val NOT_SUPPORTED_YET = DapError(
        DapError.ID_NOT_SUPPORTED_YET,
        DapError.CODE_NOT_SUPPORTED_YET,
        "$PREFIX this build does not handle this DAP request yet",
    )

    /**
     * Roadmap P3.7: engine `node` while the broker lacks `node_launch` (an older AutoJs6, or no Node.js runtime plugin).
     * zh-CN: 路线图 P3.7: 宿主代理没有 `node_launch` 时请求 `node` 引擎 (较旧的 AutoJs6, 或没有 Node.js 运行时插件).
     */
    val NODE_LAUNCH_UNAVAILABLE: DapError
        get() = DapError(
            DapMapping.errorId(C.DEBUG_ERROR_ENGINE_UNAVAILABLE),
            C.DEBUG_ERROR_ENGINE_UNAVAILABLE,
            "$PREFIX this AutoJs6 cannot launch Node.js scripts for debugging; update AutoJs6 and install Node.js runtime plugin 2.2.0 or later",
        )

    /**
     * Roadmap P3.7: a running Node.js script has no Inspector to attach to; only launch opens one.
     * zh-CN: 路线图 P3.7: 运行中的 Node.js 脚本没有可附加的 Inspector; 只有 launch 会打开它.
     */
    val NODE_NOT_ATTACHABLE: DapError
        get() = DapError(
            DapMapping.errorId(C.DEBUG_ERROR_NOT_ATTACHABLE),
            C.DEBUG_ERROR_NOT_ATTACHABLE,
            "$PREFIX a Node.js script cannot be attached through AutoJs6; launch it with engine node to debug it through the Node.js Inspector relay",
        )

    /** Roadmap P3.7: the relay port could not be bound when the listener opened. zh-CN: 路线图 P3.7: 监听打开时中继端口未能绑定. */
    fun relayUnavailable(): String =
        "$PREFIX the Node.js Inspector relay is not listening, so a Node.js script cannot be debugged; free the relay port in the debug server settings and restart the listener"

    fun relayBindFailed(port: Int, reason: String) =
        "$PREFIX the Node.js Inspector relay cannot listen on port $port ($reason); Rhino debugging still works, Node.js debugging needs a free relay port"

    fun unknownProtocol(protocol: String) =
        "$PREFIX AutoJs6 started the script for debugging over $protocol, which this build does not understand; update 3-Probe Debugger"

    fun badInspector(reason: String) =
        "$PREFIX AutoJs6 started the Node.js script but did not report a usable Inspector address ($reason)"

    /**
     * Roadmap P3.7: the custom event already carries the address; this line tells a person reading the Debug Console.
     * zh-CN: 路线图 P3.7: 自定义事件已带上地址; 这一行是给阅读调试控制台的人看的.
     */
    fun nodeWaiting(port: Int, waitMs: Long?): String {
        val wait = if (waitMs != null && waitMs > 0) " within ${(waitMs + 999) / 1000} s" else ""
        return "$PREFIX the Node.js script waits for a CDP debugger; attach one to 127.0.0.1:$port$wait " +
            "(from a computer run adb forward tcp:$port tcp:$port first)"
    }

    fun launchFailed(text: String) = DapError(DapMapping.errorId(C.DEBUG_ERROR_LAUNCH_FAILED), C.DEBUG_ERROR_LAUNCH_FAILED, text)

    const val FRONTEND_ATTACHED = "$PREFIX a CDP debugger attached to the Node.js script through the relay"

    /** HTTP body when no Node.js script waits on the relay. zh-CN: 中继上没有等待中的 Node.js 脚本时的 HTTP 正文. */
    const val RELAY_NO_ROUTE = "$PREFIX no Node.js script is waiting for a debugger; launch one with engine node through the DAP port first"

    /** HTTP body when the Inspector of the chosen script does not answer. zh-CN: 选中脚本的 Inspector 不应答时的 HTTP 正文. */
    fun relayUnreachable(name: String?) =
        "$PREFIX the Node.js Inspector of ${name ?: "the script"} does not answer; the script may have ended"

    val SESSION_ENDING = DapError(
        DapError.ID_SESSION_ENDING,
        DapError.CODE_SESSION_ENDING,
        "$PREFIX this debug session is ending",
        showUser = false,
    )

    /**
     * Q58: hover evaluation never runs code; the host refuses expressions outside its syntax whitelist.
     * zh-CN: Q58: 悬停求值从不运行代码; 宿主拒绝语法白名单之外的表达式.
     */
    val HOVER_REFUSED: DapError
        get() = DapError(
            DapMapping.errorId(C.DEBUG_ERROR_EVALUATION_SIDE_EFFECT),
            C.DEBUG_ERROR_EVALUATION_SIDE_EFFECT,
            "$PREFIX hover does not run code; add the expression to Watch or evaluate it in the Debug Console",
            showUser = false,
        )

    const val NOT_STOPPED = "$PREFIX the script is running; pause it or wait for a breakpoint first"

    const val NO_TARGET = "$PREFIX the script is no longer attached to this debug session"

    const val ALREADY_STARTED = "this session already debugs a script; open another debug session for another script"

    const val NOTHING_TO_RESTART = "restart needs a script started by launch or attach"

    const val STILL_STARTING = "the script is still starting"

    fun invalidRequest(reason: String) = DapError(
        DapError.ID_INVALID_REQUEST,
        DapError.CODE_INVALID_REQUEST,
        "$PREFIX invalid request: ${reason.replace('{', '(').replace('}', ')')}",
    )

    fun notDap(reason: String) = "$PREFIX the client sent a message that is not DAP ($reason); the connection closes"

    fun broken(error: DapFramingException): String = when (error.kind) {
        DapFramingException.Kind.TOO_LARGE -> "$PREFIX ${error.message}; the connection closes"
        else -> "$PREFIX the client broke the DAP base protocol (${error.message}); the connection closes"
    }

    fun handshakeTimeout(timeoutMs: Long) =
        "$PREFIX no initialize request within ${timeoutMs / 1000} s; the connection closes"

    fun hostLost(reason: String): String = when (reason) {
        DebugAdapterContract.REASON_HOST_DIED ->
            "$PREFIX AutoJs6 has exited, so this debug session ends; the listener keeps waiting for AutoJs6"
        DebugAdapterContract.REASON_HOST_SHUTDOWN ->
            "$PREFIX AutoJs6 closed the debug server, so this debug session ends"
        else -> "$PREFIX AutoJs6 is no longer connected, so this debug session ends"
    }

    const val SERVER_STOPPING = "$PREFIX the DAP listener is stopping, so this debug session ends"

    /**
     * Roadmap D9: the paused thread is the app's main (UI) thread.
     * zh-CN: 路线图 D9: 暂停的是应用的主 (UI) 线程.
     */
    fun uiThreadPaused(remainingMs: Long?): String {
        val base = "$PREFIX the main (UI) thread of AutoJs6 is paused, so the app does not respond to touches until you continue"
        return if (remainingMs != null && remainingMs > 0) "$base; it continues by itself in ${(remainingMs + 999) / 1000} s" else base
    }

    const val UI_THREAD_RESUMED = "$PREFIX the main (UI) thread was paused for too long and continued by itself"

    /**
     * Q143 B (T178): a stop of the main (UI) thread let go at once, because AutoJs6 keeps that thread running for the
     * frontend that controls the script (the AutoJs6 editor, Q111 B).
     * zh-CN: Q143 B (T178): 主 (UI) 线程的停下被立即放行, 因为 AutoJs6 为控制该脚本的前端 (AutoJs6 编辑器, Q111 B) 让该线程保持运行.
     */
    const val UI_THREAD_KEPT_RUNNING = "$PREFIX the main (UI) thread stopped here and went on at once, because AutoJs6 keeps that thread running for this script"

    fun droppedEvents(count: Int) =
        "$PREFIX AutoJs6 dropped $count debug events because they came faster than they could be delivered"

    fun sessionStarted(launch: Boolean) = if (launch) "A DAP client launched a script for debugging" else "A DAP client attached to a script"

    /**
     * Roadmap P3.8: the launch configuration asked for `childSessions`, which this client or AutoJs6 cannot do.
     * zh-CN: 路线图 P3.8: 启动配置要求 `childSessions`, 但该客户端或 AutoJs6 做不到.
     */
    fun childSessionsFallback(reason: ChildSessionSupport): String = when (reason) {
        ChildSessionSupport.HOST_LACKS_CHILD_SESSIONS ->
            "$PREFIX this AutoJs6 cannot give child scripts debug sessions of their own, so they join this session as threads; update AutoJs6 for childSessions"
        else -> "$PREFIX this client does not support the startDebugging request, so child scripts join this session as threads"
    }

    /**
     * Roadmap P3.8: the client refused or failed the `startDebugging` request of a held child.
     * zh-CN: 路线图 P3.8: 客户端拒绝了被持有子脚本的 `startDebugging` 请求, 或处理失败.
     */
    fun childSessionNotStarted(name: String, reason: String?): String {
        val detail = reason?.takeIf { it.isNotBlank() }?.let { " (${it.take(MAX_CLIENT_REASON_CHARS)})" }.orEmpty()
        return "$PREFIX the client did not start a debug session for the child script $name$detail; " +
            "it joins this session as a thread within ${C.CHILD_HOLD_TIMEOUT_MS / 1000} s"
    }

    private const val MAX_CLIENT_REASON_CHARS = 200

    const val SESSION_ENDED = "A DAP debug session ended"

    /**
     * Roadmap P10.2d (T253): `dataBreakpointInfo` without a container (an expression or an address), which AutoJs6
     * cannot watch.
     * zh-CN: 路线图 P10.2d (T253): 没有容器的 `dataBreakpointInfo` (表达式或地址), AutoJs6 无法监视.
     */
    fun dataBreakpointExpression(name: String) =
        "Cannot watch ${name.take(MAX_CLIENT_REASON_CHARS)}: pick a variable, a property or an array element in the Variables view; expressions cannot be watched"

    /** Failure codes of `breakpoints.setData` and `breakpointChanged` (protocol v1, "Data Breakpoints"). zh-CN: `breakpoints.setData` 与 `breakpointChanged` 的失败代码 (协议 v1 "Data Breakpoints"). */
    const val DATA_BREAKPOINT_GONE = "gone"
    const val DATA_BREAKPOINT_UNKNOWN_DATA_ID = "unknown_data_id"
    const val DATA_BREAKPOINT_UNSUPPORTED_ACCESS_TYPE = "unsupported_access_type"
    const val DATA_BREAKPOINT_INVALID_HIT_CONDITION = "invalid_hit_condition"
    const val DATA_BREAKPOINT_LIMIT = "limit"
    const val DATA_BREAKPOINT_NOT_STOPPED = "not_stopped"

    /**
     * Roadmap P10.2d (T253): the message of a data breakpoint that does not hold, readable in the client; other texts
     * (the parser message of a condition) pass unchanged.
     * zh-CN: 路线图 P10.2d (T253): 不成立的数据断点的说明, 在客户端中可读; 其他文字 (条件的解析错误) 原样转发.
     */
    fun dataBreakpointMessage(message: String): String = when (message) {
        DATA_BREAKPOINT_GONE ->
            "The watched place no longer exists: its function returned, it was deleted or turned into an accessor, the array got shorter, or the object was collected"
        DATA_BREAKPOINT_UNKNOWN_DATA_ID ->
            "AutoJs6 no longer knows this data breakpoint (its script ended or it belongs to another session); set it again from the Variables view"
        DATA_BREAKPOINT_UNSUPPORTED_ACCESS_TYPE -> "AutoJs6 stops only after a value is written (Break on Value Change); reads cannot be watched"
        DATA_BREAKPOINT_INVALID_HIT_CONDITION -> "The hit count must be N (the same as >= N), > N, == N, < N, <= N or % N, counted in writes"
        DATA_BREAKPOINT_LIMIT -> "A script can have at most 32 data breakpoints; remove one to add another"
        DATA_BREAKPOINT_NOT_STOPPED -> "Watching a new array element needs a paused script; set this data breakpoint again while the script is paused"
        else -> message
    }

}

/**
 * One DAP session on one connection: the `initialize` handshake, the session states and the cleanup (roadmap P3.2),
 * and the mapping of DAP requests and broker events (roadmap P3.3, rules in `docs/dev/dap-server.md`). Requests arrive
 * on the reader thread of the connection, broker answers and events on the delivery thread of [BrokerChannel], host
 * loss, sweeps and shutdown on other threads, so every state change and every send happens under [lock].
 * zh-CN: 一个连接上的一个 DAP 会话: `initialize` 握手, 会话状态与清理 (路线图 P3.2), 以及 DAP 请求与代理事件的映射 (路线图 P3.3, 规则见
 * `docs/dev/dap-server.md`). 请求来自连接的读线程, 代理应答与事件来自 [BrokerChannel] 的投递线程, 宿主丢失, 巡检与关闭来自其他线程, 所以每次
 * 状态变化与发送都在 [lock] 内进行.
 */
internal class DapSession(
    val id: Int,
    private val connection: DapLink,
    channel: BrokerChannel?,
    private val support: AdapterSupport,
    private val limits: DapServerLimits,
    private val owner: Owner,
    /**
     * The development connection's client name of a tunnel session (roadmap P3.6), used when `initialize` names no
     * client.
     * zh-CN: 隧道会话的开发连接客户端名称 (路线图 P3.6), `initialize` 没有给出客户端名称时使用.
     */
    private val transportClientName: String? = null,
    /**
     * The Node.js Inspector relay of the endpoint (roadmap P3.7); null when its port could not be bound.
     * zh-CN: 端点的 Node.js Inspector 中继 (路线图 P3.7); 端口未能绑定时为 null.
     */
    private val relay: NodeInspectorRelay? = null,
    /**
     * How the connection was let in (roadmap P3.5): trusted, a LAN client the phone may have to confirm, or the token mode.
     * zh-CN: 连接的准入方式 (路线图 P3.5): 可信, 可能需要手机确认的局域网客户端, 或令牌模式.
     */
    val admission: DapAdmission = DapAdmission.Trusted,
    /**
     * Q137 A (T179): the address of the computer at the other end of the development connection tunnel this session
     * runs in ([DapAdmission.tunnelPeerAddress]); null for a TCP connection, a loopback peer or a host that did not send it.
     * zh-CN: Q137 A (T179): 本会话所在开发连接隧道另一端电脑的地址 ([DapAdmission.tunnelPeerAddress]); TCP 连接, 回环对端或宿主未发送时为 null.
     */
    private val tunnelPeerAddress: String? = null,
) : DapLink.Handler {

    interface Owner {

        fun onSessionClosed(session: DapSession)

        /**
         * An adapter event for the host (`session_started`, `session_ended`); may be called under the session lock.
         * zh-CN: 发给宿主的适配器事件 (`session_started`, `session_ended`); 可能在会话锁内调用.
         */
        fun onSessionEvent(type: String, text: String, clientName: String?, targetId: String?)

        /**
         * Roadmap P3.5, decision T144: the first `launch` / `attach` of a [DapAdmission.Lan] session, with the
         * [pairingKey] it carries; a client with a paired record's key (or the child session of an allowed client) goes
         * on, an unknown one waits for the phone ([DapSession.pairingResolved] later), or it is refused. Called under
         * the session lock.
         * zh-CN: 路线图 P3.5, 决策 T144: [DapAdmission.Lan] 会话的第一个 `launch` / `attach`, 以及它带的 [pairingKey]; 带已配对记录密钥的客户端
         * (或已允许客户端的子会话) 继续, 未知的等待手机确认 (之后调用 [DapSession.pairingResolved]), 或被拒绝. 在会话锁内调用.
         */
        fun onLanStart(session: DapSession, client: DapClientInfo, pairingKey: String?): PairingGate = PairingGate(PairingGate.Decision.PROCEED)

        /**
         * Roadmap P3.5: a [State.PAIRING] session's client sent `disconnect`; the phone's question goes away before the
         * client gets its answer, so a connection that follows at once is asked instead of refused as "another computer
         * waits". Called under the session lock.
         * zh-CN: 路线图 P3.5: [State.PAIRING] 会话的客户端发来 `disconnect`; 在客户端收到应答之前撤下手机上的问题, 这样紧接着到来的连接会被询问,
         * 而不是以 "另一台电脑正在等待" 被拒绝. 在会话锁内调用.
         */
        fun onPairingAbandoned(session: DapSession) = Unit

        /**
         * Roadmap P3.5: true when [token] is the pairing token; a failure counts toward the address's rate limit.
         * zh-CN: 路线图 P3.5: [token] 是否为配对令牌; 失败计入该地址的限速.
         */
        fun checkToken(session: DapSession, token: String?): Boolean = false

        /**
         * Roadmap P4.1 / P4.3: what [snapshot] returns changed (phase, script, a pause or its location). Called under the
         * session lock, so it must only schedule work.
         * zh-CN: 路线图 P4.1 / P4.3: [snapshot] 的结果变了 (阶段, 脚本, 暂停或其位置). 在会话锁内调用, 所以只能安排后续工作.
         */
        fun onSessionInfoChanged(session: DapSession) = Unit

    }

    /**
     * Roadmap P3.5, decision T144: what the endpoint decided for a LAN client's start. [recordId] is the paired record
     * that let it in (revoking the record ends the session); [keyRejected] says the client showed a pairing key the
     * phone does not know, so it is told to forget it.
     * zh-CN: 路线图 P3.5, 决策 T144: 端点对局域网客户端启动的决定. [recordId] 是放行它的配对记录 (撤销该记录会结束会话); [keyRejected]
     * 表示客户端出示了手机不认识的配对密钥, 要告诉它忘掉.
     */
    class PairingGate(val decision: Decision, val recordId: String? = null, val keyRejected: Boolean = false) {
        enum class Decision { PROCEED, WAIT, REFUSE }
    }

    enum class State {
        /** Connected, waiting for `initialize`. zh-CN: 已连接, 等待 `initialize`. */
        AWAITING_INITIALIZE,

        /**
         * Roadmap P3.5, decision T144: a LAN client's first `launch` / `attach` waits for the phone; nothing is handled
         * but `disconnect`.
         * zh-CN: 路线图 P3.5, 决策 T144: 局域网客户端的第一个 `launch` / `attach` 在等手机确认; 除 `disconnect` 外不处理任何请求.
         */
        PAIRING,

        /** Initialized; requests are served. zh-CN: 已初始化; 处理请求. */
        READY,

        /** `terminated` was sent or the connection is flushing before it closes. zh-CN: 已发出 `terminated`, 或连接在关闭前发出剩余内容. */
        ENDING,

        CLOSED,
    }

    /**
     * What launch or attach started; [plan] is replaced by a `restart` with new arguments.
     * zh-CN: launch 或 attach 启动的内容; 带新参数的 `restart` 会替换 [plan].
     */
    private class Debuggee(val launch: Boolean, var plan: DebugStart.Plan)

    private val lock = Any()

    private val openedAt = monotonicMillis()

    /** Guarded by [lock]. zh-CN: 受 [lock] 保护. */
    private var state = State.AWAITING_INITIALIZE

    /** Guarded by [lock]. zh-CN: 受 [lock] 保护. */
    private var channel: BrokerChannel? = channel

    /** Guarded by [lock]: when an [State.ENDING] session is closed at the latest. zh-CN: 受 [lock] 保护: [State.ENDING] 会话最迟的关闭时间. */
    private var endDeadline = 0L

    /** Guarded by [lock]. zh-CN: 受 [lock] 保护. */
    private var positions = DapPositions()

    /** Guarded by [lock]: set by the first launch or attach. zh-CN: 受 [lock] 保护: 由第一次 launch 或 attach 设置. */
    private var debuggee: Debuggee? = null

    /** Guarded by [lock]: the source paths of the current launch or attach (roadmap P3.4). zh-CN: 受 [lock] 保护: 当前 launch 或 attach 的源路径映射 (路线图 P3.4). */
    private val paths: DapSourcePaths
        get() = debuggee?.plan?.paths ?: DapSourcePaths.NONE

    /** Guarded by [lock]: a launch, attach or restart waits for the broker. zh-CN: 受 [lock] 保护: launch, attach 或 restart 正在等代理. */
    private var starting = false

    /** Guarded by [lock]: the main target runs (or is held) for this session. zh-CN: 受 [lock] 保护: 本会话的主目标在运行 (或被挂起). */
    private var hasTarget = false

    /** Guarded by [lock]: the main target's id. zh-CN: 受 [lock] 保护: 主目标的 id. */
    private var mainTarget: String? = null

    /** Guarded by [lock]: the client sent `configurationDone`. zh-CN: 受 [lock] 保护: 客户端已发 `configurationDone`. */
    private var configured = false

    /** Guarded by [lock]. zh-CN: 受 [lock] 保护. */
    private var terminatedSent = false

    /** Guarded by [lock]: a `disconnect` that waits for a pending start. zh-CN: 受 [lock] 保护: 等待启动结果的 `disconnect`. */
    private var pendingDisconnect: DapIncoming.Request? = null

    /** Guarded by [lock]: `session_started` was published. zh-CN: 受 [lock] 保护: 已发布 `session_started`. */
    private var announced = false

    /**
     * Guarded by [lock]: the relay routes of this session's Node.js targets, by target id (roadmap P3.7).
     * zh-CN: 受 [lock] 保护: 本会话 Node.js 目标的中继路由, 以目标 id 为键 (路线图 P3.7).
     */
    private val nodeRoutes = HashMap<String, NodeInspectorRelay.Route>()

    /**
     * Roadmap P4.1: the display name and engine of the main target, from the `target.launch` / `target.attach` reply.
     * Guarded by [lock].
     * zh-CN: 路线图 P4.1: 主目标的显示名称与引擎, 取自 `target.launch` / `target.attach` 的应答. 受 [lock] 保护.
     */
    private var targetName: String? = null

    private var targetEngine: String? = null

    /**
     * Roadmap P4.3, decision T149: the paused threads by broker thread id, in stop order. Guarded by [lock].
     * zh-CN: 路线图 P4.3, 决策 T149: 按代理线程 id 记录的暂停线程, 按停下的顺序. 受 [lock] 保护.
     */
    private val pauses = LinkedHashMap<Int, PauseSnapshot>()

    private var pauseSerial = 0L

    /**
     * Guarded by [lock]: Q232 A (decisions T307 - T309), the continues and steps handed to the host, which `continued`
     * events belong to them, and the events that wait for their answers.
     * zh-CN: 受 [lock] 保护: Q232 A (决策 T307 - T309), 交给宿主的继续与单步, 哪些 `continued` 事件属于它们, 以及等待它们应答的事件.
     */
    private val resumes = DapResumeOrder<BrokerEvent>()

    /**
     * Guarded by [lock]: the Node.js target to announce after the launch or restart response.
     * zh-CN: 受 [lock] 保护: launch 或 restart 应答之后要公布的 Node.js 目标.
     */
    private var nodeAnnouncement: NodeInspector? = null

    @Volatile
    var client: DapClientInfo? = null
        private set

    /**
     * Guarded by [lock]: the `startDebugging` requests waiting for the client's response, by `seq` (roadmap P3.8).
     * zh-CN: 受 [lock] 保护: 等待客户端应答的 `startDebugging` 请求, 以 `seq` 为键 (路线图 P3.8).
     */
    private val childRequests = LinkedHashMap<Long, String>()

    /**
     * Roadmap P3.8: until when (monotonic ms) a child session of this session may connect; read without [lock] by the
     * endpoint's pairing check ([invitesChild]).
     * zh-CN: 路线图 P3.8: 本会话的子会话可以连接的截止时间 (单调毫秒); 端点的配对检查 ([invitesChild]) 不持 [lock] 读取.
     */
    @Volatile
    private var childInvitesUntil = 0L

    /**
     * Guarded by [lock]: the threads of child targets that joined this session, by target id (roadmap P3.8); AutoJs6
     * announces no `threadExited` when a target ends, so they end with their target here.
     * zh-CN: 受 [lock] 保护: 并入本会话的子目标的线程, 以目标 id 为键 (路线图 P3.8); 目标结束时 AutoJs6 不发 `threadExited`, 所以在这里随目标结束.
     */
    private val childThreads = HashMap<String, MutableSet<Int>>()

    /**
     * Guarded by [lock]: the `launch` / `attach` that waits for the phone (roadmap P3.5, decision T144).
     * zh-CN: 受 [lock] 保护: 等待手机确认的 `launch` / `attach` (路线图 P3.5, 决策 T144).
     */
    private var pendingStart: DapIncoming.Request? = null

    /**
     * Decision T144: the paired record that let this session in (by its key, by "allow and remember", or as the child
     * session of such a session); revoking the record ends the session. Read by the endpoint without [lock].
     * zh-CN: 决策 T144: 放行本会话的配对记录 (凭密钥, 经 "允许并记住", 或作为这类会话的子会话); 撤销该记录会结束本会话. 端点不持 [lock] 读取.
     */
    @Volatile
    var pairedRecordId: String? = null
        private set

    /**
     * Roadmap P3.5: the session may debug; false until a LAN client is paired or confirmed, or the token mode saw the token.
     * zh-CN: 路线图 P3.5: 会话可以调试; 局域网客户端配对或确认之前, 或令牌模式收到令牌之前为 false.
     */
    @Volatile
    var authorized: Boolean = admission is DapAdmission.Trusted
        private set

    /**
     * The address whose relay connections this session vouches for (roadmap P3.5); null for a trusted session.
     * zh-CN: 本会话为其中继连接担保的地址 (路线图 P3.5); 可信会话为 null.
     */
    val authorizedAddress: String? get() = if (authorized && currentState != State.CLOSED) admission.address else null

    /**
     * Q137 A (T179): the address of the computer that runs this tunnel session, which the relay lets in while the session
     * is open and the token mode is off (the host authenticated the development connection); null otherwise.
     * zh-CN: Q137 A (T179): 运行本隧道会话的电脑的地址, 会话未关闭且令牌模式关闭时中继放行它 (宿主已认证开发连接); 否则为 null.
     */
    val tunnelAddress: String? get() = if (currentState != State.CLOSED) tunnelPeerAddress else null

    val currentState: State get() = synchronized(lock) { state }

    /**
     * Roadmap P4.1 / P4.3, decision T145: the session as the status page and the pause notification show it. The
     * address is only filled for LAN and token clients and never logged.
     * zh-CN: 路线图 P4.1 / P4.3, 决策 T145: 状态页与暂停通知所显示的会话. 地址只对局域网与令牌客户端填写, 从不写入日志.
     */
    fun snapshot(): SessionSnapshot = synchronized(lock) {
        val transport = when {
            admission is DapAdmission.Lan -> SessionSnapshot.TRANSPORT_LAN
            admission is DapAdmission.Token -> SessionSnapshot.TRANSPORT_TOKEN
            transportClientName != null -> SessionSnapshot.TRANSPORT_TUNNEL
            else -> SessionSnapshot.TRANSPORT_LOOPBACK
        }
        val phase = when (state) {
            State.AWAITING_INITIALIZE -> SessionSnapshot.PHASE_CONNECTING
            State.PAIRING -> SessionSnapshot.PHASE_PAIRING
            State.READY -> if (hasTarget) SessionSnapshot.PHASE_DEBUGGING else SessionSnapshot.PHASE_IDLE
            State.ENDING, State.CLOSED -> SessionSnapshot.PHASE_ENDING
        }
        SessionSnapshot(
            id = id,
            transport = transport,
            address = admission.address,
            clientName = client?.clientName ?: transportClientName,
            phase = phase,
            scriptName = if (hasTarget) targetName else null,
            engine = if (hasTarget) targetEngine else null,
            pauses = if (state == State.READY) pauses.values.toList() else emptyList(),
        )
    }

    /** Called under [lock]. zh-CN: 在 [lock] 内调用. */
    private fun infoChanged() = owner.onSessionInfoChanged(this)

    /**
     * Roadmap P4.3, decision T149: the "Continue" action of a pause notification; ignored unless [threadId] is paused
     * in this session. The client did not ask for it, so it gets one `continued` (T309): the host's event when it comes
     * before the answer, otherwise one sent at the answer, in both cases before a later stop of the thread (T308).
     * zh-CN: 路线图 P4.3, 决策 T149: 暂停通知的 "继续" 按钮; [threadId] 不是本会话中暂停的线程时忽略. 这不是客户端请求的, 所以客户端收到一个
     * `continued` (T309): 宿主事件先于应答到达时就是该事件, 否则在应答时另发一个, 两种情况都排在该线程之后的停下之前 (T308).
     */
    fun continueThread(threadId: Int) = synchronized(lock) {
        if (state != State.READY || threadId !in pauses) return@synchronized
        val pending = resumes.begin(threadId, pauseSerial, fromClient = false)
        call(C.METHOD_THREAD_CONTINUE, buildJsonObject { put(F.THREAD_ID, threadId) }) { reply ->
            if (reply is BrokerReply.Failed) Log.i(TAG, "Session $id: the phone's continue failed (${reply.code})")
            if (resumes.answered(pending, reply is BrokerReply.Ok) && reply is BrokerReply.Ok && state == State.READY) {
                val all = reply.result.boolean(F.ALL_THREADS_CONTINUED) ?: true
                val body = buildJsonObject {
                    put(F.THREAD_ID, threadId)
                    put(F.ALL_THREADS_CONTINUED, all)
                }
                connection.send(DapOut.event(EVENT_CONTINUED, DapMapping.continuedBody(body)))
                resumePauses(threadId, all, pending.pauseSerial)
            }
            releaseHeld()
        }
    }

    /**
     * Called under [lock]: [threadId] (every thread when [all]) goes on. With [upToSerial] only the pauses recorded up to
     * that serial end, so a `continued` that arrives after the next stop of the thread keeps that stop's notice (T307).
     * zh-CN: 在 [lock] 内调用: [threadId] (为 [all] 时全部线程) 继续. 给出 [upToSerial] 时只结束序号不超过它的暂停, 因此在线程下一次停下之后才到达的
     * `continued` 不会带走那次停下的通知 (T307).
     */
    private fun resumePauses(threadId: Int?, all: Boolean, upToSerial: Long?) {
        val removed = if (all) {
            pauses.values.removeAll { upToSerial == null || it.serial <= upToSerial }
        } else {
            val pause = threadId?.let { pauses[it] }
            if (pause != null && (upToSerial == null || pause.serial <= upToSerial)) pauses.remove(threadId) != null else false
        }
        if (removed) infoChanged()
    }

    /**
     * Called under [lock]: records a stop and asks the broker for the top frame, whose source and line the
     * notification shows (one `stack.frames` call with `levels` 1 per stop).
     * zh-CN: 在 [lock] 内调用: 记录一次停下, 并向代理要栈顶帧, 通知显示其源与行号 (每次停下一次 `levels` 为 1 的 `stack.frames` 调用).
     */
    private fun recordStop(body: JsonObject) {
        val threadId = body.int(F.THREAD_ID) ?: return
        val serial = ++pauseSerial
        val remaining = body.long(F.UI_THREAD_PAUSE_REMAINING_MS)?.takeIf { it > 0 }
        pauses.remove(threadId)
        pauses[threadId] = PauseSnapshot(
            threadId = threadId,
            serial = serial,
            reason = body.string(F.REASON),
            uiThread = body.boolean(F.UI_THREAD) == true,
            autoContinueAt = remaining?.let { System.currentTimeMillis() + it },
        )
        infoChanged()
        call(C.METHOD_STACK_FRAMES, buildJsonObject {
            put(F.THREAD_ID, threadId)
            put(F.LEVELS, 1)
        }) { reply ->
            val current = pauses[threadId]?.takeIf { it.serial == serial } ?: return@call
            val frame = (reply as? BrokerReply.Ok)?.result?.array(F.STACK_FRAMES)?.firstOrNull() as? JsonObject ?: return@call
            val source = frame.obj(F.SOURCE)
            val name = source?.string(F.NAME)?.takeIf { it.isNotBlank() } ?: source?.string(F.PATH)?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            pauses[threadId] = current.copy(sourceName = name, line = frame.int(F.LINE))
            infoChanged()
        }
    }

    private fun brokerClientName(): String? =
        client?.brokerClientName ?: transportClientName?.let { DapClientInfo.truncateUtf8(it, C.MAX_CLIENT_NAME_BYTES) }

    fun start() = connection.start(this)

    override fun onMessage(message: DapIncoming) {
        synchronized(lock) {
            when (message) {
                is DapIncoming.Request -> onRequest(message)
                is DapIncoming.BadRequest -> {
                    connection.send(DapOut.error(message.seq, message.command, DapTexts.invalidRequest(message.reason)))
                }
                is DapIncoming.Invalid -> {
                    connection.send(DapOut.output(DapOut.CATEGORY_IMPORTANT, DapTexts.notDap(message.reason)))
                    sendTerminatedIfReady()
                    endAfterFlush()
                }
                is DapIncoming.Response -> onResponse(message)
            }
        }
    }

    private fun onRequest(request: DapIncoming.Request) {
        when (state) {
            State.AWAITING_INITIALIZE -> when (request.command) {
                DapCommands.INITIALIZE -> initialize(request)
                DapCommands.DISCONNECT -> disconnect(request)
                else -> connection.send(DapOut.error(request, DapTexts.NOT_INITIALIZED))
            }
            State.PAIRING -> when (request.command) {
                DapCommands.DISCONNECT -> {
                    pendingStart = null
                    owner.onPairingAbandoned(this)
                    disconnect(request)
                }
                else -> connection.send(DapOut.error(request, DapTexts.PAIRING_PENDING))
            }
            State.READY -> when (request.command) {
                DapCommands.INITIALIZE -> connection.send(DapOut.error(request, DapTexts.ALREADY_INITIALIZED))
                DapCommands.DISCONNECT -> disconnect(request)
                else -> {
                    if (!authorized && !authorize(request)) return
                    val broker = channel
                    if (broker != null && support.serves(request.command, broker.info)) serve(request, broker) else unhandled(request)
                }
            }
            State.ENDING -> when (request.command) {
                DapCommands.DISCONNECT -> disconnect(request)
                else -> connection.send(DapOut.error(request, DapTexts.SESSION_ENDING))
            }
            State.CLOSED -> Unit
        }
    }

    /**
     * The client's answer to a reverse request (roadmap P3.8); answers to nothing this session asked are ignored.
     * Called under [lock].
     * zh-CN: 客户端对反向请求的应答 (路线图 P3.8); 本会话没有发出过的请求的应答被忽略. 在 [lock] 内调用.
     */
    private fun onResponse(response: DapIncoming.Response) {
        val name = childRequests.remove(response.requestSeq) ?: return
        if (response.success) {
            Log.i(TAG, "Session $id: the client starts a child session")
        } else {
            Log.i(TAG, "Session $id: the client did not start a child session")
            if (state == State.READY) notice(DapTexts.childSessionNotStarted(name, response.message))
        }
    }

    /**
     * Roadmap P3.8: true while this session, authorized for [address] and the client [clientIdentity], waits for a child
     * session to connect; such a connection is not asked on the phone again. Reads only volatile fields, so the endpoint
     * may call it while it holds another session's lock.
     * zh-CN: 路线图 P3.8: 本会话已为 [address] 与客户端 [clientIdentity] 授权, 且正在等待子会话连接时为 true; 这样的连接不必再在手机上
     * 确认. 只读 volatile 字段, 所以端点可以在持有另一个会话的锁时调用.
     */
    fun invitesChild(address: String, clientIdentity: String): Boolean {
        if (!authorized || admission.address != address || monotonicMillis() >= childInvitesUntil) return false
        val info = client ?: return false
        return DapServerEndpoint.clientIdentity(info) == clientIdentity
    }

    private fun childSupport(broker: BrokerChannel): ChildSessionSupport = when {
        client?.supportsStartDebuggingRequest != true -> ChildSessionSupport.CLIENT_LACKS_START_DEBUGGING
        !support.hasFeature(C.FEATURE_CHILD_SESSIONS, broker.info) -> ChildSessionSupport.HOST_LACKS_CHILD_SESSIONS
        else -> ChildSessionSupport.AVAILABLE
    }

    private fun initialize(request: DapIncoming.Request) {
        val broker = channel?.takeIf { it.isAlive }
        if (broker == null) {
            connection.send(DapOut.error(request, DapTexts.HOST_UNAVAILABLE))
            endAfterFlush()
            return
        }
        val info = DapClientInfo.from(request.arguments)
        client = info
        positions = DapPositions.of(info)
        // A LAN or token session is answered like any other; it is let in at its `launch` / `attach` (decision T144: the
        // pairing key, like the token, can only travel in their arguments). zh-CN: 局域网与令牌会话照常应答; 在其 `launch` /
        // `attach` 时放行 (决策 T144: 配对密钥与令牌一样, 只能放在这两个请求的参数里).
        state = State.READY
        infoChanged()
        connection.send(DapOut.response(request, DapCapabilities.build(broker.info, support)))
        Log.i(TAG, "Session $id initialized (client ${info.clientId ?: "unknown"})")
    }

    /**
     * Lets an initialized session in at its first request (roadmap P3.5, decision T144). Called under [lock].
     * zh-CN: 在已初始化会话的第一个请求时放行它 (路线图 P3.5, 决策 T144). 在 [lock] 内调用.
     */
    private fun authorize(request: DapIncoming.Request): Boolean = when (admission) {
        is DapAdmission.Token -> authorizeByToken(request)
        is DapAdmission.Lan -> authorizeLan(request)
        DapAdmission.Trusted -> true
    }

    /**
     * Decision T144: a LAN client is let in at its `launch` / `attach`, by the `pairingKey` of a paired record, as the
     * child session of an allowed client, or by the phone; any other request before that gets `pairing_required`.
     * Called under [lock].
     * zh-CN: 决策 T144: 局域网客户端在其 `launch` / `attach` 时放行: 凭已配对记录的 `pairingKey`, 作为已允许客户端的子会话, 或经手机确认;
     * 此前的其他请求答 `pairing_required`. 在 [lock] 内调用.
     */
    private fun authorizeLan(request: DapIncoming.Request): Boolean {
        if (request.command != DapCommands.LAUNCH && request.command != DapCommands.ATTACH) {
            connection.send(DapOut.error(request, DapTexts.PAIRING_REQUIRED))
            return false
        }
        val info = client ?: DapClientInfo.from(JsonObject(emptyMap()))
        val gate = owner.onLanStart(this, info, request.arguments.string(DapAdmission.PAIRING_KEY_ARGUMENT))
        if (gate.keyRejected) forgetPairingKey(DapTexts.PAIRING_KEY_UNKNOWN_NOTICE)
        return when (gate.decision) {
            PairingGate.Decision.PROCEED -> {
                authorized = true
                pairedRecordId = gate.recordId
                true
            }
            PairingGate.Decision.WAIT -> {
                state = State.PAIRING
                infoChanged()
                pendingStart = request
                notice(DapTexts.PAIRING_WAIT_NOTICE)
                Log.i(TAG, "Session $id waits for the confirmation on the phone")
                false
            }
            PairingGate.Decision.REFUSE -> {
                connection.send(DapOut.error(request, DapTexts.PAIRING_REFUSED))
                endAfterFlush()
                false
            }
        }
    }

    /**
     * Roadmap P3.5, decision T144: the phone answered for a [State.PAIRING] session. An allowed client's held `launch` /
     * `attach` is served; with "allow and remember" ([pairing] not null) the client first gets its pairing key in the
     * `autojs6.pairingKey` event, and a client that does not save it itself (no `savesPairingKey: true`) also as an
     * `important` line to copy. A refused client gets `pairing_refused`, then the connection closes.
     * zh-CN: 路线图 P3.5, 决策 T144: 手机对 [State.PAIRING] 会话作出了回答. 被允许的客户端被挂起的 `launch` / `attach` 得到处理; "允许并记住"
     * ([pairing] 不为 null) 时客户端先在 `autojs6.pairingKey` 事件里收到配对密钥, 不自行保存密钥的客户端 (没有 `savesPairingKey: true`)
     * 还会收到一行可抄写的 `important` 输出. 被拒绝的客户端收到 `pairing_refused`, 然后连接关闭.
     */
    fun pairingResolved(allowed: Boolean, pairing: NewPairing? = null) = synchronized(lock) {
        val request = pendingStart ?: return@synchronized
        if (state != State.PAIRING) return@synchronized
        pendingStart = null
        val broker = channel?.takeIf { it.isAlive }
        when {
            !allowed -> {
                connection.send(DapOut.error(request, DapTexts.PAIRING_REFUSED))
                endAfterFlush()
            }
            broker == null -> {
                connection.send(DapOut.error(request, DapTexts.HOST_UNAVAILABLE))
                endAfterFlush()
            }
            else -> {
                state = State.READY
                infoChanged()
                authorized = true
                pairing?.let {
                    pairedRecordId = it.record.id
                    deliverPairingKey(it.key, request.arguments.boolean(DapAdmission.SAVES_PAIRING_KEY_ARGUMENT) == true)
                }
                if (support.serves(request.command, broker.info)) serve(request, broker) else unhandled(request)
            }
        }
    }

    /** Decision T144. Called under [lock]. zh-CN: 决策 T144. 在 [lock] 内调用. */
    private fun deliverPairingKey(key: String, clientSavesIt: Boolean) {
        connection.send(DapOut.event(EVENT_PAIRING_KEY, buildJsonObject {
            put(PAIRING_KEY_ACTION, PAIRING_KEY_STORE)
            put(PAIRING_KEY_KEY, key)
            put(PAIRING_KEY_ARGUMENT_NAME, DapAdmission.PAIRING_KEY_ARGUMENT)
            put(PAIRING_KEY_DEVICE_NAME, deviceName)
        }))
        if (!clientSavesIt) notice(DapTexts.pairingKeyToCopy(key))
        Log.i(TAG, "Session $id: the pairing key went to the client")
    }

    /**
     * Decision T144: tells the client to drop the pairing key it keeps for this phone, with [text] for the user.
     * Called under [lock].
     * zh-CN: 决策 T144: 告诉客户端删掉它为这台手机保存的配对密钥, 并附上给用户的 [text]. 在 [lock] 内调用.
     */
    private fun forgetPairingKey(text: String) {
        connection.send(DapOut.event(EVENT_PAIRING_KEY, buildJsonObject { put(PAIRING_KEY_ACTION, PAIRING_KEY_FORGET) }))
        notice(text)
    }

    /**
     * Roadmap P3.5, token mode: only `launch` / `attach` carrying the right `token` lets the session in; any other request
     * is refused, a wrong or missing token closes the connection. Called under [lock].
     * zh-CN: 路线图 P3.5, 令牌模式: 只有带正确 `token` 的 `launch` / `attach` 能放行会话; 其他请求被拒绝, 令牌错误或缺失时关闭连接.
     * 在 [lock] 内调用.
     */
    private fun authorizeByToken(request: DapIncoming.Request): Boolean {
        if (admission !is DapAdmission.Token) return true
        if (request.command != DapCommands.LAUNCH && request.command != DapCommands.ATTACH) {
            connection.send(DapOut.error(request, DapTexts.TOKEN_REQUIRED))
            return false
        }
        if (owner.checkToken(this, request.arguments.string(DapAdmission.TOKEN_ARGUMENT))) {
            authorized = true
            return true
        }
        Log.i(TAG, "Session $id: the pairing token was missing or wrong; closing")
        connection.send(DapOut.error(request, DapTexts.TOKEN_REJECTED))
        endAfterFlush()
        return false
    }

    /**
     * A request this build does not map: `not_supported_yet` for a command of a later roadmap stage,
     * `unsupported_request` for anything else, including commands the host broker cannot serve.
     * zh-CN: 本构建不映射的请求: 后续路线图阶段的命令回复 `not_supported_yet`, 其余 (包括宿主代理无法提供的命令) 回复 `unsupported_request`.
     */
    private fun unhandled(request: DapIncoming.Request) {
        val error = when (request.command) {
            !in DapCommands.ALL -> DapTexts.UNSUPPORTED_REQUEST
            !in support.requests -> DapTexts.NOT_SUPPORTED_YET
            else -> DapTexts.UNSUPPORTED_REQUEST
        }
        connection.send(DapOut.error(request, error))
    }

    // Requests (roadmap P3.3). Called under [lock]. zh-CN: 请求 (路线图 P3.3). 在 [lock] 内调用.

    private fun serve(request: DapIncoming.Request, broker: BrokerChannel) {
        val arguments = request.arguments
        when (request.command) {
            DapCommands.LAUNCH, DapCommands.ATTACH -> startDebuggee(request, broker)
            DapCommands.CONFIGURATION_DONE -> configurationDone(request, broker)
            DapCommands.SET_BREAKPOINTS -> forward(request, C.METHOD_BREAKPOINTS_SET, DapMapping.setBreakpointsArguments(arguments, positions, paths)) {
                DapMapping.breakpointsBody(it, positions, paths)
            }
            DapCommands.SET_EXCEPTION_BREAKPOINTS -> {
                forward(request, C.METHOD_EXCEPTIONS_SET_FILTERS, Result.success(DapMapping.exceptionFiltersArguments(arguments, broker.info))) { null }
            }
            DapCommands.BREAKPOINT_LOCATIONS -> {
                forward(request, C.METHOD_BREAKPOINTS_LOCATIONS, DapMapping.breakpointLocationsArguments(arguments, positions, paths)) {
                    DapMapping.breakpointLocationsBody(it, positions)
                }
            }
            DapCommands.THREADS -> threads(request)
            DapCommands.STACK_TRACE -> forward(request, C.METHOD_STACK_FRAMES, DapMapping.stackTraceArguments(arguments)) {
                DapMapping.stackTraceBody(it, positions, paths)
            }
            DapCommands.SCOPES -> forward(request, C.METHOD_STACK_SCOPES, DapMapping.scopesArguments(arguments)) { DapMapping.scopesBody(it) }
            DapCommands.VARIABLES -> variables(request)
            DapCommands.EVALUATE -> {
                val context = DapMapping.evaluateContext(arguments.string("context"), broker.info)
                if (context == null) {
                    connection.send(DapOut.error(request, DapTexts.HOVER_REFUSED))
                } else {
                    forward(request, C.METHOD_EVALUATE, DapMapping.evaluateArguments(arguments, context)) { DapMapping.evaluateBody(it, client) }
                }
            }
            DapCommands.SET_VARIABLE -> forward(request, C.METHOD_VARIABLES_SET, DapMapping.setVariableArguments(arguments)) {
                DapMapping.setVariableBody(it, client)
            }
            DapCommands.COMPLETIONS -> forward(request, C.METHOD_COMPLETIONS, DapMapping.completionsArguments(arguments, positions)) {
                DapMapping.completionsBody(it, positions)
            }
            DapCommands.CONTINUE -> resume(request, C.METHOD_THREAD_CONTINUE)
            DapCommands.NEXT -> resume(request, C.METHOD_THREAD_NEXT)
            DapCommands.STEP_IN -> resume(request, C.METHOD_THREAD_STEP_IN)
            DapCommands.STEP_OUT -> resume(request, C.METHOD_THREAD_STEP_OUT)
            DapCommands.PAUSE -> forward(request, C.METHOD_THREAD_PAUSE, DapMapping.threadArguments(request.command, arguments)) { null }
            DapCommands.EXCEPTION_INFO -> forward(request, C.METHOD_EXCEPTION_INFO, DapMapping.threadArguments(request.command, arguments)) {
                DapMapping.exceptionInfoBody(it)
            }
            DapCommands.SOURCE -> forward(request, C.METHOD_SOURCES_CONTENT, DapMapping.sourceArguments(arguments, paths)) { DapMapping.sourceBody(it) }
            DapCommands.LOADED_SOURCES -> forward(request, C.METHOD_SOURCES_LIST, Result.success(DapCodec.EMPTY)) { DapMapping.loadedSourcesBody(it, paths) }
            DapCommands.DATA_BREAKPOINT_INFO -> {
                val local = DapMapping.dataBreakpointInfoLocal(arguments)
                if (local != null) {
                    connection.send(DapOut.response(request, local))
                } else {
                    forward(request, C.METHOD_BREAKPOINTS_DATA_INFO, DapMapping.dataBreakpointInfoArguments(arguments)) {
                        DapMapping.dataBreakpointInfoBody(it)
                    }
                }
            }
            DapCommands.SET_DATA_BREAKPOINTS -> {
                forward(request, C.METHOD_BREAKPOINTS_SET_DATA, DapMapping.setDataBreakpointsArguments(arguments)) { DapMapping.dataBreakpointsBody(it) }
            }
            DapCommands.RESTART -> restart(request, broker)
            DapCommands.TERMINATE -> terminate(request)
            else -> unhandled(request)
        }
    }

    /**
     * Calls [method] and answers [request] with [body] of the result, or with the mapped broker error.
     * zh-CN: 调用 [method], 用结果经 [body] 转换后应答 [request], 失败时应答映射后的代理错误.
     */
    private fun forward(request: DapIncoming.Request, method: String, arguments: Result<JsonObject>, body: (JsonObject) -> JsonObject?) {
        val brokerArguments = arguments.getOrElse { error ->
            connection.send(DapOut.error(request, DapTexts.invalidRequest(error.message ?: "bad arguments")))
            return
        }
        call(method, brokerArguments) { reply ->
            when (reply) {
                is BrokerReply.Ok -> connection.send(DapOut.response(request, body(reply.result)))
                is BrokerReply.Failed -> fail(request, reply)
            }
        }
    }

    /**
     * `continue`, `next`, `stepIn` and `stepOut` of the client (Q232 A): the response says the thread goes on, so the
     * host's `continued` of the call is not sent (T307), and a stop that arrives before the host's answer waits for the
     * response (T308). The `continue` response carries the host's `allThreadsContinued` (the "pause all" mode).
     * zh-CN: 客户端的 `continue`, `next`, `stepIn` 与 `stepOut` (Q232 A): 应答本身表示线程继续, 所以不发该调用对应的宿主 `continued` (T307);
     * 早于宿主应答到达的停下等应答发出后再发 (T308). `continue` 的应答带宿主给出的 `allThreadsContinued` ("全部暂停" 模式).
     */
    private fun resume(request: DapIncoming.Request, method: String) {
        val arguments = DapMapping.threadArguments(request.command, request.arguments).getOrElse { error ->
            connection.send(DapOut.error(request, DapTexts.invalidRequest(error.message ?: "bad arguments")))
            return
        }
        val threadId = arguments.int(F.THREAD_ID) ?: return
        val pending = resumes.begin(threadId, pauseSerial, fromClient = true)
        call(method, arguments) { reply ->
            resumes.answered(pending, reply is BrokerReply.Ok)
            when (reply) {
                is BrokerReply.Ok -> {
                    val body = if (request.command == DapCommands.CONTINUE) DapMapping.continueBody(reply.result) else null
                    connection.send(DapOut.response(request, body))
                    resumePauses(threadId, body?.boolean("allThreadsContinued") == true, pending.pauseSerial)
                }
                is BrokerReply.Failed -> fail(request, reply)
            }
            releaseHeld()
        }
    }

    /**
     * Called under [lock]: sends the events that waited for an answer (T308) once they may go, in their order.
     * zh-CN: 在 [lock] 内调用: 等待应答的事件 (T308) 可以放行时按原顺序发出.
     */
    private fun releaseHeld(now: Long = monotonicMillis()) {
        for (event in resumes.release(now)) {
            if (state != State.READY) return
            dispatch(event)
        }
    }

    /**
     * One broker call for this session; [onReply] runs under [lock] unless the session is closed.
     * zh-CN: 本会话的一次代理调用; [onReply] 在 [lock] 内执行, 会话已关闭时不执行.
     */
    private fun call(method: String, arguments: JsonObject, onReply: (BrokerReply) -> Unit) {
        val broker = channel
        if (broker == null) {
            onReply(BrokerReply.Failed(BrokerChannel.LOCAL_HOST_UNAVAILABLE, "AutoJs6 is not connected"))
            return
        }
        broker.call(id, method, arguments, brokerClientName()) { reply ->
            synchronized(lock) {
                if (state != State.CLOSED) onReply(reply)
            }
        }
    }

    private fun fail(request: DapIncoming.Request, failure: BrokerReply.Failed) {
        connection.send(DapOut.error(request, DapMapping.brokerError(request.command, failure)))
    }

    private fun startDebuggee(request: DapIncoming.Request, broker: BrokerChannel) {
        if (debuggee != null) {
            connection.send(DapOut.error(request, DapTexts.invalidRequest(DapTexts.ALREADY_STARTED)))
            return
        }
        val launch = request.command == DapCommands.LAUNCH
        val children = childSupport(broker)
        val plan = when (val start = if (launch) DapMapping.launch(request.arguments, broker.info, primaryStorage, children) else DapMapping.attach(request.arguments, broker.info, primaryStorage, children)) {
            is DebugStart.Refused -> {
                connection.send(DapOut.error(request, start.error))
                return
            }
            is DebugStart.Plan -> start
        }
        val started = Debuggee(launch, plan)
        debuggee = started
        startTarget(request.command, plan) { error ->
            if (error != null) {
                // The client may try again with other arguments. zh-CN: 客户端可以换参数重试.
                debuggee = null
                connection.send(DapOut.error(request, error))
                return@startTarget
            }
            connection.send(DapOut.response(request))
            plan.childFallback?.let { notice(DapTexts.childSessionsFallback(it)) }
            announceNode()
            // Breakpoints and filters go to the held target from now on (DAP: configuration after `initialized`).
            // zh-CN: 从此时起断点与过滤器作用于被挂起的目标 (DAP: `initialized` 之后进行配置).
            connection.send(DapOut.event(EVENT_INITIALIZED))
            if (!announced) {
                announced = true
                owner.onSessionEvent(C.EVENT_SESSION_STARTED, DapTexts.sessionStarted(launch), brokerClientName(), mainTarget)
            }
            if (configured) releaseTarget { }
        }
    }

    /**
     * Calls `target.launch` or `target.attach`; [done] gets null once the main target exists, or the error to answer.
     * A disconnect that arrived meanwhile is finished here.
     * zh-CN: 调用 `target.launch` 或 `target.attach`; 主目标建立后 [done] 收到 null, 否则收到要回复的错误. 期间到达的 disconnect 在此完成.
     */
    private fun startTarget(command: String, plan: DebugStart.Plan, done: (DapError?) -> Unit) {
        starting = true
        call(plan.method, plan.arguments) { reply ->
            starting = false
            val disconnect = pendingDisconnect
            when (reply) {
                is BrokerReply.Failed -> {
                    if (disconnect != null) finishDisconnect(disconnect) else done(DapMapping.brokerError(command, reply))
                }
                is BrokerReply.Ok -> {
                    val targetId = reply.result.obj(F.TARGET)?.string(F.TARGET_ID)
                    val protocol = reply.result.string(F.PROTOCOL)
                    if (protocol != null && protocol != C.PROTOCOL_DAP) {
                        // A Node.js target (roadmap P3.7) answers over CDP: its Inspector is reached through the relay.
                        // zh-CN: Node.js 目标 (路线图 P3.7) 走 CDP: 经中继连接它的 Inspector.
                        val error = openNodeRoute(protocol, reply.result)
                        if (error != null) {
                            // The adapter cannot hand the target to a debugger, so it is stopped again.
                            // zh-CN: 适配器无法把目标交给调试器, 所以再把它停掉.
                            call(C.METHOD_TARGET_TERMINATE, targetArguments(targetId)) { }
                            if (disconnect != null) finishDisconnect(disconnect) else done(error)
                            return@call
                        }
                    }
                    hasTarget = true
                    mainTarget = targetId
                    terminatedSent = false
                    reply.result.obj(F.TARGET).let { target ->
                        targetName = target?.string(F.NAME)?.takeIf { it.isNotBlank() }
                        targetEngine = target?.string(F.ENGINE) ?: protocol?.let { C.ENGINE_NODE }
                    }
                    pauses.clear()
                    infoChanged()
                    if (disconnect != null) {
                        nodeAnnouncement = null
                        detachForDisconnect(disconnect)
                    } else {
                        done(null)
                    }
                }
            }
        }
    }

    /**
     * Called under [lock]: opens the relay route of a CDP target (roadmap P3.7); returns the error to answer when the
     * target cannot be reached through the relay.
     * zh-CN: 在 [lock] 内调用: 为 CDP 目标打开中继路由 (路线图 P3.7); 目标无法经中继到达时返回要回复的错误.
     */
    private fun openNodeRoute(protocol: String, result: JsonObject): DapError? {
        if (protocol != C.PROTOCOL_CDP) return DapTexts.launchFailed(DapTexts.unknownProtocol(protocol))
        val relay = relay ?: return DapTexts.launchFailed(DapTexts.relayUnavailable())
        val inspector = NodeInspector.from(result).getOrElse { return DapTexts.launchFailed(DapTexts.badInspector(it.message.orEmpty())) }
        val route = try {
            relay.open(inspector) { _, _ -> frontendAttached(inspector.targetId) }
        } catch (_: IllegalStateException) {
            return DapTexts.launchFailed(DapTexts.relayUnavailable())
        }
        nodeRoutes.put(inspector.targetId, route)?.close()
        nodeAnnouncement = inspector
        return null
    }

    /**
     * Called under [lock] after the launch or restart response: the custom event `autojs6.nodeInspector` tells the client
     * where to attach a CDP debugger (`docs/dev/dap-server.md`), and an important output tells the person.
     * zh-CN: 在 launch 或 restart 应答之后于 [lock] 内调用: 自定义事件 `autojs6.nodeInspector` 告诉客户端到哪里附加 CDP 调试器
     * (`docs/dev/dap-server.md`), 一条重要输出告诉使用者.
     */
    private fun announceNode() {
        val inspector = nodeAnnouncement ?: return
        nodeAnnouncement = null
        val port = relay?.port ?: return
        connection.send(DapOut.event(EVENT_NODE_INSPECTOR, DapMapping.nodeInspectorBody(inspector, port)))
        notice(DapTexts.nodeWaiting(port, inspector.waitForFrontendTimeoutMs))
    }

    /** A CDP debugger attached through the relay; called on a relay thread. zh-CN: CDP 调试器经中继附加; 在中继线程上调用. */
    private fun frontendAttached(targetId: String) = synchronized(lock) {
        if (state == State.READY && nodeRoutes.containsKey(targetId)) {
            connection.send(DapOut.output(DapOut.CATEGORY_CONSOLE, DapTexts.FRONTEND_ATTACHED))
        }
    }

    /** Called under [lock]. zh-CN: 在 [lock] 内调用. */
    private fun closeNodeRoutes() {
        nodeAnnouncement = null
        if (nodeRoutes.isEmpty()) return
        val open = nodeRoutes.values.toList()
        nodeRoutes.clear()
        for (route in open) route.close()
    }

    /**
     * `target.configurationDone`: the held target starts. [done] runs with the broker's answer.
     * zh-CN: `target.configurationDone`: 被挂起的目标开始执行. [done] 收到代理的应答.
     */
    private fun releaseTarget(done: (BrokerReply) -> Unit) {
        val broker = channel
        if (broker == null || !broker.info.supports(C.METHOD_TARGET_CONFIGURATION_DONE)) {
            done(BrokerReply.Ok(DapCodec.EMPTY))
            return
        }
        call(C.METHOD_TARGET_CONFIGURATION_DONE, DapCodec.EMPTY, done)
    }

    private fun configurationDone(request: DapIncoming.Request, broker: BrokerChannel) {
        configured = true
        // Before launch or attach answered, the start releases the target itself. zh-CN: launch 或 attach 应答之前, 由启动流程自己放行目标.
        if (!hasTarget || !broker.info.supports(C.METHOD_TARGET_CONFIGURATION_DONE)) {
            connection.send(DapOut.response(request))
            return
        }
        releaseTarget { reply ->
            when (reply) {
                is BrokerReply.Ok -> connection.send(DapOut.response(request))
                is BrokerReply.Failed -> fail(request, reply)
            }
        }
    }

    private fun threads(request: DapIncoming.Request) {
        if (!hasTarget && !starting) {
            connection.send(DapOut.response(request, DapMapping.NO_THREADS))
            return
        }
        call(C.METHOD_THREADS_LIST, DapCodec.EMPTY) { reply ->
            when (reply) {
                is BrokerReply.Ok -> connection.send(DapOut.response(request, DapMapping.threadsBody(reply.result)))
                // A target that just exited has no threads. zh-CN: 刚退出的目标没有线程.
                is BrokerReply.Failed -> when (reply.code) {
                    C.DEBUG_ERROR_DETACHED, C.DEBUG_ERROR_NO_SUCH_TARGET -> connection.send(DapOut.response(request, DapMapping.NO_THREADS))
                    else -> fail(request, reply)
                }
            }
        }
    }

    /**
     * `variables`: one broker page per [C.MAX_VARIABLES_PAGE] entries; without `count` up to
     * [DapMapping.MAX_ALL_VARIABLES] entries, since clients page only indexed children.
     * zh-CN: `variables`: 每 [C.MAX_VARIABLES_PAGE] 项一个代理分页; 不带 `count` 时最多 [DapMapping.MAX_ALL_VARIABLES] 项, 因为客户端只对带索引的子项分页.
     */
    private fun variables(request: DapIncoming.Request) {
        val arguments = request.arguments
        val reference = arguments.int("variablesReference")
        if (reference == null) {
            connection.send(DapOut.error(request, DapTexts.invalidRequest("variables needs a variablesReference")))
            return
        }
        val filter = arguments.string("filter")
        val count = arguments.int("count")?.takeIf { it > 0 }
        val limit = count ?: DapMapping.MAX_ALL_VARIABLES
        val collected = ArrayList<JsonObject>()
        val info = client

        fun page(offset: Int) {
            val size = minOf(C.MAX_VARIABLES_PAGE, limit - collected.size)
            call(C.METHOD_VARIABLES_LIST, DapMapping.variablesPage(reference, filter, offset, size)) { reply ->
                when (reply) {
                    is BrokerReply.Failed -> fail(request, reply)
                    is BrokerReply.Ok -> {
                        val entries = DapMapping.variables(reply.result)
                        for (entry in entries) if (collected.size < limit) collected += DapMapping.variable(entry, info)
                        val full = entries.size >= size
                        if (full && collected.size < limit) {
                            page(offset + entries.size)
                        } else {
                            if (full && count == null) collected += DapMapping.cappedNotice()
                            connection.send(DapOut.response(request, DapMapping.variablesBody(collected)))
                        }
                    }
                }
            }
        }

        page(arguments.int("start")?.coerceAtLeast(0) ?: 0)
    }

    /**
     * `restart`: launch mode ends the target and launches it again, attach mode detaches and attaches again; then the
     * new target is released. Breakpoints and filters stay with the broker session.
     * zh-CN: `restart`: launch 模式结束目标后重新启动, attach 模式分离后重新附加; 然后放行新目标. 断点与过滤器保留在代理会话中.
     */
    private fun restart(request: DapIncoming.Request, broker: BrokerChannel) {
        val current = debuggee
        if (current == null) {
            connection.send(DapOut.error(request, DapTexts.invalidRequest(DapTexts.NOTHING_TO_RESTART)))
            return
        }
        if (starting) {
            connection.send(DapOut.error(request, DapTexts.invalidRequest(DapTexts.STILL_STARTING)))
            return
        }
        val plan = request.arguments.obj("arguments")?.let { arguments ->
            val children = childSupport(broker)
            when (val start = if (current.launch) DapMapping.launch(arguments, broker.info, primaryStorage, children) else DapMapping.attach(arguments, broker.info, primaryStorage, children)) {
                is DebugStart.Refused -> {
                    connection.send(DapOut.error(request, start.error))
                    return
                }
                is DebugStart.Plan -> start
            }
        } ?: current.plan
        val previous = mainTarget
        val hadTarget = hasTarget
        hasTarget = false
        mainTarget = null
        starting = true
        val relaunch = {
            startTarget(DapCommands.RESTART, plan) { error ->
                if (error != null) {
                    connection.send(DapOut.error(request, error))
                    sendTerminated()
                    return@startTarget
                }
                current.plan = plan
                releaseTarget { reply ->
                    when (reply) {
                        is BrokerReply.Ok -> connection.send(DapOut.response(request))
                        is BrokerReply.Failed -> fail(request, reply)
                    }
                    announceNode()
                }
            }
        }
        if (!hadTarget) {
            relaunch()
            return
        }
        val stop = if (current.launch) C.METHOD_TARGET_TERMINATE else C.METHOD_TARGET_DETACH
        previous?.let { nodeRoutes.remove(it)?.close() }
        // A target that already exited answers an error; the restart goes on. zh-CN: 已退出的目标会回复错误; 重启照常进行.
        call(stop, targetArguments(previous)) { relaunch() }
    }

    private fun terminate(request: DapIncoming.Request) {
        if (!hasTarget) {
            connection.send(DapOut.response(request))
            sendTerminated()
            return
        }
        // `targetExited` follows and ends the session (`exited`, `terminated`). zh-CN: 随后到达的 `targetExited` 结束会话 (`exited`, `terminated`).
        forward(request, C.METHOD_TARGET_TERMINATE, Result.success(targetArguments(mainTarget))) { null }
    }

    /**
     * `disconnect`: detaches every target of the session (ending them when `terminateDebuggee` is true, by default for
     * launch), then answers and closes; the broker session is closed when the connection is gone.
     * zh-CN: `disconnect`: 分离本会话的全部目标 (`terminateDebuggee` 为 true 时结束它们, launch 默认如此), 然后应答并关闭; 连接断开后再关闭代理会话.
     */
    private fun disconnect(request: DapIncoming.Request) {
        if (state == State.READY && starting) {
            pendingDisconnect = request
            markEnding()
            return
        }
        if (state == State.READY && hasTarget) {
            markEnding()
            detachForDisconnect(request)
            return
        }
        finishDisconnect(request)
    }

    private fun detachForDisconnect(request: DapIncoming.Request) {
        pendingDisconnect = null
        val broker = channel
        if (broker == null || !broker.info.supports(C.METHOD_TARGET_DETACH)) {
            finishDisconnect(request)
            return
        }
        val terminateDebuggee = request.arguments.boolean("terminateDebuggee") ?: debuggee?.plan?.terminateOnDisconnect ?: false
        call(C.METHOD_TARGET_DETACH, buildJsonObject { put(F.TERMINATE_DEBUGGEE, terminateDebuggee) }) {
            // The client asked to leave; it gets its answer whatever the broker said. zh-CN: 客户端要离开; 无论代理怎样回答都给它应答.
            hasTarget = false
            mainTarget = null
            finishDisconnect(request)
        }
    }

    private fun finishDisconnect(request: DapIncoming.Request) {
        pendingDisconnect = null
        connection.send(DapOut.response(request))
        endAfterFlush()
    }

    private fun targetArguments(targetId: String?): JsonObject =
        if (targetId == null) DapCodec.EMPTY else buildJsonObject { put(F.TARGET_ID, targetId) }

    // Broker events (roadmap P3.3). zh-CN: 代理事件 (路线图 P3.3).

    /**
     * A debug event of this session's broker session.
     * zh-CN: 本会话所属代理会话的调试事件.
     */
    fun onBrokerEvent(event: BrokerEvent) = synchronized(lock) {
        // A Node.js target's relay route ends with the target, whatever the session's state (roadmap P3.7).
        // zh-CN: Node.js 目标的中继路由随目标结束, 无论会话处于什么状态 (路线图 P3.7).
        if (event.type == C.DEBUG_EVENT_TARGET_EXITED) event.targetId?.let { nodeRoutes.remove(it)?.close() }
        if (state != State.READY) return@synchronized
        // T308: a stop that arrives while a continue or step waits for its answer, and what follows it, waits for that answer.
        // zh-CN: T308: 继续或单步还在等应答时到达的停下, 以及其后的事件, 等该应答发出后再发.
        if (resumes.hold(event, event.type == C.DEBUG_EVENT_STOPPED, monotonicMillis())) return@synchronized
        dispatch(event)
    }

    /** Called under [lock] in the READY state. zh-CN: 在 [lock] 内, READY 状态下调用. */
    private fun dispatch(event: BrokerEvent) {
        if (event.droppedCount > 0) notice(DapTexts.droppedEvents(event.droppedCount))
        val body = event.body
        when (event.type) {
            C.DEBUG_EVENT_STOPPED -> {
                connection.send(DapOut.event(EVENT_STOPPED, DapMapping.stoppedBody(body)))
                if (body.boolean(F.UI_THREAD) == true) notice(DapTexts.uiThreadPaused(body.long(F.UI_THREAD_PAUSE_REMAINING_MS)))
                recordStop(body)
            }
            C.DEBUG_EVENT_CONTINUED -> continued(body)
            C.DEBUG_EVENT_THREAD_STARTED, C.DEBUG_EVENT_THREAD_EXITED -> {
                val started = event.type == C.DEBUG_EVENT_THREAD_STARTED
                if (!started) body.int(F.THREAD_ID)?.let(resumes::threadExited)
                if (!started && body.int(F.THREAD_ID)?.let { pauses.remove(it) } != null) infoChanged()
                trackChildThread(event.targetId, started, body)
                DapMapping.threadBody(started, body)?.let { connection.send(DapOut.event(EVENT_THREAD, it)) }
            }
            C.DEBUG_EVENT_OUTPUT -> DapMapping.outputBody(body, positions, paths)?.let { connection.send(DapOut.event(DapOut.EVENT_OUTPUT, it)) }
            C.DEBUG_EVENT_BREAKPOINT_CHANGED -> {
                DapMapping.breakpointEventBody(body, positions, paths)?.let { connection.send(DapOut.event(EVENT_BREAKPOINT, it)) }
            }
            C.DEBUG_EVENT_SOURCE_LOADED -> {
                // Only clients that were offered `loadedSources` get the event. zh-CN: 只有获得 `loadedSources` 能力的客户端收到该事件.
                if (offersLoadedSources()) DapMapping.loadedSourceBody(body, paths)?.let { connection.send(DapOut.event(EVENT_LOADED_SOURCE, it)) }
            }
            C.DEBUG_EVENT_TARGET_EXITED -> targetExited(event)
            C.DEBUG_EVENT_CHILD_TARGET_STARTED -> childTargetStarted(event)
            // Children that join the session announce themselves with thread events. zh-CN: 并入本会话的子脚本以线程事件出现.
            else -> Unit
        }
    }

    /**
     * A host `continued` (Q232 A): the one of a continue or step the client asked for is not sent (T307), the one of a
     * phone continue only when the client has not been told yet (T309); a continue of another cause (the UI thread let go,
     * D9 / Q143 B, or anything that matches no call) goes to the client with its notice, as before. Called under [lock].
     * zh-CN: 宿主的 `continued` (Q232 A): 客户端请求的继续或单步对应的不发 (T307); 手机发起的继续只在还没告诉客户端时发 (T309); 其他原因的继续
     * (UI 线程被放行, D9 / Q143 B, 或任何对不上调用的) 照旧连同提示发给客户端. 在 [lock] 内调用.
     */
    private fun continued(body: JsonObject) {
        val threadId = body.int(F.THREAD_ID)
        val all = body.boolean(F.ALL_THREADS_CONTINUED) != false
        val call = resumes.continued(threadId, body.string(F.REASON))
        if (call == null) {
            connection.send(DapOut.event(EVENT_CONTINUED, DapMapping.continuedBody(body)))
            DapMapping.continueNotice(body.string(F.REASON))?.let(::notice)
            resumePauses(threadId, all, null)
            return
        }
        if (!resumes.swallows(call)) connection.send(DapOut.event(EVENT_CONTINUED, DapMapping.continuedBody(body)))
        resumePauses(threadId, all, call.pauseSerial)
    }

    /**
     * Roadmap P3.8: the broker holds a child for a session of its own; the client is asked to start one that attaches
     * to it by `targetId`. Without an answer the host merges the child into this session after `CHILD_HOLD_TIMEOUT_MS`.
     * Called under [lock].
     * zh-CN: 路线图 P3.8: 代理为独立会话持有一个子脚本; 请客户端启动一个按 `targetId` 附加它的会话. 没有回应时宿主在 `CHILD_HOLD_TIMEOUT_MS`
     * 之后把子脚本并入本会话. 在 [lock] 内调用.
     */
    private fun childTargetStarted(event: BrokerEvent) {
        val plan = debuggee?.plan?.takeIf { it.childSessions } ?: return
        val target = event.body.obj(F.TARGET)
        val targetId = target?.string(F.TARGET_ID) ?: event.targetId ?: return
        val name = target?.string(F.NAME)?.takeIf { it.isNotEmpty() } ?: targetId
        // Before the request goes out: the child may connect before this call returns. zh-CN: 在请求发出之前设置: 子会话可能在本调用返回前连入.
        childInvitesUntil = monotonicMillis() + C.CHILD_HOLD_TIMEOUT_MS
        val arguments = DapMapping.startDebuggingArguments(plan.childConfiguration, targetId, name)
        val seq = connection.sendNumbered(DapOut.request(REQUEST_START_DEBUGGING, arguments)) ?: return
        while (childRequests.size >= MAX_CHILD_REQUESTS) childRequests.remove(childRequests.keys.first())
        childRequests[seq] = name
        Log.i(TAG, "Session $id asks the client for a child session")
    }

    /** Called under [lock]. zh-CN: 在 [lock] 内调用. */
    private fun offersLoadedSources(): Boolean {
        val broker = channel?.info ?: return false
        return support.serves(DapCommands.LOADED_SOURCES, broker) && support.hasFeature(C.FEATURE_LOADED_SOURCES, broker)
    }

    /** Called under [lock]. zh-CN: 在 [lock] 内调用. */
    private fun trackChildThread(targetId: String?, started: Boolean, body: JsonObject) {
        if (targetId == null || targetId == mainTarget) return
        if (started) {
            val threadId = body.obj(F.THREAD)?.int(F.THREAD_ID) ?: return
            childThreads.getOrPut(targetId) { LinkedHashSet() } += threadId
        } else {
            val threadId = body.int(F.THREAD_ID) ?: return
            childThreads[targetId]?.remove(threadId)
        }
    }

    /**
     * The main target ended: its error goes to `stderr`, then `exited` and `terminated`. A child target that joined the
     * session ends without them; its threads get `thread` (`exited`) events (roadmap P3.8).
     * zh-CN: 主目标结束: 它的错误输出到 `stderr`, 然后发 `exited` 与 `terminated`. 并入本会话的子目标结束时不发这些; 它的线程收到 `thread`
     * (`exited`) 事件 (路线图 P3.8).
     */
    private fun targetExited(event: BrokerEvent) {
        event.targetId?.let { childThreads.remove(it) }?.forEach { threadId ->
            DapMapping.threadBody(false, buildJsonObject { put(F.THREAD_ID, threadId) })?.let { connection.send(DapOut.event(EVENT_THREAD, it)) }
        }
        if (!hasTarget) return
        val main = mainTarget
        if (main != null && event.targetId != null && event.targetId != main) return
        hasTarget = false
        mainTarget = null
        pauses.clear()
        infoChanged()
        event.body.string(F.ERROR)?.takeIf { it.isNotEmpty() }?.let {
            connection.send(DapOut.output(C.OUTPUT_CATEGORY_STDERR, it))
        }
        connection.send(DapOut.event(EVENT_EXITED, buildJsonObject { put("exitCode", DapMapping.exitCode(event.body)) }))
        sendTerminated()
    }

    private fun notice(text: String) {
        connection.send(DapOut.output(DapOut.CATEGORY_IMPORTANT, text))
    }

    /** Called under [lock]. zh-CN: 在 [lock] 内调用. */
    private fun sendTerminated() {
        if (terminatedSent) return
        terminatedSent = true
        connection.send(DapOut.terminated())
    }

    /** Called under [lock]. zh-CN: 在 [lock] 内调用. */
    private fun sendTerminatedIfReady() {
        if (state == State.READY) sendTerminated()
    }

    override fun onBroken(error: DapFramingException) {
        synchronized(lock) {
            connection.send(DapOut.output(DapOut.CATEGORY_IMPORTANT, DapTexts.broken(error)))
            sendTerminatedIfReady()
            markEnding()
        }
    }

    override fun onClosed() {
        val ended = synchronized(lock) {
            if (state == State.CLOSED) return
            state = State.CLOSED
            closeNodeRoutes()
            childRequests.clear()
            childInvitesUntil = 0L
            resumes.clear()
            announced
        }
        Log.i(TAG, "Session $id closed")
        if (ended) owner.onSessionEvent(C.EVENT_SESSION_ENDED, DapTexts.SESSION_ENDED, brokerClientName(), null)
        owner.onSessionClosed(this)
    }

    /**
     * The host broker came back; a session still waiting for `initialize` uses it.
     * zh-CN: 宿主代理已恢复; 仍在等待 `initialize` 的会话改用它.
     */
    fun attachChannel(broker: BrokerChannel) = synchronized(lock) {
        if (state == State.AWAITING_INITIALIZE) channel = broker
    }

    /**
     * The host is gone: an initialized session tells the client and sends `terminated`, then waits for its `disconnect`
     * at most [DapServerLimits.terminateGraceMs]; a session before `initialize` refuses the handshake later.
     * zh-CN: 宿主已离开: 已初始化的会话告知客户端并发出 `terminated`, 然后最多等 [DapServerLimits.terminateGraceMs] 让客户端发 `disconnect`;
     * 还没 `initialize` 的会话之后拒绝握手.
     */
    fun hostLost(reason: String) = synchronized(lock) {
        channel = null
        hasTarget = false
        mainTarget = null
        pauses.clear()
        infoChanged()
        childThreads.clear()
        resumes.clear()
        closeNodeRoutes()
        if (state == State.PAIRING) {
            pendingStart?.let { connection.send(DapOut.error(it, DapTexts.HOST_UNAVAILABLE)) }
            pendingStart = null
            endAfterFlush()
            return@synchronized
        }
        if (state != State.READY) return@synchronized
        connection.send(DapOut.output(DapOut.CATEGORY_IMPORTANT, DapTexts.hostLost(reason)))
        sendTerminated()
        state = State.ENDING
        infoChanged()
        endDeadline = monotonicMillis() + limits.terminateGraceMs
    }

    /**
     * The listener stops: tell an initialized client, then flush and close. The scripts keep running (the broker
     * session is closed, which detaches them).
     * zh-CN: 监听停止: 告知已初始化的客户端, 然后发出剩余内容并关闭. 脚本继续运行 (代理会话被关闭, 目标随之分离).
     */
    fun shutdown() = synchronized(lock) {
        closeNodeRoutes()
        if (state == State.READY) {
            connection.send(DapOut.output(DapOut.CATEGORY_IMPORTANT, DapTexts.SERVER_STOPPING))
            sendTerminated()
        }
        endAfterFlush()
    }

    fun forceClose() = connection.close()

    /**
     * Roadmap P3.5, decision T144: the phone revoked the record that let this client in; tell it to forget its pairing
     * key, then flush and close (its scripts keep running).
     * zh-CN: 路线图 P3.5, 决策 T144: 手机撤销了放行该客户端的记录; 告诉它忘掉配对密钥, 然后发出剩余内容并关闭 (脚本继续运行).
     */
    fun revoke() = synchronized(lock) {
        closeNodeRoutes()
        if (state == State.READY) {
            forgetPairingKey(DapTexts.CLIENT_REVOKED_NOTICE)
            sendTerminated()
        }
        endAfterFlush()
    }

    /**
     * Periodic cleanup (roadmap P3.2): a missing `initialize`, an expired [State.ENDING] and a write that stalls.
     * zh-CN: 定期清理 (路线图 P3.2): 迟迟不发 `initialize`, [State.ENDING] 超时, 以及卡住的写入.
     */
    fun sweep(now: Long) {
        synchronized(lock) {
            when (state) {
                State.AWAITING_INITIALIZE -> if (now - openedAt >= limits.handshakeTimeoutMs) {
                    Log.i(TAG, "Session $id sent no initialize request in time")
                    connection.send(DapOut.output(DapOut.CATEGORY_IMPORTANT, DapTexts.handshakeTimeout(limits.handshakeTimeoutMs)))
                    endAfterFlush()
                }
                // Decision T144: a LAN or token session that is not let in by its `launch` / `attach` within the
                // handshake time does not keep a session slot. zh-CN: 决策 T144: 在握手期限内没有经 `launch` / `attach` 放行的
                // 局域网或令牌会话不占用会话槽位.
                State.READY -> {
                    // T308: stops wait for an answer at most DapResumeOrder.HOLD_LIMIT_MS. zh-CN: T308: 停下等应答最多 DapResumeOrder.HOLD_LIMIT_MS.
                    releaseHeld(now)
                    if (!authorized && now - openedAt >= limits.handshakeTimeoutMs) {
                        Log.i(TAG, "Session $id was not let in by launch or attach in time")
                        notice(DapTexts.startTimeout(limits.handshakeTimeoutMs))
                        endAfterFlush()
                    }
                }
                State.ENDING -> if (now >= endDeadline) connection.close()
                // A pairing ends through the endpoint's 90 s deadline. zh-CN: 配对由端点的 90 s 期限结束.
                State.PAIRING, State.CLOSED -> Unit
            }
        }
        val started = connection.writeStartedAt
        if (started != 0L && now - started >= limits.writeStallTimeoutMs) {
            Log.w(TAG, "Session $id: the client has not read for ${limits.writeStallTimeoutMs} ms; closing")
            connection.close()
        }
    }

    /** Called under [lock]. zh-CN: 在 [lock] 内调用. */
    private fun markEnding() {
        if (state == State.CLOSED) return
        if (state != State.ENDING) {
            state = State.ENDING
            infoChanged()
            endDeadline = monotonicMillis() + limits.terminateGraceMs
        }
    }

    /** Called under [lock]. zh-CN: 在 [lock] 内调用. */
    private fun endAfterFlush() {
        markEnding()
        connection.closeAfterFlush()
    }

    private companion object {
        const val TAG = "ProbeDapSession"
        const val EVENT_INITIALIZED = "initialized"
        const val EVENT_STOPPED = "stopped"
        const val EVENT_CONTINUED = "continued"
        const val EVENT_THREAD = "thread"
        const val EVENT_BREAKPOINT = "breakpoint"
        const val EVENT_EXITED = "exited"
        const val EVENT_LOADED_SOURCE = "loadedSource"

        /** Roadmap P3.7, decision T115. zh-CN: 路线图 P3.7, 决策 T115. */
        const val EVENT_NODE_INSPECTOR = "autojs6.nodeInspector"

        /**
         * Decision T144: `{action: "store", key, argument, deviceName}` after "allow and remember", `{action: "forget"}`
         * for an unknown or revoked key.
         * zh-CN: 决策 T144: "允许并记住" 之后为 `{action: "store", key, argument, deviceName}`, 密钥未知或已撤销时为 `{action: "forget"}`.
         */
        const val EVENT_PAIRING_KEY = "autojs6.pairingKey"
        const val PAIRING_KEY_ACTION = "action"
        const val PAIRING_KEY_STORE = "store"
        const val PAIRING_KEY_FORGET = "forget"
        const val PAIRING_KEY_KEY = "key"
        const val PAIRING_KEY_ARGUMENT_NAME = "argument"
        const val PAIRING_KEY_DEVICE_NAME = "deviceName"

        /**
         * Decision T144: the phone as the AutoJs6 development connection names it (`device_name` of its hello).
         * zh-CN: 决策 T144: 与 AutoJs6 开发连接 (其 hello 的 `device_name`) 相同的手机名称.
         */
        val deviceName: String = "${Build.BRAND} ${Build.MODEL}"

        /** Roadmap P3.8: the reverse request for a child session. zh-CN: 路线图 P3.8: 请求子会话的反向请求. */
        const val REQUEST_START_DEBUGGING = "startDebugging"

        /** Unanswered `startDebugging` requests kept for their responses. zh-CN: 为等待应答而保留的未应答 `startDebugging` 请求数. */
        const val MAX_CHILD_REQUESTS = 64

        /**
         * The primary shared storage of this user, which the host's source names use for `/sdcard` (decision T114).
         * zh-CN: 当前用户的主共享存储, 宿主源名用它代替 `/sdcard` (决策 T114).
         */
        val primaryStorage: String by lazy {
            @Suppress("DEPRECATION")
            runCatching { Environment.getExternalStorageDirectory()?.absolutePath }.getOrNull() ?: DapSourcePaths.DEFAULT_PRIMARY_STORAGE
        }
    }

}
