package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

/**
 * Q232 A (decisions T307 - T309): what a DAP session tells its client when a thread goes on, and in which order. Pure
 * bookkeeping without Android or I/O, so the JVM tests cover it; [DapSession] calls it under its lock.
 *
 * - The host answers a continue or a step after it let the thread go and sends its `Continued` event (reason `request`) on
 *   another Binder callback, so the event may come after the answer, and even after the `stopped` of the next stop. Every
 *   successful `thread.continue` / `thread.next` / `thread.stepIn` / `thread.stepOut` of the session brings exactly one such
 *   event for the thread it named (the host controls a target from one frontend only and never drops events other than
 *   output). Each call is a [Call] from [begin] to its answer and its event.
 * - T307: a call the client made ([Call.fromClient]) gets no `continued`: its response already says the thread goes on
 *   (DAP: an adapter does not send `continued` for a request that implies it). [continued] returns the call the event
 *   belongs to, so the session drops the event.
 * - T309: a call of the phone (the Continue action of a pause notice, T149) is told to the client once, by the host event
 *   when it comes before the answer, otherwise at the answer ([answered] returns true); the event that comes later is dropped.
 * - Continues of other causes (the UI thread let go after its pause time, `ui_thread_timeout`, or at once,
 *   `ui_thread_kept_running`) belong to no call and go to the client as before, like any `continued` that matches no call.
 * - T308: while a call waits for its answer, a `stopped` waits too, and every event after a waiting one, so the response
 *   (and the `continued` of a phone call) comes before the stop it caused; [release] lets them go once no call waits, or
 *   after [holdLimitMs] at the latest.
 *
 * zh-CN: Q232 A (决策 T307 - T309): 线程继续时 DAP 会话告诉客户端什么, 以什么顺序. 纯簿记, 不含 Android 与 I/O, 由 JVM 单测覆盖; [DapSession]
 * 在自己的锁内调用. 宿主在放行线程之后才应答继续或单步, 而 `Continued` 事件 (原因 `request`) 走另一条 Binder 回调, 所以事件可能晚于应答,
 * 甚至晚于下一次停下的 `stopped`. 本会话每次成功的 `thread.continue` / `thread.next` / `thread.stepIn` / `thread.stepOut` 都为所指的线程带来
 * 恰好一个这样的事件 (宿主的目标同一时间只受一个前端控制, 除输出外不丢事件). 每次调用从 [begin] 到它的应答与事件是一个 [Call].
 * T307: 客户端发起的调用 ([Call.fromClient]) 不发 `continued`: 应答已经表示线程继续 (DAP: 适配器不为暗含继续的请求发 `continued`);
 * [continued] 返回事件所属的调用, 会话丢弃该事件. T309: 手机发起的调用 (暂停通知的 "继续", T149) 只告诉客户端一次: 宿主事件先于应答到达时
 * 由事件告诉, 否则在应答时告诉 ([answered] 返回 true), 之后到达的事件丢弃. 其他原因的继续 (UI 线程暂停时间到后放行 `ui_thread_timeout`,
 * 或立即放行 `ui_thread_kept_running`) 不属于任何调用, 照旧发给客户端, 与任何对不上调用的 `continued` 一样. T308: 有调用在等应答时,
 * `stopped` 也等待, 等待中的事件之后的所有事件同样等待, 所以应答 (以及手机调用的 `continued`) 先于它引起的停下; 没有调用在等时
 * [release] 放行, 最迟在 [holdLimitMs] 之后放行.
 */
