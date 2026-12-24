package org.autojs.feature.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.random.Random

class CloudProtocolTest {

    @Test
    fun envelopeRoundTrip() {
        val frame = CloudProtocol.encode(
            CloudProtocol.TYPE_TASK_ACK,
            CloudProtocol.taskAckPayload("task-1", accepted = true, reason = null),
            ts = 1798000000000L,
        )
        val envelope = CloudProtocol.decode(frame)
        assertEquals(CloudProtocol.TYPE_TASK_ACK, envelope.type)
        assertEquals(1798000000000L, envelope.ts)
        assertTrue(envelope.id.isNotBlank())
        assertEquals("task-1", envelope.payload["taskId"])
        assertEquals(true, envelope.payload["accepted"])
        assertNull(envelope.payload["reason"])
    }

    @Test
    fun decodeRejectsBadFrames() {
        assertProtocolError("BAD_JSON") { CloudProtocol.decode("not json") }
        assertProtocolError("BAD_ENVELOPE") { CloudProtocol.decode("""{"type":"ping"}""") }
        assertProtocolError("UNSUPPORTED_VERSION") {
            CloudProtocol.decode("""{"v":2,"id":"x","type":"ping","ts":1,"payload":{}}""")
        }
        assertProtocolError("BAD_ENVELOPE") {
            CloudProtocol.decode("""{"v":1,"id":"x","ts":1,"payload":{}}""")
        }
    }

    @Test
    fun deviceRegisterPayloadShape() {
        val payload = CloudProtocol.deviceRegisterPayload(
            CloudProtocol.DeviceInfo(
                deviceId = "dev-abc",
                deviceName = "荣耀-01",
                group = "douyin-a",
                capabilities = listOf("ocr", "yolo", "hid", "cloud"),
                appVersion = "6.7.0",
                model = "RMO-AN00",
                androidVersion = "13",
                screenWidth = 1080,
                screenHeight = 2400,
                imeDefault = true,
            ),
        )
        val json = CloudJson.stringify(payload)
        val parsed = CloudJson.parseObject(json)
        assertEquals("dev-abc", parsed["deviceId"])
        assertEquals("douyin-a", parsed["group"])
        assertEquals(listOf("ocr", "yolo", "hid", "cloud"), parsed["capabilities"])
        @Suppress("UNCHECKED_CAST")
        val screen = parsed["screen"] as Map<String, Any?>
        assertEquals(1080.0, screen["width"])
        assertEquals(2400.0, screen["height"])
        assertEquals(true, parsed["imeDefault"])
    }

    @Test
    fun parseTaskAssignDefaultsAndClamps() {
        val task = CloudProtocol.parseTaskAssign(
            mapOf(
                "taskId" to "t1",
                "script" to mapOf(
                    "mode" to "inline",
                    "source" to "log(1)",
                    "sha256" to CloudProtocol.sha256Hex("log(1)"),
                ),
            ),
        )
        assertEquals("t1", task.name)
        assertEquals(CloudProtocol.DEFAULT_TASK_TIMEOUT_MS, task.timeoutMs)
        assertEquals(0L, task.expireAt)
        assertTrue(task.params.isEmpty())
        assertTrue(task.requires.isEmpty())

        val clamped = CloudProtocol.parseTaskAssign(
            mapOf(
                "taskId" to "t2",
                "script" to mapOf("mode" to "inline", "source" to "x", "sha256" to "y"),
                "timeoutMs" to 999_999_999_999.0,
                "requires" to listOf("OCR", "Hid"),
            ),
        )
        assertEquals(CloudProtocol.MAX_TASK_TIMEOUT_MS, clamped.timeoutMs)
        assertEquals(listOf("ocr", "hid"), clamped.requires)
    }

    @Test
    fun sha256Verification() {
        val source = "cloud.reportProgress(0.5, 'half')"
        val ok = task(source = source, sha256 = CloudProtocol.sha256Hex(source))
        assertTrue(CloudProtocol.verifyScriptSha256(ok))
        // Tampered source / wrong hash / missing hash all reject.
        assertFalse(CloudProtocol.verifyScriptSha256(ok.copy(source = "$source ")))
        assertFalse(CloudProtocol.verifyScriptSha256(ok.copy(sha256 = "0".repeat(64))))
        assertFalse(CloudProtocol.verifyScriptSha256(ok.copy(sha256 = "")))
        // Uppercase hash from the center is normalized at parse time.
        val parsed = CloudProtocol.parseTaskAssign(
            mapOf(
                "taskId" to "t",
                "script" to mapOf(
                    "mode" to "inline",
                    "source" to source,
                    "sha256" to CloudProtocol.sha256Hex(source).uppercase(),
                ),
            ),
        )
        assertTrue(CloudProtocol.verifyScriptSha256(parsed))
    }

