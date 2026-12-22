package org.autojs.plugin.apkbuilder.template.impl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The 8 tick combinations against the full ocr-yolo-hid template
 * (docs/ocr-yolo-hid/PACKAGING.md section 9): file deletions and
 * manifest deletions per combination.
 */
class FeatureTemplatePruningTest {

    private fun plan(vararg enabled: String, ble: Boolean = true, declared: List<String> = emptyList()) =
        FeatureTemplatePruning.plan(enabled.toList(), hidBleTransport = ble, projectDeclaredPermissions = declared)

    @Test
    fun `all 8 combinations prune exactly the unticked parts`() {
        // templateId to (removeNcnn, removeOcrModels, removeBluetooth, removeHidComponents)
        val expected = mapOf(
            "none" to listOf(true, true, true, true),
            "ocr" to listOf(false, false, true, true),
            "yolo" to listOf(false, true, true, true),
            "hid" to listOf(true, true, false, false),
            "ocr-yolo" to listOf(false, false, true, true),
            "ocr-hid" to listOf(false, false, false, false),
            "yolo-hid" to listOf(false, true, false, false),
            "ocr-yolo-hid" to listOf(false, false, false, false),
        )
        for (mask in 0..7) {
            val enabled = FeatureTemplatePruning.FEATURE_IDS.filterIndexed { index, _ ->
                mask and (1 shl index) != 0
            }
            val plan = plan(*enabled.toTypedArray())
            val want = expected.getValue(plan.templateId)
            assertEquals("ncnn for ${plan.templateId}", want[0], plan.removeNcnnLibrary)
            assertEquals("ocr models for ${plan.templateId}", want[1], plan.removeOcrModelAssets)
            assertEquals(
                "bluetooth for ${plan.templateId}",
                want[2],
                plan.removePermissions.isNotEmpty() && plan.removeUsesFeatures.isNotEmpty(),
            )
            assertEquals(
                "hid components for ${plan.templateId}",
                want[3],
                plan.removeComponents.isNotEmpty(),
            )
        }
    }

    @Test
    fun `ncnn is shared and goes only when neither ocr nor yolo is ticked`() {
        assertTrue(plan("hid").removeNcnnLibrary)
        assertTrue(plan().removeNcnnLibrary)
        assertFalse(plan("ocr").removeNcnnLibrary)
        assertFalse(plan("yolo").removeNcnnLibrary)
    }

    @Test
    fun `ocr models go whenever ocr is unticked, yolo-only included`() {
        assertTrue(plan("yolo").removeOcrModelAssets)
        assertTrue(plan("yolo", "hid").removeOcrModelAssets)
        assertFalse(plan("ocr").removeOcrModelAssets)
    }

    @Test
    fun `unticked hid removes bluetooth declarations and hid components`() {
        val plan = plan("ocr", "yolo")
        assertEquals(FeatureTemplatePruning.BLUETOOTH_PERMISSIONS, plan.removePermissions)
        assertEquals(listOf("android.hardware.bluetooth_le"), plan.removeUsesFeatures)
        assertEquals(FeatureTemplatePruning.HID_COMPONENTS, plan.removeComponents)
    }

    @Test
    fun `hid without ble still removes bluetooth but keeps hid components`() {
        val plan = plan("hid", ble = false)
        assertEquals(FeatureTemplatePruning.BLUETOOTH_PERMISSIONS, plan.removePermissions)
        assertEquals(listOf("android.hardware.bluetooth_le"), plan.removeUsesFeatures)
        assertTrue(plan.removeComponents.isEmpty())
    }

    @Test
    fun `project-declared bluetooth permissions are never pruned`() {
        val declared = listOf(
            "android.permission.BLUETOOTH_CONNECT",
            "android.permission.INTERNET",
        )
        val plan = plan(declared = declared)
        assertFalse("android.permission.BLUETOOTH_CONNECT" in plan.removePermissions)
        assertTrue("android.permission.BLUETOOTH_SCAN" in plan.removePermissions)
        // Generic permissions are never in the removal list at all.
        assertFalse(plan.removePermissions.any { it.endsWith("INTERNET") })
    }

    @Test
    fun `full tick prunes nothing and unknown ids are ignored`() {
        val full = plan("ocr", "yolo", "hid")
        assertFalse(full.prunesAnything)
        assertEquals("ocr-yolo-hid", full.templateId)
        assertEquals("hid", plan("hid", "bogus").templateId)
        assertEquals("none", plan().templateId)
    }
}
