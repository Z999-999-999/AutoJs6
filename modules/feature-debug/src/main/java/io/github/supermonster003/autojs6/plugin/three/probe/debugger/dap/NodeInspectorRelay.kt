package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import android.util.Log
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.ConnectionHandler
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.LoopbackListener
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import org.autojs.plugin.debug.adapter.api.DebugAdapterFields as F

/**
 * Limits and timeouts of the Node.js Inspector relay (roadmap P3.7, decision T115); `docs/dev/dap-server.md` lists them.
 * Tests shrink them.
 * zh-CN: Node.js Inspector 中继的上限与超时 (路线图 P3.7, 决策 T115); 见 `docs/dev/dap-server.md`. 测试会把它们调小.
 */
internal data class RelayLimits(
    /** The HTTP request or response head, up to the blank line. zh-CN: HTTP 请求或响应头, 直到空行为止. */
    val maxHeadBytes: Int = 16 * 1024,
    val headTimeoutMs: Int = 10_000,
    val connectTimeoutMs: Int = 5_000,
    /**
     * WebSocket frames up to this size are read whole and written with one write (Q68 = A); larger ones stream through.
     * zh-CN: 不超过此大小的 WebSocket 帧整帧读入后一次写出 (Q68 = A); 更大的帧边读边转发.
     */
    val maxBufferedFrameBytes: Int = 4 * 1024 * 1024,
    /**
     * Text frames of the inspector up to this size are checked for execution context events (Q69 = A).
     * zh-CN: 不超过此大小的 Inspector 文本帧会检查执行上下文事件 (Q69 = A).
     */
    val maxWatchedFrameBytes: Int = 64 * 1024,
    /** Open relay connections at once; more are closed at once. zh-CN: 同时打开的中继连接数; 超出的连接立即关闭. */
    val maxConnections: Int = 16,
)

/**
 * The device-local Inspector of one Node.js target, as `target.launch` reported it (debug adapter protocol v1,
 * "Node.js Debug Launch").
 * zh-CN: 一个 Node.js 目标在设备本机上的 Inspector, 来自 `target.launch` 的应答 (调试适配器协议 v1, "Node.js Debug Launch").
 */
internal data class NodeInspector(
    val targetId: String,
    val name: String?,
    val executionId: String?,
    val host: String,
    val port: Int,
    val entryUrl: String?,
    val remoteRoot: String?,
    val waitForFrontendTimeoutMs: Long?,
    val waitTimeoutAction: String?,
) {

    companion object {

        /**
         * Reads the `target.launch` result of a CDP target. The Inspector must listen on a loopback address of the device,
         * since the relay never connects anywhere else.
         * zh-CN: 读取 CDP 目标的 `target.launch` 结果. Inspector 必须监听设备的回环地址, 因为中继不会连接其他地址.
         */
        fun from(result: JsonObject): Result<NodeInspector> {
            val target = result.obj(F.TARGET)
            val targetId = target?.string(F.TARGET_ID)?.takeIf { it.isNotEmpty() } ?: return failure("no targetId")
            val node = result.obj(F.NODE) ?: return failure("no node object")
            val host = node.string(F.INSPECTOR_HOST)?.takeIf { it.isNotEmpty() } ?: return failure("no inspectorHost")
            if (!isLoopback(host)) return failure("inspectorHost is not a loopback address")
            val port = node.int(F.INSPECTOR_PORT)?.takeIf { it in 1..MAX_PORT } ?: return failure("no valid inspectorPort")
            return Result.success(
                NodeInspector(
                    targetId = targetId,
                    name = target.string(F.NAME),
                    executionId = node.string(F.EXECUTION_ID) ?: (node[F.EXECUTION_ID] as? JsonPrimitive)?.content,
                    host = host,
                    port = port,
                    entryUrl = node.string(F.INSPECTOR_ENTRY_URL),
                    remoteRoot = node.string(F.INSPECTOR_REMOTE_ROOT),
                    waitForFrontendTimeoutMs = node.long(F.INSPECTOR_WAIT_FOR_FRONTEND_TIMEOUT_MS),
                    waitTimeoutAction = node.string(F.INSPECTOR_WAIT_TIMEOUT_ACTION),
                ),
            )
        }

        /**
         * 127.0.0.0/8, `::1` (with or without brackets) and `localhost`.
         * zh-CN: 127.0.0.0/8, `::1` (带不带方括号均可) 与 `localhost`.
         */
        fun isLoopback(host: String): Boolean {
            val bare = host.removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)
            if (bare == "localhost" || bare == "::1" || bare == "0:0:0:0:0:0:0:1") return true
            val parts = bare.split('.')
            if (parts.size != 4) return false
            if (parts.any { part -> part.isEmpty() || part.length > 3 || part.any { !it.isDigit() } || part.toInt() > 255 }) return false
            return parts[0].toInt() == 127
        }

        private fun failure(reason: String): Result<NodeInspector> = Result.failure(IllegalArgumentException(reason))

        private const val MAX_PORT = 65535

    }

}

