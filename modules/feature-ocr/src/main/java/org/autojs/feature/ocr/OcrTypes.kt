package org.autojs.feature.ocr

/**
 * Script-side OCR types. Mirrors the `ocr` object in SCRIPT-API-SPEC.md:
 *
 * ```javascript
 * let paddleOcr = ocr.newOcr();
 * paddleOcr.initOcr({
 *     "type": "paddleOcrNcnnV6",  // PP-OCRv6 NCNN
 *     "modelTier": "small",       // tiny | small | medium, default small
 *     "numThread": 2,
 *     "padding": 32,              // white border added around the image
 *     "maxSideLen": 768,          // long-side resize, 0 = no resize
 *     "backend": "cpu"            // cpu | vulkan | auto, default cpu
 * });
 * let result = paddleOcr.ocrImage(img, 20 * 1000, {});
 * // result item: { label, confidence, x, y, width, height, center: {x, y} }
 * paddleOcr.releaseAll();
 * ```
 *
 * Models are user-supplied / external by default (custom training or a
 * converted PP-OCRv6 small NCNN pair); see README.md in this module
 * for the model directory convention. Nothing in this file depends on
 * Android, so config parsing and result mapping are unit-testable on JVM.
 */

/** Model size tier. Only used to pick a built-in assets sub-directory. */
enum class OcrModelTier(val id: String) {
    TINY("tiny"),
    SMALL("small"),
    MEDIUM("medium");

    companion object {
        /** Null when [id] is null/blank (use default) or not a known tier. */
        fun fromId(id: String?): OcrModelTier? =
            entries.firstOrNull { it.id == id?.trim()?.lowercase() }
    }
}

/** Inference backend. AUTO safely falls back to CPU (Vulkan garbles OCR on real devices; explicit VULKAN is opt-in). */
enum class OcrBackend(val id: String) {
    AUTO("auto"),
    CPU("cpu"),
    VULKAN("vulkan");

    companion object {
        /** Null when [id] is null/blank (use default) or not a known backend. */
        fun fromId(id: String?): OcrBackend? =
            entries.firstOrNull { it.id == id?.trim()?.lowercase() }
    }
}

/**
 * OCR configuration. All fields are script-side parameters; defaults are
 * the performance-balanced profile (PP-OCRv6 small, NCNN CPU backend;
 * Vulkan and FP16 are opt-in until device-validated, see [useFp16]).
 *
 * @property type engine type, first version only `"paddleOcrNcnnV6"`.
 * @property modelTier built-in model tier when [modelsDir] is not given.
 * @property numThread NCNN CPU thread count.
 * @property padding white border (px, in original image pixels) added
 *   before detection so text touching the edge is not clipped. Result
 *   coordinates are mapped back, so padding never leaks into results.
 * @property maxSideLen long side is scaled down to this before detection;
 *   `0` disables scaling. Detection input is rounded to a multiple of 32.
 * @property backend auto / cpu / vulkan.
 * @property modelsDir external model directory. When null, the engine
 *   looks for built-in assets `models/ocr/<tier>/` (packaged APK) and
 *   fails with a clear error if neither is available.
 * @property detName detection model base name: `<detName>.ncnn.param` +
 *   `<detName>.ncnn.bin` inside [modelsDir].
 * @property recName recognition model base name, same convention.
 * @property keysName dictionary file inside [modelsDir], one character
 *   per line, WITHOUT the CTC blank token. `dict.txt` is accepted as a
 *   fallback name when the configured file is missing.
 * @property detThreshold DBNet probability threshold for binarisation.
 * @property boxThreshold minimum mean probability inside a box to keep it.
 * @property unclipRatio DBNet box expansion ratio (PP-OCRv6 small default 1.4).
 * @property dropScore recognition results below this confidence are dropped
 *   unless overridden per call via [OcrExtra.minConfidence].
 * @property recHeight recognition input height (PP-OCRv6 uses 48).
 * @property recMaxWidth cap for the dynamic recognition input width.
 * @property useFp16 enable NCNN FP16 packed/storage/arithmetic. Default
 *   false: the reference NCNN pipeline for these models runs FP32
 *   (fp16=false) and FP16 is documented to produce NaN/garbled results
 *   on some devices; enable only after validating on the target phone.
 * @property recOutputIsProbability true when the converted rec model
 *   already ends with softmax; false (default) when it emits raw logits
 *   and the decoder must apply softmax itself. Argmax is identical either
 *   way; this only affects the reported confidence.
 * @property detInputName / detOutputName / recInputName / recOutputName
 *   NCNN blob names of the converted models (`in0` / `out0` for a plain
 *   Paddle -> ONNX -> NCNN conversion; override for custom conversions).
 */
