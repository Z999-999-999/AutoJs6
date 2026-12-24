package org.autojs.feature.hid

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * USB direct transport: the phone script talks to the Ubuntu HID host over
 * the AOA accessory data channel (the same USB cable that carries the AOA
 * HID reports back into the phone), instead of over WebSocket.
 *
 * The wire protocol is exactly the network one ([HidJson] commands with
 * id/ACK), framed as newline-delimited JSON (NDJSON): one JSON object per
 * line, UTF-8, `\n` terminated. The host side is `hid-host/usb_channel.py`
 * (`cli.py serve-usb`), which feeds the same `CommandExecutor` the
 * WebSocket server uses, so a command behaves identically on both
 * transports.
 *
 * This class is pure JVM logic over an injected byte channel so it is unit
 * testable without a phone; [UsbAccessoryChannel] is the Android glue that
 * opens the real accessory stream. Nothing here switches the phone into
 * accessory mode: that is the host's job (`AoaDevice.start_accessory`),
 * and it must only happen with the user present, because accessory mode
 * can drop ADB (see docs/ocr-yolo-hid/HID-ANDROID-BRIDGE.md).
 *
 * Safety mirrors [NetworkHidTransport]: commands are never queued while
 * disconnected, close() best-effort stopAll first, and a dropped channel
 * fails every pending ACK instead of hanging the script.
 */

/** A bidirectional byte stream to the host (accessory bulk endpoints). */
interface HidByteChannel : Closeable {
    val input: InputStream
    val output: OutputStream
}

/** Opens a channel, or throws [HidChannelException] with a stable code. */
fun interface HidByteChannelOpener {
    fun open(timeoutMs: Long): HidByteChannel
}

class HidChannelException(val code: String, message: String) : IOException(message)

data class UsbHidOptions(
    val screenWidth: Int = 0,
    val screenHeight: Int = 0,
    /** Surface rotation 0..3, as reported to the host in hello. */
    val orientation: Int = 0,
    /** Full display geometry for host auto-calibration; wins over width/height. */
    val screenInfo: HidScreenInfo? = null,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
    val deviceId: String = "",
    val hardwareId: String = "",
    /** Per-command ACK wait; long gestures extend it by their duration. */
    val ackTimeoutMs: Long = 5_000,
)

/**
 * NDJSON framing for the accessory stream. Bulk transfers do not preserve
 * message boundaries, so lines may arrive split across reads or coalesced;
 * [Decoder] reassembles them. A line longer than [MAX_LINE_BYTES] is a
 * protocol error (the peer is not speaking this protocol), never buffered
 * without bound.
 */
object HidNdjson {
    const val MAX_LINE_BYTES = 64 * 1024

    fun encode(json: String): ByteArray {
        require(!json.contains('\n') && !json.contains('\r')) {
            "NDJSON payload must be a single line"
        }
        return (json + "\n").toByteArray(Charsets.UTF_8)
    }

    class Decoder(private val maxLineBytes: Int = MAX_LINE_BYTES) {
        private val buffer = ByteArrayOutputStream()

        /** Feed one read chunk; returns every complete line it finished. */
        fun feed(chunk: ByteArray, length: Int = chunk.size): List<String> {
            val lines = mutableListOf<String>()
            for (i in 0 until length) {
                val b = chunk[i]
                if (b == '\n'.code.toByte()) {
                    val raw = buffer.toByteArray()
                    buffer.reset()
                    val line = String(raw, Charsets.UTF_8).trimEnd('\r')
                    if (line.isNotBlank()) lines.add(line)
                } else {
                    buffer.write(b.toInt())
                    if (buffer.size() > maxLineBytes) {
                        buffer.reset()
                        throw IOException(
                            "NDJSON line exceeds $maxLineBytes bytes without a newline",
                        )
                    }
                }
            }
            return lines
        }
    }
}

