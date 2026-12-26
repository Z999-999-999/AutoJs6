package org.autojs.feature.ocr

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.autojs.feature.api.Feature
import org.autojs.feature.api.FeatureRegistry
import org.autojs.feature.ncnn.NcnnBackend
import org.autojs.feature.ncnn.NativeNcnnRuntime
import org.autojs.feature.ncnn.NcnnRuntime
import org.autojs.feature.ncnn.NcnnOptions
import java.io.File
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * PP-OCRv6 (det + rec) OCR engine on the shared NCNN runtime.
 *
 * Script lifecycle (see SCRIPT-API-SPEC.md): `ocr.newOcr()` creates one
 * engine, [initOcr] once, [ocrBitmap] per screenshot, [releaseAll] at
 * the end; [getErrorMsg] explains the last failure. Init/recognise never
 * throw across the script boundary: they return false / an empty (or
 * partial, on timeout) list and set the error message.
 *
 * Model directory convention (user-supplied / external models, or the
 * same layout under `assets/models/ocr/<tier>/` in a packaged APK):
 *
 * ```text
 * <modelsDir>/
 *   det.ncnn.param   det.ncnn.bin     (detName = "det")
 *   rec.ncnn.param   rec.ncnn.bin     (recName = "rec")
 *   keys.txt                          (keysName; dict.txt also accepted)
 * ```
 *
 * Uses feature-ncnn NcnnRuntime: shape is [width, height, channels].
 */
