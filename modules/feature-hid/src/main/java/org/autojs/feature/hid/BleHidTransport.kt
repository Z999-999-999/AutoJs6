package org.autojs.feature.hid

import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * BLE transport: the phone script talks to a BLE HID box / host over a
 * GATT "serial" service, instead of over WebSocket or the AOA cable.
 *
 * Route choice (2026-12-21, biao asked for Bluetooth HID): the phone is
 * the GATT *client*. The peer is either an ESP32-S3-style HID box (BLE
 * in, USB HID out into the same phone) or the Ubuntu hid-host running
 * `cli.py serve-ble` (BLE in, AOA HID out). The phone-as-BLE-HID-device
 * route (BluetoothHidDevice) was rejected: a HID peripheral injects into
 * its *host*, so it cannot inject into the phone running the script.
 *
 * The wire protocol is exactly the network/USB one ([HidJson] commands
 * with id/ACK), framed as NDJSON and chunked to the GATT write size:
 * GATT writes/notifications are packets, not a stream, so one JSON line
 * is split across packets and reassembled by the same [HidNdjson.Decoder]
 * the USB transport uses. A command therefore behaves identically on
 * ble/usb/network; only the transport value in hidEvent.init changes.
 *
 * Service: the Nordic UART Service (NUS) UUIDs, because ESP32 BLE-UART
 * firmwares and host GATT servers (hid-host via bless/BlueZ) already
 * speak it: write commands to RX, receive ACK notifications on TX.
 *
 * This class is pure JVM logic over an injected packet channel so it is
 * unit testable without a phone; [BleGattChannelOpener] is the Android
 * glue that scans/connects. Pairing/bonding is a system-dialog flow and
 * still needs real-device verification with the user present.
 */

/** A packet channel to the BLE peer (one GATT write / notification). */
interface BleGattChannel : Closeable {
    /** Largest single write the peer accepts right now (MTU - 3). */
    val maxWriteBytes: Int

    /** Send one packet; false when the GATT stack rejected the write. */
    fun write(packet: ByteArray): Boolean

    fun setListener(listener: Listener?)

    interface Listener {
        fun onNotify(packet: ByteArray)
        fun onDisconnected(reason: String)
    }
}

/** Opens a channel, or throws [HidChannelException] with a stable code. */
fun interface BleGattChannelOpener {
    fun open(deviceName: String, timeoutMs: Long): BleGattChannel
}

data class BleHidOptions(
    val screenWidth: Int = 0,
    val screenHeight: Int = 0,
    /** Surface rotation 0..3, as reported to the peer in hello. */
    val orientation: Int = 0,
    /** Full display geometry for host auto-calibration; wins over width/height. */
    val screenInfo: HidScreenInfo? = null,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
    val deviceId: String = "",
    val hardwareId: String = "",
    /** Per-command ACK wait; long gestures extend it by their duration. */
    val ackTimeoutMs: Long = 5_000,
    val autoReconnect: Boolean = false,
)

object BleHidProtocol {
    /** Nordic UART Service: the de-facto BLE serial service. */
    const val SERVICE_UUID = "6e400001-b5a3-f393-e0a9-e50e24dcca9e"

    /** Phone -> peer, write (with or without response). */
    const val RX_UUID = "6e400002-b5a3-f393-e0a9-e50e24dcca9e"

    /** Peer -> phone, notify. */
    const val TX_UUID = "6e400003-b5a3-f393-e0a9-e50e24dcca9e"

    /** Advertised name hid-host serve-ble / a HID box should use. */
    const val DEFAULT_DEVICE_NAME = "autojs-hid-ble"

    /** Split [bytes] into GATT-sized packets (at least the 20-byte floor). */
    fun chunk(bytes: ByteArray, maxPacketBytes: Int): List<ByteArray> {
        val size = maxPacketBytes.coerceIn(20, 512)
        if (bytes.isEmpty()) return listOf(ByteArray(0))
        val packets = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + size, bytes.size)
            packets.add(bytes.copyOfRange(offset, end))
            offset = end
        }
        return packets
    }
}

