package org.autojs.autojs.runtime.api.modules.feature

import org.autojs.feature.yolo.YoloConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.Undefined
import org.mozilla.javascript.Wrapper

/**
 * JVM tests for the instance-wrapper value conversion. No Android
 * Bitmap / NCNN / Rhino Context is touched: [FeatureScriptValues.jsValue]
 * falls back to plain Map/List without an entered context, which is
 * the shape asserted here. The NativeObject/NativeArray construction
 * mirrors what Rhino hands the wrappers from a script.
 */
class FeatureScriptValuesTest {

    @Test
    fun configMapConvertsNativeObjectDeeply() {
        val region = NativeObject()
        region.put("x", region, 10.0)
        region.put("y", region, 20.0)
        region.put("width", region, 300.0)
        region.put("height", region, 80.0)
        val config = NativeObject()
        config.put("type", config, "paddleOcrNcnnV6")
        config.put("numThread", config, 2.0)
        config.put("region", config, region)

        val map = FeatureScriptValues.configMap(config)!!
        assertEquals("paddleOcrNcnnV6", map["type"])
        assertEquals(2.0, map["numThread"])
        @Suppress("UNCHECKED_CAST")
        val regionMap = map["region"] as Map<String, Any?>
        assertEquals(300.0, regionMap["width"])
    }

    @Test
    fun configMapRejectsNonObjects() {
        assertNull(FeatureScriptValues.configMap(null))
        assertNull(FeatureScriptValues.configMap(Undefined.instance))
        assertNull(FeatureScriptValues.configMap("small"))
        assertEquals(emptyMap<String, Any?>(), FeatureScriptValues.configMap(NativeObject()))
    }

    @Test
    fun stringListAcceptsArraySingleAndNull() {
        assertEquals(
            listOf("aixin", "pinglun"),
            FeatureScriptValues.stringList(NativeArray(arrayOf<Any>("aixin", "pinglun"))),
        )
        assertEquals(listOf("pinglun"), FeatureScriptValues.stringList("pinglun"))
        assertEquals(emptyList<String>(), FeatureScriptValues.stringList(null))
        assertEquals(emptyList<String>(), FeatureScriptValues.stringList(Undefined.instance))
        assertEquals(emptyList<String>(), FeatureScriptValues.stringList(NativeArray(arrayOf<Any>())))
    }

    @Test
    fun scalarCoercionsAcceptJsShapes() {
        assertEquals(640, FeatureScriptValues.intValue(640.0, 0))
        assertEquals(2, FeatureScriptValues.intValue("2", 0))
        assertEquals(20_000L, FeatureScriptValues.longValue(20_000.0, 0L))
        assertEquals(0.25, FeatureScriptValues.doubleValue("0.25", 0.0), 0.0)
        assertTrue(FeatureScriptValues.booleanValue("true", false))
        assertEquals("auto", FeatureScriptValues.stringValue("auto"))
        assertNull(FeatureScriptValues.stringValue("  "))
    }

    @Test
    fun bitmapOfRejectsNonImagesAndUnwraps() {
        assertNull(FeatureScriptValues.bitmapOf(null))
        assertNull(FeatureScriptValues.bitmapOf(Undefined.instance))
        assertNull(FeatureScriptValues.bitmapOf("/sdcard/model.ncnn.bin"))
        // A getBitmap() that does not yield a Bitmap is not an image.
        assertNull(FeatureScriptValues.bitmapOf(FakeImage()))
        val wrapped = object : Wrapper {
            override fun unwrap(): Any = FakeImage()
        }
        assertNull(FeatureScriptValues.bitmapOf(wrapped))
    }

    private class FakeImage {
        @Suppress("unused")
        fun getBitmap(): String = "not-a-bitmap"
    }

