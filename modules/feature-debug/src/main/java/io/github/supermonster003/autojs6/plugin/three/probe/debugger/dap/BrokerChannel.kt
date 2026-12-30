package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Log
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.BrokerInfo
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.HostBroker
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract
import org.autojs.plugin.debug.adapter.api.IDebugHostCallback
import org.autojs.plugin.debug.adapter.api.IDebugHostEventSink
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The answer of one broker call: the result object, or the broker's error code and text (debug adapter protocol v1,
 * "Broker Errors"), or one of the local codes of [BrokerChannel].
 * zh-CN: 一次代理调用的应答: 结果对象, 或代理的错误码与文字 (调试适配器协议 v1, "Broker Errors"), 或 [BrokerChannel] 的本地错误码.
 */
internal sealed interface BrokerReply {

    data class Ok(val result: JsonObject) : BrokerReply

    data class Failed(val code: String, val message: String) : BrokerReply

}

/**
 * One debug event of the broker (debug adapter protocol v1, "Debug event envelope"); [sessionId] is null while no
 * session controls the target.
 * zh-CN: 代理的一个调试事件 (调试适配器协议 v1, "Debug event envelope"); 没有会话控制该目标时 [sessionId] 为 null.
 */
internal data class BrokerEvent(
    val type: String,
    val targetId: String?,
    val sessionId: Int?,
    val sequence: Long,
    val body: JsonObject,
    val droppedCount: Int,
)

/**
 * The plugin side of one host broker (roadmap P3.3): calls `dispatch` for every DAP session, keeps each session within
 * the broker's call and session ceilings, moves large arguments and results through pipes, and receives the debug
 * events of the single subscribed sink.
 *
 * Calls of one session are sent in the order they were made, at most `maxConcurrentCalls` at a time; further calls wait
 * in the session's queue. A session that makes its first call while `maxSessions` sessions are open (closing ones
 * included) waits until one of them is closed, so the broker never answers `too_many_sessions`. Answers and events
 * are handed over on one delivery thread in the order they arrive.
 *
 * zh-CN: 一个宿主代理在插件侧的通道 (路线图 P3.3): 为每个 DAP 会话调用 `dispatch`, 让每个会话不超过代理的调用上限与会话上限, 大参数与大结果
 * 经管道传递, 并接收唯一订阅者的调试事件.
 *
 * 同一会话的调用按发起顺序发送, 同时最多 `maxConcurrentCalls` 个, 其余在该会话的队列里等待. 已有 `maxSessions` 个会话开着 (包括正在关闭的)
 * 时, 新会话的第一个调用要等其中一个关闭, 所以代理不会回复 `too_many_sessions`. 应答与事件在同一个投递线程上按到达顺序交出.
 */
