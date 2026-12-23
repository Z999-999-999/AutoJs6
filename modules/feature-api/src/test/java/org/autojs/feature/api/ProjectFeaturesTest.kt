package org.autojs.feature.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the project.json `features` selection shared by host development
 * and single-APK packaging (docs/ocr-yolo-hid/PACKAGING.md §2/§3/§4).
 * Field names and enum ids must stay in sync with
 * schemas/project-features.schema.json.
 */
class ProjectFeaturesTest {

    @Test
    fun `legacy project json without features selects nothing`() {
        val result = ProjectFeaturesParser.parseProjectJson(
            """{"name":"demo","main":"main.js"}"""
        )
        assertTrue(result.isClean)
        assertEquals(ProjectFeatures.NONE, result.features)
        assertEquals("none", result.features.templateId())
        assertFalse(result.features.needsNcnnRuntime)
    }

    @Test
    fun `full selection parses every sub option`() {
        val result = ProjectFeaturesParser.parseProjectJson(
            """
            {
              "name": "demo",
              "features": {
                "ocr":  {"enabled": true, "modelTier": "tiny", "embedModel": false},
                "yolo": {"enabled": true, "family": "yolo11", "variant": "m",
                         "embedModel": true, "modelDir": "models/yolo"},
                "hid":  {"enabled": true, "transports": ["usb", "network"]}
              }
            }
            """.trimIndent()
        )
        assertTrue(result.isClean)
        val features = result.features
        assertEquals(OcrFeature(true, OcrModelTier.TINY, false), features.ocr)
        assertEquals(
            YoloFeature(true, YoloFamily.YOLO11, YoloVariant.M, true, "models/yolo"),
            features.yolo,
        )
        assertEquals(
            HidFeature(true, listOf(HidTransportKind.USB, HidTransportKind.NETWORK)),
            features.hid,
        )
        assertEquals("ocr-yolo-hid", features.templateId())
        assertTrue(features.needsNcnnRuntime)
        assertEquals(
            setOf(Feature.OCR, Feature.YOLO, Feature.HID),
            features.enabledFeatures(),
        )
    }

    @Test
    fun `defaults are the balanced profile`() {
        val result = ProjectFeaturesParser.parseFeaturesJson(
            """{"ocr":{"enabled":true},"yolo":{"enabled":true},"hid":{"enabled":true}}"""
        )
        assertTrue(result.isClean)
        // PP-OCRv6 small FP16, existing YOLOv8s weights, all three HID
        // transports default (2026-12-21: BLE implemented, defaults
        // include ble).
        assertEquals(OcrFeature(true, OcrModelTier.SMALL, true), result.features.ocr)
        assertEquals(
            YoloFeature(true, YoloFamily.YOLOV8, YoloVariant.S, true, null),
            result.features.yolo,
        )
        assertEquals(
            HidFeature(true, listOf(HidTransportKind.BLE, HidTransportKind.USB, HidTransportKind.NETWORK)),
            result.features.hid,
        )
    }

    @Test
    fun `malformed json falls back to none with an issue`() {
        val result = ProjectFeaturesParser.parseProjectJson("{not json")
        assertEquals(ProjectFeatures.NONE, result.features)
        assertEquals(1, result.issues.size)
        assertEquals("$", result.issues[0].path)
    }