/**
 * One HTTP request or response head (start line and headers, without the blank line's bytes counted twice).
 * zh-CN: 一个 HTTP 请求或响应头 (起始行与头字段).
 */
internal class HttpHead(val bytes: ByteArray) {

    val startLine: String

    private val headers: List<Pair<String, String>>

    init {
        val lines = String(bytes, Charsets.ISO_8859_1).split("\r\n")
        startLine = lines.firstOrNull().orEmpty()
        headers = lines.drop(1).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) null else line.substring(0, colon).trim().lowercase(Locale.ROOT) to line.substring(colon + 1).trim()
        }
    }

    fun header(name: String): String? = headers(name).lastOrNull()

    /** Every value of a header that may be repeated. zh-CN: 可能重复的头字段的全部值. */
    fun headers(name: String): List<String> = name.lowercase(Locale.ROOT).let { key -> headers.filter { it.first == key }.map { it.second } }

    /** The method of a request head. zh-CN: 请求头中的方法. */
    val method: String get() = startLine.substringBefore(' ')

    /** The request target of a request head. zh-CN: 请求头中的请求目标. */
    val path: String? get() = startLine.split(' ').getOrNull(1)

    val isWebSocketUpgrade: Boolean
        get() = header("upgrade")?.equals("websocket", ignoreCase = true) == true

    /** The status code of a response head. zh-CN: 响应头中的状态码. */
    val status: Int? get() = startLine.split(' ').getOrNull(1)?.toIntOrNull()

    companion object {

        /**
         * Reads a head up to and including the first empty line; null when the stream ends before any byte.
         * zh-CN: 读取头部直到第一个空行 (含空行); 流在第一个字节之前结束时返回 null.
         */
        @Throws(IOException::class)
        fun read(input: InputStream, maxBytes: Int): HttpHead? {
            val buffer = ByteArrayOutputStream(512)
            var matched = 0
            while (true) {
                val byte = input.read()
                if (byte < 0) {
                    if (buffer.size() == 0) return null
                    throw EOFException("the stream ended inside an HTTP head")
                }
                buffer.write(byte)
                if (buffer.size() > maxBytes) throw IOException("the HTTP head exceeds $maxBytes bytes")
                matched = when {
                    byte == HEAD_END[matched].toInt() -> matched + 1
                    byte == HEAD_END[0].toInt() -> 1
                    else -> 0
                }
                if (matched == HEAD_END.size) return HttpHead(buffer.toByteArray())
            }
        }

        private val HEAD_END = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())

    }

}

/**
 * Watches the CDP traffic from the inspector to one front end (Q69 = A): the default execution context's
 * `Runtime.executionContextDestroyed` means the script ended, so the relay disconnects the front end, as Node.js does not
 * end while a debugger stays connected. Without any `Runtime.executionContextCreated` seen, any destroyed context counts.
 * zh-CN: 观察从 Inspector 发往一个前端的 CDP 流量 (Q69 = A): 默认执行上下文的 `Runtime.executionContextDestroyed` 表示脚本已结束,
 * 中继随即断开前端, 因为调试器保持连接时 Node.js 不会结束. 没有见过任何 `Runtime.executionContextCreated` 时, 任一上下文的销毁都算.
 */
