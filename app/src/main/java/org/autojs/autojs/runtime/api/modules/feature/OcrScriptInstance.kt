package org.autojs.autojs.runtime.api.modules.feature

import org.autojs.feature.ocr.OcrConfig
import org.autojs.feature.ocr.OcrEngine
import org.autojs.feature.ocr.OcrExtra
import org.autojs.feature.ocr.OcrResult
import java.io.Closeable

/**
 * Script-facing OCR instance returned by `ocr.newOcr()`
 * (SCRIPT-API-SPEC section 2). Wraps one [OcrEngine]; see
 * [FeatureScriptValues] for why the raw engine cannot be handed to
 * Rhino directly.
 *
 * Script surface (all parameters `Any?` on purpose; Rhino reflection
 * passes JS values through and overloads differ only by arity,
 * because Kotlin default parameters are invisible to reflection):
 *
 * ```javascript
 * let paddleOcr = ocr.newOcr();
 * let ok = paddleOcr.initOcr({ type: "paddleOcrNcnnV6", modelTier: "small",
 *                              numThread: 2, padding: 32, maxSideLen: 640,
 *                              backend: "auto" });
 * let img = images.captureScreen();
 * let result = paddleOcr.ocrImage(img, 20 * 1000, {}); // or ocrBitmap(...)
 * result.forEach(item => log(item.label, item.confidence, item.center.x));
 * img.recycle();
 * paddleOcr.releaseAll();
 * ```
 *
 * Errors never throw across the script boundary: init returns false,
 * recognition returns an empty array, [getErrorMsg] explains the last
 * failure (null when the last call succeeded).
 */
class OcrScriptInstance(
    private val engine: OcrEngine,
) : Closeable {

    /** Wrapper-side failure (bad argument shape); engine errors pass through. */
    @Volatile
    private var wrapperError: String? = null

    /** `initOcr()` with the default PP-OCRv6 small / auto profile. */
    fun initOcr(): Boolean = initOcr(null)

    /**
     * `initOcr({...})`: JS object / Map config (keys and aliases are
     * [OcrConfig.fromMap]'s), null/undefined for defaults, or an
     * [OcrConfig] from Java interop.
     */
    fun initOcr(config: Any?): Boolean {
        wrapperError = null
        return when {
            config == null || config is org.mozilla.javascript.Undefined ->
                engine.initOcr(emptyMap())
            config is OcrConfig -> engine.initOcr(config)
            else -> {
                val map = FeatureScriptValues.configMap(config)
                if (map == null) {
                    wrapperError = "OCR_INVALID_CONFIG: initOcr expects a config object, " +
                        "got ${FeatureScriptValues.describe(config)}"
                    false
                } else {
                    engine.initOcr(map)
                }
            }
        }
    }

    fun ocrBitmap(image: Any?): Any = ocr(image, null, null)

    fun ocrBitmap(image: Any?, timeoutMs: Any?): Any = ocr(image, timeoutMs, null)

    fun ocrBitmap(image: Any?, timeoutMs: Any?, extra: Any?): Any = ocr(image, timeoutMs, extra)

    /** Alias of [ocrBitmap]; both accept any `images` result or a Bitmap. */
    fun ocrImage(image: Any?): Any = ocr(image, null, null)

    fun ocrImage(image: Any?, timeoutMs: Any?): Any = ocr(image, timeoutMs, null)

    fun ocrImage(image: Any?, timeoutMs: Any?, extra: Any?): Any = ocr(image, timeoutMs, extra)

    private fun ocr(image: Any?, timeoutMs: Any?, extra: Any?): Any {
        wrapperError = null
        val bitmap = FeatureScriptValues.bitmapOf(image)
        if (bitmap == null) {
            wrapperError = "OCR_INVALID_IMAGE: expected a Bitmap or an " +
                "images.captureScreen()/images.read() result, " +
                "got ${FeatureScriptValues.describe(image)}"
            return FeatureScriptValues.jsValue(emptyList<Any?>())
        }
        val extraMap = if (extra == null || extra is org.mozilla.javascript.Undefined) {
            null
        } else {
            FeatureScriptValues.configMap(extra) ?: run {
                wrapperError = "OCR_INVALID_EXTRA: extra expects an object " +
                    "({region, minConfidence}), got ${FeatureScriptValues.describe(extra)}"
                return FeatureScriptValues.jsValue(emptyList<Any?>())
            }
        }
        val timeout = FeatureScriptValues.longValue(timeoutMs, OcrEngine.DEFAULT_TIMEOUT_MS)
        val parsedExtra = try {
            OcrExtra.fromMap(extraMap)
        } catch (e: IllegalArgumentException) {
            wrapperError = e.message
            return FeatureScriptValues.jsValue(emptyList<Any?>())
        }
        val results = engine.ocrBitmap(bitmap, timeout, parsedExtra)
        return FeatureScriptValues.jsValue(results.map(::resultMap))
    }

    /** Most recent error, or null when the last call succeeded. */
    fun getErrorMsg(): String? = wrapperError ?: engine.getErrorMsg()

    fun isInitialized(): Boolean = engine.isInitialized()

    /** Releases det + rec. Safe to call repeatedly; returns true. */
    fun releaseAll(): Boolean { wrapperError = null; return engine.releaseAll() }

    /** Alias of [releaseAll] (YOLO spelling, for symmetric scripts). */
    fun release(): Boolean { wrapperError = null; return engine.release() }

    override fun close() {
        runCatching { engine.releaseAll() }
    }

    override fun toString(): String =
        "OcrScriptInstance(initialized=${engine.isInitialized()})"

    companion object {
        /** `{label, confidence, x, y, width, height, center:{x, y}}` (spec section 2). */
        internal fun resultMap(result: OcrResult): Map<String, Any?> = linkedMapOf(
            "label" to result.label,
            "confidence" to result.confidence.toDouble(),
            "x" to result.x,
            "y" to result.y,
            "width" to result.width,
            "height" to result.height,
            "center" to linkedMapOf<String, Any?>(
                "x" to result.center.x,
                "y" to result.center.y,
            ),
        )
    }
}
