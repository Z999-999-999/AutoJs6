package org.autojs.feature.cloud

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The per-task context handed to the script executor and exposed to
 * the running script as the `cloud` global (params / taskId /
 * deviceId / reportProgress / heartbeat / log / isCancelled).
 * One instance per running task; serial execution means at most one
 * is live at a time.
 */
class CloudTaskContext internal constructor(
    val taskId: String,
    val taskName: String,
    val deviceId: String,
    val params: Map<String, Any?>,
    private val record: CloudTaskQueue.Record,
    private val runner: TaskRunner,
) {
    @Volatile
    private var forceStopAction: (() -> Unit)? = null

    @Volatile
    var lastHeartbeatAtMs: Long = System.currentTimeMillis()
        private set

    /** Cooperative stop check for scripts: true after control.stopTask / timeout grace starts. */
    fun isCancelled(): Boolean = record.cancelRequested

    fun reportProgress(progress: Double, message: String?) {
        runner.onProgress(record, progress, message)
    }

    /** Long-wait keepalive: resets the runner's no-progress watchdog. */
    fun heartbeat() {
        lastHeartbeatAtMs = System.currentTimeMillis()
    }

    /** Script log line, collected into this task's log.batch stream. */
    fun log(text: String, level: String = "info") {
        runner.onLogLine(record.task.taskId, level, text)
    }

    /**
     * The executor registers how to force-stop its engine here
     * (ScriptEngine.forceStop). Called by the runner when the
     * cooperative grace period expires or the hard timeout hits.
     */
    fun registerForceStop(action: () -> Unit) {
        forceStopAction = action
        // Stop may have been requested before the engine existed.
        if (record.cancelRequested) runCatching { action() }
    }

    internal fun forceStop() {
        runCatching { forceStopAction?.invoke() }
    }
}

/** Outcome of one script execution, as reported by the app-layer executor. */
data class CloudExecutionOutcome(
    val succeeded: Boolean,
    val message: String? = null,
    /** JSON-shaped result summary (script return value / error object). */
    val result: Any? = null,
)

/**
 * App-layer script execution: run [task]'s inline source in an
 * independent script engine instance and block until it finishes.
 * Implemented in the app module (CloudAppWiring) because the engine
 * (ScriptEngineService) lives there; feature-cloud stays engine-free.
 * Implementations must register a force-stop on [context] and feed
 * script log output into [CloudTaskContext.log].
 */
fun interface CloudScriptExecutor {
    fun execute(task: CloudProtocol.TaskAssign, context: CloudTaskContext): CloudExecutionOutcome
}

/**
 * Serial task runner: one dedicated thread draining [CloudTaskQueue],
 * per-task timeout with cooperative-then-force stop, log collection
 * with batched flush (every [LOG_FLUSH_INTERVAL_MS] or [LOG_FLUSH_LINES]
 * lines), and queue persistence through [persistSnapshot].
 *
 * Events go to [sink] (the WS client via CloudRuntime). When the
 * connection is down the sink buffers status/log traffic; the runner
 * itself never blocks on the network.
 */