internal class CdpContextWatch {

    private val defaultContexts = HashSet<Long>()

    private var sawContext = false

    /**
     * True when the front end should be disconnected after this message.
     * zh-CN: 转发这条消息之后应断开前端时返回 true.
     */
    fun onInspectorText(text: String): Boolean {
        if (!text.contains(CONTEXT_PREFIX)) return false
        val message = runCatching { DapJson.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return false
        val params = message.obj("params") ?: return false
        when (message.string("method")) {
            "Runtime.executionContextCreated" -> {
                val context = params.obj("context") ?: return false
                val id = context.long("id") ?: return false
                sawContext = true
                if (context.obj("auxData")?.boolean("isDefault") == true) defaultContexts += id
            }
            "Runtime.executionContextDestroyed" -> {
                if (!sawContext) return true
                val id = params.long("executionContextId") ?: return false
                return id in defaultContexts
            }
        }
        return false
    }

    private companion object {
        const val CONTEXT_PREFIX = "Runtime.executionContext"
    }

}

/**
 * The Node.js Inspector relay of roadmap P3.7 (decision T115): a TCP listener on 127.0.0.1 (the relay port) that forwards
 * each front end connection to the device-local Inspector of a waiting Node.js target. HTTP requests (`/json/list`,
 * `/json/version`) pass through unchanged, so the Inspector builds `webSocketDebuggerUrl` from the front end's own `Host`
 * header; WebSocket frames are forwarded one write per frame with TCP_NODELAY (Q68 = A), and the relay disconnects the
 * front end after the default context's `Runtime.executionContextDestroyed` (Q69 = A). An upgrade on the connection of
 * earlier HTTP requests is handled like one on a connection of its own (Q238, [RelayPassThrough]). DAP sessions [open] a
 * route per Node.js target and close it when the target ends.
 * zh-CN: 路线图 P3.7 的 Node.js Inspector 中继 (决策 T115): 127.0.0.1 上的 TCP 监听 (中继端口), 把每个前端连接转发到某个等待中的 Node.js
 * 目标在设备本机上的 Inspector. HTTP 请求 (`/json/list`, `/json/version`) 原样转发, 所以 Inspector 按前端自己的 `Host` 头生成
 * `webSocketDebuggerUrl`; WebSocket 帧每帧一次写出并开启 TCP_NODELAY (Q68 = A), 默认上下文的 `Runtime.executionContextDestroyed` 之后
 * 中继断开前端 (Q69 = A). 先前 HTTP 请求所在连接上的升级与另开连接的升级同样处理 (Q238, [RelayPassThrough]). DAP 会话为每个 Node.js 目标 [open]
 * 一条路由, 目标结束时关闭它.
 */
internal class NodeInspectorRelay private constructor(
    private val limits: RelayLimits,
    private val admit: (InetAddress) -> Boolean,
) : Closeable {

    /**
     * Told when a front end's WebSocket upgrade succeeded; called on a relay thread, never under the relay's lock.
     * zh-CN: 前端的 WebSocket 升级成功时收到通知; 在中继线程上调用, 从不在中继的锁内调用.
     */
    fun interface RouteListener {
        fun onFrontendAttached(route: Route, first: Boolean)
    }

    /**
     * The way to one Inspector. Front ends are matched to routes by the WebSocket path the Inspector accepted; a path not
     * seen yet goes to the waiting routes in the order they were opened, and the first Inspector that accepts it wins.
     * zh-CN: 通往一个 Inspector 的路由. 前端按 Inspector 接受过的 WebSocket 路径匹配路由; 尚未见过的路径按打开顺序交给等待中的路由, 第一个接受它的
     * Inspector 胜出.
     */
    inner class Route internal constructor(val inspector: NodeInspector, private val listener: RouteListener?) : Closeable {

        /** Guarded by the relay's lock. zh-CN: 受中继的锁保护. */
        internal var path: String? = null

        /** Guarded by the relay's lock. zh-CN: 受中继的锁保护. */
        internal val pipes = LinkedHashSet<Pipe>()

        /** Guarded by the relay's lock. zh-CN: 受中继的锁保护. */
        internal var frontends = 0

        /** Guarded by the relay's lock. zh-CN: 受中继的锁保护. */
        internal var attachedBefore = false

        /** Guarded by the relay's lock. zh-CN: 受中继的锁保护. */
        internal var closed = false

        internal val waiting: Boolean get() = path == null && frontends == 0

        internal fun attached(first: Boolean) {
            try {
                listener?.onFrontendAttached(this, first)
            } catch (error: RuntimeException) {
                Log.w(TAG, "A relay route listener failed (${error.javaClass.simpleName})")
            }
        }

        /** Ends the route and every connection on it. zh-CN: 结束路由及其上的全部连接. */
        override fun close() = closeRoute(this)

    }

    private val lock = Any()

    /** Guarded by [lock], in the order they were opened. zh-CN: 受 [lock] 保护, 按打开顺序排列. */
    private val routes = ArrayList<Route>()

    /** Guarded by [lock]. zh-CN: 受 [lock] 保护. */
    private val pipes = HashSet<Pipe>()

    /** Guarded by [lock]. zh-CN: 受 [lock] 保护. */
    private var closed = false

    private lateinit var listener: LoopbackListener

    val port: Int get() = listener.port

    /**
     * Opens a route to [inspector]. Throws [IllegalStateException] once the relay is closed.
     * zh-CN: 打开一条通往 [inspector] 的路由. 中继关闭后抛出 [IllegalStateException].
     */
    fun open(inspector: NodeInspector, listener: RouteListener? = null): Route = synchronized(lock) {
        check(!closed) { "the relay is closed" }
        Route(inspector, listener).also { routes += it }
    }

    /** Open routes, for tests and the status. zh-CN: 已打开的路由数, 供测试与状态使用. */
    val routeCount: Int get() = synchronized(lock) { routes.size }

    private fun closeRoute(route: Route) {
        val open = synchronized(lock) {
            if (route.closed) return
            route.closed = true
            routes -= route
            route.pipes.toList()
        }
        for (pipe in open) pipe.close()
    }

    /**
     * Answers 403 and closes [socket] gracefully on a short-lived thread: closing with the peer's request still unread
     * would reset the connection, and the peer could lose the 403 (seen on a real device, 2026-11-16). At most
     * [MAX_REFUSALS] refusals drain at once; beyond that the connection is just closed.
     * zh-CN: 在短命线程上答 403 并平稳关闭 [socket]: 对端请求未读完就关闭会重置连接, 对端可能收不到 403 (2026-11-16 真机所见). 同时最多
     * [MAX_REFUSALS] 个拒绝在读尽; 超出时直接关闭.
     */
    private fun refuse(socket: Socket) {
        if (refusals.incrementAndGet() > MAX_REFUSALS) {
            refusals.decrementAndGet()
            runCatching { socket.close() }
            return
        }
        Thread({
            try {
                runCatching {
                    socket.soTimeout = REFUSE_DRAIN_MS
                    socket.getOutputStream().write(FORBIDDEN_RESPONSE)
                    socket.getOutputStream().flush()
                    socket.shutdownOutput()
                    val input = socket.getInputStream()
                    val buffer = ByteArray(4096)
                    var left = REFUSE_DRAIN_BYTES
                    while (left > 0) {
                        val read = input.read(buffer, 0, minOf(buffer.size, left))
                        if (read < 0) break
                        left -= read
                    }
                }
                runCatching { socket.close() }
            } finally {
                refusals.decrementAndGet()
            }
        }, "probe-relay-refuse").apply { isDaemon = true }.start()
    }

    private val refusals = java.util.concurrent.atomic.AtomicInteger()

    private fun accept(socket: Socket) {
        // Roadmap P3.5: the same pairing check as the DAP port; a refused peer gets 403 and nothing of an Inspector.
        // zh-CN: 路线图 P3.5: 与 DAP 端口相同的配对检查; 被拒的对端收到 403, 拿不到 Inspector 的任何内容.
        if (!admit(socket.inetAddress)) {
            Log.i(TAG, "Refused a relay connection: no paired or authorized DAP session from that address")
            refuse(socket)
            return
        }
        val pipe = synchronized(lock) {
            if (closed || pipes.size >= limits.maxConnections) null else Pipe(socket).also { pipes += it }
        }
        if (pipe == null) {
            Log.i(TAG, "Refused a relay connection (closed or at the connection limit)")
            runCatching { socket.close() }
            return
        }
        Thread({ pipe.run() }, "probe-relay-in").apply { isDaemon = true }.start()
    }

    private fun candidates(head: HttpHead): List<Route> = synchronized(lock) {
        val live = routes.filter { !it.closed }
        if (!head.isWebSocketUpgrade) return@synchronized listOfNotNull(live.firstOrNull { it.waiting } ?: live.firstOrNull())
        val path = head.path
        val exact = live.filter { it.path != null && it.path == path }
        exact.ifEmpty { live.filter { it.waiting }.ifEmpty { live } }
    }

    /**
     * One front end connection and, once a route is chosen, its connection to the Inspector. Either side ending closes
     * both.
     * zh-CN: 一个前端连接, 以及选定路由之后它到 Inspector 的连接. 任一端结束都会关闭两端.
     */
    internal inner class Pipe(private val client: Socket) : Closeable {

        private val finished = AtomicBoolean(false)

        @Volatile
        private var upstream: Socket? = null

        /** Guarded by the relay's lock. zh-CN: 受中继的锁保护. */
        private var route: Route? = null

        /** Guarded by the relay's lock. zh-CN: 受中继的锁保护. */
        private var upgraded = false

        fun run() {
            try {
                serve()
            } catch (error: IOException) {
                if (!finished.get()) Log.i(TAG, "A relay connection ended (${error.javaClass.simpleName})")
            } catch (error: RuntimeException) {
                Log.w(TAG, "A relay connection failed (${error.javaClass.simpleName})")
            } finally {
                close()
            }
        }

        private fun serve() {
            client.tcpNoDelay = true
            client.soTimeout = limits.headTimeoutMs
            val clientIn = BufferedInputStream(client.getInputStream(), STREAM_BUFFER_BYTES)
            val clientOut = client.getOutputStream()
            val first = HttpHead.read(clientIn, limits.maxHeadBytes) ?: return
            var head = first
            if (!first.isWebSocketUpgrade) {
                head = passThrough(first, clientIn, clientOut) ?: return
                // The peer may have lost its session since the connection was let in; a new connection would get 403 too.
                // zh-CN: 连接被放行之后, 对端可能已经没有会话了; 另开连接同样会得到 403.
                if (!admit(client.inetAddress)) {
                    Log.i(TAG, "Refused a WebSocket upgrade on a kept connection: no paired or authorized DAP session from that address any more")
                    runCatching { clientOut.write(FORBIDDEN_RESPONSE) }
                    return
                }
            }
            val candidates = candidates(head)
            if (candidates.isEmpty()) {
                respond(clientOut, 503, "Service Unavailable", DapTexts.RELAY_NO_ROUTE)
                return
            }
            upgrade(head, candidates, clientIn, clientOut)
        }

        /**
         * Forwards plain HTTP to one Inspector. Returns the head of a WebSocket upgrade that came later on the connection
         * (Q238), once the front end has the answers before it and the Inspector connection is let go, or null when the
         * connection ended.
         * zh-CN: 把普通 HTTP 转发到一个 Inspector. 返回连接上后来的 WebSocket 升级请求的头 (Q238), 此时前端已收齐此前的应答, 到 Inspector 的连接已放开;
         * 连接结束时返回 null.
         */
        private fun passThrough(head: HttpHead, clientIn: BufferedInputStream, clientOut: OutputStream): HttpHead? {
            val route = candidates(head).firstOrNull() ?: run {
                respond(clientOut, 503, "Service Unavailable", DapTexts.RELAY_NO_ROUTE)
                return null
            }
            val socket = connect(route) ?: run {
                respond(clientOut, 502, "Bad Gateway", DapTexts.relayUnreachable(route.inspector.name))
                return null
            }
            if (!adopt(route, upgradedNow = false, path = null)) return null
            client.soTimeout = 0
            socket.soTimeout = 0
            val exchange = RelayPassThrough(
                clientIn, clientOut, BufferedInputStream(socket.getInputStream(), STREAM_BUFFER_BYTES), socket.getOutputStream(), limits.maxHeadBytes,
            ) { reading -> client.soTimeout = if (reading) limits.headTimeoutMs else 0 }
            startPump("probe-relay-out", { !exchange.isReleased }) { exchange.answers() }
            val later = exchange.requests(head) ?: return null
            if (!exchange.release(limits.headTimeoutMs)) return null
            leave(socket)
            return later
        }

        private fun upgrade(head: HttpHead, candidates: List<Route>, clientIn: InputStream, clientOut: OutputStream) {
            for ((index, route) in candidates.withIndex()) {
                val last = index == candidates.lastIndex
                val socket = connect(route)
                if (socket == null) {
                    if (last) respond(clientOut, 502, "Bad Gateway", DapTexts.relayUnreachable(route.inspector.name))
                    continue
                }
                socket.getOutputStream().write(head.bytes)
                val upstreamIn = BufferedInputStream(socket.getInputStream(), STREAM_BUFFER_BYTES)
                val answer = HttpHead.read(upstreamIn, limits.maxHeadBytes)
                if (answer == null || answer.status != SWITCHING_PROTOCOLS) {
                    if (!last) {
                        runCatching { socket.close() }
                        upstream = null
                        continue
                    }
                    // The last candidate's refusal reaches the front end as the Inspector sent it.
                    // zh-CN: 最后一个候选的拒绝按 Inspector 发出的原样交给前端.
                    if (answer == null) {
                        respond(clientOut, 502, "Bad Gateway", DapTexts.relayUnreachable(route.inspector.name))
                        return
                    }
                    if (!adopt(route, upgradedNow = false, path = null)) return
                    clientOut.write(answer.bytes)
                    socket.soTimeout = 0
                    HttpBody.copyRest(upstreamIn, clientOut)
                    return
                }
                val first = adoptUpgrade(route, head.path) ?: return
                clientOut.write(answer.bytes)
                client.soTimeout = 0
                socket.soTimeout = 0
                Log.i(TAG, "A front end attached to a Node.js Inspector through the relay")
                route.attached(first)
                val upstreamOut = socket.getOutputStream()
                startPump("probe-relay-out") { copyFrames(upstreamIn, clientOut, CdpContextWatch()) }
                copyFrames(clientIn, upstreamOut, null)
                return
            }
        }

        /** The Inspector connection, or null when it cannot be reached. zh-CN: Inspector 连接; 无法连接时返回 null. */
        private fun connect(route: Route): Socket? {
            val socket = Socket()
            upstream = socket
            if (finished.get()) {
                runCatching { socket.close() }
                return null
            }
            return try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(route.inspector.host, route.inspector.port), limits.connectTimeoutMs)
                socket.soTimeout = limits.headTimeoutMs
                socket
            } catch (error: IOException) {
                Log.i(TAG, "Cannot reach a Node.js Inspector (${error.javaClass.simpleName})")
                runCatching { socket.close() }
                upstream = null
                null
            }
        }

