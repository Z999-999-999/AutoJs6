package org.autojs.autojs.runtime.api.modules.feature

import org.autojs.autojs.runtime.ScriptRuntime
import org.autojs.autojs.runtime.api.modules.ScriptFunction
import org.autojs.autojs.runtime.api.modules.ScriptModule

/**
 * The `bleEvent` global: alias layer over the shared HID slot
 * (FeatureBridge's BleBridge, transport forced to "ble"). Forwards 1:1;
 * see HidEventModule for the binding conventions. Until a real BLE
 * transport (BleHidTransport, GATT client) is wired by the app factory;
 * calls fail readably when BLE is unpackaged or permission is missing.
 */
@ScriptModule(name = "bleEvent", dollarPrefix = false)
class BleEventModule(private val runtime: ScriptRuntime) {

    private val bridge get() = runtime.featureGlobals.bleEvent

    @ScriptFunction
    fun startConnect(deviceName: String, autoReconnect: Boolean, timeoutMs: Long): Boolean =
        bridge.startConnect(deviceName, autoReconnect, timeoutMs)

    @ScriptFunction
    fun stopConnect(): Boolean = bridge.stopConnect()

    @ScriptFunction
    fun isConnected(): Boolean = bridge.isConnected()

    @ScriptFunction
    fun getErrorMsg(): String? = bridge.getErrorMsg()

    @ScriptFunction
    fun init(config: Map<String, Any?>): Boolean = bridge.init(FeatureJsValues.configMap(config))

    @ScriptFunction
    fun close(): Boolean = bridge.close()

    @ScriptFunction
    fun clickPoint(x: Int, y: Int): Boolean = bridge.clickPoint(x, y)

    @ScriptFunction
    fun doubleClickPoint(x: Int, y: Int): Boolean = bridge.doubleClickPoint(x, y)

    /** Legacy bleEvent shape; intervalMs is accepted and ignored by the bridge. */
    @ScriptFunction
    fun doubleClick(x: Int, y: Int, intervalMs: Long): Boolean = bridge.doubleClick(x, y, intervalMs)

    @ScriptFunction
    fun press(x: Int, y: Int, delayMs: Long): Boolean = bridge.press(x, y, delayMs)

    @ScriptFunction
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        bridge.swipe(x1, y1, x2, y2, durationMs)

    /** points: JS array of {action, x, y, pointer, delay} objects. */
    @ScriptFunction
    fun multiTouch(points: List<Any?>, timeoutMs: Long): Boolean =
        bridge.multiTouch(FeatureJsValues.pointMaps(points), timeoutMs)

    @ScriptFunction
    fun touchDown(x: Int, y: Int): Boolean = bridge.touchDown(x, y)

    @ScriptFunction
    fun touchMove(x: Int, y: Int): Boolean = bridge.touchMove(x, y)

    @ScriptFunction
    fun touchUp(x: Int, y: Int): Boolean = bridge.touchUp(x, y)

    @ScriptFunction
    fun home(): Boolean = bridge.home()

    @ScriptFunction
    fun back(): Boolean = bridge.back()

    @ScriptFunction
    fun recents(): Boolean = bridge.recents()

    @ScriptFunction
    fun openNotification(): Boolean = bridge.openNotification()

    @ScriptFunction
    fun keyPress(modifier: String, keyCode: Int): Boolean = bridge.keyPress(modifier, keyCode)

    @ScriptFunction
    fun keyPressChar(modifier: String, charValue: String): Boolean = bridge.keyPressChar(modifier, charValue)

    @ScriptFunction
    fun stopAll(): Boolean = bridge.stopAll()
}
