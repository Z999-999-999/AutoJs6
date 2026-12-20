package org.autojs.autojs.runtime.api.modules.feature

import org.autojs.autojs.runtime.ScriptRuntime
import org.autojs.autojs.runtime.api.modules.ScriptFunction
import org.autojs.autojs.runtime.api.modules.ScriptModule

/**
 * The `yolov8Api` global: multi-instance YOLO entry
 * (FeatureBridge's YoloBridge). `newYolov8()` returns the provider's
 * script-facing instance (feature-yolo YoloEngine); the generated binding
 * passes it through ScriptArgs.toJs, so Rhino wraps the Java object.
 * NOTE (待 CI/真机验证): the instance's own methods (initYoloModel /
 * detectBitmap / release / getErrorMsg) are NOT KSP-bound; whether Rhino
 * reflection exposes them with usable argument conversion (config map,
 * Bitmap, label list) must be verified on device. If not, the provider
 * must return a script-facing wrapper instead of the raw engine.
 */
@ScriptModule(name = "yolov8Api", dollarPrefix = false)
class Yolov8ApiModule(private val runtime: ScriptRuntime) {

    private val bridge get() = runtime.featureGlobals.yolov8Api

    @ScriptFunction
    fun newYolov8(): Any = bridge.newYolov8()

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
        useVulkan: Int,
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