internal class DapResumeOrder<E>(
    private val holdLimitMs: Long = HOLD_LIMIT_MS,
    private val maxCalls: Int = MAX_CALLS,
) {

    /**
     * One continue or step of [threadId] handed to the host; [pauseSerial] is the serial of the newest pause recorded
     * before it, so a pause recorded after it is not cleared by its late event.
     * zh-CN: 交给宿主的一次 [threadId] 的继续或单步; [pauseSerial] 是此前最新一次记录的暂停的序号, 因此它迟到的事件不会清掉此后记录的暂停.
     */
    class Call internal constructor(val threadId: Int, val pauseSerial: Long, val fromClient: Boolean) {

        /** The host answered (successfully or not). zh-CN: 宿主已应答 (成功与否). */
        var answered = false
            internal set

        /** The host's `Continued` of this call arrived. zh-CN: 本调用的宿主 `Continued` 已到达. */
        var eventSeen = false
            internal set
    }

    /** In the order they were made; the oldest are forgotten beyond [maxCalls]. zh-CN: 按发起顺序; 超过 [maxCalls] 时忘掉最早的. */
    private val calls = ArrayList<Call>()

    private var waiting = 0

    private val held = ArrayDeque<E>()

    private var heldSince = 0L

    /** Calls without an answer. zh-CN: 尚未应答的调用数. */
    val awaitingAnswers: Int get() = waiting

    /** Events that wait. zh-CN: 正在等待的事件数. */
    val heldCount: Int get() = held.size

    /** Calls whose host event has not arrived yet. zh-CN: 宿主事件尚未到达的调用数. */
    val expectedEvents: Int get() = calls.count { !it.eventSeen }

    fun begin(threadId: Int, pauseSerial: Long, fromClient: Boolean): Call {
        while (calls.size >= maxCalls) {
            val dropped = calls.removeAt(0)
            if (!dropped.answered && waiting > 0) waiting--
        }
        val call = Call(threadId, pauseSerial, fromClient)
        calls += call
        waiting++
        return call
    }

    /**
     * The host answered [call] ([ok] false: it failed, so no event follows). True when the client is to be told now with a
     * `continued` of its own: a successful phone call whose host event has not arrived.
     * zh-CN: 宿主已应答 [call] ([ok] 为 false: 调用失败, 不会有事件). 返回 true 表示现在要另发 `continued` 告诉客户端: 成功的手机调用, 宿主事件尚未到达.
     */
    fun answered(call: Call, ok: Boolean): Boolean {
        if (call.answered) return false
        call.answered = true
        val known = call in calls
        if (known && waiting > 0) waiting--
        if (!ok || call.eventSeen) {
            calls.remove(call)
            return false
        }
        return known && !call.fromClient
    }

    /**
     * A host `continued` of [threadId] with [reason] (null for a host that sends none, as for `request`): the call it
     * belongs to, or null for a continue of another cause. The session drops the event unless the call is a phone call
     * that is not answered yet (then the event tells the client).
     * zh-CN: 宿主发来的 [threadId] 的 `continued`, 原因 [reason] (不带原因的宿主为 null, 按 `request` 处理): 返回它所属的调用, 其他原因的继续返回 null.
     * 除非所属调用是尚未应答的手机调用 (此时由事件告诉客户端), 会话丢弃该事件.
     */
    fun continued(threadId: Int?, reason: String?): Call? {
        if (reason != null && reason != REASON_REQUEST) return null
        val call = calls.firstOrNull { it.threadId == threadId && !it.eventSeen } ?: return null
        call.eventSeen = true
        if (call.answered) calls.remove(call)
        return call
    }

    /** True when the session sends nothing for this event of [call] (see [continued]). zh-CN: 会话不为 [call] 的这个事件发送任何内容时为 true. */
    fun swallows(call: Call): Boolean = call.fromClient || call.answered

    /**
     * The thread exited: its answered calls expect no event any more. zh-CN: 线程已退出: 它已应答的调用不再等事件.
     */
    fun threadExited(threadId: Int) {
        calls.removeAll { it.threadId == threadId && it.answered }
    }

    /**
     * True when [event] has to wait (T308): a stop while a call waits for its answer, or anything after an event that
     * waits. [now] is monotonic milliseconds.
     * zh-CN: [event] 需要等待时为 true (T308): 有调用在等应答时的停下, 或任何排在等待中的事件之后的事件. [now] 为单调毫秒.
     */
    fun hold(event: E, isStop: Boolean, now: Long): Boolean {
        if (held.isEmpty()) {
            if (!isStop || waiting == 0) return false
            heldSince = now
        }
        held.addLast(event)
        return true
    }

    /**
     * The waiting events that may go now, in their order: all of them once no call waits for its answer, or once the first
     * of them waited [holdLimitMs]; none otherwise.
     * zh-CN: 现在可以放行的等待事件, 保持原顺序: 没有调用在等应答时, 或其中第一个已等待 [holdLimitMs] 时全部放行; 否则不放行.
     */
    fun release(now: Long): List<E> {
        if (held.isEmpty()) return emptyList()
        if (waiting > 0 && now - heldSince < holdLimitMs) return emptyList()
        val out = held.toList()
        held.clear()
        return out
    }

    /** The session ends or its target restarts: nothing is expected and nothing waits. zh-CN: 会话结束或目标重启: 不再等待任何内容. */
    fun clear() {
        calls.clear()
        waiting = 0
        held.clear()
    }

    companion object {

        /** `DebugAdapterContract.CONTINUE_REASON_REQUEST`, kept here so the class needs no contract classes in JVM tests. */
        const val REASON_REQUEST = "request"

        /**
         * At most this long a stop waits for an answer (T308); the session's sweep (every second) enforces it.
         * zh-CN: 停下等待应答最多这么久 (T308); 由会话每秒一次的清理落实.
         */
        const val HOLD_LIMIT_MS = 1_000L

        /** Calls remembered at once (T307). zh-CN: 同时记住的调用数 (T307). */
        const val MAX_CALLS = 64
    }

}
