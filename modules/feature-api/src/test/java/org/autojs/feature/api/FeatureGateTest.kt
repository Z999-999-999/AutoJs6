package org.autojs.feature.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Runtime gate of a packaged app built from a superset template
 * (docs/ocr-yolo-hid/PACKAGING.md section 9): effective availability
 * is BuildConfig intersected with the ticked selection recorded in
 * the packaged project.json.
 */
class FeatureGateTest {

    private val fullBuild = setOf(Feature.OCR, Feature.YOLO, Feature.HID)

    @Test
    fun `no recorded selection keeps the build selection (host development)`() {
        assertEquals(fullBuild, FeatureGate.effectiveFeatures(fullBuild, null))
        assertEquals(
            setOf(Feature.HID),
            FeatureGate.effectiveFeatures(setOf(Feature.HID), null),
        )
    }

    @Test
    fun `ticked subset gates the rest off on a full template`() {
        val hidOnly = ProjectFeatures(hid = HidFeature(enabled = true))
        assertEquals(setOf(Feature.HID), FeatureGate.effectiveFeatures(fullBuild, hidOnly))
        assertEquals(
            emptySet<Feature>(),
            FeatureGate.effectiveFeatures(fullBuild, ProjectFeatures.NONE),
        )
        assertEquals(fullBuild, FeatureGate.effectiveFeatures(fullBuild, ProjectFeatures.ALL))
    }

    @Test
    fun `selection cannot enable a feature the template was not built with`() {
        val ocrTemplate = setOf(Feature.OCR)
        assertEquals(
            ocrTemplate,
            FeatureGate.effectiveFeatures(ocrTemplate, ProjectFeatures.ALL),
        )
    }

    @Test
    fun `missing features key means no recorded selection, present key gates`() {
        assertNull(
            FeatureGate.packagedSelection(
                ProjectFeaturesParser.parseProjectJson("""{"name":"demo"}"""),
            ),
        )
        val noneTicked = FeatureGate.packagedSelection(
            ProjectFeaturesParser.parseProjectJson(
                """{"features":{"ocr":{"enabled":false},"yolo":{"enabled":false},"hid":{"enabled":false}}}""",
            ),
        )
        assertEquals(ProjectFeatures.NONE, noneTicked)
        assertEquals(emptySet<Feature>(), FeatureGate.effectiveFeatures(fullBuild, noneTicked))
    }

    @Test
    fun `malformed recorded selection gates closed`() {
        val selection = FeatureGate.packagedSelection(
            ProjectFeaturesParser.parseProjectJson("""{"features":"oops"}"""),
        )
        assertEquals(ProjectFeatures.NONE, selection)
    }

    @Test
    fun `hid transports intersect with the ticked transports`() {
        val buildTransports = setOf("ble", "usb", "network")
        val usbOnly = ProjectFeatures(
            hid = HidFeature(enabled = true, transports = listOf(HidTransportKind.USB)),
        )
        assertEquals(
            setOf("usb"),
            FeatureGate.effectiveHidTransports(buildTransports, usbOnly, hidEffective = true),
        )
        assertEquals(
            buildTransports,
            FeatureGate.effectiveHidTransports(buildTransports, null, hidEffective = true),
        )
        assertEquals(
            emptySet<String>(),
            FeatureGate.effectiveHidTransports(buildTransports, usbOnly, hidEffective = false),
        )
    }
}
