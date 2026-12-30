package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import android.os.Bundle
import android.util.Log
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.ServerBundles
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.TunnelDelivery
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.TunnelPeer
import kotlinx.serialization.json.JsonObject
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Splitting of tunnel payloads (debug adapter protocol v1, "Tunnel frames"): a DAP message longer than a part is sent
 * as consecutive `message` frames, `tunnelMore = true` on every part but the last.
 * zh-CN: 隧道载荷的分片 (调试适配器协议 v1, "Tunnel frames"): 长于一个分片的 DAP 消息以连续的 `message` 帧发送, 除最后一片外都带
 * `tunnelMore = true`.
 */
internal object DapTunnelParts {

    /**
     * The plugin's part size (decision T113): far below `MAX_TUNNEL_FRAME_BYTES` (512 KiB) because a Bundle carries the
     * payload as UTF-16, so 64 KiB of ASCII take 128 KiB of the host's oneway binder buffer (about 512 KiB shared by
     * every pending oneway call), and a full part of the ceiling would not fit into one transaction at all.
     * zh-CN: 插件的分片大小 (决策 T113): 远小于 `MAX_TUNNEL_FRAME_BYTES` (512 KiB), 因为 Bundle 以 UTF-16 携带载荷, 64 KiB 的 ASCII 占
     * 宿主 oneway binder 缓冲区 128 KiB (该缓冲区约 512 KiB, 由全部待处理的 oneway 调用共用), 而按上限切出的分片根本放不进一次事务.
     */
    const val PART_BYTES = 64 * 1024

    class Part(val text: String, val bytes: Int)

    /**
     * Splits [text] into parts of at most [maxBytes] UTF-8 bytes without cutting a surrogate pair; an empty text is one
     * empty part.
     * zh-CN: 把 [text] 切成每片最多 [maxBytes] 个 UTF-8 字节的分片, 不拆开代理对; 空文本是一个空分片.
     */
    fun split(text: String, maxBytes: Int = PART_BYTES): List<Part> {
        require(maxBytes >= 4) { "a part must hold any code point" }
        val parts = ArrayList<Part>()
        var start = 0
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val width = if (Character.isHighSurrogate(text[index]) && index + 1 < text.length && Character.isLowSurrogate(text[index + 1])) 2 else 1
            val size = utf8Width(text, index, width)
            if (bytes + size > maxBytes) {
                parts += Part(text.substring(start, index), bytes)
                start = index
                bytes = 0
            }
            bytes += size
            index += width
        }
        parts += Part(text.substring(start), bytes)
        return parts
    }

    /**
     * UTF-8 length of [text]; a lone surrogate counts as 3 bytes.
     * zh-CN: [text] 的 UTF-8 长度; 孤立的代理项按 3 字节计.
     */
    fun utf8Length(text: CharSequence): Long {
        var total = 0L
        var index = 0
        while (index < text.length) {
            val width = if (Character.isHighSurrogate(text[index]) && index + 1 < text.length && Character.isLowSurrogate(text[index + 1])) 2 else 1
            total += utf8Width(text, index, width)
            index += width
        }
        return total
    }

    private fun utf8Width(text: CharSequence, index: Int, width: Int): Int {
        if (width == 2) return 4
        val c = text[index].code
        return when {
            c < 0x80 -> 1
            c < 0x800 -> 2
            else -> 3
        }
    }

}

/**
 * One development connection tunnel as a DAP transport (roadmap P3.6): the host forwards the client's messages as
 * `message` frames ([deliver], called in order on the runtime's lifecycle thread), a reader thread decodes complete
 * messages and hands them to the [DapLink.Handler], a writer thread splits the numbered outgoing messages into parts
 * and delivers them to the [peer] in `seq` order. A part the host's binder buffer cannot take yet is sent again after
 * a short pause; a host that takes nothing for [DapServerLimits.writeStallTimeoutMs] is cut off by the session sweep.
 * The tunnel ends with one `close` frame unless the host closed it or is gone.
 * zh-CN: 作为 DAP 传输的一条开发连接隧道 (路线图 P3.6): 宿主把客户端的消息作为 `message` 帧转发过来 ([deliver], 在运行时的生命周期线程上按序
 * 调用), 读线程解码完整消息并交给 [DapLink.Handler], 写线程把编号后的待发消息切片, 按 `seq` 顺序交给 [peer]. 宿主 binder 缓冲区暂时收不下的
 * 分片稍等后重发; [DapServerLimits.writeStallTimeoutMs] 内一片都收不下的宿主由会话巡检断开. 隧道以一个 `close` 帧结束, 除非是宿主关闭的或
 * 宿主已不在.
 */
