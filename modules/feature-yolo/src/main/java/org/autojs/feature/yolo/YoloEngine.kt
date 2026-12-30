package org.autojs.feature.yolo

import android.graphics.Bitmap
import android.util.Log
import org.autojs.feature.ncnn.CpuBinding
import org.autojs.feature.ncnn.NativeNcnnRuntime
import org.autojs.feature.ncnn.NcnnBackend
import org.autojs.feature.ncnn.NcnnOptions
import org.autojs.feature.ncnn.NcnnRuntime
import org.autojs.feature.ncnn.NcnnTensor
import java.io.File
import java.security.MessageDigest
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * YOLOv8/YOLO11 detection engine on top of the shared NCNN runtime.
 *
 * Script-facing shape (mirrors the familiar EasyClick-style API):
 *
 * ```
 * val engine = YoloEngine()
 * val config = YoloConfig.defaultConfig(
 *     "yolov8s-640", 640, 0.25f, 0.35f, "ALL", 0, listOf("aixin", "pinglun"),
 * )
 * if (!engine.initYoloModel(config, "/sdcard/model.ncnn.param", "/sdcard/model.ncnn.bin")) {
 *     log(engine.getErrorMsg())
 * }
 * val result = engine.detectBitmap(bitmap, listOf("pinglun"))
 * engine.release()
 * ```
 *
 * The model is user-supplied NCNN `param`/`bin` (e.g. an existing YOLOv8s
 * export) and is loaded from the given paths at runtime; nothing model
 * specific is compiled in. Errors never throw across this boundary:
 * [initYoloModel] returns false and detection returns an empty list, with
 * [getErrorMsg] explaining the failure.
 *
 * One engine instance serves one model and serializes inference; create a
 * separate instance per concurrently used model.
 */