    @Test
    fun `unknown keys and enum ids are reported and ignored`() {
        val result = ProjectFeaturesParser.parseFeaturesJson(
            """
            {
              "gps": {"enabled": true},
              "ocr": {"enabled": true, "modelTier": "huge", "extra": 1},
              "yolo": {"enabled": "yes", "family": "yolov9", "variant": "z"},
              "hid": {"enabled": true, "transports": ["usb", "wifi", "usb"]}
            }
            """.trimIndent()
        )
        val paths = result.issues.map { it.path }
        assertTrue("features.gps" in paths)
        assertTrue("features.ocr.modelTier" in paths)
        assertTrue("features.ocr.extra" in paths)
        assertTrue("features.yolo.enabled" in paths)
        assertTrue("features.yolo.family" in paths)
        assertTrue("features.yolo.variant" in paths)
        assertTrue("features.hid.transports" in paths)
        // Fallbacks: defaults for bad enums, wrong-typed enabled stays off,
        // duplicate transports are de-duplicated.
        assertEquals(OcrModelTier.SMALL, result.features.ocr.modelTier)
        assertTrue(result.features.ocr.enabled)
        assertFalse(result.features.yolo.enabled)
        assertEquals(YoloFamily.YOLOV8, result.features.yolo.family)
        assertEquals(YoloVariant.S, result.features.yolo.variant)
        assertEquals(listOf(HidTransportKind.USB), result.features.hid.transports)
    }

    @Test
    fun `hid transports fall back to ble usb and network when unusable`() {
        val empty = ProjectFeaturesParser.parseFeaturesJson(
            """{"hid":{"enabled":true,"transports":[]}}"""
        )
        assertEquals(listOf(HidTransportKind.BLE, HidTransportKind.USB, HidTransportKind.NETWORK), empty.features.hid.transports)
        assertFalse(empty.isClean)

        val notArray = ProjectFeaturesParser.parseFeaturesJson(
            """{"hid":{"enabled":true,"transports":"usb"}}"""
        )
        assertEquals(listOf(HidTransportKind.BLE, HidTransportKind.USB, HidTransportKind.NETWORK), notArray.features.hid.transports)
        assertFalse(notArray.isClean)
    }

    @Test
    fun `all sixteen templates have stable ids in fixed order`() {
        assertEquals(
            listOf(
                "none", "ocr", "yolo", "ocr-yolo",
                "hid", "ocr-hid", "yolo-hid", "ocr-yolo-hid",
                "cloud", "ocr-cloud", "yolo-cloud", "ocr-yolo-cloud",
                "hid-cloud", "ocr-hid-cloud", "yolo-hid-cloud", "ocr-yolo-hid-cloud",
            ),
            ProjectFeatures.allTemplates().map { it.templateId() },
        )
    }

    @Test
    fun `cloud selection and preset parse with defaults`() {
        val result = ProjectFeaturesParser.parseProjectJson(
            """
            {"features": {"cloud": {"enabled": true, "preset": {
              "serverUrl": "ws://172.16.100.211:8766", "token": "t",
              "deviceName": "荣耀-01", "group": "douyin-a",
              "bootStart": false, "heartbeatMs": 20000
            }}}}
            """.trimIndent()
        )
        assertTrue(result.isClean)
        val cloud = result.features.cloud
        assertTrue(cloud.enabled)
        assertEquals("cloud", result.features.templateId())
        assertEquals(setOf(Feature.CLOUD), result.features.enabledFeatures())
        val preset = cloud.preset!!
        assertEquals("ws://172.16.100.211:8766", preset.serverUrl)
        assertEquals("douyin-a", preset.group)
        assertTrue(preset.autoStart)
        assertFalse(preset.bootStart)
        assertTrue(preset.foregroundService)
        assertEquals(20_000L, preset.heartbeatMs)
        // Cloud permissions ride along with the tick.
        val permissions = result.features.additionalPermissions()
        assertTrue("android.permission.FOREGROUND_SERVICE" in permissions)
        assertTrue("android.permission.RECEIVE_BOOT_COMPLETED" in permissions)
        assertTrue("android.permission.WAKE_LOCK" in permissions)
    }

    @Test
    fun `cloud preset heartbeat clamps and unknown keys are reported`() {
        val result = ProjectFeaturesParser.parseFeaturesJson(
            """{"cloud":{"enabled":true,"preset":{"heartbeatMs":1000,"bogus":1}}}"""
        )
        assertFalse(result.isClean)
        assertEquals(
            CloudConnectionSettings.MIN_HEARTBEAT_MS,
            result.features.cloud.preset!!.heartbeatMs,
        )
    }