internal class DapTunnelLink(
    val tunnelId: Long,
    val peer: TunnelPeer,
    private val maxMessageBytes: Int,
    private val backlogBytes: Long,
    override val label: String,
    private val partBytes: Int = DapTunnelParts.PART_BYTES,
) : DapLink {

    private sealed interface Inbound {
        class Message(val text: String, val bytes: Long) : Inbound
        class Broken(val error: DapFramingException) : Inbound
        data object End : Inbound
    }

    private sealed interface Outgoing {
        class Frame(val bundle: Bundle, val bytes: Int) : Outgoing
        data object Finish : Outgoing
        data object Stop : Outgoing
    }

    private val sendLock = Any()

    /** Guarded by [sendLock]. zh-CN: 受 [sendLock] 保护. */
    private var nextSeq = 1L

    /** Guarded by [sendLock]: false after [closeAfterFlush] or [close]. zh-CN: 受 [sendLock] 保护: [closeAfterFlush] 或 [close] 之后为 false. */
    private var accepting = true

    private val outgoing = LinkedBlockingQueue<Outgoing>()

    private val queuedBytes = AtomicLong()

    private val inLock = Any()

    /** Guarded by [inLock]: the parts of the message that is still arriving. zh-CN: 受 [inLock] 保护: 尚未收齐的消息的已到分片. */
    private val partial = StringBuilder()

    /** Guarded by [inLock]. zh-CN: 受 [inLock] 保护. */
    private var partialBytes = 0L

    /** Guarded by [inLock]: after a message that is too long the rest is ignored. zh-CN: 受 [inLock] 保护: 出现过长消息后忽略其余内容. */
    private var inboundBroken = false

    private val inbound = LinkedBlockingQueue<Inbound>()

    private val inboundBytes = AtomicLong()

    private val closed = AtomicBoolean()

    /** False when the host closed the tunnel or is gone, so no `close` frame is sent. zh-CN: 宿主关闭了隧道或已不在时为 false, 不再发 `close` 帧. */
    private val notifyPeer = AtomicBoolean(true)

    @Volatile
    private var closeCode: String? = null

    @Volatile
    private var closeMessage: String? = null

    private lateinit var handler: DapLink.Handler

    @Volatile
    override var writeStartedAt: Long = 0L
        private set

    override val isOpen: Boolean get() = !closed.get()

    override fun start(handler: DapLink.Handler) {
        this.handler = handler
        Thread({ readLoop() }, "probe-dap-$label-read").apply { isDaemon = true }.start()
        Thread({ writeLoop() }, "probe-dap-$label-write").apply { isDaemon = true }.start()
    }

    /**
     * One `message` frame of the host: [payload] is a DAP message or a part of it, [more] says another part follows.
     * zh-CN: 宿主的一个 `message` 帧: [payload] 是一条 DAP 消息或其中一片, [more] 表示后面还有分片.
     */
    fun deliver(payload: String, more: Boolean) {
        if (closed.get()) return
        var overflow = false
        synchronized(inLock) {
            if (inboundBroken) return
            val size = DapTunnelParts.utf8Length(payload)
            if (partialBytes + size > maxMessageBytes) {
                inboundBroken = true
                val declared = partialBytes + size
                partial.setLength(0)
                partialBytes = 0L
                inbound.offer(
                    Inbound.Broken(
                        DapFramingException(
                            DapFramingException.Kind.TOO_LARGE,
                            "a DAP message of at least $declared bytes exceeds the limit of $maxMessageBytes bytes",
                            declared,
                        ),
                    ),
                )
                return
            }
            partial.append(payload)
            partialBytes += size
            if (more) return
            val total = partialBytes
            val text = partial.toString()
            partial.setLength(0)
            partialBytes = 0L
            if (inboundBytes.get() + total > backlogBytes) {
                overflow = true
            } else {
                inboundBytes.addAndGet(total)
                inbound.offer(Inbound.Message(text, total))
            }
        }
        if (overflow) {
            Log.w(TAG, "Tunnel $label: more than $backlogBytes bytes from the client wait to be handled")
            fail(DebugAdapterContract.ERROR_INTERNAL, BACKLOG_IN_DETAIL)
            close()
        }
    }

    /**
     * The host closed the tunnel: close without answering.
     * zh-CN: 宿主关闭了隧道: 直接关闭, 不回帧.
     */
    fun remoteClosed() {
        notifyPeer.set(false)
        close()
    }

    /**
     * Sets the error the final `close` frame carries; the first error wins.
     * zh-CN: 设置最后的 `close` 帧携带的错误; 以第一次设置的为准.
     */
    fun fail(code: String, message: String?) {
        synchronized(sendLock) {
            if (closeCode != null) return
            closeCode = code
            closeMessage = message
        }
    }

    override fun sendNumbered(message: JsonObject): Long? {
        var overflow = false
        var seq: Long? = null
        synchronized(sendLock) {
            if (!accepting) return null
            val parts = DapTunnelParts.split(DapCodec.encodeText(message, nextSeq), partBytes)
            val total = parts.sumOf { it.bytes.toLong() }
            if (queuedBytes.get() + total > backlogBytes) {
                overflow = true
            } else {
                seq = nextSeq
                nextSeq += 1
                queuedBytes.addAndGet(total)
                parts.forEachIndexed { index, part ->
                    outgoing.offer(Outgoing.Frame(ServerBundles.tunnelMessage(tunnelId, part.text, more = index < parts.lastIndex), part.bytes))
                }
            }
        }
        if (overflow) {
            Log.w(TAG, "Tunnel $label: the host does not take the frames; more than $backlogBytes bytes are waiting")
            fail(DebugAdapterContract.ERROR_INTERNAL, BACKLOG_OUT_DETAIL)
            close()
            return null
        }
        return seq
    }

    override fun closeAfterFlush() {
        synchronized(sendLock) {
            if (!accepting) return
            accepting = false
            outgoing.offer(Outgoing.Finish)
        }
    }

    override fun close() {
        synchronized(sendLock) { accepting = false }
        if (!closed.compareAndSet(false, true)) return
        outgoing.clear()
        queuedBytes.set(0L)
        outgoing.offer(Outgoing.Stop)
        inbound.clear()
        inboundBytes.set(0L)
        inbound.offer(Inbound.End)
        if (!::handler.isInitialized) {
            sendCloseFrame()
            return
        }
        try {
            handler.onClosed()
        } catch (error: RuntimeException) {
            Log.w(TAG, "Tunnel $label: the close handler failed (${error.javaClass.simpleName})")
        }
    }

    private fun readLoop() {
        try {
            while (!closed.get()) {
                when (val next = inbound.take()) {
                    is Inbound.Message -> {
                        inboundBytes.addAndGet(-next.bytes)
                        handler.onMessage(DapCodec.decodeText(next.text))
                    }
                    is Inbound.Broken -> {
                        Log.w(TAG, "Tunnel $label: ${next.error.kind} message (${next.error.message})")
                        handler.onBroken(next.error)
                        closeAfterFlush()
                        return
                    }
                    Inbound.End -> return
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: RuntimeException) {
            Log.w(TAG, "Tunnel $label: the message handler failed (${error.javaClass.simpleName})")
            close()
        }
    }

    private fun writeLoop() {
        try {
            while (true) {
                when (val next = outgoing.take()) {
                    is Outgoing.Frame -> {
                        if (!deliver(next.bundle)) break
                        queuedBytes.addAndGet(-next.bytes.toLong())
                    }
                    Outgoing.Finish -> break
                    Outgoing.Stop -> break
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            writeStartedAt = 0L
        }
        sendCloseFrame()
        close()
    }

    /**
     * Delivers one frame, again after a pause while the host's buffer is full; false when the tunnel closed meanwhile
     * or the host is gone.
     * zh-CN: 交付一帧, 宿主缓冲区已满时稍等后重发; 期间隧道已关闭或宿主已不在时返回 false.
     */
    private fun deliver(frame: Bundle): Boolean {
        writeStartedAt = monotonicMillis().coerceAtLeast(1L)
        var pause = FIRST_RETRY_PAUSE_MS
        try {
            while (!closed.get()) {
                when (peer.postTunnelFrame(frame)) {
                    TunnelDelivery.DELIVERED -> return true
                    TunnelDelivery.GONE -> {
                        notifyPeer.set(false)
                        return false
                    }
                    TunnelDelivery.BUSY -> {
                        Thread.sleep(pause)
                        pause = (pause * 2).coerceAtMost(MAX_RETRY_PAUSE_MS)
                    }
                }
            }
            return false
        } finally {
            writeStartedAt = 0L
        }
    }

    /**
     * Sends the `close` frame once (one attempt), unless the host closed the tunnel or is gone.
     * zh-CN: 发送一次 `close` 帧 (只尝试一次), 除非宿主关闭了隧道或已不在.
     */
    private fun sendCloseFrame() {
        if (!notifyPeer.compareAndSet(true, false)) return
        val result = peer.postTunnelFrame(ServerBundles.tunnelClose(tunnelId, closeCode, closeMessage))
        if (result != TunnelDelivery.DELIVERED) Log.w(TAG, "Tunnel $label: the close frame was not delivered ($result)")
    }

    private companion object {

        const val TAG = "ProbeDapTunnel"

        const val FIRST_RETRY_PAUSE_MS = 5L

        const val MAX_RETRY_PAUSE_MS = 200L

        const val BACKLOG_IN_DETAIL = "${DapTexts.PREFIX} the client sent more than the tunnel buffers before the plugin handled it"

        const val BACKLOG_OUT_DETAIL = "${DapTexts.PREFIX} AutoJs6 did not take the tunnel frames of the plugin in time"

    }

}
