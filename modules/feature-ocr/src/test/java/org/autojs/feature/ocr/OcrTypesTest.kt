package org.autojs.feature.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrTypesTest {

    @Test
    fun `defaults are the performance-balanced profile`() {
        val config = OcrConfig()
        assertEquals("paddleOcrNcnnV6", config.type)
        assertEquals(OcrModelTier.SMALL, config.modelTier)
        assertEquals(2, config.numThread)
        assertEquals(32, config.padding)
        assertEquals(768, config.maxSideLen)
        assertEquals(OcrBackend.CPU, config.backend)
        assertEquals(0.2f, config.detThreshold)
        assertEquals(0.45f, config.boxThreshold)
        assertEquals(1.4f, config.unclipRatio)
        assertEquals(1600, config.recMaxWidth)
        assertEquals(false, config.useFp16)
        assertNull(config.validate())
    }

    @Test
    fun `fromMap parses script config and aliases`() {
        val config = OcrConfig.fromMap(
            mapOf(
                "type" to "paddleOcrNcnnV6",
                "modelTier" to "tiny",
                "numThread" to 4.0, // JS numbers arrive as Double
                "padding" to 16,
                "maxSideLen" to 0,
                "backend" to "vulkan",
                "useFp16" to true,
                "modelsDir" to "/sdcard/models/ocr",
                "unknownFutureKey" to true,
            )
        )
        assertEquals(OcrModelTier.TINY, config.modelTier)
        assertEquals(4, config.numThread)
        assertEquals(16, config.padding)
        assertEquals(0, config.maxSideLen)
        assertEquals(OcrBackend.VULKAN, config.backend)
        assertEquals(true, config.useFp16)
        assertEquals("/sdcard/models/ocr", config.modelsDir)
        assertNull(config.validate())
    }

    @Test
    fun `validate rejects bad values`() {
        assertNotNull(OcrConfig(type = "other").validate())
        assertNotNull(OcrConfig(numThread = 0).validate())
        assertNotNull(OcrConfig(padding = -1).validate())
        assertNotNull(OcrConfig(maxSideLen = 16).validate())
        assertNotNull(OcrConfig(detName = "../det").validate())
    }

    @Test
    fun `result center and map shape match script API`() {
        val result = OcrResult("hello", 0.9f, x = 10, y = 20, width = 100, height = 40)
        assertEquals(OcrPoint(60, 40), result.center)
        val map = result.toMap()
        assertEquals("hello", map["label"])
        assertEquals(mapOf("x" to 60, "y" to 40), map["center"])
    }

    @Test
    fun `extra fromMap parses region and minConfidence`() {
        val extra = OcrExtra.fromMap(
            mapOf(
                "region" to mapOf("x" to 0, "y" to 100, "width" to 500, "height" to 300),
                "minConfidence" to 0.7,
            )
        )
        assertEquals(OcrRegion(0, 100, 500, 300), extra.region)
        assertEquals(0.7f, extra.minConfidence)
        assertEquals(OcrExtra(), OcrExtra.fromMap(null))
    }

    @Test
    fun `fromMap defaults backend to cpu and rejects bad enums`() {
        assertEquals(OcrBackend.CPU, OcrConfig.fromMap(emptyMap()).backend)
        val e1 = assertThrows(IllegalArgumentException::class.java) {
            OcrConfig.fromMap(mapOf("backend" to "gpu"))
        }
        assertTrue(e1.message!!.startsWith("OCR_INVALID_CONFIG"))
        val e2 = assertThrows(IllegalArgumentException::class.java) {
            OcrConfig.fromMap(mapOf("modelTier" to "huge"))
        }
        assertTrue(e2.message!!.startsWith("OCR_INVALID_CONFIG"))
    }

    @Test
    fun `extra fromMap rejects bad region and minConfidence`() {
        assertThrows(IllegalArgumentException::class.java) {
            OcrExtra.fromMap(mapOf("region" to mapOf("x" to 0, "y" to 0)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OcrExtra.fromMap(mapOf("minConfidence" to "high"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OcrExtra.fromMap(mapOf("minConfidence" to 2.0))
        }
    }
}