internal class BrokerChannel(
    private val host: HostBroker,
    private val onEvent: (BrokerEvent) -> Unit,
) {

    val info: BrokerInfo get() = host.info

    val isAlive: Boolean get() = !closed && host.isAlive

    private val lock = Any()

    private val requestIds = AtomicLong(1)

    /** Written under [lock]. zh-CN: 在 [lock] 内写入. */
    @Volatile
    private var closed = false

    /** Guarded by [lock]: only `session.close` is still sent. zh-CN: 受 [lock] 保护: 只再发送 `session.close`. */
    private var finishing = false

    /** Guarded by [lock], in the order the sessions were opened. zh-CN: 受 [lock] 保护, 按会话打开的顺序. */
    private val lanes = LinkedHashMap<Int, Lane>()

    /** Guarded by [lock]: calls handed to the broker and not answered yet. zh-CN: 受 [lock] 保护: 已交给代理且尚未应答的调用. */
    private val pending = HashMap<Long, Call>()

    private val sender: ExecutorService = Executors.newSingleThreadExecutor { task -> daemon(task, "probe-broker-send") }

    private val delivery: ExecutorService = Executors.newSingleThreadExecutor { task -> daemon(task, "probe-broker-delivery") }

    private val pipes: ExecutorService = Executors.newCachedThreadPool { task -> daemon(task, "probe-broker-pipe") }

    private class Call(
        val requestId: Long,
        val sessionId: Int,
        val method: String,
        val argumentsJson: String,
        val argumentsBytes: Int,
        val clientName: String?,
        val onReply: (BrokerReply) -> Unit,
    ) {
        var lane: Lane? = null
    }

    private class Lane(val sessionId: Int) {
        /** The broker knows this session (it counts toward `maxSessions`). zh-CN: 代理已知道该会话 (计入 `maxSessions`). */
        var active = false
        var inFlight = 0
        val queue = ArrayDeque<Call>()
        var closeRequested = false
    }

    private val callback = object : IDebugHostCallback.Stub() {
        override fun onResponse(response: Bundle?) {
            if (response == null) return
            // Read the envelope on the Binder thread; the result itself is read on the delivery thread.
            // zh-CN: 信封在 Binder 线程上读取; 结果本身在投递线程上读取.
            val requestId = response.getLong(DebugAdapterContract.KEY_REQUEST_ID, -1L)
            val ok = response.getBoolean(DebugAdapterContract.KEY_RESPONSE_OK, false)
            val code = response.getString(DebugAdapterContract.KEY_ERROR_CODE)
            val message = response.getString(DebugAdapterContract.KEY_ERROR_MESSAGE)
            val json = response.getString(DebugAdapterContract.KEY_RESPONSE_RESULT_JSON)
            val fd = response.fileDescriptor(DebugAdapterContract.KEY_RESPONSE_RESULT_FD)
            val payloadBytes = response.getLong(DebugAdapterContract.KEY_PAYLOAD_BYTES, -1L)
            val accepted = execute(delivery) {
                val reply = if (ok) {
                    readResult(json, fd, payloadBytes)
                } else {
                    fd.closeQuietly()
                    BrokerReply.Failed(code ?: DebugAdapterContract.ERROR_INTERNAL, message.orEmpty())
                }
                complete(requestId, reply)
            }
            if (!accepted) fd.closeQuietly()
        }
    }

    private val sink = object : IDebugHostEventSink.Stub() {
        override fun onEvent(event: Bundle?) {
            if (event == null) return
            val type = event.getString(DebugAdapterContract.KEY_DEBUG_EVENT_TYPE) ?: return
            val targetId = event.getString(DebugAdapterContract.KEY_DEBUG_EVENT_TARGET_ID)
            val sessionId = if (event.containsKey(DebugAdapterContract.KEY_DEBUG_EVENT_SESSION_ID)) {
                event.getInt(DebugAdapterContract.KEY_DEBUG_EVENT_SESSION_ID)
            } else {
                null
            }
            val sequence = event.getLong(DebugAdapterContract.KEY_DEBUG_EVENT_SEQUENCE, 0L)
            val body = event.getString(DebugAdapterContract.KEY_DEBUG_EVENT_BODY_JSON)
            val dropped = event.getInt(DebugAdapterContract.KEY_DEBUG_EVENT_DROPPED_COUNT, 0)
            execute(delivery) {
                val parsed = BrokerEvent(type, targetId, sessionId, sequence, parseObject(body) ?: DapCodec.EMPTY, dropped)
                try {
                    this@BrokerChannel.onEvent(parsed)
                } catch (error: RuntimeException) {
                    Log.w(TAG, "A debug event handler failed (${error.javaClass.simpleName})")
                }
            }
        }
    }

    /**
     * Subscribes the event sink; false when the host cannot be reached (the channel is then closed).
     * zh-CN: 订阅事件接收端; 宿主无法到达时返回 false (此时通道已关闭).
     */
    fun start(): Boolean {
        val subscribed = try {
            synchronized(SUBSCRIBERS) {
                host.remote.subscribe(sink)
                SUBSCRIBERS[host.remote.asBinder()] = WeakReference(this)
            }
            true
        } catch (error: RemoteException) {
            Log.w(TAG, "subscribe failed (${error.javaClass.simpleName})")
            false
        } catch (error: RuntimeException) {
            Log.w(TAG, "subscribe failed (${error.javaClass.simpleName})")
            false
        }
        if (!subscribed) close()
        return subscribed
    }

    /**
     * Calls [method] for DAP session [sessionId]; [onReply] runs exactly once on the delivery thread, never inside this
     * call.
     * zh-CN: 为 DAP 会话 [sessionId] 调用 [method]; [onReply] 在投递线程上恰好执行一次, 不会在本方法内执行.
     */
    fun call(sessionId: Int, method: String, arguments: JsonObject, clientName: String?, onReply: (BrokerReply) -> Unit) {
        val json = if (arguments.isEmpty()) "" else DapJson.encodeToString(JsonObject.serializer(), arguments)
        val bytes = json.encodeToByteArray().size
        if (bytes > info.maxPayloadBytes) {
            deliver(onReply, BrokerReply.Failed(DebugAdapterContract.DEBUG_ERROR_PAYLOAD_TOO_LARGE, "the request is larger than ${info.maxPayloadBytes} bytes"))
            return
        }
        val refusal = synchronized(lock) {
            val lane = lanes[sessionId]
            when {
                closed || finishing -> BrokerReply.Failed(LOCAL_HOST_UNAVAILABLE, "AutoJs6 is not connected")
                lane?.closeRequested == true -> BrokerReply.Failed(LOCAL_SESSION_CLOSED, "the DAP session has ended")
                else -> {
                    val target = lane ?: Lane(sessionId).also {
                        it.active = lanes.values.count(Lane::active) < info.maxSessions
                        lanes[sessionId] = it
                    }
                    target.queue.addLast(Call(requestIds.getAndIncrement(), sessionId, method, json, bytes, clientName, onReply))
                    pumpLocked(target)
                    null
                }
            }
        }
        refusal?.let { deliver(onReply, it) }
    }

    /**
     * Ends session [sessionId] at the broker (`session.close`, sent before anything still queued, which fails with
     * [LOCAL_SESSION_CLOSED]); nothing is sent when the broker never saw the session. Calling it again does nothing.
     * zh-CN: 在代理上结束会话 [sessionId] (`session.close`, 排在仍在排队的调用之前, 那些调用以 [LOCAL_SESSION_CLOSED] 失败); 代理从未见过该会话时
     * 什么也不发. 重复调用无效果.
     */
    fun closeSession(sessionId: Int) {
        val dropped = ArrayList<Call>()
        var finished = false
        synchronized(lock) {
            val lane = lanes[sessionId] ?: return
            if (lane.closeRequested) return
            lane.closeRequested = true
            dropped += lane.queue
            lane.queue.clear()
            if (!lane.active || closed) {
                lanes.remove(sessionId)
                activateWaitingLocked()
                finished = finishing && lanes.isEmpty()
            } else {
                val close = Call(requestIds.getAndIncrement(), sessionId, DebugAdapterContract.METHOD_SESSION_CLOSE, "", 0, null) { }
                lane.queue.addFirst(close)
                pumpLocked(lane)
            }
        }
        for (call in dropped) deliver(call.onReply, BrokerReply.Failed(LOCAL_SESSION_CLOSED, "the DAP session has ended"))
        if (finished) close()
    }

    /**
     * The endpoint stops: closes every session at the broker, then the channel once the broker has answered them all.
     * The caller schedules [close] as a fallback.
     * zh-CN: 端点停止: 在代理上关闭每个会话, 代理全部应答后关闭通道. 调用方另外安排 [close] 作为后备.
     */
    fun finish() {
        val sessionIds = synchronized(lock) {
            if (closed) return
            finishing = true
            lanes.keys.toList()
        }
        for (id in sessionIds) closeSession(id)
        val empty = synchronized(lock) { lanes.isEmpty() }
        if (empty) close()
    }

    /**
     * Closes the channel at once: unanswered calls fail with [LOCAL_HOST_UNAVAILABLE] and the sink is unsubscribed when
     * the host is still alive and the broker still holds this channel's sink. The broker holds one sink and
     * `subscribe(null)` clears whichever it holds, so the late unsubscribe of a listener that was restarted (the endpoint
     * closes its channel after the linger time, while the new endpoint already subscribed) must not clear the sink of
     * the channel that followed it: otherwise every later session of that listener sees no events and stalls after
     * `initialized` (roadmap P7.1, found on API 35 phones).
     * zh-CN: 立即关闭通道: 未应答的调用以 [LOCAL_HOST_UNAVAILABLE] 失败; 宿主仍存活且代理仍持有本通道的接收端时取消订阅. 代理只持有一个
     * 接收端, `subscribe(null)` 清除的是它当前持有的那个, 所以重启后的监听迟到的取消订阅 (端点在驻留时间之后才关闭通道, 而新端点已经订阅) 不能清除
     * 接替它的通道的接收端, 否则该监听之后的每个会话都收不到事件, 停在 `initialized` 之后 (路线图 P7.1, 在 API 35 手机上发现).
     */
    fun close() {
        val abandoned = synchronized(lock) {
            if (closed) return
            closed = true
            val calls = ArrayList<Call>(pending.values)
            for (lane in lanes.values) calls += lane.queue
            pending.clear()
            lanes.clear()
            calls
        }
        execute(sender) {
            try {
                synchronized(SUBSCRIBERS) {
                    val binder = host.remote.asBinder()
                    if (SUBSCRIBERS[binder]?.get() === this) {
                        SUBSCRIBERS.remove(binder)
                        if (host.isAlive) host.remote.subscribe(null)
                    }
                }
            } catch (_: RemoteException) {
            } catch (_: RuntimeException) {
            }
        }
        for (call in abandoned) deliver(call.onReply, BrokerReply.Failed(LOCAL_HOST_UNAVAILABLE, "AutoJs6 is not connected"))
        sender.shutdown()
        delivery.shutdown()
        pipes.shutdown()
    }

    /** Called under [lock]. zh-CN: 在 [lock] 内调用. */
    private fun pumpLocked(lane: Lane) {
        if (!lane.active || closed) return
        while (lane.inFlight < info.maxConcurrentCalls) {
            val call = lane.queue.removeFirstOrNull() ?: return
            call.lane = lane
            lane.inFlight++
            pending[call.requestId] = call
            // Handing over under the lock keeps the order of the session's calls. zh-CN: 在锁内交出, 保持会话调用的顺序.
            if (!execute(sender) { dispatchNow(call) }) {
                pending.remove(call.requestId)
                lane.inFlight--
                deliver(call.onReply, BrokerReply.Failed(LOCAL_HOST_UNAVAILABLE, "AutoJs6 is not connected"))
            }
        }
    }

    /** Called under [lock]. zh-CN: 在 [lock] 内调用. */
    private fun activateWaitingLocked() {
        var open = lanes.values.count(Lane::active)
        for (lane in lanes.values) {
            if (open >= info.maxSessions) return
            if (!lane.active) {
                lane.active = true
                open++
                pumpLocked(lane)
            }
        }
    }

    /** Runs on the sender thread. zh-CN: 在发送线程上执行. */
    private fun dispatchNow(call: Call) {
        if (closed) return
        val request = Bundle().apply {
            putLong(DebugAdapterContract.KEY_REQUEST_ID, call.requestId)
            putInt(DebugAdapterContract.KEY_REQUEST_SESSION_ID, call.sessionId)
            putString(DebugAdapterContract.KEY_REQUEST_METHOD, call.method)
            call.clientName?.let { putString(DebugAdapterContract.KEY_REQUEST_CLIENT_NAME, it) }
        }
        var readSide: ParcelFileDescriptor? = null
        try {
            if (call.argumentsBytes > info.maxInlineJsonBytes) {
                val pipe = ParcelFileDescriptor.createPipe()
                readSide = pipe[0]
                request.putParcelable(DebugAdapterContract.KEY_REQUEST_ARGUMENTS_FD, pipe[0])
                request.putLong(DebugAdapterContract.KEY_PAYLOAD_BYTES, call.argumentsBytes.toLong())
                writePipe(pipe[1], call.argumentsJson.encodeToByteArray())
            } else if (call.argumentsJson.isNotEmpty()) {
                request.putString(DebugAdapterContract.KEY_REQUEST_ARGUMENTS_JSON, call.argumentsJson)
            }
            host.remote.dispatch(request, callback)
        } catch (error: IOException) {
            Log.w(TAG, "${call.method}: no pipe for the arguments (${error.javaClass.simpleName})")
            failLater(call, BrokerReply.Failed(DebugAdapterContract.ERROR_INTERNAL, "the request could not be handed to AutoJs6"))
        } catch (error: RemoteException) {
            Log.w(TAG, "${call.method}: dispatch failed (${error.javaClass.simpleName})")
            failLater(call, BrokerReply.Failed(LOCAL_HOST_UNAVAILABLE, "AutoJs6 is not connected"))
        } catch (error: RuntimeException) {
            Log.w(TAG, "${call.method}: dispatch failed (${error.javaClass.simpleName})")
            failLater(call, BrokerReply.Failed(DebugAdapterContract.ERROR_INTERNAL, "the request could not be handed to AutoJs6"))
        } finally {
            // The host holds its own copy of the read side once dispatch returns. zh-CN: dispatch 返回后宿主已持有读端的副本.
            readSide.closeQuietly()
        }
    }

    private fun writePipe(writeSide: ParcelFileDescriptor, bytes: ByteArray) {
        val accepted = execute(pipes) {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writeSide).use { it.write(bytes) }
            } catch (error: IOException) {
                Log.w(TAG, "The arguments were not fully written (${error.javaClass.simpleName})")
            }
        }
        if (!accepted) writeSide.closeQuietly()
    }

    private fun failLater(call: Call, reply: BrokerReply.Failed) {
        execute(delivery) { complete(call.requestId, reply) }
    }

    /** Runs on the delivery thread. zh-CN: 在投递线程上执行. */
    private fun complete(requestId: Long, reply: BrokerReply) {
        var finished = false
        val call = synchronized(lock) {
            val call = pending.remove(requestId) ?: return
            val lane = call.lane
            if (lane != null && lanes[lane.sessionId] === lane) {
                lane.inFlight--
                if (call.method == DebugAdapterContract.METHOD_SESSION_CLOSE) {
                    lanes.remove(lane.sessionId)
                    activateWaitingLocked()
                    finished = finishing && lanes.isEmpty()
                } else {
                    pumpLocked(lane)
                }
            }
            call
        }
        try {
            call.onReply(reply)
        } catch (error: RuntimeException) {
            Log.w(TAG, "${call.method}: the reply handler failed (${error.javaClass.simpleName})")
        }
        if (finished) close()
    }

    private fun readResult(json: String?, fd: ParcelFileDescriptor?, payloadBytes: Long): BrokerReply {
        val text = when {
            fd != null -> {
                if (payloadBytes < 0 || payloadBytes > info.maxPayloadBytes) {
                    fd.closeQuietly()
                    return BrokerReply.Failed(DebugAdapterContract.DEBUG_ERROR_PAYLOAD_TOO_LARGE, "AutoJs6 answered more than ${info.maxPayloadBytes} bytes")
                }
                try {
                    readExactly(fd, payloadBytes.toInt())
                } catch (error: IOException) {
                    Log.w(TAG, "The result could not be read (${error.javaClass.simpleName})")
                    return BrokerReply.Failed(DebugAdapterContract.ERROR_INTERNAL, "the answer of AutoJs6 could not be read")
                }
            }
            json == null -> return BrokerReply.Ok(DapCodec.EMPTY)
            else -> json
        }
        return parseObject(text)?.let { BrokerReply.Ok(it) }
            ?: BrokerReply.Failed(DebugAdapterContract.ERROR_INTERNAL, "AutoJs6 answered a result that is not a JSON object")
    }

    private fun deliver(onReply: (BrokerReply) -> Unit, reply: BrokerReply) {
        val task: () -> Unit = {
            try {
                onReply(reply)
            } catch (error: RuntimeException) {
                Log.w(TAG, "A reply handler failed (${error.javaClass.simpleName})")
            }
        }
        // After close() the delivery thread is gone; the reply still runs once, on a thread of its own.
        // zh-CN: close() 之后投递线程已停止; 应答仍要执行一次, 改在单独的线程上执行.
        if (!execute(delivery, task)) daemon(Runnable { task() }, "probe-broker-late-reply").start()
    }

    companion object {

        private const val TAG = "ProbeBrokerChannel"

        /**
         * The channel whose sink each broker holds, by the broker's Binder; subscribing and unsubscribing happen under
         * its lock, so they reach a broker in the order this map records. Weak on both sides: neither a gone broker nor a
         * dropped channel is kept.
         * zh-CN: 各代理当前持有其接收端的通道, 以代理的 Binder 为键; 订阅与取消订阅都在它的锁内进行, 因此按本表记录的顺序到达代理. 键与值都是弱引用:
         * 不会留住已离开的代理或已丢弃的通道.
         */
        private val SUBSCRIBERS = WeakHashMap<IBinder, WeakReference<BrokerChannel>>()

        /**
         * Local code: the host is gone or the channel is closed.
         * zh-CN: 本地错误码: 宿主已离开或通道已关闭.
         */
        const val LOCAL_HOST_UNAVAILABLE = "host_unavailable"

        /**
         * Local code: the call came after the session was closed.
         * zh-CN: 本地错误码: 调用发生在会话关闭之后.
         */
        const val LOCAL_SESSION_CLOSED = "session_closed"

        private fun daemon(task: Runnable, name: String) = Thread(task, name).apply { isDaemon = true }

        private fun execute(executor: ExecutorService, task: () -> Unit): Boolean = try {
            executor.execute(task)
            true
        } catch (_: RejectedExecutionException) {
            false
        }

        private fun parseObject(text: String?): JsonObject? {
            if (text.isNullOrEmpty()) return if (text == null) null else DapCodec.EMPTY
            return try {
                DapJson.parseToJsonElement(text) as? JsonObject
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun readExactly(fd: ParcelFileDescriptor, length: Int): String {
            val buffer = ByteArray(length)
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                var offset = 0
                while (offset < length) {
                    val read = input.read(buffer, offset, length - offset)
                    if (read < 0) throw IOException("the pipe ended after $offset of $length bytes")
                    offset += read
                }
            }
            return buffer.decodeToString()
        }

        private fun Bundle.fileDescriptor(key: String): ParcelFileDescriptor? {
            @Suppress("DEPRECATION")
            return getParcelable(key) as? ParcelFileDescriptor
        }

        private fun ParcelFileDescriptor?.closeQuietly() {
            if (this == null) return
            try {
                close()
            } catch (_: IOException) {
            }
        }

    }

}
