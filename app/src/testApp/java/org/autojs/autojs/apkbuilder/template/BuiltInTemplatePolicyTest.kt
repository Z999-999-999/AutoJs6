package org.autojs.autojs.apkbuilder.template

import org.autojs.feature.api.Feature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInTemplatePolicyTest {

    @Test
    fun fullTemplateCoversEveryTickCombination() {
        for (mask in 0..7) {
            val requested = Feature.entries.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.toSet()
            assertTrue(
                "ocr-yolo-hid should cover $requested",
                BuiltInTemplatePolicy.covers("ocr-yolo-hid", requested),
            )
        }
    }

    @Test
    fun partialTemplateMissingFeatureIsReported() {
        val requested = setOf(Feature.OCR, Feature.HID)
        assertFalse(BuiltInTemplatePolicy.covers("ocr", requested))
        assertEquals(listOf(Feature.HID), BuiltInTemplatePolicy.missingFeatures("ocr", requested))
        assertTrue(BuiltInTemplatePolicy.missingError("ocr", requested).contains("HID"))
    }

    @Test
    fun noneTemplateCoversOnlyNoFeatures() {
        assertTrue(BuiltInTemplatePolicy.covers("none", emptySet()))
        assertFalse(BuiltInTemplatePolicy.covers("none", setOf(Feature.YOLO)))
        assertEquals(emptySet<Feature>(), BuiltInTemplatePolicy.featuresOf("none"))
        assertEquals("none", BuiltInTemplatePolicy.templateIdOf(emptySet()))
    }

    @Test
    fun supersetTemplateReportsPruningWithOutputTemplateId() {
        val notice = BuiltInTemplatePolicy.pruningNotice("ocr-yolo-hid", setOf(Feature.HID))
        assertTrue(notice!!.contains("pruned"))
        assertTrue(notice.contains("output template id: hid"))
        assertTrue(notice.contains("FEATURE_NOT_INCLUDED"))
        // Full tick and exact templates need no notice.
        assertNull(
            BuiltInTemplatePolicy.pruningNotice(
                "ocr-yolo-hid",
                setOf(Feature.OCR, Feature.YOLO, Feature.HID),
            ),
        )
        assertNull(BuiltInTemplatePolicy.pruningNotice("hid", setOf(Feature.HID)))
        assertNull(BuiltInTemplatePolicy.pruningNotice("none", emptySet()))
        // A template that does not cover the request errors instead.
        assertNull(BuiltInTemplatePolicy.pruningNotice("ocr", setOf(Feature.OCR, Feature.HID)))
    }
}
