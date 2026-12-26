package org.autojs.autojs.runtime.api.modules.feature

import android.graphics.Bitmap
import org.autojs.autojs.util.RhinoUtils
import org.mozilla.javascript.Context
import org.mozilla.javascript.Function
import org.mozilla.javascript.ScriptRuntime
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.VarScope
import org.mozilla.javascript.Wrapper

/**
 * Value conversion for the script-facing OCR/YOLO *instance* wrappers
 * ([OcrScriptInstance] / [YoloScriptInstance]).
 *
 * Why this exists (PLAN.md section 7.1): `ocr.newOcr()` /
 * `yolov8Api.newYolov8()` return through the KSP binding
 * (ScriptArgs.toJs), but the returned instance's own methods are NOT
 * KSP-bound. Rhino invokes them by reflection on the wrapped Java
 * object, so argument conversion is whatever Rhino does with the
 * declared Java parameter types:
 *
 *  - a JS object literal is a NativeObject, not a `Map` the engine
 *    config parsers accept reliably (nested values stay script values);
 *  - a JS array is a NativeArray, not a `List<String>`;
 *  - `images.captureScreen()` / `images.read(...)` do not return an
 *    `android.graphics.Bitmap`, so `ocrBitmap(Bitmap, ...)` /
 *    `detectBitmap(Bitmap, ...)` have no matching overload at all;
 *  - `getDefaultConfig(...)` produces a config *map*, while
 *    `YoloEngine.initYoloModel` wants a `YoloConfig`;
 *  - a returned `List<OcrResult>` / `List<YoloDetection>` is a wrapped
 *    Java list: no `forEach`, fields only via bean getters.
 *
 * The wrappers therefore declare every parameter as `Any?` (Rhino
 * passes script values through unchanged and unwraps wrapped Java
 * objects) and convert here, in one place:
 *
 *  - [configMap] / [stringList] / scalar coercions accept
 *    NativeObject / NativeArray / Map / List / ConsString / Undefined;
 *  - [bitmapOf] accepts a Bitmap or any `images` result that exposes
 *    one (see its doc);
 *  - [jsValue] turns result maps/lists back into real JS objects and
 *    arrays (NativeObject / NativeArray with the top-level prototype,
 *    so `result.forEach(...)`, `item.center.x` and `JSON.stringify`
 *    behave as SCRIPT-API-SPEC promises).
 */
internal object FeatureScriptValues {

    /** Deep plain copy (NativeObject -> Map, NativeArray -> List, ...). */
    fun plain(value: Any?): Any? = FeatureJsValues.plain(value)

    /**
     * A config object as a plain map, or null when [value] is
     * null/undefined/not an object. An empty JS object gives an empty
     * map (callers decide whether defaults are acceptable).
     */
    fun configMap(value: Any?): Map<String, Any?>? = when (val converted = plain(value)) {
        is Map<*, *> -> converted.entries.associate { (k, v) -> k.toString() to v }
        else -> null
    }

    /** Label list: JS array / Java list / single string / null -> List<String>. */
    fun stringList(value: Any?): List<String> = when (val converted = plain(value)) {
        null -> emptyList()
        is String -> if (converted.isBlank()) emptyList() else listOf(converted)
        is List<*> -> converted.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
        else -> listOf(converted.toString())
    }

    fun stringValue(value: Any?): String? =
        plain(value)?.toString()?.takeIf { it.isNotBlank() }

    fun intValue(value: Any?, default: Int): Int = when (val converted = plain(value)) {
        is Number -> converted.toInt()
        is String -> converted.toIntOrNull() ?: converted.toDoubleOrNull()?.toInt() ?: default
        is Boolean -> if (converted) 1 else 0
        else -> default
    }

    fun longValue(value: Any?, default: Long): Long = when (val converted = plain(value)) {
        is Number -> converted.toLong()
        is String -> converted.toLongOrNull() ?: converted.toDoubleOrNull()?.toLong() ?: default
        is Boolean -> if (converted) 1L else 0L
        else -> default
    }

    fun doubleValue(value: Any?, default: Double): Double = when (val converted = plain(value)) {
        is Number -> converted.toDouble()
        is String -> converted.toDoubleOrNull() ?: default
        is Boolean -> if (converted) 1.0 else 0.0
        else -> default
    }

    fun booleanValue(value: Any?, default: Boolean): Boolean = when (val converted = plain(value)) {
        is Boolean -> converted
        is Number -> converted.toInt() != 0
        is String -> when (converted.trim().lowercase()) {
            "true", "1", "yes", "on" -> true
            "false", "0", "no", "off" -> false
            else -> default
        }
        else -> default
    }