class TaskRunner(
    private val executorProvider: () -> CloudScriptExecutor?,
    private val deviceIdProvider: () -> String,
    private val sink: Sink,
    private val persistSnapshot: (String) -> Unit,
    private val loadSnapshot: () -> String?,
) {

    interface Sink {
        fun onTaskStatus(record: CloudTaskQueue.Record)
        fun onLogBatch(taskId: String, lines: List<CloudProtocol.LogLine>)
        /** Running task changed (null = idle); drives the foreground-service notification. */
        fun onRunningTaskChanged(record: CloudTaskQueue.Record?)
    }

    val queue = CloudTaskQueue()

    private val lock = Object()
    private val started = AtomicBoolean(false)

    @Volatile
    private var currentContext: CloudTaskContext? = null

    /** The live task context, for the `cloud` script global. Null outside cloud tasks. */
    fun currentContext(): CloudTaskContext? = currentContext

    // Log collection for the running task (and recently finished ones
    // whose tail has not flushed yet).
    private val logLock = Object()
    private val pendingLogs = LinkedHashMap<String, MutableList<CloudProtocol.LogLine>>()
    private var droppedLogLines = 0

    /**
     * Restores persisted queue state and starts the runner thread.
     * Idempotent. Returns records interrupted by process death so the
     * caller can report them once connected.
     */
    fun start(): List<CloudTaskQueue.Record> {
        if (!started.compareAndSet(false, true)) return emptyList()
        var interrupted: List<CloudTaskQueue.Record> = emptyList()
        loadSnapshot()?.let { json ->
            runCatching {
                interrupted = queue.restore(
                    CloudJson.parseObject(json),
                    System.currentTimeMillis(),
                )
            }
        }
        thread(name = "cloud-task-runner", isDaemon = true) { runLoop() }
        thread(name = "cloud-log-flusher", isDaemon = true) { logFlushLoop() }
        return interrupted
    }

    /**
     * Accepts a validated task (protocol/requires/sha checks happen in
     * CloudRuntime before this). Duplicate taskIds replay the recorded
     * state through the sink and are not re-run.
     */
    fun submit(task: CloudProtocol.TaskAssign): CloudTaskQueue.EnqueueResult {
        val result = queue.enqueue(task, System.currentTimeMillis())
        when (result) {
            is CloudTaskQueue.EnqueueResult.Accepted -> {
                persist()
                sink.onTaskStatus(result.record)
                synchronized(lock) { lock.notifyAll() }
            }
            is CloudTaskQueue.EnqueueResult.Duplicate -> {
                // Replay current/final state so the center can reconcile.
                sink.onTaskStatus(result.record)
            }
            is CloudTaskQueue.EnqueueResult.Rejected -> Unit
        }
        return result
    }

    /**
     * control.stopTask. Queued: dropped immediately. Running:
     * cooperative flag first, force-stop after [STOP_GRACE_MS] if the
     * script has not exited (checked by the watchdog in runLoop).
     */
    fun stopTask(taskId: String): Boolean {
        val record = queue.requestStop(taskId, System.currentTimeMillis()) ?: return false
        if (record.status == CloudTaskQueue.Status.STOPPED) {
            persist()
            sink.onTaskStatus(record)
        }
        synchronized(lock) { lock.notifyAll() }
        return true
    }

    /** Re-reports queued/running state after a reconnect (center reconciliation). */
    fun reportActiveTasks() {
        queue.running()?.let { sink.onTaskStatus(it) }
        // Queued records are not individually enumerable from the
        // queue API by design; the center re-sends assigns it still
        // cares about and duplicates replay their state (submit()).
    }

    internal fun onProgress(record: CloudTaskQueue.Record, progress: Double, message: String?) {
        queue.updateProgress(record.task.taskId, progress, message)
        currentContext?.heartbeat()
        sink.onTaskStatus(record)
    }

    internal fun onLogLine(taskId: String, level: String, text: String) {
        // Log activity also proves the task is alive (stall watchdog).
        currentContext?.takeIf { it.taskId == taskId }?.heartbeat()
        synchronized(logLock) {
            val lines = pendingLogs.getOrPut(taskId) { mutableListOf() }
            if (lines.size >= MAX_BUFFERED_LOG_LINES) {
                lines.removeAt(0)
                droppedLogLines++
            }
            lines += CloudProtocol.LogLine(System.currentTimeMillis(), level, text)
            if (lines.size >= LOG_FLUSH_LINES) flushLogsLocked(taskId)
        }
    }

    private fun logFlushLoop() {
        while (true) {
            Thread.sleep(LOG_FLUSH_INTERVAL_MS)
            synchronized(logLock) {
                pendingLogs.keys.toList().forEach { flushLogsLocked(it) }
            }
        }
    }

    /** Caller holds logLock. */
    private fun flushLogsLocked(taskId: String) {
        val lines = pendingLogs.remove(taskId) ?: return
        if (lines.isEmpty()) return
        val batch = if (droppedLogLines > 0) {
            val note = CloudProtocol.LogLine(
                System.currentTimeMillis(), "warn",
                "[cloud] $droppedLogLines log lines dropped (buffer cap)",
            )
            droppedLogLines = 0
            listOf(note) + lines
        } else {
            lines.toList()
        }
        sink.onLogBatch(taskId, batch)
    }

    private fun runLoop() {
        while (true) {
            val record = queue.pollNext(
                System.currentTimeMillis(),
                onExpired = { expired ->
                    persist()
                    sink.onTaskStatus(expired)
                },
            )
            if (record == null) {
                synchronized(lock) { lock.wait(IDLE_WAIT_MS) }
                continue
            }
            runTask(record)
        }
    }

    private fun runTask(record: CloudTaskQueue.Record) {
        val task = record.task
        persist()
        sink.onTaskStatus(record)
        sink.onRunningTaskChanged(record)

        val executor = executorProvider()
        if (executor == null) {
            finish(
                record, CloudTaskQueue.Status.FAILED,
                "EXECUTOR_UNAVAILABLE: script engine not wired in this build", null,
            )
            return
        }

        val context = CloudTaskContext(
            taskId = task.taskId,
            taskName = task.name,
            deviceId = deviceIdProvider(),
            params = task.params,
            record = record,
            runner = this,
        )
        currentContext = context

        // Watchdog: timeout + stop escalation + no-progress stall.
        val deadlineMs = System.currentTimeMillis() + task.timeoutMs
        val timedOut = AtomicBoolean(false)
        val watchdog = thread(name = "cloud-task-watchdog", isDaemon = true) {
            var stopRequestedAtMs = 0L
            while (currentContext === context) {
                try {
                    Thread.sleep(WATCHDOG_TICK_MS)
                } catch (_: InterruptedException) {
                    break
                }
                if (currentContext !== context) break
                val now = System.currentTimeMillis()
                if (record.cancelRequested && stopRequestedAtMs == 0L) {
                    stopRequestedAtMs = now
                }
                val stalled = now - context.lastHeartbeatAtMs > STALL_TIMEOUT_MS &&
                    now - record.startedAtMs > STALL_TIMEOUT_MS
                when {
                    now >= deadlineMs -> {
                        timedOut.set(true)
                        record.cancelRequested = true
                        // Short cooperative grace, then force.
                        if (now >= deadlineMs + STOP_GRACE_MS) context.forceStop()
                    }
                    stalled -> {
                        timedOut.set(true)
                        record.cancelRequested = true
                        context.forceStop()
                    }
                    stopRequestedAtMs > 0 && now - stopRequestedAtMs >= STOP_GRACE_MS ->
                        context.forceStop()
                }
            }
        }

        val outcome = try {
            executor.execute(task, context)
        } catch (e: Exception) {
            CloudExecutionOutcome(
                succeeded = false,
                message = "EXECUTOR_ERROR: ${e.message ?: e.javaClass.simpleName}",
            )
        } finally {
            currentContext = null
            watchdog.interrupt()
        }

        // Flush the log tail before the terminal status so the center
        // sees logs before the result.
        synchronized(logLock) { flushLogsLocked(task.taskId) }

        when {
            timedOut.get() -> finish(
                record, CloudTaskQueue.Status.TIMEOUT,
                outcome.message ?: "task timed out after ${task.timeoutMs}ms",
                outcome.result,
            )
            // 远程停止后脚本优雅退出也算 stopped，不报 succeeded。
            record.cancelRequested -> finish(
                record, CloudTaskQueue.Status.STOPPED,
                outcome.message ?: "远程停止",
                outcome.result,
            )
            outcome.succeeded -> finish(
                record, CloudTaskQueue.Status.SUCCEEDED,
                outcome.message, outcome.result,
            )
            else -> finish(
                record, CloudTaskQueue.Status.FAILED,
                outcome.message, outcome.result,
            )
        }
        sink.onRunningTaskChanged(null)
    }

    private fun finish(
        record: CloudTaskQueue.Record,
        status: CloudTaskQueue.Status,
        message: String?,
        result: Any?,
    ) {
        queue.finish(record.task.taskId, status, message, result, System.currentTimeMillis())
        persist()
        sink.onTaskStatus(record)
    }

    private fun persist() {
        runCatching { persistSnapshot(CloudJson.stringify(queue.snapshot())) }
    }

    companion object {
        const val LOG_FLUSH_INTERVAL_MS = 2_000L
        const val LOG_FLUSH_LINES = 50
        const val MAX_BUFFERED_LOG_LINES = 2_000
        /** Cooperative-stop grace before force-stopping the engine. */
        const val STOP_GRACE_MS = 5_000L
        /** No log/progress/heartbeat for this long = stalled task. */
        const val STALL_TIMEOUT_MS = 10 * 60 * 1000L
        private const val WATCHDOG_TICK_MS = 500L
        private const val IDLE_WAIT_MS = 1_000L
    }
}
