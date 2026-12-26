package org.autojs.feature.hid

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Extra options that do not fit the existing [HidConfig] (kept unchanged so
 * the BLE/USB transports and the script API stay stable). The bridge layer
 * fills these from the script config map: token / screenWidth /
 * screenHeight / orientation / deviceId / autoReconnect.
 */
data class NetworkHidOptions(
    /** Sent as `Authorization: Bearer <token>` and `X-HID-Token` on upgrade. Never put it in the URL. */
    val token: String = "",
    val screenWidth: Int = 0,
    val screenHeight: Int = 0,
    /** Surface rotation 0..3, as reported to the host in hello. */
    val orientation: Int = 0,
    /** Full display geometry for host auto-calibration; wins over width/height. */
    val screenInfo: HidScreenInfo? = null,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
    val deviceId: String = "",
    val hardwareId: String = "",
    /** Per-command ACK wait; long gestures extend it by their duration. */
    val ackTimeoutMs: Long = 5_000,
    val heartbeatIntervalMs: Long = 15_000,
    /** No frame (pong/message) for this long => connection is dead. */
    val heartbeatTimeoutMs: Long = 45_000,
    /** Reconnect after an established connection drops. Initial connect failure is reported, not retried. */
    val autoReconnect: Boolean = true,
    val maxReconnectAttempts: Int = 0, // 0 = unlimited, backoff capped at 30s
)

/**
 * NETWORK transport: the phone script connects out over WebSocket to the
 * Ubuntu HID host, which drives the same phone over USB AOA HID. Outbound
 * connection works across NAT / different LANs; use wss:// remotely.
 *
 * Minimal RFC 6455 client on java.net.Socket (+ SSLSocket for wss):
 * no third-party dependency, so feature-hid adds no size when packaged.
 * Client frames are masked, fragmentation is reassembled, ping is
 * answered with pong, every command carries an id and waits for its ACK.
 *
 * Safety: commands are never queued while disconnected (a stale click
 * firing after reconnect is worse than a failed call). stopAll is sent
 * best-effort on close(); the host must also stopAll on disconnect.
 */
