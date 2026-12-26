package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import android.util.Log
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.ConnectionHandler
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.DapEndpoint
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.DapEndpointFactory
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.EndpointListener
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.HostBroker
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.LoopbackListener
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.PairedClient
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.PairingAnswer
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.PairingRequest
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.PairingSupport
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.ServerBundles
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.ServerConfig
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.SessionSnapshot
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.TunnelFrame
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.TunnelPeer
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract
import java.io.IOException
import java.net.Socket
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Limits and timeouts of the DAP transport (roadmap P3.2, T23); `docs/dev/dap-server.md` lists them. Tests shrink them.
 * zh-CN: DAP 传输的上限与超时 (路线图 P3.2, T23); 见 `docs/dev/dap-server.md`. 测试会把它们调小.
 */
internal data class DapServerLimits(
    val maxMessageBytes: Int = DapWire.MAX_MESSAGE_BYTES,
    val maxSessions: Int = DebugAdapterContract.MAX_SESSIONS,
    val handshakeTimeoutMs: Long = 30_000L,
    val writeStallTimeoutMs: Long = 30_000L,
    val outboundBacklogBytes: Long = 24L * 1024 * 1024,
    val terminateGraceMs: Long = 10_000L,
    val rejectReadTimeoutMs: Int = 5_000,
    val rejectMaxMessageBytes: Int = 64 * 1024,
    val maxRejectedConnections: Int = 4,
    val sweepIntervalMs: Long = 1_000L,
    val lingerMs: Long = 2_000L,
    val relay: RelayLimits = RelayLimits(),
)

/**
 * The DAP endpoint of roadmap P3.2: one DAP session per TCP connection on 127.0.0.1, at most
 * min([DapServerLimits.maxSessions], broker `maxSessions`) at once. A connection beyond the limit is answered
 * `too_many_sessions` on its first request and closed; it never disturbs the running sessions.
 * zh-CN: 路线图 P3.2 的 DAP 端点: 127.0.0.1 上每个 TCP 连接一个 DAP 会话, 同时最多 min([DapServerLimits.maxSessions], 代理
 * `maxSessions`) 个. 超出上限的连接在第一个请求上收到 `too_many_sessions` 后关闭, 不影响正在运行的会话.
 */
