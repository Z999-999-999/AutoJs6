package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import kotlinx.serialization.json.JsonObject
import java.io.Closeable

/**
 * The transport under one DAP session: a TCP connection ([DapConnection], roadmap P3.2) or a development connection
 * tunnel ([DapTunnelLink], roadmap P3.6). [DapSession] only sees this interface, so both transports share the session
 * implementation.
 * zh-CN: 一个 DAP 会话之下的传输: TCP 连接 ([DapConnection], 路线图 P3.2) 或开发连接隧道 ([DapTunnelLink], 路线图 P3.6).
 * [DapSession] 只看到这个接口, 所以两种传输共用会话实现.
 */
internal interface DapLink : Closeable {

    /**
     * Receives what the client sends. [onMessage] and [onBroken] run on the link's reader thread, [onClosed] once on the
     * thread that closed the link.
     * zh-CN: 接收客户端发来的内容. [onMessage] 与 [onBroken] 在链路的读线程上执行, [onClosed] 在关闭链路的线程上执行一次.
     */
    interface Handler {

        fun onMessage(message: DapIncoming)

        /**
         * The client broke the base protocol; the link flushes what the handler sends now, then closes.
         * zh-CN: 客户端违反基础协议; 链路发出处理器此刻发送的内容后关闭.
         */
        fun onBroken(error: DapFramingException)

        fun onClosed()

    }

    /** For logs. zh-CN: 用于日志. */
    val label: String

    val isOpen: Boolean

    /**
     * When the current write started (monotonic ms), 0 when the link is not inside a write; a write that lasts too long
     * closes the session (roadmap P3.2).
     * zh-CN: 当前这次写入开始的时间 (单调毫秒), 不在写入中时为 0; 写入持续过久会关闭会话 (路线图 P3.2).
     */
    val writeStartedAt: Long

    fun start(handler: Handler)

    /**
     * Numbers and queues [message]; false when the link no longer sends (closing, closed, or the backlog is full, which
     * closes it).
     * zh-CN: 为 [message] 编号并排队; 链路不再发送时 (正在关闭, 已关闭, 或积压已满并因此关闭) 返回 false.
     */
    fun send(message: JsonObject): Boolean = sendNumbered(message) != null

    /**
     * Like [send], but returns the `seq` given to [message] (a reverse request finds its response by it, roadmap P3.8),
     * or null when the link no longer sends.
     * zh-CN: 与 [send] 相同, 但返回分配给 [message] 的 `seq` (反向请求凭它找到应答, 路线图 P3.8); 链路不再发送时返回 null.
     */
    fun sendNumbered(message: JsonObject): Long?

    /**
     * Sends what is queued, then ends the link.
     * zh-CN: 发出已排队的内容, 然后结束链路.
     */
    fun closeAfterFlush()

}
