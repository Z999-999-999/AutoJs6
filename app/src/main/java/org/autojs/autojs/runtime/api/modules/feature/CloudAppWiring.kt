package org.autojs.autojs.runtime.api.modules.feature

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.os.Build
import android.util.Log
import android.view.WindowManager
import org.autojs.autojs.AutoJs
import org.autojs.autojs.core.accessibility.AccessibilityTool
import org.autojs.autojs.execution.ExecutionConfig
import org.autojs.autojs.execution.ScriptExecution
import org.autojs.autojs.execution.ScriptExecutionListener
import org.autojs.autojs.runtime.exception.ScriptInterruptedException
import org.autojs.autojs.script.StringScriptSource
import org.autojs.autojs6.BuildConfig
import org.autojs.feature.api.Feature
import org.autojs.feature.api.FeatureStatusProviders
import org.autojs.feature.bridge.CloudTaskHandle
import org.autojs.feature.cloud.CloudExecutionOutcome
import org.autojs.feature.cloud.CloudProtocol
import org.autojs.feature.cloud.CloudRuntime
import org.autojs.feature.cloud.CloudSettingsActivity
import org.autojs.feature.cloud.CloudScriptExecutor
import org.autojs.feature.cloud.CloudTaskContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * App-layer wiring for cloud control （云控）: registers the script
 * executor and device-info extras into feature-cloud's [CloudRuntime]
 * and auto-connects per the effective settings.
 *
 * Every entry point is guarded by [BuildConfig.FEATURE_CLOUD] first:
 * in an inrt template built without the cloud tick, feature-cloud is
 * compileOnly (absent from the APK) and the constant guard keeps the
 * class references below from ever being resolved — the same pattern
 * FeatureAppWiring uses for OCR/YOLO/HID engines. The packaged-app
 * runtime gate (project.json features ∩ BuildConfig) additionally
 * hides/disables cloud when a superset template was pruned unticked.
 */
object CloudAppWiring {

    private val installed = AtomicBoolean(false)

    /** True when cloud is packaged in this build and ticked for this app. */
    val isIncluded: Boolean
        get() = BuildConfig.FEATURE_CLOUD &&
            FeatureAppWiring.isFeatureEffective(Feature.CLOUD)

    fun statusText(): String =
        if (BuildConfig.FEATURE_CLOUD) CloudRuntime.statusText() else "云控未打包"

    fun isConnected(): Boolean =
        BuildConfig.FEATURE_CLOUD && CloudRuntime.isConnected

    /**
     * Called from App.onCreate (every process, before any script can
     * run) so boot-started processes without UI can also execute
     * assigned tasks. Auto-connect only from the main process.
     */
    fun install(application: Application) {
        if (!BuildConfig.FEATURE_CLOUD) return
        if (!installed.compareAndSet(false, true)) return
        CloudRuntime.registerHost(
            CloudRuntime.Host(
                executor = CloudEngineExecutor(application),
                capabilities = { FeatureAppWiring.effectiveFeatureIds() },
                appVersion = {
                    runCatching {
                        application.packageManager
                            .getPackageInfo(application.packageName, 0).versionName
                    }.getOrNull() ?: ""
                },
                screenSize = { realScreenSize(application) },
                imeDefault = {
                    runCatching {
                        org.autojs.feature.ime.ImeController.isDefaultIme(application)
                    }.getOrDefault(false)
                },
            ),
        )
        // Cloud page top status chips read HID state through this
        // provider (feature-cloud cannot depend on the app layer).
        FeatureStatusProviders.hidStatus = {
            if (HidConnectionManager.isIncluded) HidConnectionManager.status()
            else mapOf("connected" to false, "reconnecting" to false)
        }
        // Cloud page accessibility chip + drawer entry: status from
        // AccessibilityTool, double-tap opens system settings. The
        // switch itself is always flipped by the user.
        FeatureStatusProviders.accessibilityStatus = {
            val tool = AccessibilityTool(application)
            mapOf(
                "enabled" to tool.hasService(),
                "running" to tool.isRunning(),
                "operational" to tool.isOperational(),
                "malfunctioning" to tool.isMalfunctioning(),
            )
        }
        FeatureStatusProviders.openAccessibilitySettings = {
            AccessibilityTool(application).launchSettings()
        }
        if (isMainProcess(application) && isIncluded) {
            CloudRuntime.maybeAutoStart(application)
        }
    }

