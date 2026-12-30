package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import android.util.Log
import kotlinx.serialization.json.JsonObject
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Monotonic milliseconds for deadlines (not wall-clock time).
 * zh-CN: 用于期限的单调毫秒数 (不是墙上时间).
 */
internal fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L

/**
 * One TCP connection of a DAP client: a reader thread decodes frames and hands them to the [DapLink.Handler], a writer thread
 * sends numbered messages in `seq` order. Outgoing frames wait in a queue capped at [backlogBytes]; a client that does
 * not read is cut off instead of filling the plugin's memory.
 * zh-CN: DAP 客户端的一个 TCP 连接: 读线程解码帧并交给 [DapLink.Handler], 写线程按 `seq` 顺序发送编号后的消息. 待发帧排在上限为 [backlogBytes]
 * 的队列里; 不读取的客户端会被断开, 而不是占满插件的内存.
 */
internal class DapConnection(
    private val socket: Socket,
    private val maxMessageBytes: Int,
    private val backlogBytes: Long,
    private val lingerMs: Long,
    override val label: String,
) : DapLink {

    private sealed interface Outgoing {
        class Frame(val bytes: ByteArray) : Outgoing
        data object Finish : Outgoing
        data object Stop : Outgoing
    }

    private val sendLock = Any()

    /** Guarded by [sendLock]. zh-CN: 受 [sendLock] 保护. */
    private var nextSeq = 1L

    /** Guarded by [sendLock]: false after [closeAfterFlush] or [close]. zh-CN: 受 [sendLock] 保护: [closeAfterFlush] 或 [close] 之后为 false. */
    private var accepting = true

    private val queue = LinkedBlockingQueue<Outgoing>()

    private val queuedBytes = AtomicLong()

    private val closed = AtomicBoolean()

    private lateinit var handler: DapLink.Handler

    private lateinit var reader: Thread

    private lateinit var writer: Thread

    /**
     * When the current socket write started (monotonic ms), 0 when the writer is not inside a write.
     * zh-CN: 当前这次套接字写入开始的时间 (单调毫秒), 写线程不在写入中时为 0.
     */
    @Volatile
    override var writeStartedAt: Long = 0L
        private set

    override val isOpen: Boolean get() = !closed.get()

    override fun start(handler: DapLink.Handler) {
        this.handler = handler
        reader = Thread({ readLoop() }, "probe-dap-$label-read").apply { isDaemon = true }
        writer = Thread({ writeLoop() }, "probe-dap-$label-write").apply { isDaemon = true }
        writer.start()
        reader.start()
    }

    /**
     * Numbers and queues [message] and returns its `seq`; null when the connection no longer sends (closing, closed, or
     * the backlog is full, which closes it).
     * zh-CN: 为 [message] 编号并排队, 返回其 `seq`; 连接不再发送时 (正在关闭, 已关闭, 或积压已满并因此关闭) 返回 null.
     */
    override fun sendNumbered(message: JsonObject): Long? {
        var overflow = false
        var seq: Long? = null
        synchronized(sendLock) {
            if (!accepting) return null
            val frame = DapWire.encode(DapCodec.encode(message, nextSeq))
            if (queuedBytes.get() + frame.size > backlogBytes) {
                overflow = true
            } else {
                seq = nextSeq
                nextSeq += 1
                queuedBytes.addAndGet(frame.size.toLong())
                queue.offer(Outgoing.Frame(frame))
            }
        }
        if (overflow) {
            Log.w(TAG, "Connection $label: the client does not read; more than $backlogBytes bytes are waiting")
            close()
            return null
        }
        return seq
    }

    /**
     * Sends what is queued, ends the output (the client reads EOF) and closes once the client closes too, at most
     * [lingerMs] later.
     * zh-CN: 发出已排队的内容, 结束输出 (客户端读到 EOF), 客户端也关闭后关闭连接, 最迟 [lingerMs] 之后.
     */
    override fun closeAfterFlush() {
        synchronized(sendLock) {
            if (!accepting) return
            accepting = false
            queue.offer(Outgoing.Finish)
        }
    }

    override fun close() {
        synchronized(sendLock) { accepting = false }
        if (!closed.compareAndSet(false, true)) return
        // On Android 7 close() neither wakes a thread blocked in a socket write nor releases the socket while that
        // write lasts, so a client that stops reading would keep both sides stuck. Shutting the socket down wakes the
        // blocked reader and writer first; when the writer is stuck, linger 0 turns the close into a reset.
        // zh-CN: Android 7 上 close() 既不唤醒阻塞在套接字写入里的线程, 也不在这次写入期间释放套接字, 停止读取的客户端会让两端一直卡住.
        // 先 shutdown 套接字以唤醒阻塞的读写线程; 写线程卡住时用 linger 0 让关闭变成重置.
        if (writeStartedAt != 0L) runCatching { socket.setSoLinger(true, 0) }
        runCatching { socket.shutdownInput() }
        runCatching { socket.shutdownOutput() }
        runCatching { socket.close() }
        queue.clear()
        queuedBytes.set(0L)
        queue.offer(Outgoing.Stop)
        try {
            handler.onClosed()
        } catch (error: RuntimeException) {
            Log.w(TAG, "Connection $label: the close handler failed (${error.javaClass.simpleName})")
        }
    }

    private fun readLoop() {
        val frames = try {
            DapFrameReader(socket.getInputStream(), maxMessageBytes)
        } catch (_: IOException) {
            close()
            return
        }
        try {
            while (!closed.get()) {
                val body = frames.read() ?: break
                handler.onMessage(DapCodec.decode(body))
            }
        } catch (error: DapFramingException) {
            if (!closed.get()) {
                Log.w(TAG, "Connection $label: ${error.kind} frame (${error.message})")
                if (error.kind == DapFramingException.Kind.TRUNCATED) {
                    close()
                    return
                }
                handler.onBroken(error)
                closeAfterFlush()
                drainInput()
                return
            }
        } catch (_: IOException) {
            // Reset by the client or closed here. zh-CN: 客户端重置连接, 或在此处已关闭.
        } catch (error: RuntimeException) {
            Log.w(TAG, "Connection $label: the message handler failed (${error.javaClass.simpleName})")
        }
        close()
    }

    /**
     * After a broken frame the stream position is lost: discard what the client still sends until it closes, so the
     * socket does not reset before the client has read the last messages. The writer closes it after [lingerMs].
     * zh-CN: 坏帧之后流的位置已丢失: 丢弃客户端还在发送的内容直到它关闭, 避免客户端读到最后几条消息之前连接被重置. 写线程在 [lingerMs] 后关闭它.
     */
    private fun drainInput() {
        val buffer = ByteArray(DRAIN_BUFFER_BYTES)
        try {
            val input = socket.getInputStream()
            socket.soTimeout = lingerMs.toInt().coerceAtLeast(1)
            while (!closed.get() && input.read(buffer) >= 0) {
                // Discard. zh-CN: 丢弃.
            }
        } catch (_: SocketTimeoutException) {
            // The writer closes the connection. zh-CN: 由写线程关闭连接.
        } catch (_: IOException) {
            // Closed. zh-CN: 已关闭.
        }
        close()
    }

    private fun writeLoop() {
        val output = try {
            BufferedOutputStream(socket.getOutputStream(), WRITE_BUFFER_BYTES)
        } catch (_: IOException) {
            close()
            return
        }
        try {
            while (true) {
                when (val next = queue.take()) {
                    is Outgoing.Frame -> {
                        writeStartedAt = monotonicMillis().coerceAtLeast(1L)
                        output.write(next.bytes)
                        queuedBytes.addAndGet(-next.bytes.size.toLong())
                        if (queue.isEmpty()) output.flush()
                        writeStartedAt = 0L
                    }
                    Outgoing.Finish -> {
                        writeStartedAt = monotonicMillis().coerceAtLeast(1L)
                        output.flush()
                        writeStartedAt = 0L
                        runCatching { socket.shutdownOutput() }
                        // Give the client time to read and close; the reader then sees EOF and closes first.
                        // zh-CN: 留时间让客户端读完并关闭; 读线程随后读到 EOF 并先行关闭.
                        reader.join(lingerMs)
                        break
                    }
                    Outgoing.Stop -> break
                }
            }
        } catch (_: IOException) {
            // The client went away. zh-CN: 客户端已离开.
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            writeStartedAt = 0L
        }
        close()
    }

    private companion object {

        const val TAG = "ProbeDapConnection"

        const val WRITE_BUFFER_BYTES = 64 * 1024

        const val DRAIN_BUFFER_BYTES = 16 * 1024

    }

}
