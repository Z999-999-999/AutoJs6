package org.autojs.autojs.runtime.api.modules.feature

import org.mozilla.javascript.ConsString
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.Wrapper

/**
 * Deep conversion of Rhino script values to the plain types FeatureBridge
 * accepts (Map / List / String / Number / Boolean / null).
 *
 * Why this exists: the KSP binding converts a `Map<String, Any?>` parameter
 * with ScriptArgs.map (NativeObject -> LinkedHashMap, values raw) and a
 * `List<...>` parameter with ScriptArgs.list (NativeArray -> List<Any?>,
 * elements raw), then casts unchecked to the declared type. So a nested
 * JS object/array inside a config map, or each point of
 * `multiTouch([{...}, ...])`, still arrives as NativeObject/NativeArray.
 * Declaring `List<Map<String, Any?>>` would compile but fail at runtime
 * when the bridge reads the points as maps. Modules therefore declare
 * `List<Any?>` / `Map<String, Any?>` and deep-convert here.
 */
internal object FeatureJsValues {

    /** One script value as a plain value; JS objects/arrays become Map/List. */
    fun plain(value: Any?): Any? = when (value) {
        null -> null
        is Undefined -> null
        is String, is Number, is Boolean -> value
        is ConsString -> value.toString()
        is NativeObject -> map(value)
        is NativeArray -> list(value)
        is Wrapper -> plain(value.unwrap())
        is Map<*, *> -> value.entries.associate { (k, v) -> k.toString() to plain(v) }
        is List<*> -> value.map { plain(it) }
        else -> value
    }

    /** A config map whose values are deep-converted (top level already a Map). */
    fun configMap(map: Map<String, Any?>): Map<String, Any?> =
        map.mapValues { (_, v) -> plain(v) }

    /** multiTouch points: each element must be a JS object (or a Java map). */
    fun pointMaps(points: List<Any?>): List<Map<String, Any?>> = points.map { point ->
        when (val converted = plain(point)) {
            is Map<*, *> -> converted.entries.associate { (k, v) -> k.toString() to v }
            else -> emptyMap()
        }
    }

    /** Label list for yolov8Api.getDefaultConfig; non-strings via toString. */
    fun strings(values: List<Any?>): List<String> = values.map { plain(it)?.toString() ?: "" }

    private fun map(obj: NativeObject): Map<String, Any?> = LinkedHashMap<String, Any?>().also { out ->
        obj.ids.forEach { id ->
            when (id) {
                is String -> out[id] = plain(obj.get(id, obj))
                is Int -> out[id.toString()] = plain(obj.get(id, obj))
            }
        }
    }

    private fun list(array: NativeArray): List<Any?> =
        List(array.length.toInt()) { i ->
            val element = array.get(i, array)
            if (element === Scriptable.NOT_FOUND) null else plain(element)
        }
}