        private fun adopt(route: Route, upgradedNow: Boolean, path: String?): Boolean = adoptLocked(route, upgradedNow, path) != null

        /** Returns whether this is the route's first front end, or null when the route closed meanwhile. zh-CN: 返回是否为该路由的第一个前端; 路由已在此期间关闭时返回 null. */
        private fun adoptUpgrade(route: Route, path: String?): Boolean? = adoptLocked(route, true, path)

        private fun adoptLocked(target: Route, upgradedNow: Boolean, path: String?): Boolean? = synchronized(lock) {
            if (target.closed || finished.get()) return@synchronized null
            route = target
            upgraded = upgradedNow
            target.pipes += this
            if (!upgradedNow) return@synchronized false
            target.frontends += 1
            if (target.path == null) target.path = path
            val first = !target.attachedBefore
            target.attachedBefore = true
            first
        }

        /** Lets go of the route and of its Inspector connection [socket]. zh-CN: 放开路由及其 Inspector 连接 [socket]. */
        private fun leave(socket: Socket) {
            synchronized(lock) {
                route?.pipes?.remove(this)
                route = null
            }
            upstream = null
            runCatching { socket.close() }
        }

        /** The pump's end closes this pipe while it [owns] the connection. zh-CN: 泵结束时, 只要它仍拥有连接 ([owns]), 就关闭这条管道. */
        private fun startPump(name: String, owns: () -> Boolean = { true }, body: () -> Unit) {
            Thread({
                try {
                    body()
                } catch (_: IOException) {
                } catch (error: RuntimeException) {
                    Log.w(TAG, "A relay pump failed (${error.javaClass.simpleName})")
                } finally {
                    if (owns()) close()
                }
            }, name).apply { isDaemon = true }.start()
        }

