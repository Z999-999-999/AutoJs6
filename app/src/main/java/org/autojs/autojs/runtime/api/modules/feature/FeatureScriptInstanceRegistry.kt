package org.autojs.autojs.runtime.api.modules.feature

import org.autojs.autojs.runtime.ScriptRuntime
import java.io.Closeable
import java.util.Collections
import java.util.WeakHashMap

/**
 * Per-runtime registry of script-created OCR/YOLO instances, so script
 * stop can release the ones the script forgot (SCRIPT-API-SPEC
 * section 1.2: explicit release in docs, automatic fallback in the
 * runtime; PLAN.md section 6 listed this as a leftover because the
 * runtime had no instance list).
 *
 * Wiring (see patches/WRAPPER-WIRING.md): FeatureAppWiring tracks
 * every provider-created instance in the runtime's registry, and
 * ScriptRuntime's exit steps call [FeatureScriptInstances.releaseAll]
 * next to `featureGlobals.onScriptStop()` (Stage.WEBSOCKETS, same
 * step as HID stopAll+close).
 */
class FeatureScriptInstanceRegistry {

    private val instances = Collections.synchronizedList(mutableListOf<Closeable>())

    /** Registers [instance] for script-stop release and returns it. */
    fun <T : Closeable> track(instance: T): T {
        instances.add(instance)
        return instance
    }

    /** Releases every tracked instance once; safe to call repeatedly. */
    fun releaseAll() {
        val snapshot = synchronized(instances) {
            val copy = instances.toList()
            instances.clear()
            copy
        }
        // Reverse creation order; one failing release must not stop the rest.
        snapshot.asReversed().forEach { runCatching { it.close() } }
    }

    val size: Int get() = instances.size
}

/**
 * Runtime -> registry map. Weak keys: a runtime that ends without the
 * exit hook (crash path) does not leak its registry; the wrappers do
 * not reference the runtime, so the key stays collectable. The normal
 * path removes the entry in [releaseAll].
 */
object FeatureScriptInstances {

    private val registries: MutableMap<ScriptRuntime, FeatureScriptInstanceRegistry> =
        Collections.synchronizedMap(WeakHashMap())

    fun registryFor(runtime: ScriptRuntime): FeatureScriptInstanceRegistry =
        synchronized(registries) {
            registries.getOrPut(runtime) { FeatureScriptInstanceRegistry() }
        }

    /** Script-stop hook: release and forget [runtime]'s instances. */
    fun releaseAll(runtime: ScriptRuntime) {
        val registry = synchronized(registries) { registries.remove(runtime) }
        registry?.releaseAll()
    }
}