    /**
     * Opens the cloud page (status card + task list) as the packaged
     * app's home when cloud is ticked. Returns false when cloud is
     * not included so the caller falls back to the normal launch.
     */
    fun openCloudPage(context: Context): Boolean {
        if (!isIncluded) return false
        context.startActivity(Intent(context, CloudSettingsActivity::class.java))
        return true
    }

    /** Drawer / settings toggle. Blocking work happens on runtime threads. */
    fun connect(context: Context) {
        if (!BuildConfig.FEATURE_CLOUD) return
        CloudRuntime.connect(context)
    }

    fun disconnect(context: Context) {
        if (!BuildConfig.FEATURE_CLOUD) return
        CloudRuntime.disconnect(context)
    }

    /**
     * The `cloud` global's live handle for FeatureBridge, or null
     * outside a cloud task / in builds without cloud. Queried per
     * script call.
     */
    fun currentTaskHandle(): CloudTaskHandle? {
        if (!BuildConfig.FEATURE_CLOUD) return null
        val context = CloudRuntime.currentContext() ?: return null
        return object : CloudTaskHandle {
            override val taskId: String get() = context.taskId
            override val taskName: String get() = context.taskName
            override val deviceId: String get() = context.deviceId
            override val params: Map<String, Any?> get() = context.params
            override fun reportProgress(progress: Double, message: String?) =
                context.reportProgress(progress, message)
            override fun heartbeat() = context.heartbeat()
            override fun log(text: String) = context.log(text)
            override fun isCancelled(): Boolean = context.isCancelled()
        }
    }

    private fun isMainProcess(application: Application): Boolean {
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            runCatching {
                val manager = application.getSystemService(Context.ACTIVITY_SERVICE)
                    as android.app.ActivityManager
                manager.runningAppProcesses
                    ?.firstOrNull { it.pid == android.os.Process.myPid() }
                    ?.processName
            }.getOrNull()
        }
        return processName == null || processName == application.packageName
    }

    private fun realScreenSize(context: Context): Pair<Int, Int> {
        val windowManager = context.getSystemService(WindowManager::class.java)
            ?: return 0 to 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            // currentWindowMetrics is the app window, not the real
            // display when nav/status bars are excluded; maximumWindowMetrics
            // is the largest window the display can show.
            val max = windowManager.maximumWindowMetrics.bounds
            val width = maxOf(bounds.width(), max.width())
            val height = maxOf(bounds.height(), max.height())
            if (width > 0 && height > 0) return width to height
        }
        @Suppress("DEPRECATION")
        val display = windowManager.defaultDisplay
        val point = Point()
        @Suppress("DEPRECATION")
        display?.getRealSize(point)
        return point.x to point.y
    }
}

/**
 * Runs one cloud task's inline source in an independent script engine
 * (ScriptEngineService creates a fresh engine + runtime per
 * execution, so globals never leak between tasks), blocks the runner
 * thread until it finishes, collects `log()` output from the global
 * console into the task's log stream, and registers the engine's
 * forceStop for timeout/stop escalation.
 *
 * Log attribution: the global console is process-wide. Cloud tasks
 * run serially and own the screen, so entries appearing during the
 * task window are attributed to it (same window approach as
 * AgentOwnedScriptExecution's console tail). A local script the user
 * runs concurrently would interleave — acceptable for phase 1 and
 * visible as such in the panel.
 */
