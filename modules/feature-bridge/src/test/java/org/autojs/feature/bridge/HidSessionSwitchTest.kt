package org.autojs.feature.bridge

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Channel-conflict regressions (cloud WS + HID WS/USB on one phone):
 * a reconnecting transport keeps its slot (no orphan second session
 * kicking it), and an explicit settings-page switch replaces the
 * live session instead of being swallowed by it.
 */
class HidSessionSwitchTest {

    private class FakeHandle : HidTransportHandle {
        override var isConnected: Boolean = false
        override var isReconnecting: Boolean = false
        override var lastError: String? = null
        var closed = false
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
        override fun clickPoint(x: Int, y: Int) = true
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
        override fun stopAll() = true
    }

    private val created = mutableListOf<FakeHandle>()
    private val bridge = HidBridge(
        FeatureBridgeConfig(
            hidTransportFactory = HidTransportFactory {
                FakeHandle().also { created += it }
            },
        ),
    )

    @After
    fun tearDown() {
        bridge.close()
        created.clear()
    }

    @Test
    fun reconnectingSessionKeepsSlotAndBlocksSecondTransport() {
        assertTrue(bridge.connectWith(HidInitConfig(transport = "network", centerUrl = "ws://h:8765")))
        val first = created.single()
        // Link drops, transport reconnects internally.
        first.isConnected = false
        first.isReconnecting = true
        // Watchdog polling must not clear the slot.
        assertFalse(bridge.isConnected())
        assertEquals(true, bridge.status()["reconnecting"])
        // Same-config connect must not create a second session.
        assertFalse(bridge.connectWith(HidInitConfig(transport = "network", centerUrl = "ws://h:8765")))
        assertEquals(1, created.size)
        assertTrue(bridge.getErrorMsg().orEmpty().startsWith("HID_RECONNECTING"))
        // Internal reconnect lands: same slot reports connected again.
        first.isReconnecting = false
        first.isConnected = true
        assertTrue(bridge.isConnected())
    }

    @Test
    fun settingsSwitchReplacesLiveUsbSessionWithNetwork() {
        assertTrue(bridge.connectWith(HidInitConfig(transport = "usb")))
        val usb = created.single()
        // Script init still conflicts...
        assertFalse(bridge.connectWith(HidInitConfig(transport = "network", centerUrl = "ws://h:8765")))
        assertEquals(1, created.size)
        // ...but the settings page switch replaces it.
        assertTrue(
            bridge.connectWith(
                HidInitConfig(transport = "network", centerUrl = "ws://h:8765"),
                replaceExisting = true,
            ),
        )
        assertTrue(usb.closed)
        assertEquals(2, created.size)
        assertEquals("network", bridge.status()["transport"])
        assertTrue(bridge.isConnected())
    }
}
