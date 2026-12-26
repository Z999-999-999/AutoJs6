package org.autojs.feature.bridge

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Per-transport session regressions: usb / network / ble each own an
 * independent session and coexist (the USB APP channel must not block
 * WS), only a connect on the SAME transport conflicts/replaces, a
 * reconnecting transport keeps its own slot without blocking other
 * channels, and closing one channel leaves the others running with
 * active falling back to a remaining connected channel.
 */
class HidSessionSwitchTest {

    private class FakeHandle(val transport: String) : HidTransportHandle {
        override var isConnected: Boolean = false
        override var isReconnecting: Boolean = false
        override var lastError: String? = null
        var closed = false
        var clicks = 0
        var stopAllCount = 0
        var offset: Pair<Int, Int>? = null
        override fun connect(config: HidInitConfig): Boolean {
            isConnected = true
            return true
        }
        override fun close(): Boolean {
            closed = true
            isConnected = false
            isReconnecting = false
            return true
        }
        override fun setOffset(offsetX: Int, offsetY: Int): Boolean {
            offset = offsetX to offsetY
            return true
        }
        override fun clickPoint(x: Int, y: Int): Boolean {
            clicks++
            return true
        }
        override fun doubleClickPoint(x: Int, y: Int) = true
        override fun press(x: Int, y: Int, delayMs: Long) = true
        override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = true
        override fun multiTouch(points: List<HidTouchPointInput>, timeoutMs: Long) = true
        override fun touchDown(x: Int, y: Int) = true
        override fun touchMove(x: Int, y: Int) = true
        override fun touchUp(x: Int, y: Int) = true
        override fun home() = true
        override fun back() = true
        override fun recents() = true
        override fun openNotification() = true
        override fun keyPress(modifier: String, keyCode: Int) = true
        override fun keyPressChar(modifier: String, char: String) = true
        override fun stopAll(): Boolean {
            stopAllCount++
            return true
        }
    }

    private val created = mutableListOf<FakeHandle>()
    private val bridge = HidBridge(
        FeatureBridgeConfig(
            hidTransportFactory = HidTransportFactory { transport ->
                FakeHandle(transport).also { created += it }
            },
        ),
    )
    private val ble = BleBridge(bridge)

    private fun handle(transport: String): FakeHandle = created.last { it.transport == transport }

    @Suppress("UNCHECKED_CAST")
    private fun channel(transport: String): Map<String, Any?> =
        (bridge.status()["channels"] as Map<String, Map<String, Any?>>).getValue(transport)

    @After
    fun tearDown() {
        // Sessions are process-wide: close every channel, not just active.
        bridge.setOffset(0, 0)
        bridge.close("usb")
        bridge.close("network")
        bridge.close("ble")
        bridge.setHidCenter("")
        created.clear()
    }

    @Test
    fun usbAndNetworkCoexistAndClosingNetworkLeavesUsb() {
        assertTrue(bridge.connectWith(HidInitConfig(transport = "usb"), owner = "app"))
        val usb = handle("usb")
        // USB APP channel connected must not block WS.
        assertTrue(
            bridge.connectWith(
                HidInitConfig(transport = "network", centerUrl = "ws://h:8765"),
                owner = "script",
            ),
        )
        val network = handle("network")
        assertFalse(usb.closed)
        assertTrue(bridge.isConnected("usb"))
        assertTrue(bridge.isConnected("network"))
        assertFalse(bridge.isConnected("ble"))
        assertTrue(bridge.isConnected())
        assertTrue(bridge.isAnyConnected())
        val status = bridge.status()
        assertEquals(true, status["connected"])
        // Active = last successful init.
        assertEquals("network", status["transport"])
        assertEquals(listOf("usb", "network"), status["connectedTransports"])
        assertEquals(true, channel("usb")["connected"])
        assertEquals("app", channel("usb")["owner"])
        assertEquals(true, channel("network")["connected"])
        assertEquals("ws://h:8765", channel("network")["peer"])
        assertEquals(false, channel("ble")["connected"])
        // Plain actions go to active (network); *ByUsb always targets usb.
        assertTrue(bridge.clickPoint(1, 2))
        assertEquals(1, network.clicks)
        assertEquals(0, usb.clicks)
        assertTrue(bridge.clickPointByUsb(1, 2))
        assertEquals(1, usb.clicks)
        // Closing WS leaves USB running and active falls back to usb.
        assertTrue(bridge.close("network"))
        assertTrue(network.closed)
        assertFalse(usb.closed)
        assertTrue(bridge.isConnected("usb"))
        assertFalse(bridge.isConnected("network"))
        assertTrue(bridge.isConnected())
        assertEquals("usb", bridge.status()["transport"])
        assertEquals(listOf("usb"), bridge.status()["connectedTransports"])
        assertTrue(bridge.clickPoint(3, 4))
        assertEquals(2, usb.clicks)
        // close() closes the active channel only.
        assertTrue(bridge.close())
        assertTrue(usb.closed)
        assertFalse(bridge.isAnyConnected())
    }

