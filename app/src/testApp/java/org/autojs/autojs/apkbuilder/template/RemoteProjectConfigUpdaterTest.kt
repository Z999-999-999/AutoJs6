package org.autojs.autojs.apkbuilder.template

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The OCR/YOLO/HID tick selection (`features` object) must survive the
 * post-packaging write-back into the source project.json, otherwise
 * the next packaging run starts from "none ticked" again.
 */
class RemoteProjectConfigUpdaterTest {

    @Test
    fun featureSelectionObjectIsPreserved() {
        val merged = """{"name":"demo","useFeatures":[]}"""
        val updated = """{"name":"demo","features":{"yolo":{"enabled":true}}}"""
        val result = JsonParser.parseString(
            RemoteProjectConfigUpdater.preserveFeatureSelection(merged, updated),
        ).asJsonObject
        assertEquals(
            true,
            result.getAsJsonObject("features")
                .getAsJsonObject("yolo").get("enabled").asBoolean,
        )
        assertEquals("demo", result.get("name").asString)
    }

    @Test
    fun legacyListFeaturesIsNotCopied() {
        val merged = """{"name":"demo"}"""
        val updated = """{"name":"demo","features":["continuation"]}"""
        val result = JsonParser.parseString(
            RemoteProjectConfigUpdater.preserveFeatureSelection(merged, updated),
        ).asJsonObject
        assertFalse(result.has("features"))
    }

    @Test
    fun missingFeaturesLeavesMergedUntouched() {
        val merged = """{"name":"demo"}"""
        assertEquals(
            merged,
            RemoteProjectConfigUpdater.preserveFeatureSelection(merged, """{"name":"demo"}"""),
        )
    }
}
