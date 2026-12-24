package org.autojs.feature.cloud

import java.security.MessageDigest
import java.util.UUID
import kotlin.random.Random

/**
 * Cloud-control wire protocol v1 (docs/ocr-yolo-hid/CLOUD-CONTROL-DESIGN.md
 * section 2, phase-1 subset). One JSON text frame per message:
 *
 *   {"v":1,"id":"uuid","type":"task.assign","ts":1798000000000,"payload":{...}}
 *
 * The phone dials `ws://host:8766/?token=xxx` (token omitted when empty)
 * and sends `device.register` as the first frame. Unknown types are
 * answered with `error {code:"UNKNOWN_TYPE"}` without dropping the
 * connection, so newer centers stay compatible with older devices.
 *
 * Pure logic only — socket/framing lives in [CloudClient].
 */
object CloudProtocol {

    const val VERSION = 1

    // Device -> center
    const val TYPE_DEVICE_REGISTER = "device.register"
    const val TYPE_TASK_ACK = "task.ack"
    const val TYPE_TASK_STATUS = "task.status"
    const val TYPE_LOG_BATCH = "log.batch"
    const val TYPE_WORDBANK_SYNCED = "wordbank.synced"

    // Center -> device
    const val TYPE_DEVICE_REGISTERED = "device.registered"
    const val TYPE_TASK_ASSIGN = "task.assign"
    const val TYPE_CONTROL_STOP_TASK = "control.stopTask"
    const val TYPE_WORDBANK_SYNC = "wordbank.sync"

    // Both directions
    const val TYPE_PING = "ping"
    const val TYPE_PONG = "pong"
    const val TYPE_ERROR = "error"

    /** Types this client understands from the center. */
    val INBOUND_TYPES = setOf(
        TYPE_DEVICE_REGISTERED,
        TYPE_TASK_ASSIGN,
        TYPE_CONTROL_STOP_TASK,
        TYPE_WORDBANK_SYNC,
        TYPE_PING,
        TYPE_PONG,
        TYPE_ERROR,
    )

    data class Envelope(
        val id: String,
        val type: String,
        val ts: Long,
        val payload: Map<String, Any?>,
    )

    class ProtocolException(val code: String, message: String) : Exception(message)

    fun encode(type: String, payload: Map<String, Any?>, ts: Long = System.currentTimeMillis()): String =
        CloudJson.stringify(
            linkedMapOf<String, Any?>(
                "v" to VERSION,
                "id" to UUID.randomUUID().toString(),
                "type" to type,
                "ts" to ts,
                "payload" to payload,
            ),
        )

    /** Parses one frame; throws [ProtocolException] with a wire error code. */
    fun decode(frame: String): Envelope {
        val root = try {
            CloudJson.parseObject(frame)
        } catch (e: CloudJson.ParseException) {
            throw ProtocolException("BAD_JSON", "frame is not a JSON object: ${e.message}")
        }
        val version = CloudJson.longOf(root, "v")
            ?: throw ProtocolException("BAD_ENVELOPE", "missing numeric v")
        if (version != VERSION.toLong()) {
            throw ProtocolException("UNSUPPORTED_VERSION", "protocol v$version not supported (v$VERSION only)")
        }
        val type = CloudJson.stringOf(root, "type")?.takeIf { it.isNotBlank() }
            ?: throw ProtocolException("BAD_ENVELOPE", "missing type")
        return Envelope(
            id = CloudJson.stringOf(root, "id") ?: "",
            type = type,
            ts = CloudJson.longOf(root, "ts") ?: 0L,
            payload = CloudJson.objectOf(root, "payload") ?: emptyMap(),
        )
    }

    // ---- device -> center payloads --------------------------------------

    data class DeviceInfo(
        val deviceId: String,
        val deviceName: String,
        val group: String,
        /** Ticked feature ids available on this device, e.g. ["ocr","yolo","hid","cloud"]. */
        val capabilities: List<String>,
        val appVersion: String,
        val model: String,
        val androidVersion: String,
        val screenWidth: Int,
        val screenHeight: Int,
        /** True when the built-in IME is the system default input method. */
        val imeDefault: Boolean,
        val hardwareId: String = "",
        val appPackage: String = "",
        val pairingCode: String = "",
        val deviceToken: String = "",
    )

