package org.autojs.feature.cloud

import org.autojs.feature.api.CloudConnectionSettings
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
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

/**
 * WebSocket client for cloud control: long connection, device
 * registration, application-level ping/pong heartbeat, exponential
 * backoff reconnect. The phone always dials out; the center listens
 * on ws://host:8766 (wss:// supported via the system trust store).
 *
 * Hand-rolled RFC 6455 on java.net.Socket, same approach as
 * NetworkHidTransport in feature-hid: ticking cloud adds no library.
 * The connect URL carries `?token=xxx` when a token is configured.
 *
 * Threading: one connection thread owns connect/register/read;
 * [send] is safe from any thread. Inbound task/control frames are
 * dispatched to [listener] on the reader thread — implementations
 * must not block it (queue work instead).
 */
class CloudClient(
    private val settingsProvider: () -> CloudConnectionSettings,
    private val deviceInfoProvider: () -> CloudProtocol.DeviceInfo,
    private val listener: Listener,
) {

    interface Listener {
        /** Registration acknowledged by the center. */
        fun onRegistered(registered: CloudProtocol.Registered)
        fun onTaskAssign(task: CloudProtocol.TaskAssign)
        fun onStopTask(taskId: String)
        /** Connection state changed; [detail] is human-readable for the UI/notification. */
        fun onStateChanged(state: State, detail: String)
        /** Pairing/auth refused; [code] e.g. PAIRING_INVALID / TOKEN_REVOKED. */
        fun onAuthError(code: String, message: String) {}
    }

    enum class State { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING }

    @Volatile
    var state: State = State.DISCONNECTED
        private set

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var connectedSinceMs: Long = 0L
        private set

    @Volatile
    var reconnectAttempts: Int = 0
        private set

    val isConnected: Boolean get() = state == State.CONNECTED

    private val running = AtomicBoolean(false)
    private val writeLock = Object()
    private val random = SecureRandom()

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var output: OutputStream? = null

    @Volatile
    private var lastSeenAtMs: Long = 0L

    /** Starts the connection loop (idempotent). Reconnects until [stop]. */
    fun start() {
        if (!running.compareAndSet(false, true)) return
        thread(name = "cloud-client", isDaemon = true) { connectionLoop() }
    }

    /**
     * Restarts the connection loop so changed settings (device name,
     * group, server address) re-register immediately instead of
     * waiting for a natural disconnect. No-op when not running.
     */
    fun restart() {
        if (!running.get()) { start(); return }
        restartRequested.set(true)
        closeSocket() // reader/backoff wakes and re-registers fresh
    }

    /** Stops reconnecting and closes the current connection. */
    fun stop() {
        running.set(false)
        closeSocket()
        setState(State.DISCONNECTED, "已断开")
    }

    /**
     * Sends one protocol frame. Returns false when not connected —
     * callers (CloudRuntime) buffer status/log traffic for replay
     * after reconnect instead of losing it.
     */
    fun send(type: String, payload: Map<String, Any?>): Boolean {
        if (!isConnected) return false
        return try {
            sendFrame(OP_TEXT, CloudProtocol.encode(type, payload).toByteArray(Charsets.UTF_8))
            true
        } catch (e: Exception) {
            lastError = "send failed: ${e.message}"
            closeSocket() // reader thread will drive reconnect
            false
        }
    }

    private fun setState(newState: State, detail: String) {
        state = newState
        listener.onStateChanged(newState, detail)
    }

    private fun connectionLoop() {
        var attempt = 0
        while (running.get()) {
            if (restartRequested.getAndSet(false)) attempt = 0
            val settings = settingsProvider()
            if (!settings.isConfigured) {
                setState(State.DISCONNECTED, "未配置中控地址")
                // Wait until settings appear or stop() is called.
                sleepInterruptibly(SETTINGS_POLL_MS)
                continue
            }
            try {
                setState(
                    if (attempt == 0) State.CONNECTING else State.RECONNECTING,
                    if (attempt == 0) "连接中…" else "重连中（第 ${attempt} 次）…",
                )
                connectOnce(settings)
                // connectOnce returns only after the connection ends.
                attempt++
            } catch (e: Exception) {
                if (!running.get()) break
                lastError = e.message ?: e.javaClass.simpleName
                attempt++
            } finally {
                closeSocket()
                if (state == State.CONNECTED) {
                    setState(State.RECONNECTING, "连接断开，准备重连")
                }
            }
            if (!running.get()) break
            reconnectAttempts = attempt
            if (restartRequested.get()) {
                attempt = 0
            } else if (sessionReplaced.getAndSet(false)) {
                setState(State.RECONNECTING, "同一设备已在其他实例连接，等待接管")
                sleepInterruptibly(SESSION_REPLACED_BACKOFF_MS)
                attempt = 0
            } else {
                sleepInterruptibly(CloudBackoff.delayMs(attempt - 1))
            }
            // A successful registration resets the backoff (see below).
            if (registeredOnce.getAndSet(false)) attempt = 0
        }
        setState(State.DISCONNECTED, "已断开")
    }

    private val registeredOnce = AtomicBoolean(false)
    private val sessionReplaced = AtomicBoolean(false)
    private val restartRequested = AtomicBoolean(false)

    private fun sleepInterruptibly(ms: Long) {
        var remaining = ms
        while (remaining > 0 && running.get() && !restartRequested.get()) {
            val step = minOf(remaining, 200L)
            Thread.sleep(step)
            remaining -= step
        }
    }

    /**
     * One connection lifecycle: handshake -> device.register -> wait
     * for device.registered -> heartbeat + read loop until the socket
     * dies or heartbeat times out. Throws on any failure; the caller
     * backs off and retries.
     */
    private fun connectOnce(settings: CloudConnectionSettings) {
        val uri = try {
            URI(settings.serverUrl.trim())
        } catch (e: Exception) {
            throw IOException("中控地址无效: ${settings.serverUrl}")
        }
        val scheme = uri.scheme?.lowercase()
            ?: throw IOException("中控地址缺少 ws:// 前缀: ${settings.serverUrl}")
        val secure = when (scheme) {
            "ws", "http" -> false
            "wss", "https" -> true
            else -> throw IOException("不支持的协议 $scheme，请用 ws:// 或 wss://")
        }
        val host = uri.host ?: throw IOException("中控地址缺少主机: ${settings.serverUrl}")
        val port = if (uri.port > 0) uri.port else CloudConnectionSettings.DEFAULT_PORT
        val path = buildString {
            append(uri.rawPath?.ifEmpty { "/" } ?: "/")
            val query = buildList {
                uri.rawQuery?.let { add(it) }
                if (settings.token.isNotEmpty()) {
                    add("token=" + URLEncoder.encode(settings.token, "UTF-8"))
                }
            }
            if (query.isNotEmpty()) append('?').append(query.joinToString("&"))
        }

        val raw = Socket()
        try {
            raw.tcpNoDelay = true
            raw.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            val connected: Socket = if (secure) {
                val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(raw, host, port, true) as SSLSocket
                ssl.soTimeout = CONNECT_TIMEOUT_MS
                ssl.startHandshake() // system trust store; self-signed centers need a real cert
                ssl
            } else {
                raw
            }
            connected.soTimeout = 0 // reader blocks; heartbeat detects a dead peer
            val inp = BufferedInputStream(connected.getInputStream())
            val out = BufferedOutputStream(connected.getOutputStream())
            handshake(host, port, secure, path, inp, out)

            socket = connected
            output = out
            lastSeenAtMs = System.currentTimeMillis()

            // First frame after upgrade: registration. State becomes
            // CONNECTED only after device.registered, so task traffic
            // never races ahead of registration.
            sendFrame(
                OP_TEXT,
                CloudProtocol.encode(
                    CloudProtocol.TYPE_DEVICE_REGISTER,
                    CloudProtocol.deviceRegisterPayload(deviceInfoProvider()),
                ).toByteArray(Charsets.UTF_8),
            )

            val heartbeat = startHeartbeat(settings.heartbeatMs)
            try {
                readLoop(inp)
            } finally {
                heartbeat.interrupt()
            }
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw e
        }
    }

    private fun startHeartbeat(heartbeatMs: Long): Thread =
        thread(name = "cloud-heartbeat", isDaemon = true) {
            val interval = heartbeatMs.coerceIn(
                CloudConnectionSettings.MIN_HEARTBEAT_MS,
                CloudConnectionSettings.MAX_HEARTBEAT_MS,
            )
            try {
                while (running.get() && socket != null) {
                    Thread.sleep(interval)
                    if (!running.get() || socket == null) break
                    // ~2 missed beats (no frame of any kind) = dead peer;
                    // 5s 心跳时约 10-15s 判定断线并快速重连。
                    if (System.currentTimeMillis() - lastSeenAtMs > interval * 2 + 1_000) {
                        lastError = "心跳超时，判定断线"
                        closeSocket()
                        break
                    }
                    runCatching {
                        sendFrame(
                            OP_TEXT,
                            CloudProtocol.encode(CloudProtocol.TYPE_PING, emptyMap())
                                .toByteArray(Charsets.UTF_8),
                        )
                    }.onFailure {
                        closeSocket()
                    }
                }
            } catch (_: InterruptedException) {
                // connection ended
            }
        }

    private fun readLoop(inp: InputStream) {
        var fragments: ByteArrayOutputStream? = null
        while (running.get()) {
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
                OP_PONG -> Unit // lastSeenAtMs already refreshed
                OP_CLOSE -> {
                    runCatching { sendFrame(OP_CLOSE, ByteArray(0)) }
                    break
                }
            }
        }
    }

    private fun onMessage(payload: ByteArray) {
        val text = payload.toString(Charsets.UTF_8)
        val envelope = try {
            CloudProtocol.decode(text)
        } catch (e: CloudProtocol.ProtocolException) {
            send(
                CloudProtocol.TYPE_ERROR,
                CloudProtocol.errorPayload(e.code, e.message ?: "bad frame"),
            )
            return
        }
        when (envelope.type) {
            CloudProtocol.TYPE_DEVICE_REGISTERED -> {
                val registered = CloudProtocol.parseRegistered(envelope.payload)
                connectedSinceMs = System.currentTimeMillis()
                reconnectAttempts = 0
                registeredOnce.set(true)
                lastError = null
                setState(State.CONNECTED, "已连接中控")
                listener.onRegistered(registered)
            }
            CloudProtocol.TYPE_TASK_ASSIGN -> {
                val task = try {
                    CloudProtocol.parseTaskAssign(envelope.payload)
                } catch (e: CloudProtocol.ProtocolException) {
                    send(
                        CloudProtocol.TYPE_ERROR,
                        CloudProtocol.errorPayload(e.code, e.message ?: "bad task.assign"),
                    )
                    return
                }
                listener.onTaskAssign(task)
            }
            CloudProtocol.TYPE_CONTROL_STOP_TASK -> {
                CloudProtocol.parseStopTaskId(envelope.payload)?.let { listener.onStopTask(it) }
            }
            CloudProtocol.TYPE_WORDBANK_SYNC -> {
                val lines = (envelope.payload["lines"] as? List<*>)
                    ?.mapNotNull { it?.toString()?.trim() }?.filter { it.isNotEmpty() }
                    ?: emptyList()
                val version = (envelope.payload["version"] as? Number)?.toInt() ?: 0
                try {
                    val dir = java.io.File("/sdcard/脚本"); dir.mkdirs()
                    java.io.File(dir, "comment-wordbank.txt")
                        .writeText(lines.joinToString("\n") + "\n")
                    java.io.File(dir, "comment-wordbank.meta")
                        .writeText("version=" + version + "\ncount=" + lines.size + "\n")
                } catch (e: Exception) { lastError = "词库落盘失败: " + e.message }
                send(CloudProtocol.TYPE_WORDBANK_SYNCED,
                    mapOf("count" to lines.size, "version" to version))
            }
            CloudProtocol.TYPE_PING -> send(CloudProtocol.TYPE_PONG, emptyMap())
            CloudProtocol.TYPE_PONG -> Unit
            CloudProtocol.TYPE_ERROR -> {
                val code = CloudJson.stringOf(envelope.payload, "code") ?: "ERROR"
                val message = CloudJson.stringOf(envelope.payload, "message") ?: ""
                lastError = "$code: $message"
                if (code == "SESSION_REPLACED") {
                    // Another instance of this device registered; back
                    // off long instead of flapping against it.
                    sessionReplaced.set(true)
                    lastError = "同一设备已在其他实例连接，本实例暂停重连"
                    closeSocket()
                } else if (code in AUTH_ERROR_CODES) {
                    listener.onAuthError(code, message)
                    closeSocket() // server closes too; backoff applies
                }
            }
            else -> send(
                CloudProtocol.TYPE_ERROR,
                CloudProtocol.errorPayload(
                    "UNKNOWN_TYPE",
                    "unknown message type: ${envelope.type}",
                ),
            )
        }
    }

    // ---- RFC 6455 framing (mirrors NetworkHidTransport) ------------------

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
        val hostHeader = if ((secure && port == 443) || (!secure && port == 80)) {
            host
        } else {
            "$host:$port"
        }
        val request = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(hostHeader).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(key).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("\r\n")
        }
        out.write(request.toByteArray(Charsets.US_ASCII))
        out.flush()

        val header = readHttpHeader(inp)
        val statusLine = header.lineSequence().firstOrNull().orEmpty()
        if (!statusLine.contains(" 101")) {
            throw IOException(
                "中控未升级 WebSocket: $statusLine" +
                    if (statusLine.contains("401") || statusLine.contains("403")) {
                        "（检查 token）"
                    } else {
                        ""
                    },
            )
        }
        val accept = header.lineSequence()
            .firstOrNull { it.startsWith("Sec-WebSocket-Accept:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()
        val expected = base64(
            MessageDigest.getInstance("SHA-1")
                .digest((key + WS_GUID).toByteArray(Charsets.US_ASCII)),
        )
        if (accept != expected) throw IOException("Sec-WebSocket-Accept 校验失败")
    }

    private fun readHttpHeader(inp: InputStream): String {
        val buffer = ByteArrayOutputStream()
        var matched = 0 // progress matching \r\n\r\n
        while (buffer.size() < MAX_HEADER_BYTES) {
            val b = inp.read()
            if (b < 0) throw EOFException("中控在握手期间关闭连接")
            buffer.write(b)
            matched = when {
                matched % 2 == 0 && b == '\r'.code -> matched + 1
                matched % 2 == 1 && b == '\n'.code -> matched + 1
                else -> if (b == '\r'.code) 1 else 0
            }
            if (matched == 4) return buffer.toString(Charsets.US_ASCII.name())
        }
        throw IOException("握手响应头过大")
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        val out = output ?: throw IOException("not connected")
        val mask = ByteArray(4).also { random.nextBytes(it) }
        val header = ByteArrayOutputStream()
        header.write(0x80 or opcode) // FIN + opcode; sends are never fragmented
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
                    lenBytes[i] = (len and 0xFF).toByte()
                    len = len ushr 8
                }
                header.write(lenBytes)
            }
        }
        header.write(mask)
        val masked = ByteArray(payload.size) { i ->
            (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        synchronized(writeLock) {
            out.write(header.toByteArray())
            out.write(masked)
            out.flush()
        }
    }

    private data class Frame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

    private fun readFrame(inp: InputStream): Frame? {
        val b0 = inp.read()
        if (b0 < 0) return null
        val b1 = inp.read()
        if (b1 < 0) throw EOFException("truncated frame header")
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
        if (length < 0 || length > MAX_FRAME_BYTES) {
            throw IOException("frame too large: $length")
        }
        val mask = if (masked) ByteArray(4) { readByte(inp).toByte() } else null
        val payload = ByteArray(length.toInt())
        var read = 0
        while (read < payload.size) {
            val n = inp.read(payload, read, payload.size - read)
            if (n < 0) throw EOFException("truncated frame payload")
            read += n
        }
        if (mask != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            }
        }
        return Frame(fin, opcode, payload)
    }

    private fun readByte(inp: InputStream): Int {
        val b = inp.read()
        if (b < 0) throw EOFException("truncated frame")
        return b
    }

    private fun closeSocket() {
        val s = socket
        socket = null
        output = null
        runCatching { s?.close() }
    }

    companion object {
        private const val OP_CONTINUATION = 0x0
        private const val OP_TEXT = 0x1
        private const val OP_BINARY = 0x2
        private const val OP_CLOSE = 0x8
        private const val OP_PING = 0x9
        private const val OP_PONG = 0xA
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val CONNECT_TIMEOUT_MS = 4_000
        private const val MAX_HEADER_BYTES = 16 * 1024
        /** Inline scripts can be large; 16 MiB cap still bounds memory. */
        private const val MAX_FRAME_BYTES = 16L * 1024 * 1024
        private const val SETTINGS_POLL_MS = 5_000L
        private const val SESSION_REPLACED_BACKOFF_MS = 60_000L
        private val AUTH_ERROR_CODES = setOf(
            "PAIRING_INVALID", "AUTH_REQUIRED",
            "TOKEN_REVOKED", "TOKEN_EXPIRED",
        )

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
