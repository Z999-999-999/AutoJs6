package org.autojs.autojs.runtime.api.modules.feature

import org.autojs.autojs.runtime.ScriptRuntime
import org.autojs.autojs.runtime.api.modules.ScriptFunction
import org.autojs.autojs.runtime.api.modules.ScriptModule

/**
 * The `features` global: pre-check before calling an optional feature,
 * e.g. `features.isAvailable("hid")` ("ocr" | "yolo" | "hid").
 * Forwards to FeatureBridge's FeaturesBridge / FeatureRegistry.
 */
@ScriptModule(name = "features", dollarPrefix = false)
class FeaturesModule(private val runtime: ScriptRuntime) {

    @ScriptFunction
    fun isAvailable(feature: String): Boolean = runtime.featureGlobals.features.isAvailable(feature)
}
