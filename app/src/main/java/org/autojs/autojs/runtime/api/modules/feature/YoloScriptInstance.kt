package org.autojs.autojs.runtime.api.modules.feature

import androidx.annotation.Keep
import org.autojs.feature.yolo.YoloConfig
import org.autojs.feature.yolo.YoloDetection
import org.autojs.feature.yolo.YoloEngine
import java.io.Closeable

/**
 * Script-facing YOLO instance returned by `yolov8Api.newYolov8()`
 * (SCRIPT-API-SPEC section 3). Wraps one [YoloEngine]; see
 * [FeatureScriptValues] for why the raw engine cannot be handed to
 * Rhino directly. Two gaps this class closes that no conversion of
 * the raw engine could:
 *
 *  - the spec/example call `getDefaultConfig(...)` on the *instance*,
 *    but [YoloEngine] has no such method (only the `yolov8Api` global
 *    and `YoloConfig.defaultConfig` do);
 *  - `initYoloModel` on the engine takes a [YoloConfig], while scripts
 *    hold the config *map* that `getDefaultConfig` returned (possibly
 *    tweaked, e.g. `config["num_thread"] = 2`).
 *
 * ```javascript
 * let yolov8s = yolov8Api.newYolov8();
 * let config = yolov8s.getDefaultConfig("yolov8s-640", 640, 0.25, 0.35,
 *                                       "ALL", 0, ["aixin", "pinglun"]);
 * let ok = yolov8s.initYoloModel(config, "/sdcard/model.ncnn.param",
 *                                "/sdcard/model.ncnn.bin");
 * let bitmap = images.captureScreen();
 * let result = yolov8s.detectBitmap(bitmap, ["pinglun"]);
 * result.forEach(item => log(item.name, item.confidence, item.center.x));
 * bitmap.recycle();
 * yolov8s.release();
 * ```
 *
 * Errors never throw across the script boundary: init returns false,
 * detection returns an empty array, [getErrorMsg] explains the last
 * failure (null when the last call succeeded; the engine's empty
 * string is normalised to null per spec section 1.2).
 */
