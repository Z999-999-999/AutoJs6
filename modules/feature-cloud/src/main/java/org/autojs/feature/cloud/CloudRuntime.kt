package org.autojs.feature.cloud

import android.content.Context
import android.os.Build
import org.autojs.feature.api.CloudConnectionSettings
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-wide cloud-control runtime: owns the [CloudClient] +
 * [TaskRunner] pair, validates inbound tasks (mode / sha256 /
 * requires / expiry) before they enter the queue, buffers
 * status/log traffic while disconnected for replay after reconnect,
 * and exposes state to the settings page, drawer and foreground
 * service notification.
 *
 * The app layer registers the script executor and device-info extras
 * (capabilities, app version, screen, IME state) via [registerHost];
 * feature-cloud itself has no engine or feature-registry dependency.
 * Registration is optional for connecting (capabilities then report
 * just ["cloud"]), but tasks cannot run without an executor.
 */
object CloudRuntime {

    /** App-layer hooks, registered once at process start (CloudAppWiring). */
    class Host(
        val executor: CloudScriptExecutor,
        /** Ticked feature ids available on this device, including "cloud". */
        val capabilities: () -> List<String>,
        val appVersion: () -> String,
        /** Real display size in pixels. */
        val screenSize: () -> Pair<Int, Int>,
        val imeDefault: () -> Boolean,
    )

    @Volatile
    private var host: Host? = null

    @Volatile
    private var appContext: Context? = null

    private val initialized = AtomicBoolean(false)

    private lateinit var client: CloudClient
    private lateinit var runner: TaskRunner

    /** Status/log frames produced while disconnected, replayed in order after registration. */
    private val outboundLock = Object()
    private val outboundBuffer = ArrayDeque<Pair<String, Map<String, Any?>>>()
    private var droppedOutbound = 0

    @Volatile
    var stateDetail: String = "未连接"
        private set

    @Volatile
    private var interruptedOnStart: List<CloudTaskQueue.Record> = emptyList()

    /** UI/notification observers; invoked on arbitrary threads. */
    private val observers = mutableListOf<() -> Unit>()

    fun registerHost(host: Host) {
        this.host = host
    }

    fun addObserver(observer: () -> Unit) {
        synchronized(observers) { observers += observer }
    }

    private fun notifyObservers() {
        val snapshot = synchronized(observers) { observers.toList() }
        snapshot.forEach { runCatching { it() } }
    }

    val isConnected: Boolean get() = initialized.get() && client.isConnected

    val connectionState: CloudClient.State
        get() = if (initialized.get()) client.state else CloudClient.State.DISCONNECTED

    val lastError: String? get() = if (initialized.get()) client.lastError else null

    val connectedSinceMs: Long get() = if (initialized.get()) client.connectedSinceMs else 0L

    fun currentTask(): CloudTaskQueue.Record? =
        if (initialized.get()) runner.queue.running() else null

    fun queuedCount(): Int = if (initialized.get()) runner.queue.queuedCount() else 0

    /** Recent received tasks (persisted), newest first, for the task-list UI. */
    fun taskRecords(): List<CloudTaskQueue.Record> =
        if (initialized.get()) runner.queue.records() else emptyList()

    /** Live task context for the `cloud` script global; null outside cloud tasks. */
    fun currentContext(): CloudTaskContext? =
        if (initialized.get()) runner.currentContext() else null

    fun statusText(): String {
        if (!initialized.get()) return "云控未启动"
        val task = currentTask()
        return when {
            client.isConnected && task != null -> "已连接 · 执行中：${task.task.name}"
            client.isConnected && queuedCount() > 0 -> "已连接 · 排队 ${queuedCount()} 个任务"
            client.isConnected -> "已连接中控"
            else -> stateDetail
        }
    }