    @Test
    fun yoloDefaultMapKeepsBridgeKeysPlusNumThread() {
        val map = YoloScriptConfig.defaultMap(
            "yolov8s-640", 640, 0.25, 0.35, "ALL", 0, listOf("aixin", "pinglun"),
        )
        assertEquals("yolov8s-640", map["modelName"])
        assertEquals(640, map["inputSize"])
        assertEquals(0, map["useVulkan"])
        assertEquals(listOf("aixin", "pinglun"), map["labels"])
        assertEquals(4, map["num_thread"])
        assertEquals(false, map["useFp16Arithmetic"])
        assertEquals(false, map["debug"])

        val auto = YoloScriptConfig.defaultMap(
            "yolov8s-640", 640, 0.25, 0.35, "big", "auto", listOf("a"),
        )
        assertEquals("auto", auto["useVulkan"])
        assertEquals("BIG", auto["bindCpu"])
    }

    @Test
    fun yoloParseAcceptsCanonicalAndLegacyKeys() {
        val canonical = YoloScriptConfig.parse(
            mapOf(
                "modelName" to "yolov8s-640",
                "inputSize" to 640.0,
                "confThreshold" to 0.25,
                "iouThreshold" to 0.35,
                "bindCpu" to "ALL",
                "useVulkan" to 0.0,
                "labels" to listOf("aixin", "pinglun"),
                "num_thread" to 2.0,
                "useFp16Arithmetic" to true,
                "debug" to true,
            ),
        )
        assertEquals(640, canonical.inputSize)
        assertEquals(0.25f, canonical.confThreshold)
        assertEquals(YoloConfig.VulkanMode.OFF, canonical.useVulkanCompute)
        assertEquals(listOf("aixin", "pinglun"), canonical.labels)
        assertEquals(2, canonical.numThreads)
        assertEquals(true, canonical.useFp16Arithmetic)
        assertEquals(true, canonical.debug)

        val legacy = YoloScriptConfig.parse(
            mapOf(
                "model_name" to "yolov8s-640",
                "imgsz" to 640.0,
                "box_thr" to 0.3,
                "obj_names" to listOf("pinglun"),
                "useVulkanCompute" to "auto",
                "bind_cpu" to "LITTLE",
            ),
        )
        assertEquals(0.3f, legacy.confThreshold)
        assertEquals(listOf("pinglun"), legacy.labels)
        assertEquals(YoloConfig.VulkanMode.AUTO, legacy.useVulkanCompute)
        assertEquals(YoloConfig.BindCpu.LITTLE, legacy.bindCpu)
        assertEquals(false, legacy.useFp16Arithmetic)
        assertEquals(false, legacy.debug)
    }

    @Test
    fun jsValueFallsBackToPlainStructureWithoutContext() {
        val value = FeatureScriptValues.jsValue(
            listOf(linkedMapOf<String, Any?>("label" to "x", "confidence" to 0.9f)),
        )
        @Suppress("UNCHECKED_CAST")
        val list = value as List<Map<String, Any?>>
        assertEquals("x", list[0]["label"])
        assertEquals(0.9f, list[0]["confidence"])
    }

    @Test
    fun yoloRawStatsExposedOnInstanceAndGlobal() {
        // Real-device 2026-12-21: script getLastRawStats() was not
        // found on the instance although it exists in source; guard
        // both the reflected instance method and the KSP-bound
        // yolov8Api global so neither route can silently vanish.
        val instanceMethod = YoloScriptInstance::class.java
            .getMethod("getLastRawStats")
        assertEquals(String::class.java, instanceMethod.returnType)
        val globalMethod = Yolov8ApiModule::class.java
            .getMethod("getLastRawStats")
        assertEquals(String::class.java, globalMethod.returnType)
    }

    @Test
    fun registryReleasesInReverseOrderOnce() {
        val closed = mutableListOf<Int>()
        val registry = FeatureScriptInstanceRegistry()
        registry.track(java.io.Closeable { closed.add(1) })
        registry.track(java.io.Closeable { closed.add(2) })
        registry.releaseAll()
        registry.releaseAll()
        assertEquals(listOf(2, 1), closed)
        assertEquals(0, registry.size)
    }
}
