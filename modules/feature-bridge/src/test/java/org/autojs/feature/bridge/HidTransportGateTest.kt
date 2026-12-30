package org.autojs.feature.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Transport-level packaging gate: a template built with e.g.
 * -Pfeature.hid.transports=usb,network must refuse transport="ble" with
 * HID_TRANSPORT_NOT_INCLUDED (its Bluetooth permissions were trimmed from
 * the manifest), and features.hidTransports() must report the packaged
 * set. The factory here never connects: the gate fires before creation.
 */
class HidTransportGateTest {

    private fun bridgeWith(transports: Set<String>): HidBridge =
        HidBridge(
            FeatureBridgeConfig(
                hidTransportFactory = HidTransportFactory { null },
                hidTransports = transports,
            ),
        )

    @Test
    fun unpackagedTransportIsRejectedWithReadableError() {
        val bridge = bridgeWith(setOf("usb", "network"))
        assertFalse(bridge.connectWith(HidInitConfig(transport = "ble")))
        val error = bridge.getErrorMsg().orEmpty()
        assertTrue(error, error.startsWith("HID_TRANSPORT_NOT_INCLUDED"))
        assertTrue(error, "ble" in error)
    }

    @Test
    fun packagedTransportPassesTheGate() {
        // Factory returns null, so a packaged transport reaches the
        // not-implemented/unknown branch instead of the packaging gate.
        val bridge = bridgeWith(setOf("usb", "network"))
        assertFalse(bridge.connectWith(HidInitConfig(transport = "usb")))
        assertTrue(bridge.getErrorMsg().orEmpty().startsWith("HID_USB_NOT_IMPLEMENTED"))
    }

    @Test
    fun unknownTransportKeepsInvalidTransportError() {
        val bridge = bridgeWith(setOf("network"))
        assertFalse(bridge.connectWith(HidInitConfig(transport = "serial")))
        assertTrue(bridge.getErrorMsg().orEmpty().startsWith("HID_INVALID_TRANSPORT"))
    }

    @Test
    fun hidTransportsReportsPackagedSetInCanonicalOrder() {
        val features = FeaturesBridge(
            FeatureBridgeConfig(
                hidTransportFactory = HidTransportFactory { null },
                hidTransports = setOf("network", "ble"),
            ),
        )
        assertEquals(listOf("ble", "network"), features.hidTransports())
    }

    @Test
    fun hidTransportsEmptyWhenHidNotPackaged() {
        assertEquals(emptyList<String>(), FeaturesBridge().hidTransports())
    }
}
