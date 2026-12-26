package org.autojs.feature.hid

/**
 * The `bleEvent` alias design + a BLE stub kept as a fallback.
 *
 * BLE is implemented by [BleHidTransport] (GATT client to a HID box /
 * hid-host serve-ble) and the app factory wires that. This stub remains
 * for builds/tests that want bleEvent to fail loudly with a stable error
 * code instead of opening a GATT link.
 *
 * Alias rule: `bleEvent` is not a second implementation. The bridge
 * layer binds `bleEvent` to the same [HidTransport] slot as `hidEvent`,
 * forcing transport=BLE; scripts are identical across transports:
 *
 *   bleEvent.startConnect(name, autoReconnect, timeout)
 *     -> hidEvent.init({transport:"ble", deviceName:name, timeout})
 *   bleEvent.stopConnect()  -> hidEvent.close()
 *   bleEvent.doubleClick(x, y, interval) -> doubleClickPoint (interval ignored for now)
 *   everything else         -> same method on the shared transport
 */
object BleEventErrorCodes {
    /** BLE stub wired instead of the real transport in this build. */
    const val NOT_IMPLEMENTED = "HID_BLE_NOT_IMPLEMENTED"

    /** A BLE call was made while another transport (network/usb) is connected. */
    const val TRANSPORT_CONFLICT = "HID_TRANSPORT_CONFLICT"
}

class BleHidTransportStub(
    @Suppress("unused") private val autoReconnect: Boolean = false,
) : HidTransport {

    override val type: HidTransportType = HidTransportType.BLE
    override val isConnected: Boolean = false

    @Volatile
    override var lastError: String? = notImplemented("connect")
        private set

    override fun connect(config: HidConfig): Boolean = fail("startConnect")
    override fun close(): Boolean = fail("stopConnect")

    override fun clickPoint(x: Int, y: Int): Boolean = fail("clickPoint")
    override fun doubleClickPoint(x: Int, y: Int): Boolean = fail("doubleClickPoint")
    override fun press(x: Int, y: Int, delayMs: Long): Boolean = fail("press")
    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean = fail("swipe")
    override fun multiTouch(points: List<HidTouchPoint>, timeoutMs: Long): Boolean = fail("multiTouch")
    override fun touchDown(x: Int, y: Int): Boolean = fail("touchDown")
    override fun touchMove(x: Int, y: Int): Boolean = fail("touchMove")
    override fun touchUp(x: Int, y: Int): Boolean = fail("touchUp")

    override fun home(): Boolean = fail("home")
    override fun back(): Boolean = fail("back")
    override fun recents(): Boolean = fail("recents")
    override fun openNotification(): Boolean = fail("openNotification")

    override fun keyPress(modifier: String, keyCode: Int): Boolean = fail("keyPress")
    override fun keyPressChar(modifier: String, char: String): Boolean = fail("keyPressChar")

    /**
     * Nothing can be held down through a stub, so releasing is a no-op
     * success: script-stop cleanup must never fail because of BLE.
     */
    override fun stopAll(): Boolean {
        lastError = null
        return true
    }

    private fun fail(method: String): Boolean {
        lastError = notImplemented(method)
        return false
    }

    private fun notImplemented(method: String): String =
        "${BleEventErrorCodes.NOT_IMPLEMENTED}: bleEvent.$method is stubbed in " +
            "this build; use hidEvent with transport:\"ble\"|\"usb\"|\"network\""
}
