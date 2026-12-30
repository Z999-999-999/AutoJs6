package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import android.os.Bundle
import java.io.Closeable
import java.io.IOException

/**
 * What the listener reports back to the runtime: DAP session counts and adapter events (`IDebugAdapterCallback.onEvent`).
 * Called from transport threads.
 * zh-CN: 监听器回报给运行时的内容: DAP 会话数与适配器事件 (`IDebugAdapterCallback.onEvent`). 从传输线程调用.
 */
internal interface EndpointListener {

    fun onSessionCountChanged(count: Int)

    fun onAdapterEvent(event: Bundle)

    /** Roadmap P3.5: a computer was paired or revoked. zh-CN: 路线图 P3.5: 有电脑完成配对或被撤销. */
    fun onPairedClientsChanged() = Unit

    /**
     * Roadmap P4.1 / P4.3: a session connected, closed, or changed what [DapEndpoint.sessionSnapshots] shows of it.
     * zh-CN: 路线图 P4.1 / P4.3: 有会话连接, 关闭, 或其在 [DapEndpoint.sessionSnapshots] 中的内容变了.
     */
    fun onSessionsChanged() = Unit

}

/**
 * The sockets of one running listener configuration: the DAP port and, from roadmap P3.7, the Node.js Inspector relay
 * port (0 until then). [close] ends every DAP session and frees the ports.
 * zh-CN: 一份运行中的监听配置所持有的套接字: DAP 端口, 以及路线图 P3.7 起的 Node.js Inspector 中继端口 (此前为 0). [close] 结束全部
 * DAP 会话并释放端口.
 */
internal interface DapEndpoint : Closeable {

    val dapPort: Int

    val relayPort: Int

    val activeSessionCount: Int

    /**
     * Switches the endpoint to a new broker of the host (the host opened the server again after it died).
     * zh-CN: 把端点切换到宿主的新代理 (宿主死亡后再次打开服务).
     */
    fun attachHost(host: HostBroker)

    /**
     * The host died: every DAP session ends with an `important` output line and `terminated`, the sockets stay open
     * and new connections are told the host is unavailable (debug adapter protocol v1, "Lifecycle").
     * zh-CN: 宿主已死亡: 每个 DAP 会话以一行 `important` 输出与 `terminated` 结束, 套接字保持打开, 新连接会被告知宿主不可用
     * (调试适配器协议 v1, "Lifecycle").
     */
    fun detachHost(reason: String)

    /**
     * A tunnel frame of a development connection (roadmap P3.6) that [peer], the host session that sent it, forwarded;
     * called on the runtime's lifecycle thread in arrival order. Frames the endpoint sends back go to the same [peer].
     * zh-CN: [peer] (发来该帧的宿主会话) 转发的开发连接隧道帧 (路线图 P3.6); 在运行时的生命周期线程上按到达顺序调用. 端点回发的帧也交给同一个
     * [peer].
     */
    fun onTunnelFrame(frame: TunnelFrame, peer: TunnelPeer)

    /**
     * Roadmap P3.5: the phone's answer to the pairing request [requestId] (null: no answer in time); an unknown or
     * finished request is ignored.
     * zh-CN: 路线图 P3.5: 手机对配对请求 [requestId] 的回答 (null 表示未及时回答); 未知或已结束的请求被忽略.
     */
    fun answerPairing(requestId: Int, answer: PairingAnswer?) = Unit

    /**
     * Roadmap P3.5: [record] was revoked; its sessions end and it has to be confirmed again.
     * zh-CN: 路线图 P3.5: [record] 已被撤销; 它的会话结束, 之后需要重新确认.
     */
    fun revokeClient(record: PairedClient) = Unit

    /**
     * Roadmap P4.1 / P4.3 (decision T145): the open DAP sessions as the plugin's screens show them.
     * zh-CN: 路线图 P4.1 / P4.3 (决策 T145): 插件界面所显示的打开的 DAP 会话.
     */
    fun sessionSnapshots(): List<SessionSnapshot> = emptyList()

    /**
     * Q160 A (decision T174): the pairing request the phone is asked now (null when none), so the plugin's home page can
     * show it with the three answers when the notification does not reach the user.
     * zh-CN: Q160 A (决策 T174): 手机当前被询问的配对请求 (没有时为 null), 使通知没有送达时插件首页也能显示它与三个回答.
     */
    fun pendingPairing(): PairingRequest? = null

    /**
     * Roadmap P4.3 (decision T149): continues the paused thread [threadId] of session [sessionId] (the notification's
     * "Continue"); unknown sessions and threads are ignored.
     * zh-CN: 路线图 P4.3 (决策 T149): 继续会话 [sessionId] 中暂停的线程 [threadId] (通知的 "继续"); 未知的会话与线程忽略.
     */
    fun continueThread(sessionId: Int, threadId: Int) = Unit

}

/**
 * One parsed tunnel frame (debug adapter protocol v1, "Tunnel frames"); [kind] may be a value this build does not know.
 * zh-CN: 解析后的一个隧道帧 (调试适配器协议 v1, "Tunnel frames"); [kind] 可能是本构建不认识的值.
 */
internal data class TunnelFrame(
    val tunnelId: Long,
    val kind: String,
    val payload: String? = null,
    val more: Boolean = false,
    val clientName: String? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    /**
     * Q137 A (T179): the address of the development connection's other end, `open` frames of a host that knows it.
     * zh-CN: Q137 A (T179): 开发连接对端的地址, 只在知道它的宿主发来的 `open` 帧里.
     */
    val peerAddress: String? = null,
)

/**
 * Where the tunnel frames of the plugin go: the host session that opened the tunnel (`IDebugAdapterCallback.onTunnelFrame`).
 * zh-CN: 插件隧道帧的去处: 打开该隧道的宿主会话 (`IDebugAdapterCallback.onTunnelFrame`).
 */
internal interface TunnelPeer {

    /** False once the host session closed or the host died. zh-CN: 宿主会话关闭或宿主死亡后为 false. */
    val isAlive: Boolean

    fun postTunnelFrame(frame: Bundle): TunnelDelivery

}

internal enum class TunnelDelivery {

    DELIVERED,

    /**
     * The host is alive but the oneway binder buffer is full; the frame was not delivered and may be sent again.
     * zh-CN: 宿主还活着, 但 oneway binder 缓冲区已满; 该帧未送达, 可以重发.
     */
    BUSY,

    /** The host session is gone. zh-CN: 宿主会话已不存在. */
    GONE,

}

/**
 * Opens a [DapEndpoint] for a valid configuration; throws the bind failure.
 * zh-CN: 为有效配置打开 [DapEndpoint]; 抛出绑定失败.
 */
internal fun interface DapEndpointFactory {

    @Throws(IOException::class)
    fun open(config: ServerConfig, host: HostBroker?, listener: EndpointListener): DapEndpoint

}
