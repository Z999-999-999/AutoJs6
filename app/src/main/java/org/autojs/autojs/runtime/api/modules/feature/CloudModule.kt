package org.autojs.autojs.runtime.api.modules.feature

import org.autojs.autojs.runtime.ScriptRuntime
import org.autojs.autojs.runtime.api.modules.AugmentMembers
import org.autojs.autojs.runtime.api.modules.ScriptFunction
import org.autojs.autojs.runtime.api.modules.ScriptInstall
import org.autojs.autojs.runtime.api.modules.ScriptInstallNames
import org.autojs.autojs.runtime.api.modules.ScriptModule
import org.autojs.autojs.runtime.api.modules.ScriptModuleInstallation
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.Undefined

/**
 * The `cloud` global: thin KSP binding over FeatureBridge's
 * CloudBridge (modules/feature-bridge), backed by the live cloud
 * task context from feature-cloud's CloudRuntime.
 *
 * Only meaningful inside a task assigned by the control center:
 * `cloud.params` / `cloud.taskId` / `cloud.deviceId` are property
 * snapshots taken when the module object is built (the task context
 * is already set by then — TaskRunner sets it before the engine
 * starts), the functions query the live context per call. Outside a
 * cloud task the properties read empty and the functions throw a
 * readable CLOUD_NOT_IN_TASK error (placeholder object, same pattern
 * as unticked features).
 *
 * dollarPrefix = false: the script surface is exactly `cloud`.
 */
@ScriptModule(name = "cloud", dollarPrefix = false)
class CloudModule(private val runtime: ScriptRuntime) {

    private val bridge get() = runtime.featureGlobals.cloud

    @ScriptInstall(names = [ScriptInstallNames(["params", "taskId", "deviceId"])])
    fun install(installation: ScriptModuleInstallation) =
        installation.onBuilt { members ->
            AugmentMembers.defineProperties(
                listOf(
                    "params" to jsValue(bridge.params()),
                    "taskId" to bridge.taskId(),
                    "deviceId" to bridge.deviceId(),
                ),
                members,
            )
        }

    /**
     * EC-style task info (cf. ecloud.getTaskInfo()):
     * {taskId, name, deviceId, params}; fields read empty outside a task.
     */
    @ScriptFunction
    fun getTaskInfo(): Any? = jsValue(bridge.getTaskInfo())

    /** True when this script is running as a cloud task. Never throws. */
    @ScriptFunction
    fun isInTask(): Boolean = bridge.isInTask()

    /** Progress 0.0..1.0 with an optional message, shown on the center panel. */
    @ScriptFunction
    fun reportProgress(progress: Double, message: String?) =
        bridge.reportProgress(progress, message)

    @ScriptFunction
    fun reportProgress(progress: Double) = bridge.reportProgress(progress, null)

    /** Long-wait keepalive for the task stall watchdog (10 min). */
    @ScriptFunction
    fun heartbeat() = bridge.heartbeat()

    /** Log line collected into this task's log stream (same as log()). */
    @ScriptFunction
    fun log(text: String) = bridge.log(text)

    /** Cooperative stop check: poll in long loops, exit when true. */
    @ScriptFunction
    fun isCancelled(): Boolean = bridge.isCancelled()

    /** JSON-shaped params -> Rhino objects so cloud.params.keyword works. */
    private fun jsValue(value: Any?): Any? = when (value) {
        null -> Undefined.instance
        is Map<*, *> -> NativeObject().apply {
            for ((k, v) in value) defineProperty(k.toString(), jsValue(v), 0)
        }
        is List<*> -> NativeArray(value.map { jsValue(it) }.toTypedArray())
        is Number, is String, is Boolean -> value
        else -> value.toString()
    }
}