        /**
         * Forwards WebSocket frames; [watch] is set for the Inspector -> front end direction.
         * zh-CN: 转发 WebSocket 帧; Inspector -> 前端方向时给出 [watch].
         */
        private fun copyFrames(input: InputStream, output: OutputStream, watch: CdpContextWatch?) {
            while (true) {
                val frame = WsFrames.read(input, limits.maxBufferedFrameBytes) ?: return
                when (frame) {
                    is WsFrames.Whole -> {
                        val closeAfter = watch != null && frame.isFinalText && frame.payloadLength <= limits.maxWatchedFrameBytes &&
                            watch.onInspectorText(frame.text())
                        output.write(frame.bytes)
                        if (closeAfter) {
                            Log.i(TAG, "The Node.js script's default context was destroyed; disconnecting the front end")
                            output.write(WsFrames.CLOSE_NORMAL)
                            return
                        }
                    }
                    is WsFrames.Large -> {
                        output.write(frame.header)
                        WsFrames.copyPayload(input, output, frame.payloadLength)
                    }
                }
            }
        }

        private fun respond(output: OutputStream, status: Int, reason: String, text: String) {
            val body = (text + "\n").toByteArray(Charsets.UTF_8)
            val head = "HTTP/1.1 $status $reason\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
            runCatching { output.write(head.toByteArray(Charsets.ISO_8859_1) + body) }
        }

