package org.autojs.feature.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.Collections

/**
 * USB direct transport over a fake in-memory channel with a fake host
 * thread speaking the same NDJSON protocol as hid-host/usb_channel.py.
 * No phone, no AOA activation: the real accessory stream is only opened
 * by UsbAccessoryChannelOpener on a device.
 */
class UsbHidTransportTest {

    /** One end of a pipe pair; the fake host owns the other end. */
    private class FakeChannel : HidByteChannel {
        val toHost = PipedOutputStream()
        val fromHost = PipedInputStream(64 * 1024)
        val hostInput: InputStream = PipedInputStream(toHost, 64 * 1024)
        val hostOutput: OutputStream = PipedOutputStream(fromHost)

        override val input: InputStream get() = fromHost
        override val output: OutputStream get() = toHost

        override fun close() {
            runCatching { toHost.close() }
            runCatching { fromHost.close() }
        }
    }

    /**
     * Fake hid-host: reads NDJSON commands, records them, ACKs each id.
     * [rejectCmd] answers ok=false; [silent] never ACKs (timeout path);
     * [splitAcks] writes ACKs byte-by-byte (bulk chunking must not matter).
     */
    private class FakeHost(
        private val channel: FakeChannel,
        private val rejectCmd: String? = null,
        private val silent: Boolean = false,
        private val splitAcks: Boolean = false,
    ) {
        val commands: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var stopped = false

        fun start(): Thread {
            val thread = Thread({
                val decoder = HidNdjson.Decoder()
                val chunk = ByteArray(1024)
                try {
                    while (!stopped) {
                        val read = channel.hostInput.read(chunk)
                        if (read < 0) break
                        for (line in decoder.feed(chunk, read)) {
                            commands.add(line)
                            if (silent) continue
                            val id = Regex("\"id\":(\\d+)").find(line)?.groupValues?.get(1)
                                ?: continue
                            val cmd = Regex("\"cmd\":\"(\\w+)\"").find(line)?.groupValues?.get(1)
                            val ack = if (cmd == rejectCmd) {
                                "{\"id\":$id,\"ok\":false,\"error\":\"boom\"}"
                            } else {
                                "{\"id\":$id,\"ok\":true}"
                            }
                            val bytes = HidNdjson.encode(ack)
                            if (splitAcks) {
                                for (b in bytes) {
                                    channel.hostOutput.write(b.toInt())
                                    channel.hostOutput.flush()
                                }
                            } else {
                                channel.hostOutput.write(bytes)
                                channel.hostOutput.flush()
                            }
                        }
                    }
                } catch (_: IOException) {
                    // pipe closed by the transport under test
                }
            }, "fake-hid-host")
            thread.isDaemon = true
            thread.start()
            return thread
        }
    }

    private fun connectedTransport(
        channel: FakeChannel,
        ackTimeoutMs: Long = 2_000,
    ): UsbHidTransport {
        val transport = UsbHidTransport(
            opener = { channel },
            options = UsbHidOptions(
                screenWidth = 1080,
                screenHeight = 2400,
                ackTimeoutMs = ackTimeoutMs,
            ),
        )
        assertTrue(transport.connect(HidConfig(transport = HidTransportType.USB)))
        assertTrue(transport.isConnected)
        return transport
    }