class UsbHidTransport(
    private val opener: HidByteChannelOpener,
    private val options: UsbHidOptions = UsbHidOptions(),
) : HidTransport {

    override val type: HidTransportType = HidTransportType.USB

    @Volatile
    override var isConnected: Boolean = false
        private set

    @Volatile
    override var lastError: String? = null
        private set

    /** Machine-readable prefix of [lastError], e.g. HID_USB_NOT_FOUND. */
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

    @Volatile private var channel: HidByteChannel? = null
    @Volatile private var readerThread: Thread? = null

    private class PendingAck {
        val latch = CountDownLatch(1)
        @Volatile var response: HidJson.HidResponse? = null
    }

    // ---- lifecycle ---------------------------------------------------------

    override fun connect(config: HidConfig): Boolean {
        if (isConnected) return true
        if (config.transport != HidTransportType.USB) {
            return fail("HID_INVALID_TRANSPORT", "UsbHidTransport requires transport=usb")
        }
        closedByUser.set(false)
        val opened = try {
            opener.open(config.timeoutMs.coerceAtLeast(1_000))
        } catch (e: HidChannelException) {
            return fail(e.code, e.message ?: e.code)
        } catch (e: Exception) {
            return fail("HID_USB_OPEN_FAILED", e.message ?: e.javaClass.simpleName)
        }
        channel = opened
        isConnected = true
        startReader(opened)
        // hello is a hard requirement, same as the network transport: it
        // proves the peer speaks this protocol and gives the host the
        // screen size it needs for pixel -> Digitizer conversion.
        val helloOk = sendCommand({ id ->
            HidJson.hello(id, screenInfo, options.deviceId, offsetX, offsetY, options.hardwareId)
        })
        if (!helloOk) {
            val helloError = lastError
            teardown()
            lastError = helloError?.let {
                if (it.startsWith("HID_ACK_TIMEOUT")) {
                    "HID_USB_HELLO_FAILED: accessory stream opened but the host " +
                        "did not ACK hello; is hid-host serve-usb running? ($it)"
                } else {
                    it
                }
            }
            return false
        }
        lastError = null
        startHeartbeat()
        return true
    }

    /**
     * Periodic ping so the host can tell a live App channel from a
     * stale bulkConnected flag (phone process killed / cable pulled
     * without a bulk error). The host ACKs ping like any command and
     * refreshes its last-seen timestamp; status rendering treats a
     * channel with no frame for ~60s as disconnected, matching the
     * phone UI instead of showing connected forever.
     */
    private fun startHeartbeat() {
        Thread({
            while (isConnected && !closedByUser.get()) {
                try {
                    Thread.sleep(15_000)
                } catch (e: InterruptedException) {
                    break
                }
                if (!isConnected || closedByUser.get()) break
                if (!sendCommand({ id -> HidJson.ping(id) }, ackTimeoutMs = 3_000)) {
                    onChannelLost("HID_USB_HEARTBEAT_TIMEOUT",
                        "host did not ACK USB ping: $lastError")
                    break
                }
            }
        }, "autojs-hid-usb-heartbeat").apply { isDaemon = true }.start()
    }

    override fun close(): Boolean {
        closedByUser.set(true)
        if (isConnected) {
            // Best effort: release touch/keys before dropping the channel.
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

    // ---- HidTransport commands (same mapping as NetworkHidTransport) -------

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
                "USB HID host is not connected; call hidEvent.init({transport:\"usb\"}) first",
            )
        }
        val id = nextId.getAndIncrement()
        val ack = PendingAck()
        pending[id] = ack
        try {
            val bytes = HidNdjson.encode(build(id))
            synchronized(writeLock) {
                current.output.write(bytes)
                current.output.flush()
            }
        } catch (e: Exception) {
            pending.remove(id)
            onChannelLost("HID_USB_SEND_FAILED", e.message ?: "send failed")
            return fail("HID_USB_SEND_FAILED", e.message ?: "send failed")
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
            // The host may still execute it; caller should stopAll if unsure.
            return fail("HID_ACK_TIMEOUT", "no ACK for command id=$id within ${waitMs}ms")
        }
        val response = ack.response
            ?: return fail("HID_CONNECTION_LOST", "USB channel closed while waiting for ACK id=$id")
        if (!response.ok) {
            return fail("HID_SERVER_ERROR", response.error ?: "host rejected command id=$id")
        }
        lastError = null
        return true
    }

    // ---- reader --------------------------------------------------------------

    private fun startReader(opened: HidByteChannel) {
        val thread = Thread({
            val decoder = HidNdjson.Decoder()
            val chunk = ByteArray(4096)
            try {
                while (true) {
                    val read = opened.input.read(chunk)
                    if (read < 0) break
                    if (read == 0) continue
                    for (line in decoder.feed(chunk, read)) onLine(line)
                }
                onChannelLost("HID_CONNECTION_LOST", "USB accessory stream closed by host")
            } catch (e: Exception) {
                if (!closedByUser.get()) {
                    onChannelLost(
                        "HID_CONNECTION_LOST",
                        "USB accessory stream failed: ${e.message ?: e.javaClass.simpleName}",
                    )
                }
            }
        }, "autojs-hid-usb-reader")
        thread.isDaemon = true
        readerThread = thread
        thread.start()
    }

    private fun onLine(line: String) {
        val response = HidJson.parseResponse(line) ?: return // ignore noise lines
        val id = response.id ?: return
        val ack = pending[id] ?: return // late ACK after timeout, or unsolicited
        ack.response = response
        ack.latch.countDown()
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
        // Fail every pending ACK so no script thread hangs on a dead cable.
        for ((id, ack) in pending) {
            pending.remove(id)
            ack.latch.countDown()
        }
        runCatching { current?.close() }
        readerThread = null
    }

    private fun fail(code: String, message: String): Boolean {
        lastError = "$code: $message"
        return false
    }

    companion object {
        /**
         * Accessory identity the host sends in ACCESSORY_SEND_STRING before
         * ACCESSORY_START. Must match hid-host/aoa_hid.py
         * (ACCESSORY_MANUFACTURER / ACCESSORY_MODEL); the phone only offers
         * the accessory stream to apps for the accessory it enumerated as.
         */
        const val ACCESSORY_MANUFACTURER = "hid-host"
        const val ACCESSORY_MODEL = "aoa-hid"
    }
}
