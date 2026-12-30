package org.autojs.autojs.runtime.api.modules.feature

import org.autojs.autojs.runtime.ScriptRuntime
import org.autojs.autojs.runtime.api.modules.ScriptFunction
import org.autojs.autojs.runtime.api.modules.ScriptModule

/**
 * The `yolov8Api` global: multi-instance YOLO entry
 * (FeatureBridge's YoloBridge). `newYolov8()` returns the provider's
 * script-facing instance (YoloScriptInstance wrapping feature-yolo's
 * YoloEngine); the generated binding passes it through ScriptArgs.toJs,
 * so Rhino wraps the Java object. The instance's own methods
 * (getDefaultConfig / initYoloModel / detectBitmap / release /
 * getErrorMsg / getLastRawStats) are NOT KSP-bound: Rhino invokes
 * them by reflection, which is why the wrapper declares `Any?`
 * parameters and converts script values itself (see
 * FeatureScriptValues).
 *
 * Real-device 2026-12-21 20:29 (b8dd4b3 package): the instance call
 * `yolov8s.getLastRawStats()` threw TypeError "function not found"
 * although the method exists on [YoloScriptInstance] since b8dd4b3
 * and release minify is off, while the older reflected methods
 * (init/detect/getErrorMsg) worked in the same run. The likeliest
 * cause is a stale APK/artifact on the device, but the diagnostic
 * must not depend on that one reflective route: this module also
 * exposes a KSP-bound `yolov8Api.getLastRawStats()` delegating to
 * the most recently created instance, so the dets=0 matrix can
 * always read the stats (scripts should log both typeofs).
 */
@ScriptModule(name = "yolov8Api", dollarPrefix = false)
class Yolov8ApiModule(private val runtime: ScriptRuntime) {

    private val bridge get() = runtime.featureGlobals.yolov8Api

    /** Most recent instance from [newYolov8], for [getLastRawStats]. */
    @Volatile
    private var lastInstance: YoloScriptInstance? = null

    @ScriptFunction
    fun newYolov8(): Any {
        val instance = bridge.newYolov8()
        (instance as? YoloScriptInstance)?.let { lastInstance = it }
        return instance
    }

    /**
     * Raw-output diagnostics of the most recently created instance
     * ("" before its first detection, or when no instance exists
     * yet). KSP-bound twin of the instance's reflected
     * `getLastRawStats()`; see the class doc for why both exist.
     */
    @ScriptFunction
    fun getLastRawStats(): String = lastInstance?.getLastRawStats() ?: ""

    /**
     * Pure config-map builder. labels arrives as List<Any?> (ScriptArgs.list
     * keeps elements raw); converted to List<String> here. The returned Map
     * goes through ScriptArgs.toJs -> RhinoUtils.toJsValue (待 CI 验证
     * nested List<String> becomes a JS array).
     */
    @ScriptFunction
    fun getDefaultConfig(
        modelName: String,
        inputSize: Int,
        confThreshold: Double,
        iouThreshold: Double,
        bindCpu: String,
        useVulkan: Any?,
        labels: List<Any?>,
    ): Map<String, Any?> = bridge.getDefaultConfig(
        modelName,
        inputSize,
        confThreshold,
        iouThreshold,
        bindCpu,
        useVulkan,
        FeatureJsValues.strings(labels),
    )
}