internal class DapServerEndpoint private constructor(
    config: ServerConfig,
    host: HostBroker?,
    private val listener: EndpointListener,
    private val limits: DapServerLimits,
    private val support: AdapterSupport,
    /**
     * Roadmap P3.5: the paired store, the phone prompt and the failure limiter; null (tests of earlier stages) refuses
     * every LAN client and every token.
     * zh-CN: 路线图 P3.5: 配对存储, 手机提示与失败限速; 为 null 时 (早期阶段的测试) 拒绝所有局域网客户端与令牌.
     */
    private val pairing: PairingSupport? = null,
) : DapEndpoint, DapSession.Owner {

    /** Roadmap P3.5: every TCP connection needs the token. zh-CN: 路线图 P3.5: 每个 TCP 连接都需要令牌. */
    private val tokenMode = config.tokenMode

    /** Guarded by [lock]: the one LAN client waiting for the phone (roadmap P3.5). zh-CN: 受 [lock] 保护: 唯一一个等待手机确认的局域网客户端 (路线图 P3.5). */
    private var pendingPairing: PendingPairing? = null

    private class PendingPairing(val request: PairingRequest, val session: DapSession, val clientId: String, val timeout: java.util.concurrent.ScheduledFuture<*>)

    private val lock = Any()

    private val notifyLock = Any()

    /** Guarded by [lock]. zh-CN: 受 [lock] 保护. */
    private val sessions = LinkedHashMap<Int, DapSession>()

    /** Guarded by [lock]: connections answered `too_many_sessions`. zh-CN: 受 [lock] 保护: 收到 `too_many_sessions` 的连接. */
    private val rejected = HashSet<DapConnection>()

    /**
     * Guarded by [lock]: open development connection tunnels by tunnel id (roadmap P3.6); their sessions are also in
     * [sessions] and count toward the same limit.
     * zh-CN: 受 [lock] 保护: 按隧道 id 记录的已打开开发连接隧道 (路线图 P3.6); 它们的会话也在 [sessions] 里, 计入同一个上限.
     */
    private val tunnels = HashMap<Long, TunnelEntry>()

    private class TunnelEntry(val link: DapTunnelLink, val session: DapSession)

    /** Guarded by [lock]: the broker channel of the attached host. zh-CN: 受 [lock] 保护: 已连接宿主的代理通道. */
    private var channel: BrokerChannel? = null

    /** Guarded by [lock]. zh-CN: 受 [lock] 保护. */
    private var closed = false

    private val sweeper = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "probe-dap-sweep").apply { isDaemon = true }
    }

    private val loopback: LoopbackListener

    /**
     * The Node.js Inspector relay (roadmap P3.7); null when this build level has no Node.js launch or the relay port could
     * not be bound, in which case Rhino debugging still works.
     * zh-CN: Node.js Inspector 中继 (路线图 P3.7); 本构建等级不含 Node.js 启动, 或中继端口未能绑定时为 null, 此时 Rhino 调试照常可用.
     */
    private val relay: NodeInspectorRelay?

    init {
        channel = host?.let(::openChannel)
        sweeper.scheduleWithFixedDelay(::sweep, limits.sweepIntervalMs, limits.sweepIntervalMs, TimeUnit.MILLISECONDS)
        loopback = try {
            LoopbackListener.open(config.dapPort, ConnectionHandler(::accept), "probe-dap-accept-${config.dapPort}", LoopbackListener.bindAddress(config.bindScope))
        } catch (error: IOException) {
            sweeper.shutdownNow()
            channel?.close()
            throw error
        }
        relay = if (DebugAdapterContract.FEATURE_NODE_LAUNCH in support.features) openRelay(config.relayPort, config.bindScope) else null
    }

    private fun openRelay(port: Int, scope: String): NodeInspectorRelay? = try {
        NodeInspectorRelay.open(port, limits.relay, LoopbackListener.bindAddress(scope), ::relayAdmits)
    } catch (error: IOException) {
        val reason = LoopbackListener.failureCode(error)
        Log.w(TAG, "The Node.js Inspector relay cannot listen on port $port ($reason)")
        // The runtime delivers adapter events after the start, so the warning reaches the host.
        // zh-CN: 运行时在启动之后才投递适配器事件, 所以这条警告能到达宿主.
        onSessionEvent(DebugAdapterContract.EVENT_WARNING, DapTexts.relayBindFailed(port, reason), null, null)
        null
    }

    override val dapPort: Int get() = loopback.port

    /** Roadmap P3.7: 0 while the relay is not listening. zh-CN: 路线图 P3.7: 中继未监听时为 0. */
    override val relayPort: Int get() = relay?.port ?: 0

    override val activeSessionCount: Int get() = synchronized(lock) { sessions.size }

    /**
     * The session limit: T23 and the broker's announcement, whichever is lower.
     * zh-CN: 会话上限: T23 与代理声明中较小的一个.
     */
    val sessionLimit: Int get() = synchronized(lock) { limitLocked() }

    private fun limitLocked(): Int = minOf(limits.maxSessions, channel?.info?.maxSessions ?: limits.maxSessions).coerceAtLeast(1)

    private fun accept(socket: Socket) {
        runCatching {
            socket.tcpNoDelay = true
            socket.keepAlive = true
        }
        val admission = DapAdmission.of(peerOf(socket.inetAddress), tokenMode)
        // Roadmap P3.5: an address blocked after failures is closed before anything is read.
        // zh-CN: 路线图 P3.5: 因失败被封锁的地址在读取任何内容之前关闭.
        val blockedMs = admission.address?.let { pairing?.limiter?.blockedForMs(it) } ?: 0L
        if (blockedMs > 0L) {
            Log.i(TAG, "Refused a DAP connection: the address is blocked for $blockedMs ms after failed attempts")
            runCatching { socket.close() }
            return
        }
        var session: DapSession? = null
        var refused: DapConnection? = null
        synchronized(lock) {
            when {
                closed -> Unit
                sessions.size < limitLocked() -> {
                    val id = nextSessionId.getAndIncrement()
                    val connection = DapConnection(socket, limits.maxMessageBytes, limits.outboundBacklogBytes, limits.lingerMs, "s$id")
                    session = admitLocked(id, connection, null, admission)
                }
                rejected.size < limits.maxRejectedConnections -> {
                    refused = DapConnection(socket, limits.rejectMaxMessageBytes, REJECT_BACKLOG_BYTES, limits.lingerMs, "rejected")
                        .also { rejected += it }
                }
            }
        }
        session?.let {
            Log.i(TAG, "Session ${it.id} connected")
            notifyCount()
            it.start()
            return
        }
        refused?.let {
            Log.i(TAG, "Refused a DAP connection: the session limit is reached")
            runCatching { socket.soTimeout = limits.rejectReadTimeoutMs }
            it.start(RejectingHandler(it))
            return
        }
        runCatching { socket.close() }
    }

    /**
     * Answers the first message of a connection beyond the session limit with `too_many_sessions`, then closes it.
     * zh-CN: 对超出会话上限的连接, 用 `too_many_sessions` 应答它的第一条消息后关闭.
     */
    /** Called under [lock]. zh-CN: 在 [lock] 内调用. */
    private fun admitLocked(
        id: Int,
        link: DapLink,
        transportClientName: String?,
        admission: DapAdmission = DapAdmission.Trusted,
        tunnelPeerAddress: String? = null,
    ): DapSession =
        DapSession(id, link, channel, support, limits, this, transportClientName, relay, admission, tunnelPeerAddress).also { sessions[id] = it }

    /**
     * A development connection tunnel frame (roadmap P3.6): `open` starts a session on a [DapTunnelLink] under the same
     * limit as TCP connections (a tunnel over the limit is closed with `too_many_sessions`), `message` parts go to the
     * tunnel's link, `close` ends it without an answer. A `message` for a tunnel that is not open is answered with a
     * `close` frame.
     * zh-CN: 开发连接隧道帧 (路线图 P3.6): `open` 在 [DapTunnelLink] 上开启会话, 与 TCP 连接共用上限 (超出上限的隧道以 `too_many_sessions`
     * 关闭), `message` 分片交给该隧道的链路, `close` 结束隧道且不回帧. 发给未打开隧道的 `message` 以 `close` 帧回应.
     */
    override fun onTunnelFrame(frame: TunnelFrame, peer: TunnelPeer) {
        when (frame.kind) {
            DebugAdapterContract.TUNNEL_FRAME_OPEN -> openTunnel(frame, peer)
            DebugAdapterContract.TUNNEL_FRAME_MESSAGE -> {
                val link = synchronized(lock) { tunnels[frame.tunnelId]?.link }?.takeIf { it.peer === peer }
                if (link == null) {
                    peer.postTunnelFrame(ServerBundles.tunnelClose(frame.tunnelId, DebugAdapterContract.ERROR_INTERNAL, DapTexts.TUNNEL_NOT_OPEN))
                    return
                }
                link.deliver(frame.payload.orEmpty(), frame.more)
            }
            DebugAdapterContract.TUNNEL_FRAME_CLOSE -> {
                synchronized(lock) { tunnels[frame.tunnelId]?.link }?.takeIf { it.peer === peer }?.remoteClosed()
            }
            else -> Log.w(TAG, "Ignored a tunnel frame of an unknown kind")
        }
    }

    private fun openTunnel(frame: TunnelFrame, peer: TunnelPeer) {
        // A reused id replaces the old tunnel, which the host can no longer address. zh-CN: 重复的 id 取代旧隧道, 宿主已无法再寻址旧隧道.
        synchronized(lock) { tunnels[frame.tunnelId]?.link }?.remoteClosed()
        var session: DapSession? = null
        var refusal: Pair<String, String>? = null
        synchronized(lock) {
            when {
                closed -> refusal = DebugAdapterContract.ERROR_INTERNAL to DapTexts.SERVER_STOPPING
                sessions.size < limitLocked() -> {
                    val id = nextSessionId.getAndIncrement()
                    val link = DapTunnelLink(frame.tunnelId, peer, limits.maxMessageBytes, limits.outboundBacklogBytes, "t${frame.tunnelId}-s$id")
                    val peerAddress = DapAdmission.tunnelPeerAddress(frame.peerAddress)
                    session = admitLocked(id, link, frame.clientName, tunnelPeerAddress = peerAddress).also { tunnels[frame.tunnelId] = TunnelEntry(link, it) }
                }
                else -> refusal = DebugAdapterContract.DEBUG_ERROR_TOO_MANY_SESSIONS to DapTexts.TOO_MANY_SESSIONS.text
            }
        }
        refusal?.let { (code, text) ->
            Log.i(TAG, "Refused a development connection tunnel ($code)")
            peer.postTunnelFrame(ServerBundles.tunnelClose(frame.tunnelId, code, text))
            return
        }
        session?.let {
            Log.i(TAG, "Session ${it.id} opened on a development connection tunnel")
            notifyCount()
            it.start()
        }
    }

    private inner class RejectingHandler(private val connection: DapConnection) : DapLink.Handler {

        override fun onMessage(message: DapIncoming) {
            when (message) {
                is DapIncoming.Request -> connection.send(DapOut.error(message, DapTexts.TOO_MANY_SESSIONS))
                is DapIncoming.BadRequest -> connection.send(DapOut.error(message.seq, message.command, DapTexts.TOO_MANY_SESSIONS))
                is DapIncoming.Invalid, is DapIncoming.Response -> Unit
            }
            connection.closeAfterFlush()
        }

        override fun onBroken(error: DapFramingException) = Unit

        override fun onClosed() {
            synchronized(lock) { rejected -= connection }
        }

    }

    override fun onSessionClosed(session: DapSession) {
        val (removed, broker) = synchronized(lock) {
            tunnels.values.removeAll { it.session === session }
            (sessions.remove(session.id) != null) to channel
        }
        // A client that leaves while the phone asks takes the question away. zh-CN: 手机提问期间离开的客户端撤下该问题.
        abandonPairing(session)
        // `session.close` detaches the session's targets (they keep running) and frees the broker slot.
        // zh-CN: `session.close` 分离该会话的目标 (目标继续运行) 并释放代理槽位.
        broker?.closeSession(session.id)
        if (removed) notifyCount()
    }

    override fun onSessionEvent(type: String, text: String, clientName: String?, targetId: String?) {
        try {
            listener.onAdapterEvent(ServerBundles.adapterEvent(type, text, clientName, targetId))
        } catch (error: RuntimeException) {
            Log.w(TAG, "The adapter event listener failed (${error.javaClass.simpleName})")
        }
    }

    // Pairing and tokens (roadmap P3.5). zh-CN: 配对与令牌 (路线图 P3.5).

    /**
     * Decision T144 (Q122 B): a LAN client's first `launch` / `attach`. A pairing key of a paired record lets it in from
     * any address; an unknown key counts as a failure and tells the client to forget it. Without a valid key, the child
     * session of an allowed client (roadmap P3.8, Q123) is let in, otherwise the phone is asked.
     * zh-CN: 决策 T144 (Q122 B): 局域网客户端的第一个 `launch` / `attach`. 已配对记录的配对密钥在任何地址都能放行; 未知密钥计一次失败, 并让
     * 客户端忘掉它. 没有有效密钥时, 已允许客户端的子会话 (路线图 P3.8, Q123) 放行, 否则询问手机.
     */
    override fun onLanStart(session: DapSession, client: DapClientInfo, pairingKey: String?): DapSession.PairingGate {
        val refuse = DapSession.PairingGate(DapSession.PairingGate.Decision.REFUSE)
        val support = pairing ?: return refuse
        val address = session.admission.address ?: return refuse
        var keyRejected = false
        if (pairingKey != null) {
            val record = support.store.findByKey(pairingKey)
            if (record != null) {
                support.store.touch(record.id, address)
                support.limiter.success(address)
                Log.i(TAG, "Session ${session.id}: a paired computer connected from the LAN with its pairing key")
                return DapSession.PairingGate(DapSession.PairingGate.Decision.PROCEED, record.id)
            }
            keyRejected = true
            Log.i(TAG, "Session ${session.id}: the pairing key was not recognized")
            failed(address)
            if (support.limiter.blockedForMs(address) > 0L) {
                return DapSession.PairingGate(DapSession.PairingGate.Decision.REFUSE, keyRejected = true)
            }
        }
        val clientId = clientIdentity(client)
        // Roadmap P3.8: the child session that a session of this computer and client asked for is not confirmed again;
        // it belongs to the same record as its parent. The other sessions only read volatile fields here (lock order:
        // session, then endpoint).
        // zh-CN: 路线图 P3.8: 同一电脑与客户端的会话请求的子会话不再确认; 它与父会话属于同一条记录. 这里对其他会话只读 volatile 字段
        // (锁顺序: 先会话, 后端点).
        snapshot().firstOrNull { it !== session && it.invitesChild(address, clientId) }?.let { parent ->
            Log.i(TAG, "Session ${session.id}: a child session of an allowed computer connected from the LAN")
            return DapSession.PairingGate(DapSession.PairingGate.Decision.PROCEED, parent.pairedRecordId, keyRejected)
        }
        val name = client.brokerClientName ?: clientId
        val request = synchronized(lock) {
            if (closed || pendingPairing != null) {
                Log.i(TAG, "Session ${session.id}: refused, another computer waits for the phone")
                return DapSession.PairingGate(DapSession.PairingGate.Decision.REFUSE, keyRejected = keyRejected)
            }
            val request = PairingRequest(nextPairingId.getAndIncrement(), name, address, System.currentTimeMillis() + support.confirmTimeoutMs)
            val timeout = sweeper.schedule({ answerPairing(request.id, null) }, support.confirmTimeoutMs, TimeUnit.MILLISECONDS)
            pendingPairing = PendingPairing(request, session, clientId, timeout)
            request
        }
        support.prompter.show(request)
        pairingChanged()
        onSessionEvent(DebugAdapterContract.EVENT_PAIRING_REQUESTED, DapTexts.pairingRequested(name, address), name, null)
        return DapSession.PairingGate(DapSession.PairingGate.Decision.WAIT, keyRejected = keyRejected)
    }

    override fun onPairingAbandoned(session: DapSession) = abandonPairing(session)

    // Takes the phone's question of [session] away, if it is the one the phone shows; no failure is counted.
    // zh-CN: 若手机正在显示 [session] 的问题则撤下它; 不计失败.
    private fun abandonPairing(session: DapSession) {
        val abandoned = synchronized(lock) { pendingPairing?.takeIf { it.session === session }?.also { pendingPairing = null } } ?: return
        abandoned.timeout.cancel(false)
        pairing?.prompter?.dismiss(abandoned.request.id)
        pairingChanged()
        Log.i(TAG, "Session ${session.id}: the client left while the phone asked")
    }

    override fun pendingPairing(): PairingRequest? = synchronized(lock) { pendingPairing?.request }

    // Q160 A (decision T174): the home page shows the pending request, so its snapshot follows every change.
    // zh-CN: Q160 A (决策 T174): 首页显示待确认的请求, 所以快照随每次变化更新.
    private fun pairingChanged() {
        try {
            listener.onSessionsChanged()
        } catch (error: RuntimeException) {
            Log.w(TAG, "The session listener failed (${error.javaClass.simpleName})")
        }
    }

    override fun answerPairing(requestId: Int, answer: PairingAnswer?) {
        val support = pairing ?: return
        val entry = synchronized(lock) { pendingPairing?.takeIf { it.request.id == requestId }?.also { pendingPairing = null } } ?: return
        entry.timeout.cancel(false)
        support.prompter.dismiss(requestId)
        pairingChanged()
        val request = entry.request
        when (answer) {
            PairingAnswer.ALLOW_AND_REMEMBER -> {
                val created = support.store.pair(request.address, entry.clientId, request.clientName)
                support.limiter.success(request.address)
                Log.i(TAG, "Session ${entry.session.id}: the phone allowed and remembered the computer")
                listener.onPairedClientsChanged()
                onSessionEvent(DebugAdapterContract.EVENT_CLIENT_PAIRED, DapTexts.clientPaired(request.clientName, request.address), request.clientName, null)
                entry.session.pairingResolved(true, created)
            }
            PairingAnswer.ALLOW_ONCE -> {
                support.limiter.success(request.address)
                Log.i(TAG, "Session ${entry.session.id}: the phone allowed the computer once")
                entry.session.pairingResolved(true)
            }
            PairingAnswer.DENY, null -> {
                Log.i(TAG, "Session ${entry.session.id}: the phone ${if (answer == null) "did not answer in time" else "refused the computer"}")
                failed(request.address)
                entry.session.pairingResolved(false)
            }
        }
    }

    override fun checkToken(session: DapSession, token: String?): Boolean {
        val support = pairing ?: return false
        val address = session.admission.address ?: return false
        if (support.store.matchesToken(token)) {
            support.limiter.success(address)
            return true
        }
        failed(address)
        return false
    }

    // Counts a failure of [address]; the start of a block is reported once (a rate-limited warning).
    // zh-CN: 计入 [address] 的一次失败; 封锁开始时报告一次 (限频的警告).
    private fun failed(address: String) {
        val block = pairing?.limiter?.failure(address) ?: 0L
        if (block > 0L) {
            Log.w(TAG, "An address is blocked for $block ms after repeated failed attempts")
            onSessionEvent(DebugAdapterContract.EVENT_WARNING, DapTexts.addressBlocked(address, block), null, null)
        }
    }

    /**
     * Decision T144: ends every session the record let in (by its key, by "allow and remember", or as their child
     * sessions); each is told to forget the key.
     * zh-CN: 决策 T144: 结束该记录放行的每个会话 (凭密钥, 经 "允许并记住", 或作为它们的子会话); 每个会话都被告知忘掉密钥.
     */
    override fun revokeClient(record: PairedClient) {
        for (session in snapshot()) if (session.pairedRecordId == record.id) session.revoke()
        listener.onPairedClientsChanged()
        onSessionEvent(DebugAdapterContract.EVENT_CLIENT_REVOKED, DapTexts.clientRevoked(record.displayName, record.address), record.clientName, null)
    }

    /**
     * Roadmap P3.5: the relay lets in 127.0.0.1 while the token mode is off, otherwise only an address with a DAP session
     * that was paired, confirmed or showed the token. Q137 A (T179): while the token mode is off it also lets in the
     * computer of an open development connection tunnel session, at the address the host saw for that connection (the
     * address is not a credential, so the token mode keeps asking for the token).
     * zh-CN: 路线图 P3.5: 令牌模式关闭时中继放行 127.0.0.1, 否则只放行拥有已配对, 已确认或已出示令牌的 DAP 会话的地址. Q137 A (T179): 令牌模式
     * 关闭时还放行开发连接隧道会话 (未关闭) 的电脑, 按宿主为该连接看到的地址 (地址不是凭据, 所以令牌模式仍要求令牌).
     */
    private fun relayAdmits(peer: java.net.InetAddress): Boolean {
        val seen = peerOf(peer)
        if (!tokenMode && seen.isLoopbackAddress) return true
        val address = DapAdmission.addressText(seen)
        if ((pairing?.limiter?.blockedForMs(address) ?: 0L) > 0L) return false
        return snapshot().any { it.authorizedAddress == address || (!tokenMode && it.tunnelAddress == address) }
    }

    /** Decision T144: the address a peer counts as (tests may alias it). zh-CN: 决策 T144: 对端被视为的地址 (测试可设别名). */
    private fun peerOf(peer: java.net.InetAddress): java.net.InetAddress = pairing?.peerAddress?.invoke(peer) ?: peer

    private fun openChannel(host: HostBroker): BrokerChannel? {
        val opened = BrokerChannel(host, ::onBrokerEvent)
        return if (opened.start()) opened else null
    }

    /**
     * Hands a broker event to the DAP session that controls its target; events of uncontrolled targets are dropped
     * (roadmap P3.8 announces attachable child targets).
     * zh-CN: 把代理事件交给控制其目标的 DAP 会话; 无人控制的目标的事件丢弃 (路线图 P3.8 会提示可附加的子目标).
     */
    private fun onBrokerEvent(event: BrokerEvent) {
        val sessionId = event.sessionId ?: return
        val session = synchronized(lock) { sessions[sessionId] } ?: return
        session.onBrokerEvent(event)
    }

    /**
     * Reading the count and handing it over happen under one lock, so the listener sees the counts in the order they
     * were read and the last one is never stale (an accept and a close on two threads could otherwise swap them).
     * zh-CN: 读取计数与交给监听器在同一把锁内完成, 监听器按读取顺序收到计数, 最后一个不会过时 (否则两个线程上的接入与关闭可能颠倒).
     */
    private fun notifyCount() {
        synchronized(notifyLock) {
            try {
                listener.onSessionCountChanged(activeSessionCount)
                listener.onSessionsChanged()
            } catch (error: RuntimeException) {
                Log.w(TAG, "The session count listener failed (${error.javaClass.simpleName})")
            }
        }
    }

    override fun onSessionInfoChanged(session: DapSession) {
        try {
            listener.onSessionsChanged()
        } catch (error: RuntimeException) {
            Log.w(TAG, "The session listener failed (${error.javaClass.simpleName})")
        }
    }

    /**
     * Roadmap P4.1 / P4.3 (decision T145): the open sessions in the order they connected.
     * zh-CN: 路线图 P4.1 / P4.3 (决策 T145): 按连接顺序排列的打开的会话.
     */
    override fun sessionSnapshots(): List<SessionSnapshot> = snapshot().map { it.snapshot() }

    /** Roadmap P4.3 (decision T149). zh-CN: 路线图 P4.3 (决策 T149). */
    override fun continueThread(sessionId: Int, threadId: Int) {
        synchronized(lock) { sessions[sessionId] }?.continueThread(threadId)
    }

    private fun snapshot(): List<DapSession> = synchronized(lock) { sessions.values.toList() }

    private fun tunnelSnapshot(): List<DapTunnelLink> = synchronized(lock) { tunnels.values.map { it.link } }

    /**
     * Tunnels whose host session closed or died end without a frame: nobody could receive it.
     * zh-CN: 宿主会话已关闭或已死亡的隧道直接结束, 不发帧: 已没有接收方.
     */
    private fun dropOrphanTunnels() {
        for (link in tunnelSnapshot()) if (!link.peer.isAlive) link.remoteClosed()
    }

    private fun sweep() {
        try {
            val now = monotonicMillis()
            dropOrphanTunnels()
            for (session in snapshot()) session.sweep(now)
        } catch (error: RuntimeException) {
            Log.w(TAG, "The DAP session sweep failed (${error.javaClass.simpleName})")
        }
    }

    override fun attachHost(host: HostBroker) {
        val opened = openChannel(host)
        val previous = synchronized(lock) {
            if (closed) {
                opened?.close()
                return
            }
            channel.also { channel = opened }
        }
        previous?.close()
        dropOrphanTunnels()
        if (opened != null) for (session in snapshot()) session.attachChannel(opened)
    }

    override fun detachHost(reason: String) {
        val previous = synchronized(lock) { channel.also { channel = null } }
        previous?.close()
        val tunnelLinks = tunnelSnapshot()
        for (session in snapshot()) session.hostLost(reason)
        // A tunnel lives inside the host's development connection, so it ends with the host instead of waiting for the
        // client's disconnect. zh-CN: 隧道存在于宿主的开发连接之中, 随宿主结束, 不等客户端的 disconnect.
        for (link in tunnelLinks) {
            link.fail(reason, DapTexts.hostLost(reason))
            link.closeAfterFlush()
        }
    }

    /**
     * Stops accepting, tells every initialized client and closes every connection, at the latest
     * [DapServerLimits.lingerMs] plus one sweep interval later.
     * zh-CN: 停止接受连接, 告知每个已初始化的客户端并关闭每个连接, 最迟在 [DapServerLimits.lingerMs] 加一个巡检间隔之后.
     */
    override fun close() {
        val (refusedConnections, broker) = synchronized(lock) {
            if (closed) return
            closed = true
            rejected.toList() to channel
        }
        loopback.close()
        val abandoned = synchronized(lock) { pendingPairing.also { pendingPairing = null } }
        abandoned?.let {
            it.timeout.cancel(false)
            pairing?.prompter?.dismiss(it.request.id)
        }
        val running = snapshot()
        for (session in running) session.shutdown()
        relay?.close()
        for (connection in refusedConnections) connection.close()
        // Every broker session is closed (the scripts keep running); the channel closes once the broker answered.
        // zh-CN: 关闭全部代理会话 (脚本继续运行); 代理全部应答后通道关闭.
        broker?.finish()
        sweeper.schedule({
            for (session in running) session.forceClose()
            broker?.close()
        }, limits.lingerMs + limits.sweepIntervalMs, TimeUnit.MILLISECONDS)
        // Delayed one-shot tasks still run after shutdown; the periodic sweep stops.
        // zh-CN: 关闭后延迟的一次性任务仍会执行; 周期巡检停止.
        sweeper.shutdown()
    }

    companion object {

        private const val TAG = "ProbeDapServer"

        private const val REJECT_BACKLOG_BYTES = 64L * 1024

        /**
         * Session ids are unique in the process, so a broker session of a stopped listener never meets a new one.
         * zh-CN: 会话 id 在进程内唯一, 已停止的监听留下的代理会话不会与新会话撞号.
         */
        private val nextSessionId = AtomicInteger(1)

        private val nextPairingId = AtomicInteger(1)

        /**
         * The client identity of a LAN client: the DAP `clientID`, else the client name. Since decision T144 it only tells
         * the child session of a client allowed once apart (Q123) and labels a new record; records match by key.
         * zh-CN: 局域网客户端的客户端身份: DAP `clientID`, 没有时为客户端名称. 自决策 T144 起只用于认出仅本次允许的客户端的子会话 (Q123)
         * 与标注新记录; 记录按密钥匹配.
         */
        fun clientIdentity(client: DapClientInfo): String = client.clientId ?: client.clientName ?: UNKNOWN_CLIENT

        private const val UNKNOWN_CLIENT = "unknown"

        fun factory(limits: DapServerLimits = DapServerLimits(), support: AdapterSupport = AdapterSupport.CURRENT, pairing: PairingSupport? = null) =
            DapEndpointFactory { config, host, listener -> DapServerEndpoint(config, host, listener, limits, support, pairing) }

        val FACTORY: DapEndpointFactory = factory()

    }

}