    @Test
    fun `ncnn runtime is packaged iff ocr or yolo is enabled`() {
        for (template in ProjectFeatures.allTemplates()) {
            assertEquals(
                template.templateId(),
                template.ocr.enabled || template.yolo.enabled,
                template.needsNcnnRuntime,
            )
        }
    }

    @Test
    fun `permissions follow the ticked transports only`() {
        // Nothing ticked / OCR+YOLO only: no added permissions at all.
        assertEquals(emptyList<String>(), ProjectFeatures.NONE.additionalPermissions())
        assertEquals(
            emptyList<String>(),
            ProjectFeatures(ocr = OcrFeature(true), yolo = YoloFeature(true))
                .additionalPermissions(),
        )
        // HID disabled: transports on paper must not leak permissions.
        assertEquals(
            emptyList<String>(),
            ProjectFeatures(hid = HidFeature(false, listOf(HidTransportKind.BLE)))
                .additionalPermissions(),
        )
        // BLE is the only transport that brings Bluetooth permissions.
        assertEquals(
            listOf(
                "android.permission.BLUETOOTH_SCAN",
                "android.permission.BLUETOOTH_CONNECT",
            ),
            ProjectFeatures(hid = HidFeature(true, listOf(HidTransportKind.BLE)))
                .additionalPermissions(),
        )
        // USB-only HID (Ubuntu host over OTG/AOA): no Bluetooth, no network.
        val usbOnly = ProjectFeatures(
            hid = HidFeature(true, listOf(HidTransportKind.USB))
        )
        assertEquals(emptyList<String>(), usbOnly.additionalPermissions())
        // Accessory mode: phone is not the USB host, no usb.host feature.
        assertEquals(emptyList<String>(), usbOnly.additionalUsesFeatures())
        // Network HID: WebSocket to the remote host.
        assertEquals(
            listOf(
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
            ),
            ProjectFeatures(hid = HidFeature(true, listOf(HidTransportKind.NETWORK)))
                .additionalPermissions(),
        )
        assertEquals(
            listOf("android.hardware.bluetooth_le"),
            ProjectFeatures(hid = HidFeature(true, listOf(HidTransportKind.BLE)))
                .additionalUsesFeatures(),
        )
    }

    @Test
    fun `scanner suggestion only turns features on`() {
        val user = ProjectFeatures(
            ocr = OcrFeature(enabled = true, modelTier = OcrModelTier.MEDIUM),
            hid = HidFeature(enabled = true, transports = listOf(HidTransportKind.USB)),
        )
        val suggested = ProjectFeatures(
            yolo = YoloFeature(enabled = true, variant = YoloVariant.N),
            hid = HidFeature(enabled = true, transports = listOf(HidTransportKind.NETWORK)),
        )
        val merged = user.mergedWithSuggestion(suggested)
        // User sub-options win for already-enabled features.
        assertEquals(OcrModelTier.MEDIUM, merged.ocr.modelTier)
        // Newly suggested feature keeps the suggested sub-options.
        assertEquals(YoloFeature(true, variant = YoloVariant.N), merged.yolo)
        // HID transports union instead of replacing the user's choice.
        assertEquals(
            listOf(HidTransportKind.USB, HidTransportKind.NETWORK),
            merged.hid.transports,
        )
        // An empty suggestion never unchecks anything.
        assertEquals(user, user.mergedWithSuggestion(ProjectFeatures.NONE))
    }

