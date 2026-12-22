package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Where the body of an HTTP message ends (RFC 9112 section 6.3): the next message of a connection that stays open begins
 * right after it.
 * zh-CN: HTTP 消息的正文到哪里结束 (RFC 9112 第 6.3 节): 保持打开的连接上, 下一条消息紧接其后.
 */
internal sealed interface HttpBody {

    data object None : HttpBody

    data class Length(val bytes: Long) : HttpBody

    data object Chunked : HttpBody

    /**
     * Up to the end of the stream, or the end cannot be told.
     * zh-CN: 直到流结束, 或无法判断在哪里结束.
     */
    data object Rest : HttpBody

    /** Forwards the body as it is. zh-CN: 原样转发正文. */
    @Throws(IOException::class)
    fun forward(input: InputStream, output: OutputStream, maxLineBytes: Int) {
        when (this) {
            None -> Unit
            is Length -> copyBytes(input, output, bytes)
            Chunked -> copyChunks(input, output, maxLineBytes)
            Rest -> copyRest(input, output)
        }
    }

    companion object {

        private const val BUFFER_BYTES = 64 * 1024

        private const val LINE_FEED = 10

        /** CR LF. zh-CN: 回车换行. */
        private const val LINE_END_BYTES = 2

        private const val MAX_LENGTH_DIGITS = 18

        private const val MAX_CHUNK_DIGITS = 15

        /**
         * The body of a request. After `CONNECT` or an upgrade to another protocol the bytes need not be HTTP any more.
         * zh-CN: 请求的正文. `CONNECT` 或升级到其他协议之后的字节不一定还是 HTTP.
         */
        fun ofRequest(head: HttpHead): HttpBody =
            if (head.method == "CONNECT" || head.header("upgrade") != null) Rest else declared(head, None)

        /** The body of the answer to a [method] request. zh-CN: 对 [method] 请求的应答的正文. */
        fun ofAnswer(head: HttpHead, method: String?): HttpBody {
            val status = head.status ?: return Rest
            return when {
                status == 101 || method == "CONNECT" -> Rest
                method == "HEAD" || status in 100..199 || status == 204 || status == 304 -> None
                else -> declared(head, Rest)
            }
        }

        private fun declared(head: HttpHead, otherwise: HttpBody): HttpBody {
            val codings = head.headers("transfer-encoding")
            val lengths = head.headers("content-length").distinct()
            if (codings.isEmpty() && lengths.isEmpty()) return otherwise
            if (codings.isNotEmpty()) {
                val last = codings.last().substringAfterLast(',').trim()
                return if (lengths.isEmpty() && last.equals("chunked", ignoreCase = true)) Chunked else Rest
            }
            val digits = lengths.singleOrNull()?.takeIf { text -> text.length in 1..MAX_LENGTH_DIGITS && text.all { it in '0'..'9' } } ?: return Rest
            val bytes = digits.toLong()
            return if (bytes == 0L) None else Length(bytes)
        }

        /** Copies until the stream ends. zh-CN: 复制到流结束. */
        @Throws(IOException::class)
        fun copyRest(input: InputStream, output: OutputStream) {
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) return
                output.write(buffer, 0, read)
            }
        }

        private fun copyBytes(input: InputStream, output: OutputStream, count: Long) {
            val buffer = ByteArray(minOf(count, BUFFER_BYTES.toLong()).toInt())
            var left = count
            while (left > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (read < 0) throw EOFException("the stream ended inside an HTTP body")
                output.write(buffer, 0, read)
                left -= read
            }
        }

        private fun copyChunks(input: InputStream, output: OutputStream, maxLineBytes: Int) {
            while (true) {
                val line = readLine(input, maxLineBytes)
                output.write(line)
                val digits = String(line, Charsets.ISO_8859_1).substringBefore(';').trim()
                val size = digits.takeIf { it.length in 1..MAX_CHUNK_DIGITS }?.toLongOrNull(16)?.takeIf { it >= 0 && digits[0].isLetterOrDigit() }
                    ?: throw IOException("bad HTTP chunk size")
                if (size == 0L) break
                copyBytes(input, output, size + LINE_END_BYTES)
            }
            // The trailers end with an empty line. zh-CN: 尾部字段以空行结束.
            do {
                val line = readLine(input, maxLineBytes)
                output.write(line)
            } while (line.size > LINE_END_BYTES)
        }

        private fun readLine(input: InputStream, maxBytes: Int): ByteArray {
            val line = ByteArrayOutputStream(32)
            while (true) {
                val byte = input.read()
                if (byte < 0) throw EOFException("the stream ended inside an HTTP body")
                line.write(byte)
                if (byte == LINE_FEED) return line.toByteArray()
                if (line.size() >= maxBytes) throw IOException("an HTTP line exceeds $maxBytes bytes")
            }
        }

    }

}

