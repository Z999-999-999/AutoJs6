package org.autojs.feature.hid

/**
 * HID transport abstraction. The script API (hidEvent / bleEvent) stays
 * the same regardless of how input reaches the phone:
 *
 * - USB: Ubuntu host USB-direct. The host switches the phone into AOA
 *   accessory mode and injects HID reports; the phone script sends the
 *   same JSON commands back over the accessory data channel (NDJSON).
 * - NETWORK: same Ubuntu host, reached over WebSocket (LAN/remote)
 *   instead of the USB cable; identical command protocol.
 * - BLE: GATT client to a BLE HID box / hid-host serve-ble (NUS service,
 *   same NDJSON protocol chunked to the MTU). See BleHidTransport.
 */
enum class HidTransportType { BLE, USB, NETWORK }

/**
 * Display geometry reported to the host in hello/screen so it can map
 * script pixels to the HID Digitizer logical range (0..32767) without
 * manual --screen-width/--screen-height on the host.
 *
 * [width]/[height] must be the REAL display size (including status and
 * navigation bars), matching screenshot coordinates. Reporting the
 * usable app area (DisplayMetrics.widthPixels/heightPixels, which
 * excludes the navigation bar) makes the host overshoot on Y: every
 * tap lands below its target, worse towards the bottom/right edge.
 */
data class HidScreenInfo(
    val width: Int = 0,
    val height: Int = 0,
    val densityDpi: Int = 0,
    val statusBarHeight: Int = 0,
    val navigationBarHeight: Int = 0,
    /** Surface rotation 0..3 (Surface.ROTATION_*). */
    val rotation: Int = 0,
) {
    val isValid: Boolean get() = width > 1 && height > 1

    /** Landscape rotations swap the axes relative to portrait reporting. */
    fun oriented(): HidScreenInfo =
        if ((rotation == 1 || rotation == 3) && width < height) {
            copy(width = height, height = width)
        } else if ((rotation == 0 || rotation == 2) && width > height && height > 1) {
            copy(width = height, height = width)
        } else {
            this
        }
}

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
    /** True while the transport itself is re-establishing a dropped link.
     *  Callers must not create a second transport in this state: the
     *  orphaned one would reconnect too and the two sessions (same
     *  deviceId) would kick each other in a reconnect loop. */
    val isReconnecting: Boolean get() = false
    val lastError: String?

    fun connect(config: HidConfig): Boolean
    fun close(): Boolean

    /** Fixed pixel offset micro-adjustment (set_offset style). */
    fun setOffset(offsetX: Int, offsetY: Int): Boolean = false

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