        override fun close() {
            if (!finished.compareAndSet(false, true)) return
            runCatching { client.close() }
            upstream?.let { runCatching { it.close() } }
            synchronized(lock) {
                pipes -= this
                route?.let { owner ->
                    owner.pipes -= this
                    if (upgraded) owner.frontends -= 1
                }
            }
        }

    }

    override fun close() {
        val open = synchronized(lock) {
            if (closed) return
            closed = true
            routes.forEach { it.closed = true }
            routes.clear()
            pipes.toList()
        }
        if (::listener.isInitialized) listener.close()
        for (pipe in open) pipe.close()
    }

    companion object {

        private const val TAG = "ProbeNodeRelay"

        private const val STREAM_BUFFER_BYTES = 64 * 1024

        private const val SWITCHING_PROTOCOLS = 101

        /** Refusals that drain at once, and how long and how much each reads. zh-CN: 同时读尽的拒绝数, 以及每个读多久, 读多少. */
        private const val MAX_REFUSALS = 4
        private const val REFUSE_DRAIN_MS = 2_000
        private const val REFUSE_DRAIN_BYTES = 16 * 1024

        private val FORBIDDEN_RESPONSE: ByteArray =
            "HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII)

        /**
         * Binds the relay port on [address] (127.0.0.1, or 0.0.0.0 for the LAN scope of roadmap P3.5) and starts accepting
         * the peers [admit] lets in.
         * zh-CN: 在 [address] 上绑定中继端口 (127.0.0.1, 路线图 P3.5 的局域网范围为 0.0.0.0), 并接受 [admit] 放行的对端.
         */
        @Throws(IOException::class)
        fun open(
            port: Int,
            limits: RelayLimits = RelayLimits(),
            address: InetAddress = LoopbackListener.LOOPBACK_V4,
            admit: (InetAddress) -> Boolean = { it.isLoopbackAddress },
        ): NodeInspectorRelay {
            val relay = NodeInspectorRelay(limits, admit)
            relay.listener = LoopbackListener.open(port, ConnectionHandler(relay::accept), "probe-relay-accept-$port", address)
            return relay
        }

    }

}