@Keep
class YoloScriptInstance(
    private val engine: YoloEngine,
    /**
     * Resolves a relative model path against the script working
     * directory (the project dir in the host, the extracted
     * `files/project` dir in a packaged app), same semantics as
     * `files.path(...)`. Wired to `ScriptRuntime.files.path` by
     * FeatureAppWiring; identity by default so a relative path keeps
     * failing loudly instead of resolving against the process cwd.
     */
    private val pathResolver: (String) -> String? = { it },
) : Closeable {

    /** Wrapper-side failure (bad argument shape); engine errors pass through. */
    @Volatile
    private var wrapperError: String? = null

    /**
     * `getDefaultConfig(modelName, inputSize, confThreshold,
     * iouThreshold, bindCpu, useVulkan, labels)` -> plain JS config
     * object the script may tweak before [initYoloModel]. Same keys as
     * the `yolov8Api.getDefaultConfig` global (FeatureBridge), plus
     * `num_thread` (spec example). `useVulkan` accepts 0 / 1 / "auto"
     * (also true/false, "cpu"/"vulkan"); "auto" is preserved in the
     * returned object and honoured by [initYoloModel].
     */
    fun getDefaultConfig(
        modelName: Any?,
        inputSize: Any?,
        confThreshold: Any?,
        iouThreshold: Any?,
        bindCpu: Any?,
        useVulkan: Any?,
        labels: Any?,
    ): Any {
        wrapperError = null
        return FeatureScriptValues.jsValue(
            YoloScriptConfig.defaultMap(
                modelName = FeatureScriptValues.stringValue(modelName) ?: "yolov8s-640",
                inputSize = FeatureScriptValues.intValue(inputSize, 640),
                confThreshold = FeatureScriptValues.doubleValue(confThreshold, 0.25),
                iouThreshold = FeatureScriptValues.doubleValue(iouThreshold, 0.35),
                bindCpu = FeatureScriptValues.stringValue(bindCpu) ?: "ALL",
                useVulkan = useVulkan,
                labels = FeatureScriptValues.stringList(labels),
            ),
        )
    }

    /**
     * `initYoloModel(config, paramPath, binPath)`: config is the object
     * from [getDefaultConfig] (JS object / Map, aliases in
     * [YoloScriptConfig.parse]) or a [YoloConfig] from Java interop.
     * Blank paths fall back to `paramPath` / `binPath` inside config.
     * Relative paths resolve against the script working directory
     * (project dir), so weights bundled in the project load with the
     * same `models/model.ncnn.param` spelling in the host and in a
     * packaged app; absolute paths are used as-is.
     */
    fun initYoloModel(config: Any?, paramPath: Any?, binPath: Any?): Boolean =
        initYoloModel(config, paramPath, binPath, null, null)

    /** With optional expected SHA-256 of the param/bin files (null = skip). */
    fun initYoloModel(
        config: Any?,
        paramPath: Any?,
        binPath: Any?,
        expectedParamSha256: Any?,
        expectedBinSha256: Any?,
    ): Boolean {
        wrapperError = null
        val configMap = if (config is YoloConfig) null else FeatureScriptValues.configMap(config)
        val parsed = when {
            config is YoloConfig -> config
            configMap != null -> YoloScriptConfig.parse(configMap)
            else -> {
                wrapperError = "YOLO_INVALID_CONFIG: initYoloModel expects the config " +
                    "object from getDefaultConfig(...), " +
                    "got ${FeatureScriptValues.describe(config)}"
                return false
            }
        }
        val param = FeatureScriptValues.stringValue(paramPath)
            ?: configMap?.let { FeatureScriptValues.stringValue(it["paramPath"] ?: it["param_path"]) }
        val bin = FeatureScriptValues.stringValue(binPath)
            ?: configMap?.let { FeatureScriptValues.stringValue(it["binPath"] ?: it["bin_path"]) }
        if (param == null || bin == null) {
            wrapperError = "YOLO_INVALID_MODEL_PATH: initYoloModel(config, paramPath, " +
                "binPath) needs non-empty .ncnn.param/.ncnn.bin paths"
            return false
        }
        return engine.initYoloModel(
            parsed,
            resolveModelPath(param, pathResolver),
            resolveModelPath(bin, pathResolver),
            FeatureScriptValues.stringValue(expectedParamSha256),
            FeatureScriptValues.stringValue(expectedBinSha256),
        )
    }

    fun detectBitmap(image: Any?): Any = detect(image, null)

    /** labels: JS array of class names to keep; empty/null keeps all. */
    fun detectBitmap(image: Any?, labels: Any?): Any = detect(image, labels)

    /** Alias of [detectBitmap]; both accept any `images` result or a Bitmap. */
    fun detectImage(image: Any?): Any = detect(image, null)

    fun detectImage(image: Any?, labels: Any?): Any = detect(image, labels)

    private fun detect(image: Any?, labels: Any?): Any {
        wrapperError = null
        val bitmap = FeatureScriptValues.bitmapOf(image)
        if (bitmap == null) {
            wrapperError = "YOLO_INVALID_IMAGE: expected a Bitmap or an " +
                "images.captureScreen()/images.read() result, " +
                "got ${FeatureScriptValues.describe(image)}"
            return FeatureScriptValues.jsValue(emptyList<Any?>())
        }
        val results = engine.detectBitmap(bitmap, FeatureScriptValues.stringList(labels))
        return FeatureScriptValues.jsValue(results.map(::resultMap))
    }

    /** Most recent error, or null when the last call succeeded. */
    fun getErrorMsg(): String? =
        wrapperError ?: engine.getErrorMsg().takeIf { it.isNotBlank() }

    /**
     * Diagnostic summary of the most recent raw model output (shape,
     * per-channel ranges, top-5 raw class scores), "" before the
     * first detection. Log it after a dets=0 result to tell
     * preprocessing / channel-order / output-layout causes apart.
     */
    @Keep
    fun getLastRawStats(): String = engine.getLastRawStats()

    fun isInitialized(): Boolean = engine.isInitialized

    /** Releases the native model. Safe to call repeatedly; returns true. */
    fun release(): Boolean {
        engine.release()
        return true
    }

    /** Alias of [release] (OCR spelling, for symmetric scripts). */
    fun releaseAll(): Boolean = release()

    override fun close() {
        runCatching { engine.release() }
    }

    override fun toString(): String =
        "YoloScriptInstance(initialized=${engine.isInitialized})"

    companion object {
        /**
         * Absolute paths pass through; relative paths (the bundled
         * weights layout, e.g. `models/model.ncnn.bin` inside the
         * project) resolve against the script working directory via
         * [resolver], falling back to the raw path when the resolver
         * cannot resolve it so the engine error names what the script
         * actually passed.
         */
        internal fun resolveModelPath(path: String, resolver: (String) -> String?): String =
            if (java.io.File(path).isAbsolute) path else resolver(path) ?: path

        /**
         * `{name, label, classId, confidence, left, top, right, bottom,
         * width, height, center:{x, y}}`. Spec section 3 names the class
         * field `name`; `label`/`width`/`height` are migration-friendly
         * aliases (YOLO-API-DRAFT) with identical values.
         */
        internal fun resultMap(result: YoloDetection): Map<String, Any?> = linkedMapOf(
            "name" to result.name,
            "label" to result.name,
            "classId" to result.classId,
            "confidence" to result.confidence.toDouble(),
            "left" to result.left.toDouble(),
            "top" to result.top.toDouble(),
            "right" to result.right.toDouble(),
            "bottom" to result.bottom.toDouble(),
            "width" to (result.right - result.left).toDouble(),
            "height" to (result.bottom - result.top).toDouble(),
            "center" to linkedMapOf<String, Any?>(
                "x" to result.centerX.toDouble(),
                "y" to result.centerY.toDouble(),
            ),
        )
    }
}

/**
 * Script config map <-> [YoloConfig]. Canonical keys are the ones
 * FeatureBridge's `yolov8Api.getDefaultConfig` returns
 * (modelName/inputSize/confThreshold/iouThreshold/bindCpu/useVulkan/
 * labels) plus `num_thread`; parsing additionally accepts the
 * snake_case / legacy spellings scripts historically wrote
 * (model_name, imgsz, box_thr, obj_names, useVulkanCompute, backend).
 */