    @Test
    fun helloCarriesScreenSizeAndCommandsShareNetworkProtocol() {
        val channel = FakeChannel()
        val host = FakeHost(channel)
        host.start()
        val transport = connectedTransport(channel)

        assertTrue(transport.clickPoint(500, 800))
        assertTrue(transport.swipe(100, 100, 100, 900, 300))
        assertTrue(transport.home())
        assertTrue(transport.stopAll())
        assertTrue(transport.close())
        assertFalse(transport.isConnected)

        val lines = synchronized(host.commands) { host.commands.toList() }
        assertTrue(lines[0].contains("\"cmd\":\"hello\""))
        assertTrue(lines[0].contains("\"screenWidth\":1080"))
        assertTrue(lines[0].contains("\"screenHeight\":2400"))
        assertTrue(lines.any { it.contains("\"cmd\":\"click\"") && it.contains("\"x\":500") })
        assertTrue(lines.any { it.contains("\"cmd\":\"swipe\"") })
        assertTrue(lines.any { it.contains("\"cmd\":\"key\"") && it.contains("\"key\":\"home\"") })
        assertTrue(lines.last().contains("\"cmd\":\"stopAll\""))
        // ids are unique and increasing, like the network transport
        val ids = lines.map { Regex("\"id\":(\\d+)").find(it)!!.groupValues[1].toLong() }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.toSet().size, ids.size)
    }

    @Test
    fun splitAckBytesStillMatchPendingCommand() {
        val channel = FakeChannel()
        FakeHost(channel, splitAcks = true).start()
        val transport = connectedTransport(channel)
        assertTrue(transport.clickPoint(1, 2))
        assertTrue(transport.close())
    }

    @Test
    fun hostRejectionSurfacesAsServerError() {
        val channel = FakeChannel()
        FakeHost(channel, rejectCmd = "click").start()
        val transport = connectedTransport(channel)
        assertFalse(transport.clickPoint(1, 2))
        assertEquals("HID_SERVER_ERROR", transport.lastErrorCode)
        assertTrue(transport.lastError!!.contains("boom"))
        assertTrue(transport.close())
    }

    @Test
    fun silentHostFailsHelloInsteadOfHanging() {
        val channel = FakeChannel()
        FakeHost(channel, silent = true).start()
        val transport = UsbHidTransport(
            opener = { channel },
            options = UsbHidOptions(screenWidth = 1080, screenHeight = 2400, ackTimeoutMs = 300),
        )
        assertFalse(transport.connect(HidConfig(transport = HidTransportType.USB)))
        assertFalse(transport.isConnected)
        assertEquals("HID_USB_HELLO_FAILED", transport.lastErrorCode)
    }

    @Test
    fun missingAccessoryFailsWithReadableCode() {
        val transport = UsbHidTransport(
            opener = {
                throw HidChannelException("HID_USB_NOT_FOUND", "no USB accessory attached")
            },
        )
        assertFalse(transport.connect(HidConfig(transport = HidTransportType.USB)))
        assertEquals("HID_USB_NOT_FOUND", transport.lastErrorCode)
    }

    @Test
    fun wrongTransportAndDisconnectedCommandsFail() {
        val channel = FakeChannel()
        FakeHost(channel).start()
        val transport = UsbHidTransport(opener = { channel })
        assertFalse(transport.connect(HidConfig(transport = HidTransportType.NETWORK)))
        assertEquals("HID_INVALID_TRANSPORT", transport.lastErrorCode)
        assertFalse(transport.clickPoint(1, 2))
        assertEquals("HID_NOT_CONNECTED", transport.lastErrorCode)
    }

    @Test
    fun ndjsonDecoderHandlesSplitCoalescedAndCrlf() {
        val decoder = HidNdjson.Decoder()
        assertTrue(decoder.feed("{\"id\":1".toByteArray()).isEmpty())
        assertEquals(
            listOf("{\"id\":1,\"ok\":true}", "{\"id\":2,\"ok\":true}"),
            decoder.feed(",\"ok\":true}\r\n{\"id\":2,\"ok\":true}\n\n".toByteArray()),
        )
    }

    @Test
    fun ndjsonDecoderRejectsUnboundedLine() {
        val decoder = HidNdjson.Decoder(maxLineBytes = 8)
        try {
            decoder.feed("123456789".toByteArray())
            fail("expected IOException for overlong line")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    fun accessoryIdentityMatchesHostDefaults() {
        // hid-host/aoa_hid.py ACCESSORY_MANUFACTURER / ACCESSORY_MODEL;
        // if either side changes, the phone will not offer the stream.
        assertEquals("hid-host", UsbHidTransport.ACCESSORY_MANUFACTURER)
        assertEquals("aoa-hid", UsbHidTransport.ACCESSORY_MODEL)
    }
}