    @Test
    fun reconnectingNetworkKeepsSlotAndDoesNotBlockUsb() {
        assertTrue(bridge.connectWith(HidInitConfig(transport = "network", centerUrl = "ws://h:8765")))
        val network = handle("network")
        // Link drops, transport reconnects internally.
        network.isConnected = false
        network.isReconnecting = true
        // Watchdog polling must not clear the network slot.
        assertFalse(bridge.isConnected("network"))
        assertEquals(true, channel("network")["reconnecting"])
        // Same-config connect must not create a second network session.
        assertFalse(bridge.connectWith(HidInitConfig(transport = "network", centerUrl = "ws://h:8765")))
        assertEquals(1, created.size)
        assertTrue(bridge.getErrorMsg().orEmpty().startsWith("HID_RECONNECTING"))
        // ...but USB connects fine while network is reconnecting.
        assertTrue(bridge.connectWith(HidInitConfig(transport = "usb")))
        assertEquals(2, created.size)
        assertTrue(bridge.isConnected("usb"))
        assertEquals(true, bridge.status()["reconnecting"])
        assertEquals("usb", bridge.status()["transport"])
        // Internal reconnect lands: same network slot reports connected.
        network.isReconnecting = false
        network.isConnected = true
        assertTrue(bridge.isConnected("network"))
        assertEquals(listOf("usb", "network"), bridge.status()["connectedTransports"])
    }

    @Test
    fun settingsReplaceSameTransportOnly() {
        assertTrue(bridge.connectWith(HidInitConfig(transport = "usb"), owner = "app"))
        assertTrue(bridge.connectWith(HidInitConfig(transport = "network", centerUrl = "ws://h:8765")))
        val usb = handle("usb")
        val oldNetwork = handle("network")
        // Script init with a different endpoint on the same transport
        // still conflicts and touches nothing.
        assertFalse(bridge.connectWith(HidInitConfig(transport = "network", centerUrl = "ws://other:8765")))
        assertEquals(2, created.size)
        assertTrue(bridge.getErrorMsg().orEmpty().startsWith("HID_ALREADY_CONNECTED"))
        assertFalse(oldNetwork.closed)
        // Settings-page replace swaps only the network session.
        assertTrue(
            bridge.connectWith(
                HidInitConfig(transport = "network", centerUrl = "ws://other:8765"),
                replaceExisting = true,
                owner = "app",
            ),
        )
        assertTrue(oldNetwork.closed)
        assertFalse(usb.closed)
        assertEquals(3, created.size)
        assertTrue(bridge.isConnected("usb"))
        assertTrue(bridge.isConnected("network"))
        assertEquals("network", bridge.status()["transport"])
        assertEquals("ws://other:8765", channel("network")["peer"])
        assertEquals("app", channel("network")["owner"])
        assertEquals("app", channel("usb")["owner"])
    }