class OcrEngine internal constructor(
    private val context: Context?,
    private val netFactory: () -> NcnnRuntime,
) {
    /** External models only: [OcrConfig.modelsDir] must be set. */
    constructor() : this(null, { NativeNcnnRuntime() })

    /** Enables the built-in `assets/models/ocr/<tier>/` fallback. */
    constructor(context: Context) : this(context.applicationContext, { NativeNcnnRuntime() })

    private val lock = Any()
    private var config: OcrConfig? = null
    private var detNet: NcnnRuntime? = null
    private var recNet: NcnnRuntime? = null
    private var keys: List<String> = emptyList()
    private var lastError: String? = null

    fun isInitialized(): Boolean = synchronized(lock) { detNet != null && recNet != null }

    /** Most recent error, or null when the last call succeeded. */
    fun getErrorMsg(): String? = synchronized(lock) { lastError }

    /** Script-bridge overload: config as the plain map from JS. */
    fun initOcr(configMap: Map<String, Any?>): Boolean = try {
        initOcr(OcrConfig.fromMap(configMap))
    } catch (e: IllegalArgumentException) {
        synchronized(lock) { lastError = e.message }
        false
    }

    /**
     * Validates the model directory and loads det + rec. Re-initialising
     * releases the previous models first; if the new init fails the
     * engine is left uninitialised (never half-loaded).
     */
    fun initOcr(newConfig: OcrConfig): Boolean = synchronized(lock) {
        releaseLocked()
        lastError = null
        // This class being present means OCR was selected into the build;
        // the not-included stub lives in the host layer, not here.
        FeatureRegistry.register(Feature.OCR)

        newConfig.validate()?.let { return fail("OCR_INVALID_CONFIG: $it") }

        val modelDir = resolveModelDir(newConfig) ?: return false
        val detParam = modelFile(modelDir, newConfig.detName, ".ncnn.param")
        val detBin = modelFile(modelDir, newConfig.detName, ".ncnn.bin")
        val recParam = modelFile(modelDir, newConfig.recName, ".ncnn.param")
        val recBin = modelFile(modelDir, newConfig.recName, ".ncnn.bin")
        val keysFile = resolveKeysFile(modelDir, newConfig.keysName)

        for (file in listOf(detParam, detBin, recParam, recBin)) {
            validateModelFile(file)?.let { return fail(it) }
        }
        if (keysFile == null) {
            return fail(
                "OCR_KEYS_NOT_FOUND: ${newConfig.keysName} (or dict.txt) not found in " +
                    "${modelDir.absolutePath}"
            )
        }
        val parsedKeys = try {
            CtcDecoder.parseKeys(keysFile.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            return fail("OCR_KEYS_INVALID: cannot read ${keysFile.name}: ${e.message}")
        }
        CtcDecoder.validateKeys(parsedKeys)?.let {
            return fail("OCR_KEYS_INVALID: ${keysFile.name}: $it")
        }

        val det = netFactory()
        val rec = netFactory()
        try {
            if (!det.load(detParam.absolutePath, detBin.absolutePath, options(newConfig))) {
                det.release(); rec.release()
                return fail("OCR_DET_LOAD_FAILED: ${detParam.name} / ${detBin.name} " +
                    "(check NCNN conversion, FP16, blob names " +
                    "${newConfig.detInputName}/${newConfig.detOutputName})")
            }
            if (!rec.load(recParam.absolutePath, recBin.absolutePath, options(newConfig))) {
                det.release(); rec.release()
                return fail("OCR_REC_LOAD_FAILED: ${recParam.name} / ${recBin.name} " +
                    "(check NCNN conversion, FP16, blob names " +
                    "${newConfig.recInputName}/${newConfig.recOutputName})")
            }
        } catch (e: Exception) {
            runCatching { det.release() }
            runCatching { rec.release() }
            return fail("OCR_MODEL_LOAD_FAILED: ${e.message}")
        }

        config = newConfig
        detNet = det
        recNet = rec
        keys = parsedKeys
        true
    }

    /** Recognises an Android [Bitmap] (e.g. a screenshot). */
    fun ocrBitmap(
        bitmap: Bitmap,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        extra: OcrExtra = OcrExtra(),
    ): List<OcrResult> {
        if (bitmap.isRecycled) {
            synchronized(lock) { lastError = "OCR_INVALID_IMAGE: bitmap is recycled" }
            return emptyList()
        }
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return ocrPixels(pixels, bitmap.width, bitmap.height, timeoutMs, extra)
    }

    /**
     * Recognises ARGB pixels (row-major, `0xAARRGGBB`). This is the core
     * pipeline; [ocrBitmap] is a thin adapter over it, and tests / other
     * image sources can call it directly.
     *
     * On timeout the results recognised so far are returned and
     * [getErrorMsg] reports `OCR_TIMEOUT`; `timeoutMs <= 0` disables it.
     */
    fun ocrPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        extra: OcrExtra = OcrExtra(),
    ): List<OcrResult> = synchronized(lock) {
        lastError = null
        val cfg = config
        val det = detNet
        val rec = recNet
        if (cfg == null || det == null || rec == null) {
            lastError = "OCR_NOT_INITIALIZED: call initOcr(...) first"
            return emptyList()
        }
        if (width <= 0 || height <= 0 || pixels.size < width * height) {
            lastError = "OCR_INVALID_IMAGE: ${width}x$height, ${pixels.size} pixels"
            return emptyList()
        }
        val deadline = if (timeoutMs > 0) System.currentTimeMillis() + timeoutMs else Long.MAX_VALUE
        val minConfidence = extra.minConfidence ?: cfg.dropScore
        val results = ArrayList<OcrResult>()

        try {
            // 1) Region of interest, clamped to the image.
            val region = clampRegion(extra.region, width, height)
            if (region.width <= 0 || region.height <= 0) {
                lastError = "OCR_INVALID_REGION: ${extra.region} outside ${width}x$height"
                return emptyList()
            }
            val regionPixels = cropPixels(pixels, width, region.x, region.y, region.width, region.height)

            // 2) White padding, then det resize (long side, multiple of 32).
            val paddedWidth = region.width + cfg.padding * 2
            val paddedHeight = region.height + cfg.padding * 2
            val padded = padPixels(regionPixels, region.width, region.height, cfg.padding)
            val detSize = detInputSize(paddedWidth, paddedHeight, cfg.maxSideLen)
            val detPixels = resizeBilinear(padded, paddedWidth, paddedHeight, detSize.first, detSize.second)
            val scaleX = detSize.first.toFloat() / paddedWidth
            val scaleY = detSize.second.toFloat() / paddedHeight

            // 3) Detection forward + DBNet post-processing.
            val detInput = toChwNormalized(detPixels, detSize.first, detSize.second, DET_MEAN, DET_STD)
            val detOutput = det.forward(detInput, detSize.first, detSize.second, 3, cfg.detInputName, cfg.detOutputName)
                ?: run { lastError = "OCR_DET_FAILED: ${det.lastError()}"; return results }
            val probMap = detProbabilityMap(detOutput.data, detOutput.shape, detSize.first, detSize.second)
            val boxes = DbNetPostProcess.extractBoxes(
                probMap.data, probMap.width, probMap.height,
                DbNetPostProcess.Params(
                    threshold = cfg.detThreshold,
                    boxThreshold = cfg.boxThreshold,
                    unclipRatio = cfg.unclipRatio,
                ),
            )
            // Probability map may differ from det input size for exotic
            // conversions; fold that into the coordinate mapping.
            val mapScaleX = scaleX * probMap.width / detSize.first
            val mapScaleY = scaleY * probMap.height / detSize.second

            // 4) Per-box recognition + CTC decode.
            var keysChecked = false
            for (box in boxes) {
                if (System.currentTimeMillis() > deadline) {
                    lastError = "OCR_TIMEOUT: exceeded ${timeoutMs}ms, " +
                        "returning ${results.size}/${boxes.size} results"
                    break
                }
                val cropX = (box.x / mapScaleX).roundToInt().coerceIn(0, paddedWidth - 1)
                val cropY = (box.y / mapScaleY).roundToInt().coerceIn(0, paddedHeight - 1)
                val cropW = (box.width / mapScaleX).roundToInt()
                    .coerceIn(1, paddedWidth - cropX)
                val cropH = (box.height / mapScaleY).roundToInt()
                    .coerceIn(1, paddedHeight - cropY)
                if (cropW < 2 || cropH < 2) continue

                var crop = cropPixels(padded, paddedWidth, cropX, cropY, cropW, cropH)
                var cw = cropW
                var ch = cropH
                // Vertical text line: rotate to horizontal for rec.
                // Direction (CW vs CCW) needs device validation, see README.
                if (ch > cw * 3 / 2) {
                    crop = rotate90Clockwise(crop, cw, ch)
                    val tmp = cw; cw = ch; ch = tmp
                }
                val recWidth = (cfg.recHeight.toFloat() * cw / ch).roundToInt()
                    .coerceIn(16, cfg.recMaxWidth)
                val recPixels = resizeBilinear(crop, cw, ch, recWidth, cfg.recHeight)
                val recInput = toChwNormalized(
                    recPixels, recWidth, cfg.recHeight, REC_MEAN, REC_STD
                )
                val recOutput = rec.forward(recInput, recWidth, cfg.recHeight, 3, cfg.recInputName, cfg.recOutputName)
                    ?: run { lastError = "OCR_REC_FAILED: ${rec.lastError()}"; return results }
                val shape = recOutput.shape
                if (shape.size < 2) {
                    lastError = "OCR_REC_OUTPUT_SHAPE: expected [C, T, 1], " +
                        "got ${shape.contentToString()}"
                    return results
                }
                // NcnnTensor shape is [width, height, channels]; a 2-D
                // rec output [T, C] arrives as width=C, height=T.
                val numClasses = shape[0]
                val timeSteps = shape[1]
                if (!keysChecked) {
                    keysChecked = true
                    CtcDecoder.validateKeys(keys, numClasses)?.let {
                        lastError = "OCR_KEYS_INVALID: $it"
                        return emptyList()
                    }
                }
                val decoded = CtcDecoder.decode(
                    recOutput.data, timeSteps, numClasses, keys, cfg.recOutputIsProbability
                )
                // Diagnostic line per box (logcat tag AutoJsOcr): if text
                // still garbles on device, this separates det-box problems
                // (crop/recWidth) from rec/dictionary problems (classes,
                // confidence, token count) without another build.
                Log.i(
                    LOG_TAG,
                    "box=($cropX,$cropY,${cropW}x$cropH) rec=${recWidth}x${cfg.recHeight} " +
                        "shape=${shape.contentToString()} keys=${keys.size} " +
                        "conf=${"%.3f".format(decoded.confidence)} " +
                        "tokens=${decoded.tokenIndices.size} text=${decoded.text}",
                )
                if (decoded.text.isBlank() || decoded.confidence < minConfidence) continue

                // 5) Map back: undo scaling, padding; apply region offset.
                val x = (cropX - cfg.padding + region.x).coerceIn(0, width - 1)
                val y = (cropY - cfg.padding + region.y).coerceIn(0, height - 1)
                val w = cropW.coerceAtMost(width - x)
                val h = cropH.coerceAtMost(height - y)
                if (w <= 0 || h <= 0) continue
                results += OcrResult(decoded.text, decoded.confidence, x, y, w, h)
            }
        } catch (e: Exception) {
            lastError = "OCR_INFERENCE_FAILED: ${e.message}"
            return results
        }
        results
    }

    /** Releases det + rec. Safe to call repeatedly / when uninitialised. */
    fun release(): Boolean = synchronized(lock) {
        releaseLocked()
        lastError = null
        true
    }

    /** Script-API name for [release]. */
    fun releaseAll(): Boolean = release()

    // -- internals -------------------------------------------------------

    private fun fail(message: String): Boolean {
        lastError = message
        return false
    }

    private fun releaseLocked() {
        runCatching { detNet?.release() }
        runCatching { recNet?.release() }
        detNet = null
        recNet = null
        config = null
        keys = emptyList()
    }

    private fun options(cfg: OcrConfig): NcnnOptions = NcnnOptions(
        numThreads = cfg.numThread,
        backend = when (cfg.backend) {
            // AUTO safely falls back to CPU: NCNN AUTO picks Vulkan
            // whenever a GPU exists, and the PP-OCRv6 Vulkan path
            // garbles most lines on real devices (2026-12-26 HONOR:
            // cpu 23 lines correct, auto 35 lines garbled). Vulkan
            // stays explicit opt-in via backend="vulkan" only.
            OcrBackend.AUTO -> NcnnBackend.CPU
            OcrBackend.CPU -> NcnnBackend.CPU
            OcrBackend.VULKAN -> NcnnBackend.VULKAN
        },
        // FP16 off by default (OcrConfig.useFp16): the reference NCNN
        // pipeline for the packaged PP-OCRv6 models runs FP32, and FP16
        // packed/storage/arithmetic is documented to yield NaN/garbled
        // output on some devices.
        useFp16Storage = cfg.useFp16,
        useFp16Arithmetic = cfg.useFp16,
    )

    private fun resolveModelDir(cfg: OcrConfig): File? {
        cfg.modelsDir?.let { dir ->
            val file = File(dir)
            if (!file.isDirectory) {
                lastError = "OCR_MODEL_DIR_NOT_FOUND: $dir"
                return null
            }
            return file
        }
        val ctx = context
        if (ctx == null) {
            lastError = "OCR_MODEL_DIR_REQUIRED: set modelsDir in initOcr config, " +
                "or construct OcrEngine(context) with built-in " +
                "assets/models/ocr/${cfg.modelTier.id}/ models"
            return null
        }
        // Built-in models (packaged single APK): copy assets to filesDir
        // once, because NCNN loads from file paths.
        val assetDir = "models/ocr/${cfg.modelTier.id}"
        val targetDir = File(ctx.filesDir, assetDir)
        val assetNames = runCatching { ctx.assets.list(assetDir)?.toList() }.getOrNull()
        if (assetNames.isNullOrEmpty()) {
            lastError = "OCR_MODEL_NOT_INCLUDED: no built-in models at assets/$assetDir/ " +
                "and no modelsDir given"
            return null
        }
        try {
            targetDir.mkdirs()
            // Re-extract when the packaged model manifest changed (app
            // upgrade with a new model/adaptation); otherwise an old
            // extracted keys/model would silently survive the upgrade.
            val manifest = runCatching {
                ctx.assets.open("$assetDir/model.json").bufferedReader().readText()
            }.getOrNull()
            val marker = File(targetDir, ".extracted-model.json")
            val stale = manifest != null &&
                (!marker.isFile || marker.readText() != manifest)
            for (name in assetNames) {
                val target = File(targetDir, name)
                if (stale || !target.exists() || target.length() == 0L) {
                    ctx.assets.open("$assetDir/$name").use { input ->
                        target.outputStream().use { input.copyTo(it) }
                    }
                }
            }
            if (manifest != null && stale) marker.writeText(manifest)
        } catch (e: Exception) {
            lastError = "OCR_MODEL_EXTRACT_FAILED: assets/$assetDir: ${e.message}"
            return null
        }
        return targetDir
    }

    /** `<base>.ncnn.param|bin`; a base already carrying a suffix is normalised. */
    private fun modelFile(dir: File, baseName: String, suffix: String): File {
        val base = baseName
            .removeSuffix(".ncnn.param").removeSuffix(".ncnn.bin")
            .removeSuffix(".param").removeSuffix(".bin")
        return File(dir, base + suffix)
    }

    private fun resolveKeysFile(dir: File, keysName: String): File? =
        listOf(keysName, "keys.txt", "dict.txt")
            .distinct()
            .map { File(dir, it) }
            .firstOrNull { it.isFile }

    /** Existence/size check plus the NCNN param magic number (7767517). */
    private fun validateModelFile(file: File): String? {
        if (!file.isFile) return "OCR_MODEL_NOT_FOUND: ${file.absolutePath}"
        if (file.length() == 0L) return "OCR_MODEL_EMPTY: ${file.absolutePath}"
        if (file.name.endsWith(".param")) {
            val head = try {
                file.inputStream().use { input ->
                    val buffer = ByteArray(64)
                    val read = input.read(buffer)
                    if (read <= 0) "" else String(buffer, 0, read, Charsets.US_ASCII)
                }
            } catch (e: Exception) {
                return "OCR_MODEL_UNREADABLE: ${file.absolutePath}: ${e.message}"
            }
            if (!head.trimStart().startsWith(NCNN_PARAM_MAGIC)) {
                return "OCR_MODEL_INVALID: ${file.name} is not an NCNN param file " +
                    "(missing magic $NCNN_PARAM_MAGIC); convert PP-OCRv6 to NCNN first"
            }
        }
        return null
    }

    private data class ProbMap(val data: FloatArray, val width: Int, val height: Int)

    /**
     * Interprets det output as a probability map. Shape's last two dims
     * win when consistent with the data size; otherwise the det input
     * size is assumed. Logit outputs (values outside 0..1) get a sigmoid.
     */
    private fun detProbabilityMap(
        data: FloatArray,
        shape: IntArray,
        inputWidth: Int,
        inputHeight: Int,
    ): ProbMap {
        var w = inputWidth
        var h = inputHeight
        if (shape.size >= 2) {
            val sw = shape[0]
            val sh = shape[1]
            if (sh > 0 && sw > 0 && data.size >= sh * sw) {
                h = sh; w = sw
            }
        }
        require(data.size >= w * h) { "det output too small: ${data.size} < ${w * h}" }
        var min = Float.POSITIVE_INFINITY
        var max = Float.NEGATIVE_INFINITY
        for (i in 0 until w * h) {
            if (data[i] < min) min = data[i]
            if (data[i] > max) max = data[i]
        }
        if (min >= 0f && max <= 1f) return ProbMap(data, w, h)
        val probs = FloatArray(w * h) { i ->
            val v = data[i]
            if (v.isFinite()) (1.0 / (1.0 + exp(-v.toDouble()))).toFloat() else 0f
        }
        return ProbMap(probs, w, h)
    }

    private fun clampRegion(region: OcrRegion?, width: Int, height: Int): OcrRegion {
        if (region == null) return OcrRegion(0, 0, width, height)
        val x = region.x.coerceIn(0, width)
        val y = region.y.coerceIn(0, height)
        val right = (region.x + region.width).coerceIn(x, width)
        val bottom = (region.y + region.height).coerceIn(y, height)
        return OcrRegion(x, y, right - x, bottom - y)
    }

    /** Long side capped at [maxSideLen] (0 = uncapped), sides rounded to /32. */
    private fun detInputSize(width: Int, height: Int, maxSideLen: Int): Pair<Int, Int> {
        val longSide = maxOf(width, height)
        val scale = if (maxSideLen > 0 && longSide > maxSideLen) {
            maxSideLen.toFloat() / longSide
        } else {
            1f
        }
        fun round32(value: Float): Int =
            maxOf(32, (value / 32f).roundToInt() * 32)
        return round32(width * scale) to round32(height * scale)
    }

    private fun cropPixels(
        pixels: IntArray, srcWidth: Int, x: Int, y: Int, width: Int, height: Int,
    ): IntArray {
        val out = IntArray(width * height)
        for (row in 0 until height) {
            System.arraycopy(pixels, (y + row) * srcWidth + x, out, row * width, width)
        }
        return out
    }

    private fun padPixels(pixels: IntArray, width: Int, height: Int, padding: Int): IntArray {
        if (padding == 0) return pixels
        val outWidth = width + padding * 2
        val out = IntArray(outWidth * (height + padding * 2)) { WHITE }
        for (row in 0 until height) {
            System.arraycopy(pixels, row * width, out, (row + padding) * outWidth + padding, width)
        }
        return out
    }

    private fun rotate90Clockwise(pixels: IntArray, width: Int, height: Int): IntArray {
        val out = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                out[x * height + (height - 1 - y)] = pixels[y * width + x]
            }
        }
        return out
    }

    private fun resizeBilinear(
        pixels: IntArray, srcWidth: Int, srcHeight: Int, dstWidth: Int, dstHeight: Int,
    ): IntArray {
        if (srcWidth == dstWidth && srcHeight == dstHeight) return pixels
        val out = IntArray(dstWidth * dstHeight)
        val xRatio = srcWidth.toFloat() / dstWidth
        val yRatio = srcHeight.toFloat() / dstHeight
        for (dy in 0 until dstHeight) {
            val srcY = (dy + 0.5f) * yRatio - 0.5f
            val y0 = srcY.toInt().coerceIn(0, srcHeight - 1)
            val y1 = (y0 + 1).coerceAtMost(srcHeight - 1)
            val fy = (srcY - y0).coerceIn(0f, 1f)
            for (dx in 0 until dstWidth) {
                val srcX = (dx + 0.5f) * xRatio - 0.5f
                val x0 = srcX.toInt().coerceIn(0, srcWidth - 1)
                val x1 = (x0 + 1).coerceAtMost(srcWidth - 1)
                val fx = (srcX - x0).coerceIn(0f, 1f)
                out[dy * dstWidth + dx] = bilinear(
                    pixels[y0 * srcWidth + x0], pixels[y0 * srcWidth + x1],
                    pixels[y1 * srcWidth + x0], pixels[y1 * srcWidth + x1], fx, fy,
                )
            }
        }
        return out
    }

    private fun bilinear(c00: Int, c10: Int, c01: Int, c11: Int, fx: Float, fy: Float): Int {
        fun channel(shift: Int): Int {
            val top = ((c00 shr shift) and 0xFF) * (1 - fx) + ((c10 shr shift) and 0xFF) * fx
            val bottom = ((c01 shr shift) and 0xFF) * (1 - fx) + ((c11 shr shift) and 0xFF) * fx
            return (top * (1 - fy) + bottom * fy).roundToInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    /**
     * ARGB -> CHW float, BGR order, `(v/255 - mean) / std` per channel.
     * PP-OCR is trained and deployed on BGR images (official
     * inference.yml `img_mode: BGR`; the reference NCNN pipeline feeds
     * PIXEL_BGR with the mean/std below in that order), so channel 0 is
     * blue, not red. Feeding RGB garbles coloured screen text.
     */
    private fun toChwNormalized(
        pixels: IntArray, width: Int, height: Int, mean: FloatArray, std: FloatArray,
    ): FloatArray {
        val plane = width * height
        val out = FloatArray(plane * 3)
        for (i in 0 until plane) {
            val pixel = pixels[i]
            out[i] = ((pixel and 0xFF) / 255f - mean[0]) / std[0]
            out[plane + i] = (((pixel shr 8) and 0xFF) / 255f - mean[1]) / std[1]
            out[plane * 2 + i] = (((pixel shr 16) and 0xFF) / 255f - mean[2]) / std[2]
        }
        return out
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 20_000L
        private const val LOG_TAG = "AutoJsOcr"
        private const val NCNN_PARAM_MAGIC = "7767517"
        private const val WHITE = -0x1 // 0xFFFFFFFF
        // PP-OCR det normalisation (ImageNet values, applied in BGR order).
        private val DET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val DET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        // PP-OCR rec normalisation: (v/255 - 0.5) / 0.5.
        private val REC_MEAN = floatArrayOf(0.5f, 0.5f, 0.5f)
        private val REC_STD = floatArrayOf(0.5f, 0.5f, 0.5f)
    }
}