class YoloEngine(
    private val runtime: NcnnRuntime = NativeNcnnRuntime(),
) {
    private var config: YoloConfig? = null
    private var lastError: String = ""
    private var lastRawStats: String = ""

    /** True after a successful [initYoloModel] and before [release]. */
    val isInitialized: Boolean
        @Synchronized get() = config != null && runtime.isLoaded

    /**
     * Validates and loads a YOLO NCNN model.
     *
     * Validation, in order: config sanity (input size, thresholds, labels),
     * model files exist and are non-empty, the param file looks like a text
     * NCNN param (magic `7767517`), optional SHA-256 checksums, then the
     * native load with the config's thread count / CPU binding / Vulkan
     * mode. The labels-vs-output-channels check (`4 + labels.size`) can
     * only happen against real inference output, so it runs on the first
     * detection call.
     *
     * Calling this again replaces the previously loaded model.
     *
     * @param expectedParamSha256 optional lowercase/uppercase hex SHA-256 of
     *   the param file; null skips the check.
     * @param expectedBinSha256 optional hex SHA-256 of the bin file.
     * @return true on success; false with [getErrorMsg] set on failure.
     */
    @Synchronized
    fun initYoloModel(
        config: YoloConfig,
        paramPath: String,
        binPath: String,
        expectedParamSha256: String? = null,
        expectedBinSha256: String? = null,
    ): Boolean {
        releaseLocked()

        validateConfig(config)?.let { problem ->
            lastError = problem
            return false
        }
        validateModelFile("param", paramPath, expectedParamSha256)?.let { problem ->
            lastError = problem
            return false
        }
        validateModelFile("bin", binPath, expectedBinSha256)?.let { problem ->
            lastError = problem
            return false
        }
        if (!hasNcnnParamMagic(File(paramPath))) {
            lastError = "Not a text NCNN param file (missing 7767517 magic): " +
                "$paramPath. Binary params are not supported in this version; " +
                "export model.ncnn.param + model.ncnn.bin with pnnx."
            return false
        }

        val options = NcnnOptions(
            numThreads = config.numThreads,
            backend = when (config.useVulkanCompute) {
                YoloConfig.VulkanMode.OFF -> NcnnBackend.CPU
                YoloConfig.VulkanMode.ON -> NcnnBackend.VULKAN
                YoloConfig.VulkanMode.AUTO -> NcnnBackend.AUTO
            },
            cpuBinding = when (config.bindCpu) {
                YoloConfig.BindCpu.ALL -> CpuBinding.ALL
                YoloConfig.BindCpu.BIG -> CpuBinding.BIG
                YoloConfig.BindCpu.LITTLE -> CpuBinding.LITTLE
            },
            useFp16Arithmetic = config.useFp16Arithmetic,
        )
        // One init line naming every knob that affects speed/accuracy,
        // so a slow or drifting run is diagnosable from logcat alone.
        // bindCpu is process-global in NCNN (set_cpu_powersave): the
        // most recently loaded model (OCR or YOLO) wins for both.
        Log.i(
            TAG,
            "yolo init model=${config.modelName} imgsz=${config.inputSize} " +
                "conf=${config.confThreshold} iou=${config.iouThreshold} " +
                "threads=${config.numThreads} bind=${config.bindCpu} " +
                "backend=${config.useVulkanCompute} " +
                "fp16Storage=${options.useFp16Storage} " +
                "fp16Arithmetic=${config.useFp16Arithmetic} " +
                "preprocess=${config.preprocessMode}/${config.channelOrder} " +
                "debug=${config.debug} " +
                "(bindCpu is process-global in NCNN; last loaded model wins)",
        )
        if (!runtime.load(paramPath, binPath, options)) {
            lastError = runtime.lastError()
                .ifBlank { "Failed to load YOLO model: $paramPath / $binPath" }
            return false
        }

        this.config = config
        lastError = ""
        return true
    }

    /**
     * Detects objects in [bitmap]. The bitmap is fitted to the config
     * input size per [YoloConfig.preprocessMode] (letterbox with gray
     * 114 padding by default, or direct stretch), normalized to /255
     * planar CHW in [YoloConfig.channelOrder] order, inferred, and
     * boxes are mapped back to bitmap pixel coordinates by
     * [YoloDecoder] with class-wise NMS.
     *
     * @param classFilter label names to keep; empty keeps every class.
     * @return detections sorted by confidence, or an empty list on failure
     *   (see [getErrorMsg]) or when nothing passes the thresholds. The
     *   caller keeps ownership of [bitmap]; it is not recycled here.
     */
    @Synchronized
    fun detectBitmap(
        bitmap: Bitmap,
        classFilter: List<String> = emptyList(),
    ): List<YoloDetection> {
        val cfg = config ?: run {
            lastError = "YOLO model is not initialized; call initYoloModel() first"
            return emptyList()
        }
        if (bitmap.isRecycled) {
            lastError = "Bitmap is recycled"
            return emptyList()
        }
        val imageWidth = bitmap.width
        val imageHeight = bitmap.height
        if (imageWidth <= 0 || imageHeight <= 0) {
            lastError = "Invalid bitmap size: ${imageWidth}x$imageHeight"
            return emptyList()
        }

        return try {
            val preprocessStartNs = System.nanoTime()
            val prepared = when (cfg.preprocessMode) {
                YoloConfig.PreprocessMode.LETTERBOX ->
                    letterbox(bitmap, cfg.inputSize, cfg.channelOrder)
                YoloConfig.PreprocessMode.STRETCH ->
                    stretch(bitmap, cfg.inputSize, cfg.channelOrder)
            }
            runInference(
                cfg, prepared.input, imageWidth, imageHeight,
                prepared.scaleX, prepared.scaleY,
                prepared.padX, prepared.padY, classFilter,
                preprocessMs = (System.nanoTime() - preprocessStartNs) / 1_000_000,
            )
        } catch (e: Exception) {
            lastError = "YOLO detection failed: ${e.message}"
            emptyList()
        }
    }

    /**
     * Detects from an already-prepared input tensor: planar CHW RGB floats
     * normalized to 0..1, letterboxed to `inputSize x inputSize` with the
     * standard gray-114 padding (the same preprocessing [detectBitmap]
     * applies). [imageWidth]/[imageHeight] are the original image size the
     * letterbox was computed from, used to map boxes back.
     */
    @Synchronized
    fun detectFloat(
        input: FloatArray,
        imageWidth: Int,
        imageHeight: Int,
        classFilter: List<String> = emptyList(),
    ): List<YoloDetection> {
        val cfg = config ?: run {
            lastError = "YOLO model is not initialized; call initYoloModel() first"
            return emptyList()
        }
        val expected = 3 * cfg.inputSize * cfg.inputSize
        if (input.size != expected) {
            lastError = "Input size ${input.size} does not match " +
                "3x${cfg.inputSize}x${cfg.inputSize} = $expected"
            return emptyList()
        }
        if (imageWidth <= 0 || imageHeight <= 0) {
            lastError = "Invalid image size: ${imageWidth}x$imageHeight"
            return emptyList()
        }

        val scaleX: Float
        val scaleY: Float
        val padX: Float
        val padY: Float
        when (cfg.preprocessMode) {
            YoloConfig.PreprocessMode.LETTERBOX -> {
                val scale = min(
                    cfg.inputSize.toFloat() / imageWidth,
                    cfg.inputSize.toFloat() / imageHeight,
                )
                scaleX = scale
                scaleY = scale
                padX = (cfg.inputSize - (imageWidth * scale).roundToInt()) / 2f
                padY = (cfg.inputSize - (imageHeight * scale).roundToInt()) / 2f
            }
            YoloConfig.PreprocessMode.STRETCH -> {
                scaleX = cfg.inputSize.toFloat() / imageWidth
                scaleY = cfg.inputSize.toFloat() / imageHeight
                padX = 0f
                padY = 0f
            }
        }
        return try {
            runInference(
                cfg, input, imageWidth, imageHeight,
                scaleX, scaleY, padX, padY, classFilter,
            )
        } catch (e: Exception) {
            lastError = "YOLO detection failed: ${e.message}"
            emptyList()
        }
    }

    /** Releases the native model. Safe to call repeatedly. */
    @Synchronized
    fun release() {
        releaseLocked()
        lastError = ""
    }

    /** Human-readable description of the most recent failure, or "". */
    @Synchronized
    fun getErrorMsg(): String = lastError

    /**
     * Diagnostic summary of the most recent raw model output (shape,
     * input plane ranges, per-channel ranges, top-5 raw class scores;
     * see [YoloRawStats]), or "" before the first detection. Also
     * computed (and written to logcat under tag `AutoJsYolo`) only when a
     * detection returns zero boxes or YoloConfig.debug is on, so a
     * dets=0 retest can tell preprocessing, channel order, output
     * layout and stripped-sigmoid causes apart from one log line.
     */
    @Synchronized
    fun getLastRawStats(): String = lastRawStats

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun releaseLocked() {
        runtime.release()
        config = null
    }

    private fun validateConfig(config: YoloConfig): String? {
        if (config.inputSize <= 0) {
            return "inputSize must be positive, was ${config.inputSize}"
        }
        if (config.inputSize % 32 != 0) {
            return "inputSize must be a multiple of 32 for YOLO, was ${config.inputSize}"
        }
        if (config.confThreshold !in 0f..1f) {
            return "confThreshold must be in 0..1, was ${config.confThreshold}"
        }
        if (config.iouThreshold !in 0f..1f) {
            return "iouThreshold must be in 0..1, was ${config.iouThreshold}"
        }
        if (config.numThreads !in 1..16) {
            return "numThreads must be in 1..16, was ${config.numThreads}"
        }
        if (config.labels.isEmpty()) {
            return "labels must not be empty; pass class names in training order, " +
                "e.g. [\"aixin\", \"pinglun\"]"
        }
        if (config.labels.any { it.isBlank() }) {
            return "labels must not contain blank names"
        }
        if (config.labels.distinct().size != config.labels.size) {
            return "labels must not contain duplicates: ${config.labels}"
        }
        return null
    }

    private fun validateModelFile(
        label: String,
        path: String,
        expectedSha256: String?,
    ): String? {
        val file = File(path)
        if (!file.isFile) {
            return "YOLO $label file not found: $path"
        }
        if (file.length() <= 0L) {
            return "YOLO $label file is empty: $path"
        }
        if (!expectedSha256.isNullOrBlank()) {
            val actual = sha256Hex(file)
                ?: return "Failed to read YOLO $label file for SHA-256: $path"
            if (!actual.equals(expectedSha256.trim(), ignoreCase = true)) {
                return "YOLO $label SHA-256 mismatch for $path: " +
                    "expected ${expectedSha256.trim().lowercase()}, was $actual"
            }
        }
        return null
    }

    /** Text NCNN params start with the magic number 7767517. */
    private fun hasNcnnParamMagic(file: File): Boolean = try {
        val head = ByteArray(64)
        val read = file.inputStream().use { it.read(head) }
        if (read <= 0) {
            false
        } else {
            String(head, 0, read, Charsets.US_ASCII)
                .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
                .startsWith(NCNN_PARAM_MAGIC)
        }
    } catch (e: Exception) {
        false
    }

    private fun sha256Hex(file: File): String? = try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    } catch (e: Exception) {
        null
    }

    private class Prepared(
        val input: FloatArray,
        val scaleX: Float,
        val scaleY: Float,
        val padX: Float,
        val padY: Float,
    )

    /**
     * Letterboxes [bitmap] into a planar CHW tensor of
     * `inputSize x inputSize`, values normalized to 0..1, padding filled
     * with gray 114/255 (the YOLO training convention).
     */
    private fun letterbox(
        bitmap: Bitmap,
        inputSize: Int,
        channelOrder: YoloConfig.ChannelOrder,
    ): Prepared {
        val scale = min(
            inputSize.toFloat() / bitmap.width,
            inputSize.toFloat() / bitmap.height,
        )
        val newWidth = (bitmap.width * scale).roundToInt().coerceIn(1, inputSize)
        val newHeight = (bitmap.height * scale).roundToInt().coerceIn(1, inputSize)
        val padX = (inputSize - newWidth) / 2f
        val padY = (inputSize - newHeight) / 2f

        val input = FloatArray(3 * inputSize * inputSize) { PAD_VALUE }
        fillPlanes(
            bitmap, newWidth, newHeight,
            padX.roundToInt(), padY.roundToInt(),
            inputSize, channelOrder, input,
        )
        return Prepared(input, scale, scale, padX, padY)
    }

    /**
     * Stretches [bitmap] directly to `inputSize x inputSize` (aspect
     * not preserved, no padding). Some closed-source automation
     * plugins preprocess this way; a model trained on stretched
     * full-screen screenshots needs the same treatment at inference.
     */
    private fun stretch(
        bitmap: Bitmap,
        inputSize: Int,
        channelOrder: YoloConfig.ChannelOrder,
    ): Prepared {
        val input = FloatArray(3 * inputSize * inputSize)
        fillPlanes(bitmap, inputSize, inputSize, 0, 0, inputSize, channelOrder, input)
        return Prepared(
            input,
            inputSize.toFloat() / bitmap.width,
            inputSize.toFloat() / bitmap.height,
            0f, 0f,
        )
    }

    /**
     * Bilinear-scales [bitmap] to `newWidth x newHeight` via the
     * platform and writes it into [input] (planar CHW, /255) at the
     * given offset, in [channelOrder] plane order.
     */
    private fun fillPlanes(
        bitmap: Bitmap,
        newWidth: Int,
        newHeight: Int,
        offsetX: Int,
        offsetY: Int,
        inputSize: Int,
        channelOrder: YoloConfig.ChannelOrder,
        input: FloatArray,
    ) {
        val plane = inputSize * inputSize
        // The scaled bitmap is ours to recycle unless it is the caller's.
        val scaled = if (newWidth == bitmap.width && newHeight == bitmap.height) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
        }
        try {
            val pixels = IntArray(newWidth * newHeight)
            scaled.getPixels(pixels, 0, newWidth, 0, 0, newWidth, newHeight)
            // Plane 0/2 swap for BGR; plane 1 (green) never moves.
            val shift0 = if (channelOrder == YoloConfig.ChannelOrder.BGR) 0 else 16
            val shift2 = if (channelOrder == YoloConfig.ChannelOrder.BGR) 16 else 0
            for (y in 0 until newHeight) {
                val rowBase = (y + offsetY) * inputSize + offsetX
                val pixelRow = y * newWidth
                for (x in 0 until newWidth) {
                    val pixel = pixels[pixelRow + x]
                    val index = rowBase + x
                    input[index] = ((pixel shr shift0) and 0xFF) / 255f
                    input[plane + index] = ((pixel shr 8) and 0xFF) / 255f
                    input[2 * plane + index] = ((pixel shr shift2) and 0xFF) / 255f
                }
            }
        } finally {
            if (scaled !== bitmap) {
                scaled.recycle()
            }
        }
    }

    private fun runInference(
        cfg: YoloConfig,
        input: FloatArray,
        imageWidth: Int,
        imageHeight: Int,
        scaleX: Float,
        scaleY: Float,
        padX: Float,
        padY: Float,
        classFilter: List<String>,
        preprocessMs: Long = 0,
    ): List<YoloDetection> {
        val forwardStartNs = System.nanoTime()
        val output = runtime.forward(
            input, cfg.inputSize, cfg.inputSize, 3, INPUT_BLOB, OUTPUT_BLOB,
        ) ?: run {
            lastError = runtime.lastError().ifBlank { "YOLO inference failed" }
            return emptyList()
        }

        val oriented = orientOutput(output, cfg.labels.size) ?: run {
            // First-output (and every-output) consistency check: the model
            // must emit 4 + labels.size channels. A mismatch almost always
            // means the labels do not belong to this model.
            lastError = "YOLO output shape ${output.shape.contentToString()} does " +
                "not match 4 + ${cfg.labels.size} labels = ${4 + cfg.labels.size} " +
                "channels; check that labels ${cfg.labels} match the model " +
                "class order and count"
            lastRawStats = "yoloRaw shape=${output.shape.contentToString()} " +
                "size=${output.data.size} orientFailed=true labels=${cfg.labels}"
            Log.w(TAG, lastRawStats)
            return emptyList()
        }

        val forwardMs = (System.nanoTime() - forwardStartNs) / 1_000_000
        val decodeStartNs = System.nanoTime()
        val channels = oriented.second
        val anchors = oriented.third
        // Exports that strip the sigmoid emit raw logits; only then
        // (scores clearly outside 0..1) transform a copy, keeping the
        // original for the diagnostic summary below.
        val sigmoidApplied = YoloScores.looksLikeLogits(oriented.first, channels, anchors)
        val rawForDecode = if (sigmoidApplied) {
            oriented.first.copyOf().also {
                YoloScores.applySigmoidIfLogits(it, channels, anchors)
            }
        } else {
            oriented.first
        }
        val detections = YoloDecoder.decode(
            raw = rawForDecode,
            channels = channels,
            anchors = anchors,
            config = cfg,
            scaleX = scaleX,
            scaleY = scaleY,
            padX = padX,
            padY = padY,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            classFilter = classFilter.toSet(),
        )
        val decodeMs = (System.nanoTime() - decodeStartNs) / 1_000_000
        if (cfg.debug) {
            Log.d(
                TAG,
                "yolo timing preprocess=${preprocessMs}ms forward=${forwardMs}ms " +
                    "decode=${decodeMs}ms dets=${detections.size} " +
                    "threads=${cfg.numThreads} bind=${cfg.bindCpu} " +
                    "backend=${cfg.useVulkanCompute} " +
                    "fp16Arithmetic=${cfg.useFp16Arithmetic}",
            )
        }
        // RawStats scans input planes + every output channel; only pay
        // it for the dets=0 failure mode (or explicit debug), not on
        // every successful frame.
        if (detections.isEmpty() || cfg.debug) {
            lastRawStats = YoloRawStats.summarize(
                shape = output.shape,
                raw = oriented.first,
                channels = channels,
                anchors = anchors,
                labels = cfg.labels,
                input = input,
                inputSize = cfg.inputSize,
                preprocess = "${cfg.preprocessMode.name.lowercase()}/" +
                    cfg.channelOrder.name.lowercase(),
                sigmoidApplied = sigmoidApplied,
            )
            Log.i(TAG, lastRawStats)
        } else {
            lastRawStats = ""
        }

        lastError = ""
        return detections
    }

    /**
     * Normalizes a raw model output to the decoder's expected layout:
     * `(channels = 4 + nc, anchors)` row-major, i.e.
     * `raw[channel * anchors + anchor]`.
     *
     * NCNN YOLO exports typically produce a 2-D Mat `(w = anchors,
     * h = 4 + nc, c = 1)` whose memory layout already matches; a 3-D
     * `(anchors, 1, 4 + nc)` layout matches too. A transposed
     * `(4 + nc, anchors)` output is transposed here.
     *
     * @return Triple(raw, channels, anchors), or null when the shape cannot
     *   be a YOLO detect output for [labelCount] classes.
     */
    private fun orientOutput(
        output: NcnnTensor,
        labelCount: Int,
    ): Triple<FloatArray, Int, Int>? {
        val expectedChannels = 4 + labelCount
        val w = output.width
        val h = output.height
        val c = output.channels
        if (output.data.size != w * h * c) return null

        return when {
            // (anchors, channels, 1) or (anchors, 1, channels):
            // memory is already [channel][anchor].
            h == expectedChannels && c == 1 && w > 0 ->
                Triple(output.data, expectedChannels, w)
            c == expectedChannels && h == 1 && w > 0 ->
                Triple(output.data, expectedChannels, w)
            // (channels, anchors, 1): memory is [anchor][channel].
            w == expectedChannels && c == 1 && h > 0 -> {
                val anchors = h
                val transposed = FloatArray(output.data.size)
                for (anchor in 0 until anchors) {
                    for (channel in 0 until expectedChannels) {
                        transposed[channel * anchors + anchor] =
                            output.data[anchor * expectedChannels + channel]
                    }
                }
                Triple(transposed, expectedChannels, anchors)
            }
            else -> null
        }
    }

    companion object {
        private const val TAG = "AutoJsYolo"

        /** Input blob name in typical pnnx YOLO exports; verify in .param. */
        const val INPUT_BLOB = "in0"

        /** Output blob name in typical pnnx YOLO exports; verify in .param. */
        const val OUTPUT_BLOB = "out0"

        private const val NCNN_PARAM_MAGIC = "7767517"

        /** Letterbox padding gray (114) normalized to 0..1. */
        private const val PAD_VALUE = 114f / 255f
    }
}
