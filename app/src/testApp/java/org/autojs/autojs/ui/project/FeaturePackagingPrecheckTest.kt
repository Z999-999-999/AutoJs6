package org.autojs.autojs.ui.project

import org.autojs.feature.api.Feature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/ocr-yolo-hid/PACKAGING.md section 8: script calls vs the project.json feature selection. */
class FeaturePackagingPrecheckTest {

    @Test
    fun scriptCallingUntickedFeatureIsMissing() {
        val result = FeaturePackagingPrecheck.evaluate(
            projectJson = """{"name": "demo"}""",
            sources = mapOf("main.js" to "let yolo = yolov8Api.newYolov8();\n"),
        )
        assertEquals(listOf(Feature.YOLO), result.missing)
        assertTrue(result.needsAttention)
        val evidence = result.firstEvidenceFor(Feature.YOLO)
        assertEquals("main.js", evidence?.fileName)
        assertEquals(1, evidence?.line)
        assertEquals("yolo", result.merged.templateId())
    }

    @Test
    fun tickedFeatureIsNotMissing() {
        val result = FeaturePackagingPrecheck.evaluate(
            projectJson = """{"features": {"ocr": {"enabled": true}, "hid": {"enabled": true, "transports": ["usb"]}}}""",
            sources = mapOf(
                "main.js" to "let o = ocr.newOcr();\nhidEvent.init({transport: 'usb'});\n",
            ),
        )
        assertEquals(emptyList<Feature>(), result.missing)
        assertFalse(result.needsAttention)
        assertEquals("ocr-hid", result.configured.templateId())
    }

    @Test
    fun missingProjectJsonMeansNothingTicked() {
        val result = FeaturePackagingPrecheck.evaluate(
            projectJson = null,
            sources = mapOf("main.js" to "bleEvent.init();\n"),
        )
        assertEquals(listOf(Feature.HID), result.missing)
        assertTrue(result.issues.isEmpty())
    }

    @Test
    fun configIssuesSurfaceWithoutMissing() {
        val result = FeaturePackagingPrecheck.evaluate(
            projectJson = """{"features": {"ocr": {"enabled": true, "modelTier": "huge"}}}""",
            sources = mapOf("main.js" to "toast('hi');\n"),
        )
        assertEquals(emptyList<Feature>(), result.missing)
        assertTrue(result.issues.isNotEmpty())
        assertTrue(result.needsAttention)
    }

    @Test
    fun mentionsInCommentsAndStringsDoNotSuggest() {
        val result = FeaturePackagingPrecheck.evaluate(
            projectJson = null,
            sources = mapOf(
                "main.js" to "// yolov8Api.newYolov8()\nlet s = 'ocr.newOcr()';\n",
            ),
        )
        assertEquals(emptyList<Feature>(), result.missing)
        assertFalse(result.needsAttention)
    }

    @Test
    fun missingKeepsOcrYoloHidOrder() {
        val result = FeaturePackagingPrecheck.evaluate(
            projectJson = """{"features": {"yolo": {"enabled": true}}}""",
            sources = mapOf(
                "main.js" to "hidEvent.init({transport: 'network'});\nocr.newOcr();\nyolov8Api.newYolov8();\n",
            ),
        )
        assertEquals(listOf(Feature.OCR, Feature.HID), result.missing)
        assertEquals("ocr-yolo-hid", result.merged.templateId())
    }
}
