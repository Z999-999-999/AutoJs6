package org.autojs.autojs.runtime.api.modules.feature

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Model path resolution for bundled YOLO weights: relative paths
 * resolve against the script working directory (project dir in the
 * host, extracted files/project in a packaged app), absolute paths
 * pass through untouched.
 */
class YoloScriptInstanceTest {

    private val cwdResolver: (String) -> String? = { "/data/project/$it" }

    @Test
    fun relativeModelPathResolvesAgainstScriptCwd() {
        assertEquals(
            "/data/project/models/model.ncnn.bin",
            YoloScriptInstance.resolveModelPath("models/model.ncnn.bin", cwdResolver),
        )
    }

    @Test
    fun absoluteModelPathPassesThrough() {
        assertEquals(
            "/sdcard/脚本/model.ncnn.bin",
            YoloScriptInstance.resolveModelPath("/sdcard/脚本/model.ncnn.bin", cwdResolver),
        )
    }

    @Test
    fun unresolvableRelativePathFallsBackToRawPath() {
        assertEquals(
            "models/model.ncnn.param",
            YoloScriptInstance.resolveModelPath("models/model.ncnn.param") { null },
        )
    }
}
