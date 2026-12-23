package org.autojs.feature.cloud

/**
 * Serial task queue + taskId idempotency for cloud control.
 *
 * Automation flows own the screen and HID input, so exactly one task
 * runs at a time; the rest wait FIFO. A taskId that was already
 * accepted is never executed twice: re-delivery (center re-sends after
 * a reconnect because the ack/status was lost) replays the recorded
 * outcome instead of re-running the flow (no duplicate comments).
 *
 * Pure logic with an explicit snapshot/restore so [TaskRunner] can
 * persist it (process death -> queued tasks resume, a task that was
 * running when the process died is reported failed/interrupted, and
 * finished taskIds stay idempotent across restarts). All methods are
 * synchronized; callers are the WS reader thread, the runner thread
 * and the UI.
 */
class CloudTaskQueue(
    /** Max queued (not yet running) tasks; beyond this, assigns are rejected. */
    private val maxQueued: Int = DEFAULT_MAX_QUEUED,
    /** Finished records kept for idempotent replay; oldest evicted first. */
    private val maxFinishedRecords: Int = DEFAULT_MAX_FINISHED_RECORDS,
) {

    enum class Status(val wire: String) {
        QUEUED("queued"),
        RUNNING("running"),
        SUCCEEDED("succeeded"),
        FAILED("failed"),
        STOPPED("stopped"),
        TIMEOUT("timeout"),
        ;

        val isTerminal: Boolean get() = this != QUEUED && this != RUNNING

        companion object {
            fun fromWire(wire: String): Status? = entries.firstOrNull { it.wire == wire }
        }
    }

    data class Record(
        val task: CloudProtocol.TaskAssign,
        var status: Status = Status.QUEUED,
        var progress: Double? = null,
        var message: String? = null,
        /** JSON-shaped result summary replayed on duplicate delivery. */
        var result: Any? = null,
        var enqueuedAtMs: Long = 0L,
        var startedAtMs: Long = 0L,
        var finishedAtMs: Long = 0L,
        /** Cooperative-stop flag polled by cloud.isCancelled(). */
        @Volatile var cancelRequested: Boolean = false,
    )

    sealed interface EnqueueResult {
        /** New task accepted into the queue. */
        data class Accepted(val record: Record) : EnqueueResult

        /** taskId already known; do not run again, replay [record]'s state. */
        data class Duplicate(val record: Record) : EnqueueResult

        /** Queue full; reject with this reason. */
        data class Rejected(val reason: String) : EnqueueResult
    }

    private val records = LinkedHashMap<String, Record>()
    private val pending = ArrayDeque<String>() // taskIds, FIFO
    private var runningId: String? = null

    @Synchronized
    fun enqueue(task: CloudProtocol.TaskAssign, nowMs: Long): EnqueueResult {
        records[task.taskId]?.let { return EnqueueResult.Duplicate(it) }
        if (pending.size >= maxQueued) {
            return EnqueueResult.Rejected(
                "QUEUE_FULL: $maxQueued tasks already queued on this device",
            )
        }
        val record = Record(task = task, enqueuedAtMs = nowMs)
        records[task.taskId] = record
        pending.addLast(task.taskId)
        evictFinishedLocked()
        return EnqueueResult.Accepted(record)
    }

    /**
     * Takes the next queued task and marks it running, or null when
     * the queue is empty or a task is already running (serial rule).
     * Expired queued tasks are finished as failed/expired and skipped,
     * returned via [onExpired] so the runner can report them.
     */
    @Synchronized
    fun pollNext(nowMs: Long, onExpired: (Record) -> Unit = {}): Record? {
        if (runningId != null) return null
        while (pending.isNotEmpty()) {
            val record = records[pending.first()] ?: run {
                pending.removeFirst()
                continue
            }
            pending.removeFirst()
            if (record.task.expireAt in 1..nowMs) {
                record.status = Status.FAILED
                record.message = "TASK_EXPIRED: expired while queued"
                record.finishedAtMs = nowMs
                onExpired(record)
                continue
            }
            record.status = Status.RUNNING
            record.startedAtMs = nowMs
            runningId = record.task.taskId
            return record
        }
        return null
    }

    /** Marks the running (or queued) task terminal and frees the serial slot. */
    @Synchronized
    fun finish(taskId: String, status: Status, message: String?, result: Any?, nowMs: Long): Record? {
        require(status.isTerminal) { "finish() needs a terminal status, was $status" }
        val record = records[taskId] ?: return null
        if (record.status.isTerminal) return record // first terminal state wins
        record.status = status
        record.message = message
        record.result = result
        record.finishedAtMs = nowMs
        if (status == Status.SUCCEEDED && record.progress == null) record.progress = 1.0
        pending.remove(taskId)
        if (runningId == taskId) runningId = null
        evictFinishedLocked()
        return record
    }

    /**
     * control.stopTask: queued tasks are dropped as stopped at once;
     * the running task only gets its cooperative flag set (the runner
     * escalates to a force-stop after a grace period). Returns the
     * record, or null for an unknown/already-terminal taskId.
     */
    @Synchronized
    fun requestStop(taskId: String, nowMs: Long): Record? {
        val record = records[taskId] ?: return null
        if (record.status.isTerminal) return null
        record.cancelRequested = true
        if (record.status == Status.QUEUED) {
            record.status = Status.STOPPED
            record.message = "stopped by center while queued"
            record.finishedAtMs = nowMs
            pending.remove(taskId)
        }
        return record
    }

    @Synchronized
    fun record(taskId: String): Record? = records[taskId]

    /** Recent tasks for the device task-list UI, newest first. */
    @Synchronized
    fun records(): List<Record> = records.values.sortedByDescending {
        maxOf(it.enqueuedAtMs, it.startedAtMs, it.finishedAtMs)
    }

    @Synchronized
    fun running(): Record? = runningId?.let { records[it] }

    @Synchronized
    fun queuedCount(): Int = pending.size

    @Synchronized
    fun updateProgress(taskId: String, progress: Double?, message: String?) {
        records[taskId]?.let {
            if (progress != null) it.progress = progress.coerceIn(0.0, 1.0)
            if (message != null) it.message = message
        }
    }

    private fun evictFinishedLocked() {
        val finished = records.values.filter { it.status.isTerminal }
        var excess = finished.size - maxFinishedRecords
        if (excess <= 0) return
        // LinkedHashMap order is insertion order: oldest first. A
        // queued/running record is never evicted.
        val iterator = records.entries.iterator()
        while (excess > 0 && iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.status.isTerminal) {
                iterator.remove()
                excess--
            }
        }
    }

    // ---- persistence snapshot -------------------------------------------
    //
    // JSON-shaped map (CloudJson-serializable). Script source is kept
    // for queued tasks so they can resume after process death; for
    // terminal records only the outcome is kept (idempotent replay
    // does not need the source, and sources can be large).

    @Synchronized
    fun snapshot(): Map<String, Any?> = linkedMapOf(
        "records" to records.values.map { record ->
            linkedMapOf<String, Any?>(
                "taskId" to record.task.taskId,
                "name" to record.task.name,
                "status" to record.status.wire,
                "progress" to record.progress,
                "message" to record.message,
                "result" to record.result,
                "enqueuedAtMs" to record.enqueuedAtMs,
                "startedAtMs" to record.startedAtMs,
                "finishedAtMs" to record.finishedAtMs,
                "source" to if (record.status.isTerminal) "" else record.task.source,
                "sha256" to record.task.sha256,
                "params" to record.task.params,
                "requires" to record.task.requires,
                "timeoutMs" to record.task.timeoutMs,
                "expireAt" to record.task.expireAt,
                "scheduleType" to record.task.scheduleType,
                "scheduleNextRunAt" to record.task.scheduleNextRunAt,
                "scheduleEnabled" to record.task.scheduleEnabled,
            )
        },
    )

    /**
     * Restores a [snapshot]. A record that was RUNNING when the
     * snapshot was taken (process died mid-task) becomes
     * failed/interrupted — it is reported, never silently re-run,
     * because the flow may already have acted on the screen.
     * Returns records whose state changed during restore (the
     * interrupted ones) so the caller can report them after reconnect.
     */
    @Synchronized
    fun restore(snapshot: Map<String, Any?>, nowMs: Long): List<Record> {
        records.clear()
        pending.clear()
        runningId = null
        val changed = mutableListOf<Record>()
        val list = snapshot["records"] as? List<*> ?: return changed
        for (item in list) {
            @Suppress("UNCHECKED_CAST")
            val map = item as? Map<String, Any?> ?: continue
            val taskId = CloudJson.stringOf(map, "taskId") ?: continue
            val status = Status.fromWire(CloudJson.stringOf(map, "status") ?: "") ?: continue
            val record = Record(
                task = CloudProtocol.TaskAssign(
                    taskId = taskId,
                    name = CloudJson.stringOf(map, "name") ?: taskId,
                    scriptMode = "inline",
                    source = CloudJson.stringOf(map, "source") ?: "",
                    sha256 = CloudJson.stringOf(map, "sha256") ?: "",
                    params = CloudJson.objectOf(map, "params") ?: emptyMap(),
                    requires = CloudJson.stringListOf(map, "requires"),
                    timeoutMs = CloudJson.longOf(map, "timeoutMs")
                        ?: CloudProtocol.DEFAULT_TASK_TIMEOUT_MS,
                    expireAt = CloudJson.longOf(map, "expireAt") ?: 0L,
                    scheduleType = CloudJson.stringOf(map, "scheduleType") ?: "",
                    scheduleNextRunAt = CloudJson.longOf(map, "scheduleNextRunAt") ?: 0L,
                    scheduleEnabled = map["scheduleEnabled"] as? Boolean ?: false,
                ),
                status = status,
                progress = CloudJson.doubleOf(map, "progress"),
                message = CloudJson.stringOf(map, "message"),
                result = map["result"],
                enqueuedAtMs = CloudJson.longOf(map, "enqueuedAtMs") ?: 0L,
                startedAtMs = CloudJson.longOf(map, "startedAtMs") ?: 0L,
                finishedAtMs = CloudJson.longOf(map, "finishedAtMs") ?: 0L,
            )
            when (status) {
                Status.RUNNING -> {
                    record.status = Status.FAILED
                    record.message = "interrupted: device process restarted during execution"
                    record.finishedAtMs = nowMs
                    changed += record
                }
                Status.QUEUED -> pending.addLast(taskId)
                else -> Unit
            }
            records[taskId] = record
        }
        evictFinishedLocked()
        return changed
    }

    companion object {
        const val DEFAULT_MAX_QUEUED = 20
        const val DEFAULT_MAX_FINISHED_RECORDS = 100
    }
}
