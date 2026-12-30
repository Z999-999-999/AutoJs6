package org.autojs.feature.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the packaging pre-check scan (docs/ocr-yolo-hid/PACKAGING.md §1/§8):
 * script entry points pre-check features, comments and string literals do
 * not, and HID transports are inferred from literals/aliases.
 */
class FeatureScannerTest {

    @Test
    fun `entry points pre-check their features with evidence`() {
        val result = FeatureScanner.scan(
            """
            let engine = ocr.newOcr();
            let det = yolov8Api.newYolov8();
            hidEvent.init({transport: "usb"});
            """.trimIndent(),
            "main.js",
        )
        assertTrue(result.suggested.ocr.enabled)
        assertTrue(result.suggested.yolo.enabled)
        assertTrue(result.suggested.hid.enabled)
        assertEquals(listOf(HidTransportKind.USB), result.suggested.hid.transports)
        assertEquals("ocr-yolo-hid", result.suggested.templateId())
        assertEquals(listOf(1), result.evidenceFor(Feature.OCR).map { it.line })
        assertEquals(listOf(2), result.evidenceFor(Feature.YOLO).map { it.line })
        assertEquals(listOf(3), result.evidenceFor(Feature.HID).map { it.line })
        assertEquals("ocr.", result.evidenceFor(Feature.OCR)[0].matched)
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun `comments and string literals do not pre-check`() {
        val result = FeatureScanner.scan(
            """
            // ocr.newOcr() would be nice here
            /* yolov8Api.newYolov8()
               hidEvent.init() */
            log("call ocr.detect() later");
            log(`bleEvent.connect()`);
            """.trimIndent()
        )
        assertEquals(ProjectFeatures.NONE, result.suggested)
        assertTrue(result.evidence.isEmpty())
    }

    @Test
    fun `lookalike identifiers and bare references do not match`() {
        val result = FeatureScanner.scan(
            """
            myocr.detect();
            ocr2.detect();
            let alias = ocr;
            if (features.isAvailable("ocr")) { log("guarded"); }
            """.trimIndent()
        )
        assertEquals(ProjectFeatures.NONE, result.suggested)
        assertTrue(result.evidence.isEmpty())
    }

    @Test
    fun `bracket access still pre-checks`() {
        val result = FeatureScanner.scan("""ocr["newOcr"]();""")
        assertTrue(result.suggested.ocr.enabled)
        assertEquals("ocr[", result.evidenceFor(Feature.OCR)[0].matched)
    }

    @Test
    fun `ble entry point implies ble transport`() {
        val result = FeatureScanner.scan("bleEvent.connect();")
        assertTrue(result.suggested.hid.enabled)
        assertEquals(listOf(HidTransportKind.BLE), result.suggested.hid.transports)
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun `usb alias and network literal infer transports`() {
        val usb = FeatureScanner.scan("hidEvent.connectByUsb();")
        assertEquals(listOf(HidTransportKind.USB), usb.suggested.hid.transports)

        val network = FeatureScanner.scan(
            """hidEvent.init({ "transport": 'network', url: "ws://host:8765" });"""
        )
        assertEquals(
            listOf(HidTransportKind.NETWORK),
            network.suggested.hid.transports,
        )
    }

    @Test
    fun `hid without a transport hint warns and defaults to ble usb and network`() {
        val result = FeatureScanner.scan("hidEvent.click(100, 200);")
        assertTrue(result.suggested.hid.enabled)
        assertEquals(listOf(HidTransportKind.BLE, HidTransportKind.USB, HidTransportKind.NETWORK), result.suggested.hid.transports)
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0].contains("transport"))
    }

    @Test
    fun `dynamic access warns that pre-check may miss calls`() {
        val result = FeatureScanner.scan("""eval("ocr" + ".newOcr()");""")
        assertFalse(result.suggested.ocr.enabled)
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings[0].contains("dynamic"))
    }

    @Test
    fun `scanAll merges evidence across project files`() {
        val result = FeatureScanner.scanAll(
            mapOf(
                "main.js" to "ocr.newOcr();",
                "lib/hid.js" to "hidEvent.init({transport: \"network\"});",
                "lib/util.js" to "log('nothing here');",
            )
        )
        assertEquals("ocr-hid", result.suggested.templateId())
        assertEquals(
            listOf(HidTransportKind.NETWORK),
            result.suggested.hid.transports,
        )
        assertEquals(
            setOf("main.js", "lib/hid.js"),
            result.evidence.map { it.fileName }.toSet(),
        )
    }

    @Test
    fun `empty script suggests nothing`() {
        val result = FeatureScanner.scan("")
        assertEquals(ProjectFeatures.NONE, result.suggested)
        assertTrue(result.evidence.isEmpty())
        assertTrue(result.warnings.isEmpty())
    }
}