    @Test
    fun bleIsIndependentChannel() {
        assertTrue(bridge.connectWith(HidInitConfig(transport = "usb")))
        assertTrue(bridge.connectWith(HidInitConfig(transport = "network", centerUrl = "ws://h:8765")))
        val usb = handle("usb")
        val network = handle("network")
        // bleEvent actions must not fall through to usb/network.
        assertFalse(ble.isConnected())
        assertFalse(ble.clickPoint(1, 2))
        assertEquals(0, usb.clicks)
        assertEquals(0, network.clicks)
        // Connecting BLE leaves usb/network running; active becomes ble.
        // (connectWith directly: ble.startConnect also goes through
        // FeatureRegistry.require, which unit tests do not register.)
        assertTrue(
            bridge.connectWith(
                HidInitConfig(transport = "ble", deviceName = "hid-box"),
                owner = "script",
            ),
        )
        val bleHandle = handle("ble")
        assertTrue(ble.isConnected())
        assertTrue(bridge.isConnected("usb"))
        assertTrue(bridge.isConnected("network"))
        assertEquals("ble", bridge.status()["transport"])
        assertEquals(listOf("ble", "usb", "network"), bridge.status()["connectedTransports"])
        assertTrue(ble.clickPoint(1, 2))
        assertEquals(1, bleHandle.clicks)
        // Closing usb does not disturb ble/network.
        assertTrue(bridge.close("usb"))
        assertTrue(ble.isConnected())
        assertTrue(bridge.isConnected("network"))
        // bleEvent close targets ble only; network survives, active
        // falls back to network.
        assertTrue(ble.close())
        assertTrue(bleHandle.closed)
        assertFalse(network.closed)
        assertFalse(ble.isConnected())
        assertTrue(bridge.isConnected("network"))
        assertEquals("network", bridge.status()["transport"])
    }

    @Test
    fun scriptStopStopsAllAndClosesScriptOwnedOnly() {
        assertTrue(bridge.connectWith(HidInitConfig(transport = "usb"), owner = "app"))
        assertTrue(
            bridge.connectWith(
                HidInitConfig(transport = "network", centerUrl = "ws://h:8765"),
                owner = "script",
            ),
        )
        val usb = handle("usb")
        val network = handle("network")
        bridge.releaseForScriptStop()
        // stopAll on every channel, close only the script-owned one.
        assertEquals(1, usb.stopAllCount)
        assertEquals(1, network.stopAllCount)
        assertTrue(network.closed)
        assertFalse(usb.closed)
        assertTrue(bridge.isConnected("usb"))
        assertFalse(bridge.isConnected("network"))
        assertEquals("usb", bridge.status()["transport"])
    }

    @Test
    fun setOffsetAppliesToAllConnectedChannels() {
        assertTrue(bridge.connectWith(HidInitConfig(transport = "usb")))
        assertTrue(bridge.connectWith(HidInitConfig(transport = "network", centerUrl = "ws://h:8765")))
        assertTrue(bridge.setOffset(3, -4))
        assertEquals(3 to -4, handle("usb").offset)
        assertEquals(3 to -4, handle("network").offset)
    }

    @Test
    fun deadNetworkCleanupLeavesUsbAndFallsBack() {
        assertTrue(bridge.connectWith(HidInitConfig(transport = "usb")))
        assertTrue(bridge.connectWith(HidInitConfig(transport = "network", centerUrl = "ws://h:8765")))
        val usb = handle("usb")
        val network = handle("network")
        // WS drops without internal reconnect.
        network.isConnected = false
        assertFalse(bridge.isConnected("network"))
        assertTrue(network.closed)
        assertFalse(usb.closed)
        assertTrue(bridge.isConnected("usb"))
        assertEquals("usb", bridge.status()["transport"])
        assertTrue(
            channel("network")["lastDisconnectReason"].toString()
                .startsWith("HID_WS_DISCONNECTED"),
        )
        assertEquals(false, channel("network")["connected"])
        assertEquals(true, channel("usb")["connected"])
    }

    @Test
    fun statusForReportsSingleChannel() {
        assertTrue(bridge.connectWith(HidInitConfig(transport = "usb"), owner = "app"))
        val usb = bridge.statusFor("usb")
        assertEquals(true, usb["connected"])
        assertEquals("app", usb["owner"])
        assertEquals(true, usb["active"])
        val network = bridge.statusFor("network")
        assertEquals(false, network["connected"])
        assertEquals(false, network["active"])
        assertEquals(false, bridge.statusFor("wifi")["connected"])
        assertFalse(bridge.close("wifi"))
        assertFalse(bridge.close("network"))
        assertTrue(bridge.isConnected("usb"))
    }
}