/**
 * The plain HTTP of one relay connection (roadmap P3.7, Q238): every byte goes through unchanged, but both directions are
 * followed message by message, so a WebSocket upgrade that comes later on the connection is found. Clients with a
 * connection pool (Java `HttpClient`, OkHttp) send it on the connection that read `/json/list`. [requests] runs on the
 * connection's thread and [answers] on a second one; [release] waits until the front end has every answer before the
 * upgrade. A request whose end cannot be told (another protocol, `CONNECT`, contradicting lengths) makes the rest of the
 * connection blind, as all of it was before Q238.
 * zh-CN: 一个中继连接上的普通 HTTP (路线图 P3.7, Q238): 每个字节原样通过, 但两个方向都按消息跟踪, 从而认出连接上后来的 WebSocket 升级请求. 带连接池的
 * 客户端 (Java `HttpClient`, OkHttp) 会把它发在读取过 `/json/list` 的连接上. [requests] 在连接的线程上运行, [answers] 在另一个线程上运行;
 * [release] 等到前端收齐升级之前的全部应答. 结尾无法判断的请求 (其他协议, `CONNECT`, 互相矛盾的长度) 使该连接的余下部分不再解析, 即 Q238 之前整条连接的
 * 做法.
 */
internal class RelayPassThrough(
    private val clientIn: BufferedInputStream,
    private val clientOut: OutputStream,
    private val upstreamIn: BufferedInputStream,
    private val upstreamOut: OutputStream,
    private val maxHeadBytes: Int,
    /**
     * Told when a request head begins (true) and when it was read (false): only then the front end has to be quick.
     * zh-CN: 请求头开始 (true) 与读完 (false) 时收到通知: 只在这期间前端必须及时发送.
     */
    private val onHead: (Boolean) -> Unit = {},
) {

    private val lock = ReentrantLock()

    private val changed = lock.newCondition()

    /** Guarded by [lock]: the methods of requests without a whole answer yet. zh-CN: 受 [lock] 保护: 尚未收齐应答的请求的方法. */
    private val pending = ArrayDeque<String>()

    /** Guarded by [lock]: an answer is being written. zh-CN: 受 [lock] 保护: 正在写出一个应答. */
    private var answering = false

    /** Guarded by [lock]: the rest of the requests is copied unread. zh-CN: 受 [lock] 保护: 余下的请求不再解析. */
    private var blind = false

    /** Guarded by [lock]: [answers] ended. zh-CN: 受 [lock] 保护: [answers] 已结束. */
    private var ended = false

    /** Guarded by [lock]. zh-CN: 受 [lock] 保护. */
    private var released = false

    /** The connection went on without this pass-through. zh-CN: 连接已不再经过这里. */
    val isReleased: Boolean get() = lock.withLock { released }

    /**
     * Forwards [first] and every request after it. Returns the head of a WebSocket upgrade, which is not forwarded, or null
     * when the front end's stream ends.
     * zh-CN: 转发 [first] 及其后的每个请求. 返回 WebSocket 升级请求的头 (不转发); 前端的流结束时返回 null.
     */
    @Throws(IOException::class)
    fun requests(first: HttpHead): HttpHead? {
        var head = first
        while (true) {
            val body = HttpBody.ofRequest(head)
            lock.withLock {
                pending.addLast(head.method)
                if (body == HttpBody.Rest) blind = true
            }
            upstreamOut.write(head.bytes)
            body.forward(clientIn, upstreamOut, maxHeadBytes)
            if (body == HttpBody.Rest) return null
            head = nextHead() ?: return null
            if (head.isWebSocketUpgrade) return head
        }
    }

    /** Waits for the next request without a limit, then reads its head. zh-CN: 不限时地等待下一个请求, 然后读取它的头. */
    private fun nextHead(): HttpHead? {
        while (true) {
            clientIn.mark(1)
            val byte = clientIn.read()
            if (byte < 0) return null
            // Empty lines before a request are allowed (RFC 9112 section 2.2). zh-CN: 请求之前允许有空行 (RFC 9112 第 2.2 节).
            if (byte == CR || byte == LF) {
                upstreamOut.write(byte)
                continue
            }
            clientIn.reset()
            onHead(true)
            return HttpHead.read(clientIn, maxHeadBytes).also { onHead(false) }
        }
    }

    /** Forwards the answers until the Inspector's stream ends. zh-CN: 转发应答, 直到 Inspector 的流结束. */
    @Throws(IOException::class)
    fun answers() {
        try {
            while (true) {
                val head = HttpHead.read(upstreamIn, maxHeadBytes) ?: return
                val method = lock.withLock {
                    if (released) return
                    answering = true
                    pending.firstOrNull()
                }
                clientOut.write(head.bytes)
                val body = HttpBody.ofAnswer(head, method)
                body.forward(upstreamIn, clientOut, maxHeadBytes)
                if (body == HttpBody.Rest) return
                val interim = head.status in 100..199
                val rest = lock.withLock {
                    answering = false
                    if (!interim) pending.removeFirstOrNull()
                    changed.signalAll()
                    blind && pending.isEmpty()
                }
                if (rest) return HttpBody.copyRest(upstreamIn, clientOut)
            }
        } finally {
            lock.withLock {
                ended = true
                changed.signalAll()
            }
        }
    }

    /**
     * Waits until the front end has the answer to every request before, then takes the connection out of this
     * pass-through; false when the answers do not come in time or the Inspector ended the connection.
     * zh-CN: 等到前端收齐此前每个请求的应答, 然后让连接不再经过这里; 应答没有及时到齐或 Inspector 结束了连接时返回 false.
     */
    fun release(timeoutMs: Int): Boolean = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
        while (!ended && (answering || pending.isNotEmpty())) {
            if (left <= 0) return@withLock false
            left = changed.awaitNanos(left)
        }
        released = !ended
        released
    }

    private companion object {
        const val CR = 13
        const val LF = 10
    }

}