    fun deviceRegisterPayload(info: DeviceInfo): Map<String, Any?> = linkedMapOf(
        "deviceId" to info.deviceId,
        "deviceName" to info.deviceName,
        "group" to info.group,
        "capabilities" to info.capabilities,
        "appVersion" to info.appVersion,
        "model" to info.model,
        "androidVersion" to info.androidVersion,
        "screen" to linkedMapOf("width" to info.screenWidth, "height" to info.screenHeight),
        "imeDefault" to info.imeDefault,
        "hardwareId" to info.hardwareId,
        "appPackage" to info.appPackage,
        "pairingCode" to info.pairingCode,
        "deviceToken" to info.deviceToken,
    )

    fun taskAckPayload(taskId: String, accepted: Boolean, reason: String?): Map<String, Any?> =
        linkedMapOf(
            "taskId" to taskId,
            "accepted" to accepted,
            "reason" to reason,
        )

    /**
     * status: queued | running | succeeded | failed | stopped | timeout.
     * progress is 0.0..1.0 when known, result is a JSON-shaped summary
     * (script return value / error object) or null.
     */
    fun taskStatusPayload(
        taskId: String,
        status: String,
        progress: Double?,
        message: String?,
        result: Any?,
    ): Map<String, Any?> = linkedMapOf(
        "taskId" to taskId,
        "status" to status,
        "progress" to progress,
        "message" to message,
        "result" to result,
    )

    data class LogLine(val ts: Long, val level: String, val text: String)

    fun logBatchPayload(taskId: String, lines: List<LogLine>): Map<String, Any?> =
        linkedMapOf(
            "taskId" to taskId,
            "lines" to lines.map {
                linkedMapOf<String, Any?>("ts" to it.ts, "level" to it.level, "text" to it.text)
            },
        )

    fun errorPayload(code: String, message: String): Map<String, Any?> =
        linkedMapOf("code" to code, "message" to message)

    // ---- center -> device payloads --------------------------------------

    data class Registered(
        val sessionId: String,
        val serverTime: Long,
        val pendingTasks: Int,
        val deviceToken: String = "",
        val tokenExpiresAt: Long = 0L,
        val owner: String = "",
        val authMode: String = "",
    )

    fun parseRegistered(payload: Map<String, Any?>): Registered = Registered(
        sessionId = CloudJson.stringOf(payload, "sessionId") ?: "",
        serverTime = CloudJson.longOf(payload, "serverTime") ?: 0L,
        pendingTasks = (CloudJson.longOf(payload, "pendingTasks") ?: 0L).toInt(),
        deviceToken = CloudJson.stringOf(payload, "deviceToken") ?: "",
        tokenExpiresAt = CloudJson.longOf(payload, "tokenExpiresAt") ?: 0L,
        owner = CloudJson.stringOf(payload, "owner") ?: "",
        authMode = CloudJson.stringOf(payload, "authMode") ?: "",
    )

    /**
     * One assigned task. Phase 1 is inline source only; bundle mode is
     * rejected at ack time (phase 2) instead of being silently ignored.
     */
    data class TaskAssign(
        val taskId: String,
        val name: String,
        val scriptMode: String,
        val source: String,
        val sha256: String,
        val params: Map<String, Any?>,
        val requires: List<String>,
        val timeoutMs: Long,
        /** Epoch ms after which a still-queued task must not start; 0 = no expiry. */
        val expireAt: Long,
        /** Schedule display info (定时任务): type/nextRunAt/enabled, empty for one-shot. */
        val scheduleType: String = "",
        val scheduleNextRunAt: Long = 0L,
        val scheduleEnabled: Boolean = false,
    )

    const val DEFAULT_TASK_TIMEOUT_MS: Long = 30 * 60 * 1000L
    const val MAX_TASK_TIMEOUT_MS: Long = 24 * 60 * 60 * 1000L