    @Test
    fun requiresPrecheck() {
        val capabilities = listOf("ocr", "hid", "cloud")
        assertEquals(
            emptyList<String>(),
            CloudProtocol.missingCapabilities(listOf("ocr", "hid"), capabilities),
        )
        assertEquals(
            listOf("yolo"),
            CloudProtocol.missingCapabilities(listOf("ocr", "yolo"), capabilities),
        )
        // Unknown future capability counts as missing, duplicates collapse.
        assertEquals(
            listOf("gps"),
            CloudProtocol.missingCapabilities(listOf("gps", "GPS"), capabilities),
        )
    }

    @Test
    fun rejectionReasonOrder() {
        val now = 1_000_000L
        val caps = listOf("cloud")
        // Bundle mode rejected before anything else.
        assertTrue(
            CloudProtocol.rejectionReason(
                task(scriptMode = "bundle", source = "", sha256 = ""), caps, now,
            )!!.startsWith("SCRIPT_MODE_UNSUPPORTED"),
        )
        assertTrue(
            CloudProtocol.rejectionReason(task(source = "", sha256 = ""), caps, now)!!
                .startsWith("SCRIPT_EMPTY"),
        )
        assertTrue(
            CloudProtocol.rejectionReason(task(sha256 = "0".repeat(64)), caps, now)!!
                .startsWith("SHA256_MISMATCH"),
        )
        assertTrue(
            CloudProtocol.rejectionReason(task(requires = listOf("yolo")), caps, now)!!
                .startsWith("CAPABILITY_MISSING"),
        )
        assertTrue(
            CloudProtocol.rejectionReason(task(expireAt = now - 1), caps, now)!!
                .startsWith("TASK_EXPIRED"),
        )
        assertNull(CloudProtocol.rejectionReason(task(), caps, now))
        assertNull(CloudProtocol.rejectionReason(task(expireAt = now + 60_000), caps, now))
    }

    @Test
    fun backoffStepsAndJitterBounds() {
        assertEquals(500L, CloudBackoff.baseDelayMs(0))
        assertEquals(1_000L, CloudBackoff.baseDelayMs(1))
        assertEquals(2_000L, CloudBackoff.baseDelayMs(2))
        assertEquals(5_000L, CloudBackoff.baseDelayMs(3))
        assertEquals(10_000L, CloudBackoff.baseDelayMs(4))
        assertEquals(10_000L, CloudBackoff.baseDelayMs(99))
        val random = Random(42)
        repeat(200) {
            val delay = CloudBackoff.delayMs(3, random)
            assertTrue("delay $delay out of jitter bounds", delay in 4_000..6_000)
        }
    }

    @Test
    fun jsonRoundTripNestedAndEscapes() {
        val value = linkedMapOf<String, Any?>(
            "text" to "引号\"反斜杠\\换行\n制表\temoji😀",
            "nums" to listOf(1.0, 2.5, -3.0),
            "nested" to linkedMapOf("a" to listOf(true, false, null)),
            "big" to 1798000000000L,
        )
        val parsed = CloudJson.parseObject(CloudJson.stringify(value))
        assertEquals(value["text"], parsed["text"])
        assertEquals(value["nums"], parsed["nums"])
        assertEquals(1798000000000.0, parsed["big"])
    }

    @Test
    fun pairingRegisterAndRegisteredParse() {
        val payload = CloudProtocol.deviceRegisterPayload(
            CloudProtocol.DeviceInfo(
                deviceId = "dev-1", deviceName = "n", group = "g",
                capabilities = listOf("cloud"), appVersion = "1",
                model = "M", androidVersion = "13",
                screenWidth = 1080, screenHeight = 2400,
                imeDefault = true, pairingCode = "AB3K9XYZ",
            ),
        )
        assertEquals("AB3K9XYZ", payload["pairingCode"])
        val registered = CloudProtocol.parseRegistered(
            mapOf(
                "sessionId" to "s", "serverTime" to 1L,
                "pendingTasks" to 0L, "deviceToken" to "dt",
                "tokenExpiresAt" to 2L, "owner" to "alice",
                "authMode" to "paired",
            ),
        )
        assertEquals("dt", registered.deviceToken)
        assertEquals("alice", registered.owner)
        assertEquals("paired", registered.authMode)
    }

    private fun task(
        scriptMode: String = "inline",
        source: String = "log('hi')",
        sha256: String = CloudProtocol.sha256Hex("log('hi')"),
        requires: List<String> = emptyList(),
        expireAt: Long = 0L,
    ) = CloudProtocol.TaskAssign(
        taskId = "task-1",
        name = "test",
        scriptMode = scriptMode,
        source = source,
        sha256 = sha256,
        params = emptyMap(),
        requires = requires,
        timeoutMs = 60_000,
        expireAt = expireAt,
    )

    private fun assertProtocolError(code: String, block: () -> Unit) {
        try {
            block()
            fail("expected ProtocolException $code")
        } catch (e: CloudProtocol.ProtocolException) {
            assertEquals(code, e.code)
        }
    }
}