/**
 * Just enough of RFC 6455 framing to forward frames whole: the header is parsed, the payload is copied as is (masked or
 * not).
 * zh-CN: 足以整帧转发的 RFC 6455 分帧: 解析帧头, 负载 (无论是否掩码) 原样复制.
 */
internal object WsFrames {

    sealed interface Frame {
        val payloadLength: Long
    }

    /** A frame read whole. zh-CN: 整帧读入的帧. */
    class Whole(val bytes: ByteArray, private val headerLength: Int, override val payloadLength: Long) : Frame {

        private val first = bytes[0].toInt() and 0xff

        private val masked = bytes[1].toInt() and 0x80 != 0

        val isFinalText: Boolean get() = first and 0x80 != 0 && first and 0x0f == OPCODE_TEXT

        /** The payload as UTF-8, unmasked. zh-CN: 去掉掩码后按 UTF-8 解出的负载. */
        fun text(): String {
            val payload = bytes.copyOfRange(headerLength, bytes.size)
            if (masked) {
                val mask = headerLength - 4
                for (i in payload.indices) payload[i] = (payload[i].toInt() xor bytes[mask + (i and 3)].toInt()).toByte()
            }
            return String(payload, Charsets.UTF_8)
        }

    }

    /** A frame above the buffering limit; its payload follows on the stream. zh-CN: 超过缓冲上限的帧; 负载仍在流上. */
    class Large(val header: ByteArray, override val payloadLength: Long) : Frame