    @Test
    fun `withEnabled sets ticks and preserves sub-options`() {
        val base = ProjectFeatures(
            ocr = OcrFeature(enabled = true, modelTier = OcrModelTier.MEDIUM, embedModel = false),
            yolo = YoloFeature(enabled = false, variant = YoloVariant.N, modelDir = "models/yolo"),
            hid = HidFeature(enabled = true, transports = listOf(HidTransportKind.USB)),
        )
        val ticked = base.withEnabled(ocrEnabled = false, yoloEnabled = true, hidEnabled = true)
        assertEquals(OcrFeature(false, OcrModelTier.MEDIUM, false), ticked.ocr)
        assertEquals(YoloFeature(true, variant = YoloVariant.N, modelDir = "models/yolo"), ticked.yolo)
        assertEquals(base.hid, ticked.hid)
        assertEquals("yolo-hid", ticked.templateId())
        assertEquals(base, base.withEnabled(true, false, true))
    }

    @Test
    fun `toJson round trips through the parser`() {
        val original = ProjectFeatures(
            ocr = OcrFeature(true, OcrModelTier.TINY, false),
            yolo = YoloFeature(true, YoloFamily.YOLO26, YoloVariant.X, false, "models\\y\"olo"),
            hid = HidFeature(true, listOf(HidTransportKind.USB, HidTransportKind.BLE)),
            cloud = CloudFeature(
                true,
                CloudConnectionSettings(
                    serverUrl = "ws://172.16.100.211:8766",
                    token = "tok\"en",
                    deviceName = "荣耀-01",
                    group = "douyin-a",
                    autoStart = true,
                    bootStart = false,
                    foregroundService = true,
                    heartbeatMs = 20_000,
                ),
            ),
        )
        val reparsed = ProjectFeaturesParser.parseFeaturesJson(original.toJson())
        assertTrue(reparsed.isClean)
        assertEquals(original, reparsed.features)
        // And NONE round-trips too (packaging UI writes back untouched projects).
        val none = ProjectFeaturesParser.parseFeaturesJson(ProjectFeatures.NONE.toJson())
        assertTrue(none.isClean)
        assertEquals(ProjectFeatures.NONE, none.features)
    }

    @Test
    fun `writer replaces only the features span`() {
        val json = "{\n  \"name\": \"demo } { \\\"x\\\"\",\n" +
            "  \"versionCode\": 12,\n" +
            "  \"features\": {\"ocr\": {\"enabled\": false}},\n" +
            "  \"nested\": {\"features\": {\"keep\": true}}\n}\n"
        val merged = ProjectFeatures(ocr = OcrFeature(enabled = true))
        val out = ProjectFeaturesJsonWriter.mergeIntoProjectJson(json, merged)!!
        // Untouched bytes stay untouched: integer, tricky string, nested key.
        assertTrue(out.contains("\"versionCode\": 12"))
        assertTrue(out.contains("\"nested\": {\"features\": {\"keep\": true}}"))
        assertEquals(merged, ProjectFeaturesParser.parseProjectJson(out).features)
    }

    @Test
    fun `writer inserts features into legacy and empty documents`() {
        val merged = ProjectFeatures(yolo = YoloFeature(enabled = true))
        val legacy = ProjectFeaturesJsonWriter.mergeIntoProjectJson(
            "{\"name\": \"demo\", \"versionCode\": 3}", merged)!!
        assertTrue(legacy.contains("\"versionCode\": 3"))
        assertEquals(merged, ProjectFeaturesParser.parseProjectJson(legacy).features)
        val empty = ProjectFeaturesJsonWriter.mergeIntoProjectJson("{}", merged)!!
        assertEquals(merged, ProjectFeaturesParser.parseProjectJson(empty).features)
        val created = ProjectFeaturesJsonWriter.mergeIntoProjectJson(null, merged)!!
        assertEquals(merged, ProjectFeaturesParser.parseProjectJson(created).features)
    }

    @Test
    fun `writer refuses malformed or non object documents`() {
        assertEquals(null, ProjectFeaturesJsonWriter.mergeIntoProjectJson("{oops", ProjectFeatures.ALL))
        assertEquals(null, ProjectFeaturesJsonWriter.mergeIntoProjectJson("[1,2]", ProjectFeatures.ALL))
    }
}