    fun parseTaskAssign(payload: Map<String, Any?>): TaskAssign {
        val taskId = CloudJson.stringOf(payload, "taskId")?.takeIf { it.isNotBlank() }
            ?: throw ProtocolException("BAD_TASK", "task.assign missing taskId")
        val script = CloudJson.objectOf(payload, "script")
            ?: throw ProtocolException("BAD_TASK", "task.assign missing script object")
        val mode = CloudJson.stringOf(script, "mode") ?: "inline"
        val timeoutMs = (CloudJson.longOf(payload, "timeoutMs") ?: DEFAULT_TASK_TIMEOUT_MS)
            .coerceIn(1_000L, MAX_TASK_TIMEOUT_MS)
        return TaskAssign(
            taskId = taskId,
            name = CloudJson.stringOf(payload, "name") ?: taskId,
            scriptMode = mode,
            source = CloudJson.stringOf(script, "source") ?: "",
            sha256 = (CloudJson.stringOf(script, "sha256") ?: "").lowercase(),
            params = CloudJson.objectOf(payload, "params") ?: emptyMap(),
            requires = CloudJson.stringListOf(payload, "requires").map { it.lowercase() },
            timeoutMs = timeoutMs,
            expireAt = CloudJson.longOf(payload, "expireAt") ?: 0L,
            scheduleType = CloudJson.objectOf(payload, "schedule")
                ?.let { CloudJson.stringOf(it, "type") } ?: "",
            scheduleNextRunAt = CloudJson.objectOf(payload, "schedule")
                ?.let { CloudJson.longOf(it, "nextRunAt") } ?: 0L,
            scheduleEnabled = CloudJson.objectOf(payload, "schedule")
                ?.get("enabled") as? Boolean ?: false,
        )
    }

    fun parseStopTaskId(payload: Map<String, Any?>): String? =
        CloudJson.stringOf(payload, "taskId")?.takeIf { it.isNotBlank() }

    // ---- validation helpers (pure, unit-tested) --------------------------

    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /**
     * Script integrity: the center's sha256 must match the inline
     * source exactly. A missing/blank hash is a mismatch (phase 1
     * centers always send it), never a silent pass.
     */
    fun verifyScriptSha256(task: TaskAssign): Boolean =
        task.sha256.isNotEmpty() && task.sha256 == sha256Hex(task.source)

    /**
     * Capability precheck: every `requires` entry must be in the
     * device's registered capabilities. Returns the missing ids
     * (empty = runnable). Unknown capability names count as missing,
     * so a task requiring a future feature is rejected readably
     * instead of failing mid-run.
     */
    fun missingCapabilities(requires: List<String>, capabilities: Collection<String>): List<String> {
        val available = capabilities.map { it.lowercase() }.toSet()
        return requires.map { it.lowercase() }.filter { it !in available }.distinct()
    }

    /**
     * Rejection reason for a task that must not enter the queue, or
     * null when it may. Checked in wire order: mode, integrity,
     * capabilities, expiry. Idempotency (already-seen taskId) is the
     * queue's job, not this function's.
     */
    fun rejectionReason(
        task: TaskAssign,
        capabilities: Collection<String>,
        nowMs: Long,
    ): String? = when {
        task.scriptMode != "inline" ->
            "SCRIPT_MODE_UNSUPPORTED: mode=${task.scriptMode} (phase 1 supports inline only)"
        task.source.isEmpty() ->
            "SCRIPT_EMPTY: inline source is empty"
        !verifyScriptSha256(task) ->
            "SHA256_MISMATCH: script source does not match sha256, refusing to run"
        else -> {
            val missing = missingCapabilities(task.requires, capabilities)
            when {
                missing.isNotEmpty() ->
                    "CAPABILITY_MISSING: requires ${missing.joinToString(",")} " +
                        "but device capabilities are ${capabilities.joinToString(",").ifEmpty { "(none)" }}"
                task.expireAt in 1..nowMs ->
                    "TASK_EXPIRED: expireAt=${task.expireAt} already passed"
                else -> null
            }
        }
    }
}

/**
 * Reconnect backoff: 2s -> 5s -> 15s -> 30s cap, with +/-20% jitter so
 * a fleet of devices does not reconnect in lockstep after the center
 * restarts. Attempt counting resets after a successful registration.
 */
object CloudBackoff {

    // 内网优先快速重连：首重试 0.5s，封顶 10s（原 2/5/15/30s，
    // 服务重启时累计等待约 30s）。
    private val STEPS_MS = longArrayOf(500, 1_000, 2_000, 5_000, 10_000)

    /** Base delay (before jitter) for a 0-based failed-attempt count. */
    fun baseDelayMs(attempt: Int): Long =
        STEPS_MS[attempt.coerceIn(0, STEPS_MS.lastIndex)]

    fun delayMs(attempt: Int, random: Random = Random.Default): Long {
        val base = baseDelayMs(attempt)
        val jitter = (base * 0.2).toLong()
        if (jitter <= 0) return base
        return base + random.nextLong(-jitter, jitter + 1)
    }
}