    /**
     * Creates client+runner on first use. Safe from any thread;
     * does not connect by itself (see [connect] / [maybeAutoStart]).
     */
    fun ensureInitialized(context: Context) {
        appContext = context.applicationContext
        if (!initialized.compareAndSet(false, true)) return
        val ctx = context.applicationContext
        runner = TaskRunner(
            executorProvider = { host?.executor },
            deviceIdProvider = { CloudSettings.deviceId(ctx) },
            sink = object : TaskRunner.Sink {
                override fun onTaskStatus(record: CloudTaskQueue.Record) {
                    sendOrBuffer(
                        CloudProtocol.TYPE_TASK_STATUS,
                        CloudProtocol.taskStatusPayload(
                            taskId = record.task.taskId,
                            status = record.status.wire,
                            progress = record.progress,
                            message = record.message,
                            result = record.result,
                        ),
                    )
                    notifyObservers()
                }

                override fun onLogBatch(taskId: String, lines: List<CloudProtocol.LogLine>) {
                    sendOrBuffer(
                        CloudProtocol.TYPE_LOG_BATCH,
                        CloudProtocol.logBatchPayload(taskId, lines),
                    )
                }

                override fun onRunningTaskChanged(record: CloudTaskQueue.Record?) {
                    CloudService.refreshNotification(ctx)
                    notifyObservers()
                }
            },
            persistSnapshot = { json ->
                runCatching { queueFile(ctx).writeText(json) }
            },
            loadSnapshot = {
                runCatching {
                    queueFile(ctx).takeIf { it.isFile }?.readText()
                }.getOrNull()
            },
        )
        client = CloudClient(
            settingsProvider = { CloudSettings.loadEffective(ctx) },
            deviceInfoProvider = { deviceInfo(ctx) },
            listener = object : CloudClient.Listener {
                override fun onRegistered(registered: CloudProtocol.Registered) {
                    if (registered.deviceToken.isNotEmpty()) {
                        // Pairing / renewal / legacy migration: save
                        // device token, pairing code no longer needed.
                        CloudSettings.saveDeviceToken(
                            ctx, registered.deviceToken,
                            registered.owner, registered.tokenExpiresAt,
                        )
                    }
                    flushOutbound()
                    // Report tasks interrupted by process death and
                    // the currently running task, so the center's
                    // view reconciles with local truth.
                    interruptedOnStart.forEach { record ->
                        sendOrBuffer(
                            CloudProtocol.TYPE_TASK_STATUS,
                            CloudProtocol.taskStatusPayload(
                                record.task.taskId, record.status.wire,
                                record.progress, record.message, record.result,
                            ),
                        )
                    }
                    interruptedOnStart = emptyList()
                    runner.reportActiveTasks()
                    notifyObservers()
                }

                override fun onTaskAssign(task: CloudProtocol.TaskAssign) {
                    handleAssign(task)
                }

                override fun onStopTask(taskId: String) {
                    runner.stopTask(taskId)
                }

                override fun onAuthError(code: String, message: String) {
                    if (code == "TOKEN_REVOKED" || code == "TOKEN_EXPIRED") {
                        CloudSettings.clearDeviceToken(ctx)
                    }
                    stateDetail = "需要重新配对：$message"
                    notifyObservers()
                }

                override fun onStateChanged(state: CloudClient.State, detail: String) {
                    stateDetail = detail
                    CloudService.refreshNotification(ctx)
                    notifyObservers()
                }
            },
        )
        interruptedOnStart = runner.start()
    }

    private fun queueFile(context: Context): File =
        File(context.filesDir, "cloud-task-queue.json")

    private fun deviceInfo(context: Context): CloudProtocol.DeviceInfo {
        val settings = CloudSettings.loadEffective(context)
        val (width, height) = host?.screenSize?.invoke() ?: (0 to 0)
        return CloudProtocol.DeviceInfo(
            deviceId = CloudSettings.deviceId(context),
            deviceName = settings.deviceName.ifBlank {
                CloudSettings.defaultDeviceName(context)
            },
            group = settings.group,
            capabilities = host?.capabilities?.invoke() ?: listOf("cloud"),
            appVersion = host?.appVersion?.invoke() ?: "",
            model = Build.MODEL ?: "",
            androidVersion = Build.VERSION.RELEASE ?: "",
            screenWidth = width,
            screenHeight = height,
            imeDefault = host?.imeDefault?.invoke() ?: false,
            pairingCode = if (CloudSettings.loadDeviceToken(context).isEmpty()) {
                settings.pairingCode
            } else {
                ""
            },
            hardwareId = CloudSettings.hardwareId(context),
            appPackage = context.packageName,
            deviceToken = CloudSettings.loadDeviceToken(context),
        )
    }

