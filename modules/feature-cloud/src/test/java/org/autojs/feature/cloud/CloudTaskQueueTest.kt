package org.autojs.feature.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudTaskQueueTest {

    private fun task(id: String, expireAt: Long = 0L) = CloudProtocol.TaskAssign(
        taskId = id,
        name = "task-$id",
        scriptMode = "inline",
        source = "log('$id')",
        sha256 = CloudProtocol.sha256Hex("log('$id')"),
        params = mapOf("k" to id),
        requires = emptyList(),
        timeoutMs = 60_000,
        expireAt = expireAt,
    )

    @Test
    fun serialFifoExecution() {
        val queue = CloudTaskQueue()
        queue.enqueue(task("a"), nowMs = 1)
        queue.enqueue(task("b"), nowMs = 2)
        queue.enqueue(task("c"), nowMs = 3)

        val first = queue.pollNext(nowMs = 4)
        assertEquals("a", first?.task?.taskId)
        // Serial rule: nothing else starts while a is running.
        assertNull(queue.pollNext(nowMs = 5))
        assertEquals(2, queue.queuedCount())

        queue.finish("a", CloudTaskQueue.Status.SUCCEEDED, null, "ok", nowMs = 6)
        assertEquals("b", queue.pollNext(nowMs = 7)?.task?.taskId)
        queue.finish("b", CloudTaskQueue.Status.FAILED, "boom", null, nowMs = 8)
        assertEquals("c", queue.pollNext(nowMs = 9)?.task?.taskId)
    }

    @Test
    fun duplicateTaskIdNeverReruns() {
        val queue = CloudTaskQueue()
        val first = queue.enqueue(task("a"), nowMs = 1)
        assertTrue(first is CloudTaskQueue.EnqueueResult.Accepted)
        // Duplicate while queued.
        val dupQueued = queue.enqueue(task("a"), nowMs = 2)
        assertTrue(dupQueued is CloudTaskQueue.EnqueueResult.Duplicate)
        assertEquals(1, queue.queuedCount())

        queue.pollNext(nowMs = 3)
        queue.finish(
            "a", CloudTaskQueue.Status.SUCCEEDED, "done",
            mapOf("count" to 3.0), nowMs = 4,
        )
        // Duplicate after completion replays the recorded outcome.
        val dupDone = queue.enqueue(task("a"), nowMs = 5)
        assertTrue(dupDone is CloudTaskQueue.EnqueueResult.Duplicate)
        val record = (dupDone as CloudTaskQueue.EnqueueResult.Duplicate).record
        assertEquals(CloudTaskQueue.Status.SUCCEEDED, record.status)
        assertEquals("done", record.message)
        assertEquals(mapOf("count" to 3.0), record.result)
        assertEquals(1.0, record.progress)
        assertNull(queue.pollNext(nowMs = 6))
    }

    @Test
    fun queueFullRejects() {
        val queue = CloudTaskQueue(maxQueued = 2)
        queue.enqueue(task("a"), nowMs = 1)
        queue.enqueue(task("b"), nowMs = 2)
        val rejected = queue.enqueue(task("c"), nowMs = 3)
        assertTrue(rejected is CloudTaskQueue.EnqueueResult.Rejected)
        assertTrue(
            (rejected as CloudTaskQueue.EnqueueResult.Rejected).reason
                .startsWith("QUEUE_FULL"),
        )
        // A duplicate of an existing task is not a queue-full rejection.
        assertTrue(queue.enqueue(task("a"), nowMs = 4)
            is CloudTaskQueue.EnqueueResult.Duplicate)
    }

    @Test
    fun stopQueuedDropsImmediatelyStopRunningSetsFlag() {
        val queue = CloudTaskQueue()
        queue.enqueue(task("a"), nowMs = 1)
        queue.enqueue(task("b"), nowMs = 2)
        queue.pollNext(nowMs = 3)

        val stoppedQueued = queue.requestStop("b", nowMs = 4)
        assertEquals(CloudTaskQueue.Status.STOPPED, stoppedQueued?.status)
        assertEquals(0, queue.queuedCount())

        val running = queue.requestStop("a", nowMs = 5)
        assertEquals(CloudTaskQueue.Status.RUNNING, running?.status)
        assertTrue(running!!.cancelRequested)

        assertNull(queue.requestStop("unknown", nowMs = 6))
        queue.finish("a", CloudTaskQueue.Status.STOPPED, null, null, nowMs = 7)
        assertNull(queue.requestStop("a", nowMs = 8))
    }

    @Test
    fun expiredQueuedTasksAreSkippedAndReported() {
        val queue = CloudTaskQueue()
        queue.enqueue(task("old", expireAt = 100), nowMs = 1)
        queue.enqueue(task("fresh"), nowMs = 2)
        val expired = mutableListOf<String>()
        val next = queue.pollNext(nowMs = 200) { expired += it.task.taskId }
        assertEquals(listOf("old"), expired)
        assertEquals("fresh", next?.task?.taskId)
        assertEquals(
            CloudTaskQueue.Status.FAILED,
            queue.record("old")?.status,
        )
    }

    @Test
    fun snapshotRestoreKeepsQueueAndIdempotency() {
        val queue = CloudTaskQueue()
        queue.enqueue(task("done"), nowMs = 1)
        queue.enqueue(task("running"), nowMs = 2)
        queue.enqueue(task("queued"), nowMs = 3)
        queue.pollNext(nowMs = 4)
        queue.finish("done", CloudTaskQueue.Status.SUCCEEDED, null, "r", nowMs = 5)
        queue.pollNext(nowMs = 6) // running

        val json = CloudJson.stringify(queue.snapshot())
        val restored = CloudTaskQueue()
        val interrupted = restored.restore(CloudJson.parseObject(json), nowMs = 100)

        // Running-at-death becomes failed/interrupted, never re-run.
        assertEquals(listOf("running"), interrupted.map { it.task.taskId })
        assertEquals(
            CloudTaskQueue.Status.FAILED,
            restored.record("running")?.status,
        )
        assertTrue(
            restored.record("running")!!.message!!.contains("interrupted"),
        )
        // Queued resumes with its source intact.
        val next = restored.pollNext(nowMs = 101)
        assertEquals("queued", next?.task?.taskId)
        assertEquals("log('queued')", next?.task?.source)
        // Finished stays idempotent across the restart.
        assertTrue(
            restored.enqueue(task("done"), nowMs = 102)
                is CloudTaskQueue.EnqueueResult.Duplicate,
        )
        // Terminal snapshot drops the source (replay needs only outcome).
        assertEquals("", restored.record("done")?.task?.source)
    }

    @Test
    fun finishedRecordsEvictOldestFirst() {
        val queue = CloudTaskQueue(maxFinishedRecords = 2)
        for (id in listOf("a", "b", "c")) {
            queue.enqueue(task(id), nowMs = 1)
            queue.pollNext(nowMs = 2)
            queue.finish(id, CloudTaskQueue.Status.SUCCEEDED, null, null, nowMs = 3)
        }
        assertNull(queue.record("a"))
        assertEquals(CloudTaskQueue.Status.SUCCEEDED, queue.record("c")?.status)
    }

    @Test
    fun firstTerminalStateWins() {
        val queue = CloudTaskQueue()
        queue.enqueue(task("a"), nowMs = 1)
        queue.pollNext(nowMs = 2)
        queue.finish("a", CloudTaskQueue.Status.TIMEOUT, "slow", null, nowMs = 3)
        val again = queue.finish("a", CloudTaskQueue.Status.SUCCEEDED, null, null, nowMs = 4)
        assertEquals(CloudTaskQueue.Status.TIMEOUT, again?.status)
        assertEquals("slow", again?.message)
    }
}
