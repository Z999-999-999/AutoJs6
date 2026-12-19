package org.autojs.feature.hid

/**
 * HID transport abstraction. The script API (hidEvent / bleEvent) stays
 * the same regardless of how input reaches the phone:
 *
 * - BLE: ESP32-S3 BLE HID + custom GATT command channel.
 * - USB: ESP32-S3 USB HID Digitizer connected directly to the phone.
 * - NETWORK: an open-source HID host program running on a server/PC,
 *   driving a USB HID device plugged into the phone. The phone script
 *   sends commands to the host over the LAN; the host forwards them
 *   to the USB HID hardware.
 */
enum class HidTransportType { BLE, USB, NETWORK }

data class HidConfig(
    val transport: HidTransportType = HidTransportType.BLE,
    val deviceName: String = "",
    val centerUrl: String = "",
    val timeoutMs: Long = 15_000,
)

data class HidTouchPoint(
    /** 0 = down, 1 = up, 2 = move */
    val action: Int,
    val x: Int,
    val y: Int,
    /** Finger index, starting at 1 */
    val pointer: Int,
    val delayMs: Long,
)

interface HidTransport {
    val type: HidTransportType
    val isConnected: Boolean
    val lastError: String?

    fun connect(config: HidConfig): Boolean
    fun close(): Boolean

    fun clickPoint(x: Int, y: Int): Boolean
    fun doubleClickPoint(x: Int, y: Int): Boolean
    fun press(x: Int, y: Int, delayMs: Long): Boolean
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean
    fun multiTouch(points: List<HidTouchPoint>, timeoutMs: Long): Boolean
    fun touchDown(x: Int, y: Int): Boolean
    fun touchMove(x: Int, y: Int): Boolean
    fun touchUp(x: Int, y: Int): Boolean

    fun home(): Boolean
    fun back(): Boolean
    fun recents(): Boolean
    fun openNotification(): Boolean

    fun keyPress(modifier: String, keyCode: Int): Boolean
    fun keyPressChar(modifier: String, char: String): Boolean

    /** Release every touch point and key. Called on script stop/disconnect. */
    fun stopAll(): Boolean
}