    /**
     * Extracts the [Bitmap] behind a script image argument, or null.
     *
     * Accepted, in order:
     *  1. a Bitmap itself (`img.bitmap` in scripts that expose it, or a
     *     Bitmap obtained from Java interop);
     *  2. a Rhino [Wrapper] around any of the below (unwrapped);
     *  3. a script object with a `bitmap` property or a `getBitmap()`
     *     function (augmented `images` results);
     *  4. a Java object with a public no-arg `getBitmap()` / `bitmap()` /
     *     `getImageBitmap()` method or a public `bitmap` / `mBitmap` /
     *     `imageBitmap` field returning a Bitmap. This is the
     *     `images.captureScreen()` / `images.read(...)` result shape
     *     (ImageWrapper-style) without compile-depending on its class,
     *     whose exact name/package is an upstream detail.
     *
     * Ownership stays with the script: the bitmap is only read by the
     * engines and is never recycled here (examples call
     * `img.recycle()` themselves after recognition).
     */
    fun bitmapOf(value: Any?): Bitmap? = bitmapOf(value, depth = 0)

    private fun bitmapOf(value: Any?, depth: Int): Bitmap? {
        if (value == null || value is Undefined || depth > 3) return null
        if (value is Bitmap) return value
        if (value is Wrapper) return bitmapOf(value.unwrap(), depth + 1)

        if (value is Scriptable) {
            val property = runCatching { value.get("bitmap", value) }.getOrNull()
            if (property != null && property !== Scriptable.NOT_FOUND) {
                bitmapOf(property, depth + 1)?.let { return it }
            }
            val function = runCatching { value.get("getBitmap", value) }.getOrNull()
            if (function is Function) {
                val cx = Context.getCurrentContext()
                if (cx != null) {
                    val scope = runCatching { ScriptRuntime.getTopCallScope(cx) }.getOrNull()
                    if (scope != null) {
                        val result = runCatching {
                            function.call(cx, scope, value, emptyArray())
                        }.getOrNull()
                        bitmapOf(result, depth + 1)?.let { return it }
                    }
                }
            }
            // Fall through: a ScriptableObject subclass may still expose
            // a Java getBitmap() method, handled reflectively below.
        }

        for (name in BITMAP_METHODS) {
            val method = runCatching { value.javaClass.getMethod(name) }.getOrNull() ?: continue
            if (method.parameterCount != 0) continue
            val result = runCatching { method.invoke(value) }.getOrNull()
            bitmapOf(result, depth + 1)?.let { return it }
        }
        for (name in BITMAP_FIELDS) {
            val field = runCatching { value.javaClass.getField(name) }.getOrNull() ?: continue
            val result = runCatching { field.get(value) }.getOrNull()
            bitmapOf(result, depth + 1)?.let { return it }
        }
        return null
    }

    /** Short type description for error messages, e.g. `String`, `null`. */
    fun describe(value: Any?): String = when (value) {
        null -> "null"
        is Undefined -> "undefined"
        else -> value.javaClass.simpleName.ifBlank { value.javaClass.name }
    }

    /**
     * Converts a plain result structure (Map / List / String / Number /
     * Boolean / null) into a JS value: NativeObject / NativeArray built
     * in the current top call scope, so prototypes are the script's own
     * (`forEach`, `JSON.stringify`, `Array.isArray` all work).
     *
     * When no Rhino context is entered on this thread (JVM unit tests,
     * Java-side callers) the plain structure is returned unchanged;
     * Rhino would wrap it as NativeJavaMap/NativeJavaList if it later
     * crossed into a script, which is exactly the degraded shape this
     * function exists to avoid on the script path.
     */
    // Non-null in, non-null out: every caller passes a result list or a
    // config map, and plain()/toJs() only yield null for a null input,
    // so the script-facing wrappers can declare a non-null Any return.
    fun jsValue(value: Any): Any {
        val cx = Context.getCurrentContext() ?: return plain(value) ?: value
        val scope = runCatching { ScriptRuntime.getTopCallScope(cx) }.getOrNull()
            ?: return plain(value) ?: value
        return toJs(cx, scope, value) ?: value
    }

    // Rhino 2.0 splits VarScope from Scriptable: getTopCallScope returns a
    // TopLevel (a VarScope, not a Scriptable) and ScriptRuntime has no
    // newObject(cx, scope)/newArray. Build objects the way upstream does
    // (RhinoUtils.newNativeObject / Context.newArray, cf. MapExtensions /
    // IterableExtensions) so prototypes come from the script's own scope.
    private fun toJs(cx: Context, scope: VarScope, value: Any?): Any? = when (value) {
        null -> null
        is Map<*, *> -> RhinoUtils.newNativeObject(scope).also { obj ->
            value.forEach { (key, item) -> obj.put(key.toString(), obj, toJs(cx, scope, item)) }
        }
        is List<*> -> cx.newArray(
            scope,
            value.map { toJs(cx, scope, it) }.toTypedArray(),
        )
        is Float -> value.toDouble()
        else -> value
    }

    private val BITMAP_METHODS = listOf("getBitmap", "bitmap", "getImageBitmap")
    private val BITMAP_FIELDS = listOf("bitmap", "mBitmap", "imageBitmap")
}