data class OcrConfig(
    val type: String = TYPE_PADDLE_OCR_NCNN_V6,
    val modelTier: OcrModelTier = OcrModelTier.SMALL,
    val numThread: Int = 2,
    val padding: Int = 32,
    val maxSideLen: Int = 768,
    val backend: OcrBackend = OcrBackend.CPU,
    val modelsDir: String? = null,
    val detName: String = "det",
    val recName: String = "rec",
    val keysName: String = "keys.txt",
    val detThreshold: Float = 0.2f,
    val boxThreshold: Float = 0.45f,
    val unclipRatio: Float = 1.4f,
    val dropScore: Float = 0.5f,
    val recHeight: Int = 48,
    val recMaxWidth: Int = 1600,
    val useFp16: Boolean = false,
    val recOutputIsProbability: Boolean = false,
    val detInputName: String = "in0",
    val detOutputName: String = "out0",
    val recInputName: String = "in0",
    val recOutputName: String = "out0",
) {
    /** Returns a human-readable problem, or null when the config is usable. */
    fun validate(): String? = when {
        type != TYPE_PADDLE_OCR_NCNN_V6 ->
            "unsupported type \"$type\", expected \"$TYPE_PADDLE_OCR_NCNN_V6\""
        numThread !in 1..16 -> "numThread must be in 1..16, was $numThread"
        padding !in 0..256 -> "padding must be in 0..256, was $padding"
        maxSideLen != 0 && maxSideLen < 32 ->
            "maxSideLen must be 0 (no resize) or >= 32, was $maxSideLen"
        detThreshold !in 0f..1f -> "detThreshold must be in 0..1, was $detThreshold"
        boxThreshold !in 0f..1f -> "boxThreshold must be in 0..1, was $boxThreshold"
        unclipRatio !in 1f..3f -> "unclipRatio must be in 1..3, was $unclipRatio"
        dropScore !in 0f..1f -> "dropScore must be in 0..1, was $dropScore"
        recHeight !in 16..128 -> "recHeight must be in 16..128, was $recHeight"
        recMaxWidth < recHeight -> "recMaxWidth must be >= recHeight"
        detName.isBlank() || recName.isBlank() || keysName.isBlank() ->
            "detName/recName/keysName must not be blank"
        listOf(detName, recName, keysName).any { it.contains("..") } ->
            "detName/recName/keysName must not contain \"..\""
        else -> null
    }

    companion object {
        const val TYPE_PADDLE_OCR_NCNN_V6 = "paddleOcrNcnnV6"

        /**
         * Builds a config from the script-side map. Unknown keys are
         * ignored (forward compatibility); numbers may arrive as any
         * [Number] from the JS bridge; snake_case aliases are accepted
         * for the fields scripts historically wrote that way.
         */
        fun fromMap(map: Map<String, Any?>): OcrConfig {
            fun str(vararg keys: String): String? =
                keys.firstNotNullOfOrNull { map[it]?.toString()?.takeIf(String::isNotBlank) }
            fun int(vararg keys: String): Int? =
                keys.firstNotNullOfOrNull { (map[it] as? Number)?.toInt() }
            fun float(vararg keys: String): Float? =
                keys.firstNotNullOfOrNull { (map[it] as? Number)?.toFloat() }
            fun bool(vararg keys: String): Boolean? =
                keys.firstNotNullOfOrNull { map[it] as? Boolean }

            val d = OcrConfig()
            val tierRaw = str("modelTier", "model_tier")
            val modelTier = tierRaw?.let {
                OcrModelTier.fromId(it) ?: throw IllegalArgumentException(
                    "OCR_INVALID_CONFIG: modelTier \"$it\" is not one of tiny|small|medium"
                )
            } ?: d.modelTier
            val backendRaw = str("backend")
            val backend = backendRaw?.let {
                OcrBackend.fromId(it) ?: throw IllegalArgumentException(
                    "OCR_INVALID_CONFIG: backend \"$it\" is not one of cpu|vulkan|auto"
                )
            } ?: d.backend
            return d.copy(
                type = str("type") ?: d.type,
                modelTier = modelTier,
                numThread = int("numThread", "num_thread", "numThreads") ?: d.numThread,
                padding = int("padding") ?: d.padding,
                maxSideLen = int("maxSideLen", "max_side_len") ?: d.maxSideLen,
                backend = backend,
                modelsDir = str("modelsDir", "models_dir", "modelDir"),
                detName = str("detName", "det_name") ?: d.detName,
                recName = str("recName", "rec_name") ?: d.recName,
                keysName = str("keysName", "keys_name", "dictName") ?: d.keysName,
                detThreshold = float("detThreshold", "det_threshold") ?: d.detThreshold,
                boxThreshold = float("boxThreshold", "box_threshold") ?: d.boxThreshold,
                unclipRatio = float("unclipRatio", "unclip_ratio") ?: d.unclipRatio,
                dropScore = float("dropScore", "drop_score") ?: d.dropScore,
                recHeight = int("recHeight", "rec_height") ?: d.recHeight,
                recMaxWidth = int("recMaxWidth", "rec_max_width") ?: d.recMaxWidth,
                useFp16 = bool("useFp16", "use_fp16", "fp16") ?: d.useFp16,
                recOutputIsProbability = bool("recOutputIsProbability") ?: d.recOutputIsProbability,
                detInputName = str("detInputName") ?: d.detInputName,
                detOutputName = str("detOutputName") ?: d.detOutputName,
                recInputName = str("recInputName") ?: d.recInputName,
                recOutputName = str("recOutputName") ?: d.recOutputName,
            )
        }
    }
}

