package org.autojs.feature.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CloudBridgeTest {

    private class FakeHandle : CloudTaskHandle {
        override val taskId = "task-1"
        override val taskName = "示例任务"
        override val deviceId = "dev-abc"
        override val params = mapOf<String, Any?>("keyword" to "哈哈哈")
        var progress: Double? = null
        var message: String? = null
        var heartbeats = 0
        val logs = mutableListOf<String>()
        var cancelled = false

        override fun reportProgress(progress: Double, message: String?) {
            this.progress = progress
            this.message = message
        }

        override fun heartbeat() {
            heartbeats++
        }

        override fun log(text: String) {
            logs += text
        }

        override fun isCancelled(): Boolean = cancelled
    }

    @Test
    fun placeholderOutsideTask() {
        val bridge = CloudBridge(FeatureBridgeConfig())
        assertFalse(bridge.isInTask())
        assertEquals("", bridge.taskId())
        assertEquals("", bridge.deviceId())
        assertTrue(bridge.params().isEmpty())
        // EC-style getTaskInfo reads empty outside a task, never throws.
        val empty = bridge.getTaskInfo()
        assertEquals("", empty["taskId"])
        assertEquals("", empty["name"])
        assertEquals("", empty["deviceId"])
        assertTrue((empty["params"] as Map<*, *>).isEmpty())
        // Calls fail readably instead of missing-symbol crashes.
        assertNotInTask { bridge.reportProgress(0.5, null) }
        assertNotInTask { bridge.heartbeat() }
        assertNotInTask { bridge.log("hi") }
        assertNotInTask { bridge.isCancelled() }
    }

    @Test
    fun forwardsToLiveTask() {
        val handle = FakeHandle()
        val bridge = CloudBridge(
            FeatureBridgeConfig(cloudTaskProvider = { handle }),
        )
        assertTrue(bridge.isInTask())
        assertEquals("task-1", bridge.taskId())
        assertEquals("dev-abc", bridge.deviceId())
        assertEquals("哈哈哈", bridge.params()["keyword"])
        val info = bridge.getTaskInfo()
        assertEquals("task-1", info["taskId"])
        assertEquals("示例任务", info["name"])
        assertEquals("dev-abc", info["deviceId"])
        assertEquals("哈哈哈", (info["params"] as Map<*, *>)["keyword"])
        bridge.reportProgress(1.5, "done") // clamped to 1.0
        assertEquals(1.0, handle.progress)
        assertEquals("done", handle.message)
        bridge.heartbeat()
        assertEquals(1, handle.heartbeats)
        bridge.log("line")
        assertEquals(listOf("line"), handle.logs)
        assertFalse(bridge.isCancelled())
        handle.cancelled = true
        assertTrue(bridge.isCancelled())
    }

    @Test
    fun providerIsQueriedPerCall() {
        var handle: CloudTaskHandle? = null
        val bridge = CloudBridge(
            FeatureBridgeConfig(cloudTaskProvider = { handle }),
        )
        assertFalse(bridge.isInTask())
        handle = FakeHandle()
        assertTrue(bridge.isInTask())
        handle = null
        assertFalse(bridge.isInTask())
    }

    private fun assertNotInTask(block: () -> Unit) {
        try {
            block()
            fail("expected CLOUD_NOT_IN_TASK")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.startsWith("CLOUD_NOT_IN_TASK"))
        }
    }
}