class BleHidTransport(
    private val opener: BleGattChannelOpener,
    private val options: BleHidOptions = BleHidOptions(),
) : HidTransport {

    override val type: HidTransportType = HidTransportType.BLE

    @Volatile
    override var isConnected: Boolean = false
        private set

    @Volatile
    override var lastError: String? = null
        private set

    /** Machine-readable prefix of [lastError], e.g. HID_BLE_NOT_FOUND. */
    val lastErrorCode: String? get() = lastError?.substringBefore(':', "")?.ifEmpty { null }

    @Volatile private var offsetX: Int = options.offsetX
    @Volatile private var offsetY: Int = options.offsetY
    @Volatile private var screenInfo: HidScreenInfo =
        options.screenInfo?.takeIf { it.isValid }
            ?: HidScreenInfo(options.screenWidth, options.screenHeight, rotation = options.orientation)

    private val nextId = AtomicLong(1)
    private val pending = ConcurrentHashMap<Long, PendingAck>()
    private val writeLock = Any()
    private val closedByUser = AtomicBoolean(false)
    private val decoder = HidNdjson.Decoder()

    @Volatile private var channel: BleGattChannel? = null

    private class PendingAck {
        val latch = CountDownLatch(1)
        @Volatile var response: HidJson.HidResponse? = null
    }

    // ---- lifecycle ---------------------------------------------------------

    override fun connect(config: HidConfig): Boolean {
        if (isConnected) return true
        if (config.transport != HidTransportType.BLE) {
            return fail("HID_INVALID_TRANSPORT", "BleHidTransport requires transport=ble")
        }
        closedByUser.set(false)
        val opened = try {
            opener.open(
                config.deviceName.ifBlank { BleHidProtocol.DEFAULT_DEVICE_NAME },
                config.timeoutMs.coerceAtLeast(1_000),
            )
        } catch (e: HidChannelException) {
            return fail(e.code, e.message ?: e.code)
        } catch (e: Exception) {
            return fail("HID_BLE_OPEN_FAILED", e.message ?: e.javaClass.simpleName)
        }
        channel = opened
        opened.setListener(object : BleGattChannel.Listener {
            override fun onNotify(packet: ByteArray) = onPacket(packet)
            override fun onDisconnected(reason: String) {
                if (!closedByUser.get()) {
                    onChannelLost("HID_CONNECTION_LOST", "BLE peer disconnected: $reason")
                }
            }
        })
        isConnected = true
        // hello is a hard requirement, same as usb/network: it proves the
        // peer speaks this protocol (not just any NUS device) and gives
        // it the screen size needed for pixel -> Digitizer conversion.
        val helloOk = sendCommand({ id ->
            HidJson.hello(id, screenInfo, options.deviceId, offsetX, offsetY, options.hardwareId)
        })
        if (!helloOk) {
            val helloError = lastError
            teardown()
            lastError = helloError?.let {
                if (it.startsWith("HID_ACK_TIMEOUT")) {
                    "HID_BLE_HELLO_FAILED: BLE peer connected but did not ACK " +
                        "hello; is it running the HID firmware / hid-host " +
                        "serve-ble? ($it)"
                } else {
                    it
                }
            }
            return false
        }
        lastError = null
        return true
    }

    override fun close(): Boolean {
        closedByUser.set(true)
        if (isConnected) {
            // Best effort: release touch/keys before dropping the link.
            runCatching { sendCommand({ id -> HidJson.stopAll(id) }, ackTimeoutMs = 800) }
        }
        teardown()
        lastError = null
        return true
    }

    /** Report a new screen size / rotation; call on configuration change. */
    fun updateScreenSize(width: Int, height: Int, orientation: Int = screenInfo.rotation): Boolean =
        updateScreenInfo(screenInfo.copy(width = width, height = height, rotation = orientation))

    /** Report new display geometry / rotation; call on configuration change. */
    fun updateScreenInfo(info: HidScreenInfo): Boolean {
        screenInfo = info
        if (!isConnected) return true // sent in the next hello
        return sendCommand({ id -> HidJson.screen(id, info) })
    }

    override fun setOffset(offsetX: Int, offsetY: Int): Boolean {
        this.offsetX = offsetX
        this.offsetY = offsetY
        if (!isConnected) return true // carried in the next hello
        return sendCommand({ id -> HidJson.setOffset(id, offsetX, offsetY) })
    }

    // ---- HidTransport commands (same mapping as Usb/Network) ---------------

    override fun clickPoint(x: Int, y: Int): Boolean =
        sendCommand({ id -> HidJson.click(id, x, y) })

    override fun doubleClickPoint(x: Int, y: Int): Boolean =
        sendCommand({ id -> HidJson.doubleClick(id, x, y) })

    override fun press(x: Int, y: Int, delayMs: Long): Boolean =
        sendCommand({ id -> HidJson.press(id, x, y, delayMs) }, extraWaitMs = delayMs)

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        sendCommand({ id -> HidJson.swipe(id, x1, y1, x2, y2, durationMs) }, extraWaitMs = durationMs)

    override fun multiTouch(points: List<HidTouchPoint>, timeoutMs: Long): Boolean {
        if (points.isEmpty()) return fail("HID_INVALID_ARGUMENT", "multiTouch points is empty")
        val gestureMs = points.sumOf { it.delayMs }.coerceAtLeast(timeoutMs)
        return sendCommand({ id -> HidJson.multiTouch(id, points, timeoutMs) }, extraWaitMs = gestureMs)
    }

    override fun touchDown(x: Int, y: Int): Boolean =
        sendCommand({ id -> HidJson.touchDown(id, x, y) })

    override fun touchMove(x: Int, y: Int): Boolean =
        sendCommand({ id -> HidJson.touchMove(id, x, y) })

    override fun touchUp(x: Int, y: Int): Boolean =
        sendCommand({ id -> HidJson.touchUp(id, x, y) })

    override fun home(): Boolean = sendCommand({ id -> HidJson.keyNamed(id, "home") })
    override fun back(): Boolean = sendCommand({ id -> HidJson.keyNamed(id, "back") })
    override fun recents(): Boolean = sendCommand({ id -> HidJson.keyNamed(id, "recents") })
    override fun openNotification(): Boolean =
        sendCommand({ id -> HidJson.keyNamed(id, "notification") })

    override fun keyPress(modifier: String, keyCode: Int): Boolean =
        sendCommand({ id -> HidJson.keyCode(id, modifier, keyCode) })

    override fun keyPressChar(modifier: String, char: String): Boolean {
        if (char.isEmpty()) return fail("HID_INVALID_ARGUMENT", "keyPressChar char is empty")
        return sendCommand({ id -> HidJson.keyChar(id, modifier, char) })
    }

    override fun stopAll(): Boolean =
        sendCommand({ id -> HidJson.stopAll(id) }, ackTimeoutMs = 2_000)

    // ---- command / ACK -------------------------------------------------------

    private fun sendCommand(
        build: (Long) -> String,
        ackTimeoutMs: Long = options.ackTimeoutMs,
        extraWaitMs: Long = 0,
    ): Boolean {
        val current = channel
        if (!isConnected || current == null) {
            return fail(
                "HID_NOT_CONNECTED",
                "BLE HID peer is not connected; call " +
                    "hidEvent.init({transport:\"ble\", deviceName:\"...\"}) first",
            )
        }
        val id = nextId.getAndIncrement()
        val ack = PendingAck()
        pending[id] = ack
        try {
            val bytes = HidNdjson.encode(build(id))
            synchronized(writeLock) {
                for (packet in BleHidProtocol.chunk(bytes, current.maxWriteBytes)) {
                    if (!current.write(packet)) {
                        throw java.io.IOException("GATT write rejected by the stack")
                    }
                }
            }
        } catch (e: Exception) {
            pending.remove(id)
            onChannelLost("HID_BLE_SEND_FAILED", e.message ?: "send failed")
            return fail("HID_BLE_SEND_FAILED", e.message ?: "send failed")
        }
        val waitMs = (ackTimeoutMs + extraWaitMs).coerceAtLeast(100)
        val answered = try {
            ack.latch.await(waitMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        pending.remove(id)
        if (!answered) {
            // The peer may still execute it; caller should stopAll if unsure.
            return fail("HID_ACK_TIMEOUT", "no ACK for command id=$id within ${waitMs}ms")
        }
        val response = ack.response
            ?: return fail("HID_CONNECTION_LOST", "BLE link closed while waiting for ACK id=$id")
        if (!response.ok) {
            return fail("HID_SERVER_ERROR", response.error ?: "peer rejected command id=$id")
        }
        lastError = null
        return true
    }

    private fun onPacket(packet: ByteArray) {
        val lines = try {
            decoder.feed(packet, packet.size)
        } catch (e: Exception) {
            onChannelLost("HID_CONNECTION_LOST", "BLE protocol error: ${e.message}")
            return
        }
        for (line in lines) {
            val response = HidJson.parseResponse(line) ?: continue // ignore noise
            val id = response.id ?: continue
            val ack = pending[id] ?: continue // late ACK after timeout
            ack.response = response
            ack.latch.countDown()
        }
    }

    private fun onChannelLost(code: String, message: String) {
        if (!isConnected && channel == null) return
        teardown()
        if (!closedByUser.get()) lastError = "$code: $message"
    }

    private fun teardown() {
        isConnected = false
        val current = channel
        channel = null
        // Fail every pending ACK so no script thread hangs on a dead link.
        for ((id, ack) in pending) {
            pending.remove(id)
            ack.latch.countDown()
        }
        runCatching { current?.setListener(null) }
        runCatching { current?.close() }
    }

    private fun fail(code: String, message: String): Boolean {
        lastError = "$code: $message"
        return false
    }
}
