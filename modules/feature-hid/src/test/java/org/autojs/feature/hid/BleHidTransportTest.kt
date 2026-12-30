package org.autojs.feature.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * BLE transport over a fake GATT packet channel with a fake peer speaking
 * the same NDJSON protocol as hid-host/ble_channel.py. No phone, no
 * pairing: the real GATT link is only opened by BleGattChannelOpener on
 * a device, and pairing verification waits for the user to be present.
 */
class BleHidTransportTest {

    /** Fake peer: reassembles NDJSON from write packets, ACKs by notify. */
    private class FakeChannel(
        override val maxWriteBytes: Int = 20,
        private val rejectCmd: String? = null,
        private val silent: Boolean = false,
    ) : BleGattChannel {
        val commands: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val packets: MutableList<Int> = Collections.synchronizedList(mutableListOf())
        @Volatile var closed = false
        private var listener: BleGattChannel.Listener? = null
        private val decoder = HidNdjson.Decoder()

        override fun setListener(listener: BleGattChannel.Listener?) {
            this.listener = listener
        }

        override fun write(packet: ByteArray): Boolean {
            if (closed) return false
            packets.add(packet.size)
            for (line in decoder.feed(packet, packet.size)) {
                commands.add(line)
                if (silent) continue
                val id = Regex("\"id\":(\\d+)").find(line)?.groupValues?.get(1) ?: continue
                val cmd = Regex("\"cmd\":\"(\\w+)\"").find(line)?.groupValues?.get(1)
                val ack = if (cmd == rejectCmd) {
                    "{\"id\":$id,\"ok\":false,\"error\":\"boom\"}"
                } else {
                    "{\"id\":$id,\"ok\":true}"
                }
                // ACKs arrive chunked too, like real notifications.
                val bytes = HidNdjson.encode(ack)
                for (chunk in BleHidProtocol.chunk(bytes, maxWriteBytes)) {
                    listener?.onNotify(chunk)
                }
            }
            return true
        }

        fun dropLink() {
            listener?.onDisconnected("fake drop")
        }

        override fun close() {
            closed = true
        }
    }

    private fun transport(channel: FakeChannel): BleHidTransport =
        BleHidTransport(
            opener = BleGattChannelOpener { _, _ -> channel },
            options = BleHidOptions(screenWidth = 1080, screenHeight = 2400, ackTimeoutMs = 1_000),
        )

    private fun bleConfig() = HidConfig(
        transport = HidTransportType.BLE,
        deviceName = "autojs-hid-ble",
        timeoutMs = 5_000,
    )

    @Test
    fun `chunk respects the 20 byte floor and reassembles`() {
        val bytes = ByteArray(45) { it.toByte() }
        val packets = BleHidProtocol.chunk(bytes, 20)
        assertEquals(listOf(20, 20, 5), packets.map { it.size })
        assertEquals(listOf(20, 20, 5), BleHidProtocol.chunk(bytes, 1).map { it.size })
        val joined = packets.fold(ByteArray(0)) { acc, packet -> acc + packet }
        assertTrue(bytes.contentEquals(joined))
    }

    @Test
    fun `connect sends hello chunked and commands share the hidEvent mapping`() {
        val channel = FakeChannel()
        val ble = transport(channel)
        assertTrue(ble.connect(bleConfig()))
        assertTrue(ble.isConnected)
        assertTrue(channel.commands[0].contains("\"cmd\":\"hello\""))
        assertTrue(channel.packets.all { it <= 20 })

        assertTrue(ble.clickPoint(540, 1200))
        assertTrue(ble.swipe(100, 100, 100, 500, 300))
        assertTrue(ble.home())
        assertTrue(channel.commands.any { it.contains("\"cmd\":\"click\"") })
        assertTrue(channel.commands.any { it.contains("\"cmd\":\"swipe\"") })
        assertTrue(channel.commands.any { it.contains("\"cmd\":\"key\"") })

        assertTrue(ble.close())
        assertFalse(ble.isConnected)
        assertTrue(channel.commands.any { it.contains("\"cmd\":\"stopAll\"") })
        assertTrue(channel.closed)
    }

    @Test
    fun `rejected command surfaces the peer error`() {
        val channel = FakeChannel(rejectCmd = "click")
        val ble = transport(channel)
        assertTrue(ble.connect(bleConfig()))
        assertFalse(ble.clickPoint(1, 2))
        assertTrue(ble.lastError!!.startsWith("HID_SERVER_ERROR"))
        assertTrue(ble.lastError!!.contains("boom"))
    }

    @Test
    fun `silent peer fails hello with a readable code`() {
        val channel = FakeChannel(silent = true)
        val ble = BleHidTransport(
            opener = BleGattChannelOpener { _, _ -> channel },
            options = BleHidOptions(ackTimeoutMs = 200),
        )
        assertFalse(ble.connect(bleConfig()))
        assertFalse(ble.isConnected)
        assertTrue(ble.lastError!!.startsWith("HID_BLE_HELLO_FAILED"))
        assertTrue(channel.closed)
    }

    @Test
    fun `opener failure keeps its stable code`() {
        val ble = BleHidTransport(
            opener = BleGattChannelOpener { _, _ ->
                throw HidChannelException("HID_BLE_NOT_FOUND", "no peer")
            },
        )
        assertFalse(ble.connect(bleConfig()))
        assertEquals("HID_BLE_NOT_FOUND", ble.lastErrorCode)
    }

    @Test
    fun `commands before connect and after link drop fail, never queue`() {
        val channel = FakeChannel()
        val ble = transport(channel)
        assertFalse(ble.clickPoint(1, 2))
        assertTrue(ble.lastError!!.startsWith("HID_NOT_CONNECTED"))

        assertTrue(ble.connect(bleConfig()))
        channel.dropLink()
        assertFalse(ble.isConnected)
        assertFalse(ble.clickPoint(1, 2))
        assertTrue(ble.lastError!!.startsWith("HID_NOT_CONNECTED"))
    }

    @Test
    fun `wrong transport config is rejected`() {
        val ble = transport(FakeChannel())
        assertFalse(ble.connect(HidConfig(transport = HidTransportType.USB)))
        assertTrue(ble.lastError!!.startsWith("HID_INVALID_TRANSPORT"))
    }
}