internal object YoloScriptConfig {

    fun defaultMap(
        modelName: String,
        inputSize: Int,
        confThreshold: Double,
        iouThreshold: Double,
        bindCpu: String,
        useVulkan: Any?,
        labels: List<String>,
    ): Map<String, Any?> = linkedMapOf(
        "modelName" to modelName,
        "inputSize" to inputSize,
        "confThreshold" to confThreshold,
        "iouThreshold" to iouThreshold,
        "bindCpu" to bindCpu.uppercase(),
        // Preserve "auto"; normalise everything else to the 0/1 spelling
        // existing scripts compare against.
        "useVulkan" to when (vulkanMode(useVulkan)) {
            YoloConfig.VulkanMode.AUTO -> "auto"
            YoloConfig.VulkanMode.ON -> 1
            YoloConfig.VulkanMode.OFF -> 0
        },
        "labels" to labels,
        "num_thread" to 4,
        // Preprocessing defaults; scripts may set config["preprocess"]
        // = "stretch" and/or config["channelOrder"] = "bgr" for models
        // exported against stretched / BGR inputs (see YoloConfig).
        "preprocess" to "letterbox",
        "channelOrder" to "rgb",
        // Optional: FP16 arithmetic (default off, may drift confidences)
        // and debug diagnostics (timing + raw stats every frame).
        "useFp16Arithmetic" to false,
        "debug" to false,
    )

    fun parse(map: Map<String, Any?>): YoloConfig {
        fun pick(vararg keys: String): Any? =
            keys.firstNotNullOfOrNull { key -> map[key] }
        return YoloConfig(
            modelName = FeatureScriptValues.stringValue(
                pick("modelName", "model_name", "name"),
            ) ?: "yolov8s-640",
            inputSize = FeatureScriptValues.intValue(
                pick("inputSize", "input_size", "imgsz"), 640,
            ),
            confThreshold = FeatureScriptValues.doubleValue(
                pick("confThreshold", "conf_threshold", "box_thr", "conf"), 0.25,
            ).toFloat(),
            iouThreshold = FeatureScriptValues.doubleValue(
                pick("iouThreshold", "iou_threshold", "iou"), 0.35,
            ).toFloat(),
            bindCpu = when (
                FeatureScriptValues.stringValue(pick("bindCpu", "bind_cpu"))?.uppercase()
            ) {
                "BIG" -> YoloConfig.BindCpu.BIG
                "LITTLE" -> YoloConfig.BindCpu.LITTLE
                else -> YoloConfig.BindCpu.ALL
            },
            useVulkanCompute = vulkanMode(
                pick(
                    "useVulkan", "use_vulkan", "useVulkanCompute",
                    "use_vulkan_compute", "backend", "vulkan",
                ),
            ),
            labels = FeatureScriptValues.stringList(
                pick("labels", "obj_names", "classNames", "classes"),
            ),
            numThreads = FeatureScriptValues.intValue(
                pick("num_thread", "numThreads", "numThread", "threads"), 4,
            ),
            preprocessMode = when (
                FeatureScriptValues.stringValue(
                    pick("preprocess", "preprocessMode", "preprocess_mode"),
                )?.trim()?.lowercase()
            ) {
                "stretch", "resize", "direct" -> YoloConfig.PreprocessMode.STRETCH
                else -> YoloConfig.PreprocessMode.LETTERBOX
            },
            channelOrder = when (
                FeatureScriptValues.stringValue(
                    pick("channelOrder", "channel_order", "colorOrder", "color_order"),
                )?.trim()?.uppercase()
            ) {
                "BGR" -> YoloConfig.ChannelOrder.BGR
                else -> YoloConfig.ChannelOrder.RGB
            },
            useFp16Arithmetic = FeatureScriptValues.booleanValue(
                pick(
                    "useFp16Arithmetic", "use_fp16_arithmetic",
                    "fp16Arithmetic", "fp16_arith",
                ),
                false,
            ),
            debug = FeatureScriptValues.booleanValue(
                pick("debug", "yoloDebug", "yolo_debug"),
                false,
            ),
        )
    }

    /** 1/true/"vulkan" -> ON, "auto" -> AUTO, everything else -> OFF. */
    fun vulkanMode(value: Any?): YoloConfig.VulkanMode = when (val plain = FeatureScriptValues.plain(value)) {
        is String -> when (plain.trim().lowercase()) {
            "auto" -> YoloConfig.VulkanMode.AUTO
            "1", "true", "on", "vulkan" -> YoloConfig.VulkanMode.ON
            else -> YoloConfig.VulkanMode.OFF
        }
        is Boolean -> if (plain) YoloConfig.VulkanMode.ON else YoloConfig.VulkanMode.OFF
        is Number -> if (plain.toInt() == 1) YoloConfig.VulkanMode.ON else YoloConfig.VulkanMode.OFF
        else -> YoloConfig.VulkanMode.OFF
    }
}
