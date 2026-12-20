package org.autojs.feature.yolo

import android.graphics.Bitmap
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
     * Detects objects in [bitmap]. The bitmap is letterboxed to the config
     * input size (aspect preserved, padded with gray 114), normalized to
     * RGB / 255 planar CHW, inferred, and boxes are mapped back to bitmap
     * pixel coordinates by [YoloDecoder] with class-wise NMS.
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
            val letterbox = letterbox(bitmap, cfg.inputSize)
            runInference(
                cfg, letterbox.input, imageWidth, imageHeight,
                letterbox.scale, letterbox.padX, letterbox.padY, classFilter,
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

        val scale = min(
            cfg.inputSize.toFloat() / imageWidth,
            cfg.inputSize.toFloat() / imageHeight,
        )
        val padX = (cfg.inputSize - (imageWidth * scale).roundToInt()) / 2f
        val padY = (cfg.inputSize - (imageHeight * scale).roundToInt()) / 2f
        return try {
            runInference(cfg, input, imageWidth, imageHeight, scale, padX, padY, classFilter)
        } catch (e: Exception) {
            lastError = "YOLO detection failed: ${e.message}"
            emptyList()
        }
    }

    /** Releases the native model. Safe to call repeatedly. */
    @Synchronized
    fun release() {
        releaseLocked()
    }

    /** Human-readable description of the most recent failure, or "". */
    @Synchronized
    fun getErrorMsg(): String = lastError.ifBlank { runtime.lastError() }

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

    private class Letterbox(
        val input: FloatArray,
        val scale: Float,
        val padX: Float,
        val padY: Float,
    )

    /**
     * Letterboxes [bitmap] into a planar CHW RGB tensor of
     * `inputSize x inputSize`, values normalized to 0..1, padding filled
     * with gray 114/255 (the YOLO training convention).
     */
    private fun letterbox(bitmap: Bitmap, inputSize: Int): Letterbox {
        val scale = min(
            inputSize.toFloat() / bitmap.width,
            inputSize.toFloat() / bitmap.height,
        )
        val newWidth = (bitmap.width * scale).roundToInt().coerceIn(1, inputSize)
        val newHeight = (bitmap.height * scale).roundToInt().coerceIn(1, inputSize)
        val padX = (inputSize - newWidth) / 2f
        val padY = (inputSize - newHeight) / 2f
        val offsetX = padX.roundToInt()
        val offsetY = padY.roundToInt()

        val input = FloatArray(3 * inputSize * inputSize) { PAD_VALUE }
        val plane = inputSize * inputSize

        // Bilinear scale via the platform, then read pixels once. The
        // scaled bitmap is ours to recycle unless it is the caller's.
        val scaled = if (newWidth == bitmap.width && newHeight == bitmap.height) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
        }
        try {
            val pixels = IntArray(newWidth * newHeight)
            scaled.getPixels(pixels, 0, newWidth, 0, 0, newWidth, newHeight)
            for (y in 0 until newHeight) {
                val rowBase = (y + offsetY) * inputSize + offsetX
                val pixelRow = y * newWidth
                for (x in 0 until newWidth) {
                    val pixel = pixels[pixelRow + x]
                    val index = rowBase + x
                    input[index] = ((pixel shr 16) and 0xFF) / 255f
                    input[plane + index] = ((pixel shr 8) and 0xFF) / 255f
                    input[2 * plane + index] = (pixel and 0xFF) / 255f
                }
            }
        } finally {
            if (scaled !== bitmap) {
                scaled.recycle()
            }
        }
        return Letterbox(input, scale, padX, padY)
    }

    private fun runInference(
        cfg: YoloConfig,
        input: FloatArray,
        imageWidth: Int,
        imageHeight: Int,
        scale: Float,
        padX: Float,
        padY: Float,
        classFilter: List<String>,
    ): List<YoloDetection> {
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
            return emptyList()
        }

        lastError = ""
        return YoloDecoder.decode(
            raw = oriented.first,
            channels = oriented.second,
            anchors = oriented.third,
            config = cfg,
            scale = scale,
            padX = padX,
            padY = padY,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            classFilter = classFilter.toSet(),
        )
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
        /** Input blob name in typical pnnx YOLO exports; verify in .param. */
        const val INPUT_BLOB = "in0"

        /** Output blob name in typical pnnx YOLO exports; verify in .param. */
        const val OUTPUT_BLOB = "out0"

        private const val NCNN_PARAM_MAGIC = "7767517"

        /** Letterbox padding gray (114) normalized to 0..1. */
        private const val PAD_VALUE = 114f / 255f
    }
}