    /**
     * Inbound task.assign: validate first (rejected tasks never enter
     * the queue), then enqueue; ack either way. Duplicates ack as
     * accepted and replay their recorded status (idempotency).
     */
    private fun handleAssign(task: CloudProtocol.TaskAssign) {
        val capabilities = host?.capabilities?.invoke() ?: listOf("cloud")
        val rejection = CloudProtocol.rejectionReason(
            task, capabilities, System.currentTimeMillis(),
        )
        if (rejection != null) {
            sendOrBuffer(
                CloudProtocol.TYPE_TASK_ACK,
                CloudProtocol.taskAckPayload(task.taskId, accepted = false, reason = rejection),
            )
            sendOrBuffer(
                CloudProtocol.TYPE_TASK_STATUS,
                CloudProtocol.taskStatusPayload(
                    task.taskId, CloudTaskQueue.Status.FAILED.wire,
                    progress = null, message = rejection, result = null,
                ),
            )
            return
        }
        when (val result = runner.submit(task)) {
            is CloudTaskQueue.EnqueueResult.Accepted -> sendOrBuffer(
                CloudProtocol.TYPE_TASK_ACK,
                CloudProtocol.taskAckPayload(task.taskId, accepted = true, reason = null),
            )
            is CloudTaskQueue.EnqueueResult.Duplicate -> sendOrBuffer(
                CloudProtocol.TYPE_TASK_ACK,
                CloudProtocol.taskAckPayload(
                    task.taskId, accepted = true,
                    reason = "duplicate taskId, replaying recorded state (${result.record.status.wire})",
                ),
            )
            is CloudTaskQueue.EnqueueResult.Rejected -> sendOrBuffer(
                CloudProtocol.TYPE_TASK_ACK,
                CloudProtocol.taskAckPayload(task.taskId, accepted = false, reason = result.reason),
            )
        }
        notifyObservers()
    }

    private fun sendOrBuffer(type: String, payload: Map<String, Any?>) {
        if (initialized.get() && client.send(type, payload)) return
        synchronized(outboundLock) {
            if (outboundBuffer.size >= MAX_BUFFERED_FRAMES) {
                outboundBuffer.removeFirst()
                droppedOutbound++
            }
            outboundBuffer.addLast(type to payload)
        }
    }

    private fun flushOutbound() {
        val frames = synchronized(outboundLock) {
            val copy = outboundBuffer.toList()
            outboundBuffer.clear()
            copy
        }
        frames.forEach { (type, payload) -> client.send(type, payload) }
    }

    // ---- start / stop ----------------------------------------------------

    /**
     * Manual connect from the settings page / drawer: clears the
     * manual-stop flag, starts the foreground service when configured
     * (it owns the connection lifecycle), otherwise connects in-process.
     */
    fun connect(context: Context) {
        ensureInitialized(context)
        CloudSettings.setManualStop(context, false)
        val settings = CloudSettings.loadEffective(context)
        if (settings.foregroundService) {
            CloudService.start(context)
            // Service may already be running with stale settings
            // (renamed device / changed group): force re-register.
            if (client.state != CloudClient.State.DISCONNECTED) client.restart()
        } else {
            client.restart()
        }
        notifyObservers()
    }

    /** Manual disconnect: stops reconnecting and the foreground service. */
    fun disconnect(context: Context) {
        ensureInitialized(context)
        CloudSettings.setManualStop(context, true)
        client.stop()
        CloudService.stop(context)
        notifyObservers()
    }

    /**
     * App-process-start hook: connect when the effective settings say
     * autoStart, a serverUrl exists, and the user has not manually
     * disconnected. Foreground-service start from the background is
     * restricted on Android 12+; when the process was started by the
     * user opening the app this is fine, and failures fall back to an
     * in-process connection attempt.
     */
    fun maybeAutoStart(context: Context) {
        ensureInitialized(context)
        val settings = CloudSettings.loadEffective(context)
        if (!settings.isConfigured || !settings.autoStart) return
        if (CloudSettings.isManualStop(context)) return
        startConnection(context, settings)
    }

    /** BOOT_COMPLETED hook: same as [maybeAutoStart] but gated on bootStart. */
    fun maybeBootStart(context: Context) {
        ensureInitialized(context)
        val settings = CloudSettings.loadEffective(context)
        if (!settings.isConfigured || !settings.bootStart) return
        if (CloudSettings.isManualStop(context)) return
        startConnection(context, settings)
    }

    private fun startConnection(context: Context, settings: CloudConnectionSettings) {
        if (settings.foregroundService) {
            val started = runCatching { CloudService.start(context) }.isSuccess
            if (started) return
            // Background FGS start denied: connect in-process; the
            // service can be started later from the settings page.
        }
        client.start()
    }

    /** Called by CloudService once it is foreground: begin connecting. */
    internal fun onServiceStarted(context: Context) {
        ensureInitialized(context)
        client.start()
    }

    internal fun onServiceStopped() {
        if (initialized.get()) client.stop()
    }

    private const val MAX_BUFFERED_FRAMES = 200
}