/** Axis-aligned region of interest, in original image pixels. */
data class OcrRegion(val x: Int, val y: Int, val width: Int, val height: Int) {
    companion object {
        fun fromMap(map: Map<String, Any?>): OcrRegion? {
            fun int(key: String): Int? = (map[key] as? Number)?.toInt()
            val x = int("x") ?: return null
            val y = int("y") ?: return null
            val w = int("width") ?: return null
            val h = int("height") ?: return null
            return if (w > 0 && h > 0) OcrRegion(x, y, w, h) else null
        }
    }
}

/** Per-call extension parameters (`extra` in the script API). */
data class OcrExtra(
    val region: OcrRegion? = null,
    /** Overrides [OcrConfig.dropScore] for this call when set. */
    val minConfidence: Float? = null,
) {
    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromMap(map: Map<String, Any?>?): OcrExtra {
            if (map.isNullOrEmpty()) return OcrExtra()
            val regionRaw = map["region"]
            val region = if (regionRaw == null) {
                null
            } else {
                @Suppress("UNCHECKED_CAST")
                (regionRaw as? Map<String, Any?>)?.let(OcrRegion::fromMap)
                    ?: throw IllegalArgumentException(
                        "OCR_INVALID_EXTRA: region must be {x, y, width, height} " +
                            "with numeric fields and width/height > 0"
                    )
            }
            val minRaw = map["minConfidence"]
            val minConfidence = if (minRaw == null) {
                null
            } else {
                (minRaw as? Number)?.toFloat()?.takeIf { it in 0f..1f }
                    ?: throw IllegalArgumentException(
                        "OCR_INVALID_EXTRA: minConfidence must be a number in 0..1"
                    )
            }
            return OcrExtra(region = region, minConfidence = minConfidence)
        }
    }
}

data class OcrPoint(val x: Int, val y: Int)

/**
 * One recognised text line. Coordinates are in original image pixels
 * (region offset already applied, padding/scaling already undone), so a
 * script can tap [center] directly on the captured screen image.
 */
data class OcrResult(
    val label: String,
    val confidence: Float,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
) {
    val center: OcrPoint get() = OcrPoint(x + width / 2, y + height / 2)

    /** Plain map for the JS bridge: `{label, confidence, x, y, width, height, center:{x,y}}`. */
    fun toMap(): Map<String, Any> = linkedMapOf(
        "label" to label,
        "confidence" to confidence,
        "x" to x,
        "y" to y,
        "width" to width,
        "height" to height,
        "center" to linkedMapOf("x" to center.x, "y" to center.y),
    )
}