class NetworkHidTransport(
    private val options: NetworkHidOptions = NetworkHidOptions(),
) : HidTransport {

    override val type: HidTransportType = HidTransportType.NETWORK

    @Volatile
    override var isConnected: Boolean = false
        private set

    @Volatile
    override var lastError: String? = null
        private set

    override val isReconnecting: Boolean get() = reconnecting.get()

    /** Machine-readable prefix of [lastError], e.g. HID_ACK_TIMEOUT. */
    val lastErrorCode: String? get() = lastError?.substringBefore(':', "")?.ifEmpty { null }

    @Volatile private var offsetX: Int = options.offsetX
    @Volatile private var offsetY: Int = options.offsetY
    @Volatile private var screenInfo: HidScreenInfo =
        options.screenInfo?.takeIf { it.isValid }
            ?: HidScreenInfo(options.screenWidth, options.screenHeight, rotation = options.orientation)

    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, PendingAck>()
    private val writeLock = Any()
    private val closedByUser = AtomicBoolean(false)
    private val reconnecting = AtomicBoolean(false)
    private val random = SecureRandom()

    @Volatile private var socket: Socket? = null
    @Volatile private var input: InputStream? = null
    @Volatile private var output: OutputStream? = null
    @Volatile private var config: HidConfig? = null
    @Volatile private var lastSeenAtMs: Long = 0
    /** Only reconnect after a fully established (hello-ACKed) connection drops. */
    @Volatile private var everConnected: Boolean = false

    private class PendingAck {
        val latch = CountDownLatch(1)
        @Volatile var response: HidJson.HidResponse? = null
    }

    // ---- lifecycle --------------------------------------------------------

    override fun connect(config: HidConfig): Boolean {
        if (isConnected) return true
        if (config.transport != HidTransportType.NETWORK) {
            return fail("HID_INVALID_TRANSPORT", "WS 远程通道要求 transport=network")
        }
        if (config.centerUrl.isBlank()) {
            return fail("HID_INVALID_URL", "WS 中控地址为空：请在 HID 连接设置填写（如 ws://192.168.1.10:8765），或先配好云控地址自动推导同主机 8765")
        }
        this.config = config
        closedByUser.set(false)
        return try {
            openConnection(config)
            true
        } catch (e: Exception) {
            fail(errorCodeOf(e), connectErrorText(e))
        }
    }

    override fun close(): Boolean {
        closedByUser.set(true)
        if (isConnected) {
            // Best effort: release touch/keys before dropping the socket.
            runCatching { sendCommand({ id -> HidJson.stopAll(id) }, ackTimeoutMs = 800) }
            runCatching { sendFrame(OP_CLOSE, ByteArray(0)) }
        }
        teardown("HID_CLOSED", "已由脚本关闭")
        lastError = null
        return true
    }

    /** Report a new screen size / rotation; call on configuration change. */
    fun updateScreenSize(width: Int, height: Int, orientation: Int = screenInfo.rotation): Boolean =
        updateScreenInfo(screenInfo.copy(width = width, height = height, rotation = orientation))

    /** Report new display geometry / rotation; call on configuration change. */
    fun updateScreenInfo(info: HidScreenInfo): Boolean {
        screenInfo = info
        if (!isConnected) return true // sent in the next hello
        return sendCommand({ id -> HidJson.screen(id, info) })
    }

    override fun setOffset(offsetX: Int, offsetY: Int): Boolean {
        this.offsetX = offsetX
        this.offsetY = offsetY
        if (!isConnected) return true // carried in the next hello
        return sendCommand({ id -> HidJson.setOffset(id, offsetX, offsetY) })
    }

    // ---- HidTransport commands --------------------------------------------

    override fun clickPoint(x: Int, y: Int): Boolean =
        sendCommand({ id -> HidJson.click(id, x, y) })

    override fun doubleClickPoint(x: Int, y: Int): Boolean =
        sendCommand({ id -> HidJson.doubleClick(id, x, y) })

    override fun press(x: Int, y: Int, delayMs: Long): Boolean =
        sendCommand({ id -> HidJson.press(id, x, y, delayMs) }, extraWaitMs = delayMs)

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        sendCommand({ id -> HidJson.swipe(id, x1, y1, x2, y2, durationMs) }, extraWaitMs = durationMs)

    override fun multiTouch(points: List<HidTouchPoint>, timeoutMs: Long): Boolean {
        if (points.isEmpty()) return fail("HID_INVALID_ARGUMENT", "multiTouch 触点为空")
        val gestureMs = points.sumOf { it.delayMs }.coerceAtLeast(timeoutMs)
        return sendCommand({ id -> HidJson.multiTouch(id, points, timeoutMs) }, extraWaitMs = gestureMs)
    }

    override fun touchDown(x: Int, y: Int): Boolean =
        sendCommand({ id -> HidJson.touchDown(id, x, y) })

    override fun touchMove(x: Int, y: Int): Boolean =
        sendCommand({ id -> HidJson.touchMove(id, x, y) })

    override fun touchUp(x: Int, y: Int): Boolean =
        sendCommand({ id -> HidJson.touchUp(id, x, y) })

    override fun home(): Boolean = sendCommand({ id -> HidJson.keyNamed(id, "home") })
    override fun back(): Boolean = sendCommand({ id -> HidJson.keyNamed(id, "back") })
    override fun recents(): Boolean = sendCommand({ id -> HidJson.keyNamed(id, "recents") })
    override fun openNotification(): Boolean =
        sendCommand({ id -> HidJson.keyNamed(id, "notification") })

    override fun keyPress(modifier: String, keyCode: Int): Boolean =
        sendCommand({ id -> HidJson.keyCode(id, modifier, keyCode) })

    override fun keyPressChar(modifier: String, char: String): Boolean {
        if (char.isEmpty()) return fail("HID_INVALID_ARGUMENT", "keyPressChar 字符为空")
        return sendCommand({ id -> HidJson.keyChar(id, modifier, char) })
    }

    override fun stopAll(): Boolean =
        sendCommand({ id -> HidJson.stopAll(id) }, ackTimeoutMs = 2_000)

    // ---- command / ACK ------------------------------------------------------

    private fun sendCommand(
        build: (Long) -> String,
        ackTimeoutMs: Long = options.ackTimeoutMs,
        extraWaitMs: Long = 0,
    ): Boolean {
        if (!isConnected) {
            return fail("HID_NOT_CONNECTED", "HID 主控未连接：请先调用 hidEvent.init({transport:\"network\"})")
        }
        val id = nextId.getAndIncrement()
        val ack = PendingAck()
        pending[id] = ack
        try {
            sendFrame(OP_TEXT, build(id).toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            pending.remove(id)
            onConnectionLost("HID_SEND_FAILED", e.message ?: "发送失败")
            return fail("HID_SEND_FAILED", e.message ?: "发送失败")
        }
        val waitMs = (ackTimeoutMs + extraWaitMs).coerceAtLeast(100)
        val answered = try {
            ack.latch.await(waitMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        pending.remove(id)
        if (!answered) {
            // The host may still execute it; caller should stopAll if unsure.
            return fail("HID_ACK_TIMEOUT", "命令 id=$id 在 ${waitMs}ms 内未收到主控确认（ACK）")
        }
        val response = ack.response
            ?: return fail("HID_CONNECTION_LOST", "等待主控确认（ACK id=$id）时连接已关闭")
        if (!response.ok) {
            return fail("HID_SERVER_ERROR", response.error ?: "主控拒绝了命令 id=$id")
        }
        lastError = null
        return true
    }

    // ---- connection ---------------------------------------------------------

    private fun openConnection(config: HidConfig) {
        val uri = try {
            URI(config.centerUrl.trim())
        } catch (e: Exception) {
            throw HidException("HID_INVALID_URL", "WS 中控地址无效：${config.centerUrl}")
        }
        val scheme = uri.scheme?.lowercase()
            ?: throw HidException("HID_INVALID_URL", "WS 中控地址缺少协议头（应为 ws:// 或 wss://）：${config.centerUrl}")
        val secure = when (scheme) {
            "ws", "http" -> false
            "wss", "https" -> true
            else -> throw HidException("HID_INVALID_URL", "不支持的协议 $scheme，请使用 ws:// 或 wss://")
        }
        val host = uri.host ?: throw HidException("HID_INVALID_URL", "WS 中控地址缺少主机：${config.centerUrl}")
        val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
        val path = buildString {
            append(uri.rawPath?.ifEmpty { "/" } ?: "/")
            uri.rawQuery?.let { append('?').append(it) }
        }
        val connectTimeoutMs = config.timeoutMs.coerceIn(1_000, 60_000).toInt()

        val raw = Socket()
        try {
            raw.tcpNoDelay = true
            raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
            val connected: Socket = if (secure) {
                val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(raw, host, port, true) as SSLSocket
                ssl.soTimeout = connectTimeoutMs
                ssl.startHandshake() // system trust store; self-signed hosts need a real cert
                ssl
            } else {
                raw
            }
            connected.soTimeout = 0 // reader thread blocks; heartbeat detects a dead peer
            val inp = BufferedInputStream(connected.getInputStream())
            val out = BufferedOutputStream(connected.getOutputStream())
            handshake(host, port, secure, path, inp, out)

            socket = connected
            input = inp
            output = out
            lastSeenAtMs = System.currentTimeMillis()
            isConnected = true
            lastError = null
            startReader(inp)
            startHeartbeat()

            // Host needs the screen size to map pixels -> Digitizer range.
            val helloOk = sendCommand({ id ->
                HidJson.hello(id, screenInfo, options.deviceId, offsetX, offsetY, options.hardwareId)
            })
            if (!helloOk) {
                val reason = lastError ?: "主控拒绝了设备注册（hello）"
                teardown("HID_HELLO_FAILED", reason)
                throw HidException("HID_HELLO_FAILED", reason)
            }
            everConnected = true
        } catch (e: Exception) {
            runCatching { raw.close() }
            if (socket != null) teardown("HID_CONNECT_FAILED", e.message ?: "连接失败")
            throw e
        }
    }

    private fun handshake(
        host: String,
        port: Int,
        secure: Boolean,
        path: String,
        inp: InputStream,
        out: OutputStream,
    ) {
        val keyBytes = ByteArray(16).also { random.nextBytes(it) }
        val key = base64(keyBytes)
        val hostHeader = if ((secure && port == 443) || (!secure && port == 80)) host else "$host:$port"
        val request = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(key).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            if (options.token.isNotEmpty()) {
                append("Authorization: Bearer ").append(options.token).append("\r\n")
                append("X-HID-Token: ").append(options.token).append("\r\n")
            }
            if (options.deviceId.isNotEmpty()) {
                append("X-HID-Device: ").append(options.deviceId).append("\r\n")
            }
            append("\r\n")
        }
        out.write(request.toByteArray(Charsets.US_ASCII))
        out.flush()

        val header = readHttpHeader(inp)
        val statusLine = header.lineSequence().firstOrNull().orEmpty()
        if (!statusLine.contains(" 101")) {
            throw HidException(
                "HID_HANDSHAKE_FAILED",
                "主控未升级为 WebSocket 连接：$statusLine" +
                    if (statusLine.contains("401") || statusLine.contains("403")) "（请检查令牌）" else "",
            )
        }
        val accept = header.lineSequence()
            .firstOrNull { it.startsWith("Sec-WebSocket-Accept:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()
        val expected = base64(
            MessageDigest.getInstance("SHA-1")
                .digest((key + WS_GUID).toByteArray(Charsets.US_ASCII)),
        )
        if (accept != expected) {
            throw HidException("HID_HANDSHAKE_FAILED", "主控 WebSocket 握手响应无效（Sec-WebSocket-Accept 不匹配）")
        }
    }

    private fun readHttpHeader(inp: InputStream): String {
        val buffer = ByteArrayOutputStream()
        var matched = 0 // progress matching \r\n\r\n
        while (buffer.size() < MAX_HEADER_BYTES) {
            val b = inp.read()
            if (b < 0) throw EOFException("握手期间主控关闭了连接")
            buffer.write(b)
            matched = when {
                matched % 2 == 0 && b == '\r'.code -> matched + 1
                matched % 2 == 1 && b == '\n'.code -> matched + 1
                else -> if (b == '\r'.code) 1 else 0
            }
            if (matched == 4) return buffer.toString(Charsets.US_ASCII.name())
        }
        throw HidException("HID_HANDSHAKE_FAILED", "WebSocket 握手响应头过大")
    }

    // ---- frame layer --------------------------------------------------------

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        val out = output ?: throw IOException("未连接")
        val mask = ByteArray(4).also { random.nextBytes(it) }
        val header = ByteArrayOutputStream()
        header.write(0x80 or opcode) // FIN + opcode; we never fragment sends
        when {
            payload.size < 126 -> header.write(0x80 or payload.size)
            payload.size <= 0xFFFF -> {
                header.write(0x80 or 126)
                header.write(payload.size ushr 8)
                header.write(payload.size)
            }
            else -> {
                header.write(0x80 or 127)
                var len = payload.size.toLong()
                val lenBytes = ByteArray(8)
                for (i in 7 downTo 0) {
                    lenBytes[i] = (len and 0xFF).toByte(); len = len ushr 8
                }
                header.write(lenBytes)
            }
        }
        header.write(mask)
        val masked = ByteArray(payload.size) { i -> (payload[i].toInt() xor mask[i % 4].toInt()).toByte() }
        synchronized(writeLock) {
            out.write(header.toByteArray())
            out.write(masked)
            out.flush()
        }
    }

    private fun startReader(inp: InputStream) {
        val inpSocket = socket
        Thread({
            var fragments: ByteArrayOutputStream? = null
            try {
                while (true) {
                    val frame = readFrame(inp) ?: break
                    lastSeenAtMs = System.currentTimeMillis()
                    when (frame.opcode) {
                        OP_TEXT, OP_BINARY, OP_CONTINUATION -> {
                            if (frame.fin && fragments == null) {
                                onMessage(frame.payload)
                            } else {
                                val acc = fragments ?: ByteArrayOutputStream().also { fragments = it }
                                acc.write(frame.payload)
                                if (frame.fin) {
                                    onMessage(acc.toByteArray())
                                    fragments = null
                                }
                            }
                        }
                        OP_PING -> runCatching { sendFrame(OP_PONG, frame.payload) }
                        OP_PONG -> Unit // lastSeenAtMs already updated
                        OP_CLOSE -> break
                    }
                }
                // Only the current socket's reader may declare the link
                // lost; a stale reader from before a reconnect must not
                // tear down the fresh connection.
                if (socket === inpSocket) {
                    onConnectionLost("HID_CONNECTION_LOST", "host closed the WebSocket")
                }
            } catch (e: Exception) {
                if (socket === inpSocket) {
                    onConnectionLost("HID_CONNECTION_LOST", e.message ?: "读取失败")
                }
            }
        }, "hid-ws-reader").apply { isDaemon = true }.start()
    }

    private class Frame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

    private fun readFrame(inp: InputStream): Frame? {
        val b0 = inp.read()
        if (b0 < 0) return null
        val b1 = readByte(inp)
        val fin = b0 and 0x80 != 0
        val opcode = b0 and 0x0F
        val masked = b1 and 0x80 != 0
        var length = (b1 and 0x7F).toLong()
        when (length) {
            126L -> length = ((readByte(inp) shl 8) or readByte(inp)).toLong()
            127L -> {
                length = 0
                repeat(8) { length = (length shl 8) or readByte(inp).toLong() }
            }
        }
        if (length < 0 || length > MAX_PAYLOAD_BYTES) {
            throw HidException("HID_PROTOCOL_ERROR", "WebSocket 数据帧过大：$length")
        }
        val mask = if (masked) readFully(inp, 4) else null
        val payload = readFully(inp, length.toInt())
        if (mask != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            }
        }
        return Frame(fin, opcode, payload)
    }

    private fun readByte(inp: InputStream): Int {
        val b = inp.read()
        if (b < 0) throw EOFException("连接意外中断（数据流结束）")
        return b
    }

    private fun readFully(inp: InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = inp.read(buffer, offset, count - offset)
            if (read < 0) throw EOFException("连接意外中断（数据流结束）")
            offset += read
        }
        return buffer
    }

    private fun onMessage(payload: ByteArray) {
        val text = payload.toString(Charsets.UTF_8)
        val response = HidJson.parseResponse(text) ?: return // ignore non-JSON events
        val id = response.id ?: return
        pending.remove(id)?.let { ack ->
            ack.response = response
            ack.latch.countDown()
        }
    }

    // ---- heartbeat / reconnect ----------------------------------------------

    private fun startHeartbeat() {
        Thread({
            while (isConnected && !closedByUser.get()) {
                try {
                    Thread.sleep(options.heartbeatIntervalMs.coerceAtLeast(1_000))
                } catch (e: InterruptedException) {
                    break
                }
                if (!isConnected || closedByUser.get()) break
                if (System.currentTimeMillis() - lastSeenAtMs > options.heartbeatTimeoutMs) {
                    onConnectionLost("HID_HEARTBEAT_TIMEOUT", "no frame from host within ${options.heartbeatTimeoutMs}ms")
                    break
                }
                try {
                    sendFrame(OP_PING, ByteArray(0))
                } catch (e: Exception) {
                    onConnectionLost("HID_SEND_FAILED", e.message ?: "心跳发送失败")
                    break
                }
            }
        }, "hid-ws-heartbeat").apply { isDaemon = true }.start()
    }

    private fun onConnectionLost(code: String, message: String) {
        if (!isConnected && socket == null) return
        teardown(code, message)
        if (!closedByUser.get() && everConnected && options.autoReconnect && config != null) {
            startReconnect()
        }
    }

    private fun startReconnect() {
        if (!reconnecting.compareAndSet(false, true)) return
        Thread({
            var attempt = 0
            try {
                while (!closedByUser.get() && !isConnected) {
                    attempt++
                    if (options.maxReconnectAttempts > 0 && attempt > options.maxReconnectAttempts) {
                        lastError = "HID_RECONNECT_FAILED: 重连 ${options.maxReconnectAttempts} 次仍失败，已停止自动重连"
                        break
                    }
                    val backoffMs = when (attempt) {
                        1 -> 1_000L; 2 -> 2_000L; 3 -> 5_000L; 4 -> 10_000L; else -> 30_000L
                    }
                    try {
                        Thread.sleep(backoffMs)
                    } catch (e: InterruptedException) {
                        break
                    }
                    if (closedByUser.get() || isConnected) break
                    val cfg = config ?: break
                    try {
                        openConnection(cfg) // re-hellos with current screen size
                        // Host must stopAll on disconnect; repeat it here in
                        // case a touch was held when the link dropped.
                        runCatching { sendCommand({ id -> HidJson.stopAll(id) }, ackTimeoutMs = 2_000) }
                    } catch (e: Exception) {
                        lastError = "HID_RECONNECTING: 第 $attempt 次重连失败：${e.message}"
                    }
                }
            } finally {
                reconnecting.set(false)
            }
        }, "hid-ws-reconnect").apply { isDaemon = true }.start()
    }

    private fun teardown(code: String, message: String) {
        isConnected = false
        lastError = "$code: $message"
        val pendingAcks = pending.values.toList()
        pending.clear()
        pendingAcks.forEach { it.latch.countDown() } // response stays null => lost
        runCatching { socket?.close() }
        socket = null
        input = null
        output = null
    }

    // ---- helpers --------------------------------------------------------------

    private fun fail(code: String, message: String): Boolean {
        lastError = "$code: $message"
        return false
    }

    /** Chinese, actionable connect error (raw socket messages are English). */
    private fun connectErrorText(e: Exception): String = when (e) {
        is HidException -> e.message ?: "连接失败"
        is javax.net.ssl.SSLException -> "TLS 握手失败：${e.message}"
        is java.net.UnknownHostException -> "找不到主控主机（地址解析失败）：${config?.centerUrl}"
        is java.net.SocketTimeoutException -> "连接主控超时：请确认主控已启动且手机与主控在同一网络"
        is java.net.ConnectException -> "主控拒绝连接：请确认主控 WS 服务（8765）已启动、地址端口正确"
        else -> e.message ?: "连接失败（${e.javaClass.simpleName}）"
    }

    private fun errorCodeOf(e: Exception): String =
        (e as? HidException)?.code ?: when (e) {
            is javax.net.ssl.SSLException -> "HID_TLS_FAILED"
            is java.net.UnknownHostException -> "HID_HOST_NOT_FOUND"
            is java.net.SocketTimeoutException -> "HID_CONNECT_TIMEOUT"
            is java.net.ConnectException -> "HID_CONNECT_REFUSED"
            else -> "HID_CONNECT_FAILED"
        }

    private class HidException(val code: String, message: String) : IOException(message)

    companion object {
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_PAYLOAD_BYTES = 1024 * 1024
        private const val OP_CONTINUATION = 0x0
        private const val OP_TEXT = 0x1
        private const val OP_BINARY = 0x2
        private const val OP_CLOSE = 0x8
        private const val OP_PING = 0x9
        private const val OP_PONG = 0xA

        /** Hand-rolled Base64: java.util.Base64 needs API 26, android.util.Base64 breaks JVM tests. */
        internal fun base64(data: ByteArray): String {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            val out = StringBuilder((data.size + 2) / 3 * 4)
            var i = 0
            while (i < data.size) {
                val b0 = data[i].toInt() and 0xFF
                val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
                val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
                out.append(alphabet[b0 ushr 2])
                out.append(alphabet[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                out.append(if (i + 1 < data.size) alphabet[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
                out.append(if (i + 2 < data.size) alphabet[b2 and 0x3F] else '=')
                i += 3
            }
            return out.toString()
        }
    }
}