    /** Close frame with status 1000, server to client (unmasked). zh-CN: 状态码 1000 的关闭帧, 服务端发往客户端 (不加掩码). */
    val CLOSE_NORMAL = byteArrayOf(0x88.toByte(), 0x02, 0x03, 0xE8.toByte())

    const val OPCODE_TEXT = 1

    /**
     * The next frame, or null when the stream ends between frames.
     * zh-CN: 下一帧; 流在两帧之间结束时返回 null.
     */
    @Throws(IOException::class)
    fun read(input: InputStream, maxBufferedBytes: Int): Frame? {
        val b0 = input.read()
        if (b0 < 0) return null
        val header = ByteArray(14)
        header[0] = b0.toByte()
        header[1] = readByte(input)
        var length = (header[1].toInt() and 0x7f).toLong()
        var size = 2
        when (length) {
            126L -> {
                readFully(input, header, 2, 2)
                length = ((header[2].toLong() and 0xff) shl 8) or (header[3].toLong() and 0xff)
                size = 4
            }
            127L -> {
                readFully(input, header, 2, 8)
                length = 0
                for (i in 2 until 10) length = (length shl 8) or (header[i].toLong() and 0xff)
                if (length < 0) throw IOException("bad WebSocket frame length")
                size = 10
            }
        }
        if (header[1].toInt() and 0x80 != 0) {
            readFully(input, header, size, 4)
            size += 4
        }
        if (size + length > maxBufferedBytes) return Large(header.copyOf(size), length)
        val bytes = ByteArray(size + length.toInt())
        System.arraycopy(header, 0, bytes, 0, size)
        readFully(input, bytes, size, length.toInt())
        return Whole(bytes, size, length)
    }

    @Throws(IOException::class)
    fun copyPayload(input: InputStream, output: OutputStream, length: Long) {
        val buffer = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) throw EOFException("the stream ended inside a WebSocket frame")
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun readByte(input: InputStream): Byte {
        val value = input.read()
        if (value < 0) throw EOFException("the stream ended inside a WebSocket frame")
        return value.toByte()
    }

    private fun readFully(input: InputStream, target: ByteArray, offset: Int, length: Int) {
        var done = 0
        while (done < length) {
            val read = input.read(target, offset + done, length - done)
            if (read < 0) throw EOFException("the stream ended inside a WebSocket frame")
            done += read
        }
    }

}