private class CloudEngineExecutor(
    private val application: Application,
) : CloudScriptExecutor {

    override fun execute(
        task: CloudProtocol.TaskAssign,
        context: CloudTaskContext,
    ): CloudExecutionOutcome {
        // Boot-started processes may never have opened UI.
        AutoJs.initInstance(application)
        val autoJs = AutoJs.instance
        val console = autoJs.globalConsole
        var lastLogId = console.latestLogId

        val lock = Object()
        var outcome: CloudExecutionOutcome? = null
        var execution: ScriptExecution? = null

        val listener = object : ScriptExecutionListener {
            override fun onStart(started: ScriptExecution) {
                synchronized(lock) { execution = started }
                context.registerForceStop {
                    runCatching { started.engine?.forceStop() }
                }
                if (context.isCancelled()) {
                    runCatching { started.engine?.forceStop() }
                }
            }

            override fun onSuccess(finished: ScriptExecution, result: Any?) {
                synchronized(lock) {
                    if (outcome == null) {
                        outcome = CloudExecutionOutcome(
                            succeeded = true,
                            result = jsonShaped(result),
                        )
                    }
                    lock.notifyAll()
                }
            }

            override fun onException(finished: ScriptExecution, e: Throwable) {
                synchronized(lock) {
                    if (outcome == null) {
                        outcome = CloudExecutionOutcome(
                            succeeded = false,
                            message = when {
                                ScriptInterruptedException.causedByInterrupt(e) ->
                                    "script interrupted (stopped)"
                                else -> e.message ?: e.javaClass.simpleName
                            },
                            result = linkedMapOf<String, Any?>(
                                "error" to (e.message ?: e.javaClass.simpleName),
                                "errorClass" to e.javaClass.name,
                            ),
                        )
                    }
                    lock.notifyAll()
                }
            }
        }

        // Log pump: poll the global console window while running.
        val pumping = AtomicBoolean(true)
        val pump = thread(name = "cloud-log-pump", isDaemon = true) {
            while (pumping.get()) {
                lastLogId = drainLogs(console, lastLogId, context)
                Thread.sleep(LOG_POLL_MS)
            }
            drainLogs(console, lastLogId, context)
        }

        try {
            val workingDir = File(application.filesDir, "cloud-tasks").apply { mkdirs() }
            val config = ExecutionConfig().apply {
                workingDirectory = workingDir.absolutePath
            }
            val source = StringScriptSource("cloud:${task.name}", task.source)
            val started = autoJs.scriptEngineService.execute(source, listener, config)
            synchronized(lock) { if (execution == null) execution = started }
            context.registerForceStop {
                runCatching { started.engine?.forceStop() }
            }
            synchronized(lock) {
                while (outcome == null) {
                    lock.wait(OUTCOME_WAIT_MS)
                    // Engine destroyed without a listener callback
                    // (force-stop path): do not hang the queue forever.
                    val engine = execution?.engine
                    if (outcome == null && engine != null && engine.isDestroyed) {
                        outcome = CloudExecutionOutcome(
                            succeeded = false,
                            message = "script engine destroyed (force-stopped)",
                        )
                    }
                }
            }
        } catch (e: Exception) {
            synchronized(lock) {
                if (outcome == null) {
                    outcome = CloudExecutionOutcome(
                        succeeded = false,
                        message = "EXECUTOR_ERROR: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        } finally {
            pumping.set(false)
            pump.join(LOG_POLL_MS * 4)
        }
        return synchronized(lock) { outcome!! }
    }

    /** Forwards new console entries to the task log; returns the new cursor. */
    private fun drainLogs(
        console: org.autojs.autojs.core.console.GlobalConsole,
        sinceId: Int,
        context: CloudTaskContext,
    ): Int {
        var cursor = sinceId
        runCatching {
            for (entry in console.snapshotLogEntries()) {
                if (entry.id > sinceId) {
                    context.log(entry.content.toString(), levelName(entry.level))
                    if (entry.id > cursor) cursor = entry.id
                }
            }
        }
        return cursor
    }

    private fun levelName(level: Int): String = when (level) {
        Log.VERBOSE, Log.DEBUG -> "debug"
        Log.WARN -> "warn"
        Log.ERROR, Log.ASSERT -> "error"
        else -> "info"
    }

    /** Script return value -> JSON-shaped summary (bounded). */
    private fun jsonShaped(value: Any?): Any? = when (value) {
        null, is String, is Boolean, is Number -> value
        is Map<*, *> -> value.entries.take(MAX_RESULT_ENTRIES).associate {
            it.key.toString() to jsonShaped(it.value)
        }
        is Iterable<*> -> value.take(MAX_RESULT_ENTRIES).map { jsonShaped(it) }
        is Array<*> -> value.take(MAX_RESULT_ENTRIES).map { jsonShaped(it) }
        else -> value.toString().take(MAX_RESULT_TEXT)
    }

    companion object {
        private const val LOG_POLL_MS = 500L
        private const val OUTCOME_WAIT_MS = 1_000L
        private const val MAX_RESULT_ENTRIES = 100
        private const val MAX_RESULT_TEXT = 4_000
    }
}
