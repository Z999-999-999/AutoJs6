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

    /** No-arg init: in-app HID settings, transport forced to ble. */
    @ScriptFunction
    fun init(): Boolean = init(emptyMap())

    @ScriptFunction
    fun init(config: Map<String, Any?>): Boolean {
        val context = org.autojs.autojs.runtime.ScriptRuntime.applicationContext
        val map = org.autojs.feature.api.HidSettingsResolver.resolve(
            FeatureJsValues.configMap(config),
            HidConnectionSettingsStore.loadUser(context),
            HidConnectionSettingsStore.loadPreset(context),
            runCatching {
                org.autojs.feature.cloud.CloudSettings.loadEffective(context).serverUrl
            }.getOrNull(),
        ).toMutableMap()
        map["transport"] = "ble"
        if ((map["deviceId"] as? String).isNullOrBlank()) {
            map["deviceId"] = HidConnectionManager.deviceIdentity(context)
        }
        if ("offsetX" !in map && "offsetY" !in map) {
            val prefs = context.getSharedPreferences(
                "hid_offset", android.content.Context.MODE_PRIVATE,
            )
            map["offsetX"] = prefs.getInt("offsetX", 0)
            map["offsetY"] = prefs.getInt("offsetY", 0)
        }
        return bridge.init(map)
    }

    @ScriptFunction
    fun setOffset(offsetX: Int, offsetY: Int): Boolean {
        org.autojs.autojs.runtime.ScriptRuntime.applicationContext
            .getSharedPreferences("hid_offset", android.content.Context.MODE_PRIVATE)
            .edit().putInt("offsetX", offsetX).putInt("offsetY", offsetY).apply()
        return bridge.setOffset(offsetX, offsetY)
    }

    @ScriptFunction
    fun setHidCenter(url: String): Boolean = bridge.setHidCenter(url)

    @ScriptFunction
    fun initUsbDevice(): Boolean {
        val url = runtime.featureGlobals.hidEvent.hidCenterUrl()
        val context = org.autojs.autojs.runtime.ScriptRuntime.applicationContext
        val script = if (url.isNotBlank()) {
            mapOf<String, Any?>("transport" to "network", "centerUrl" to url)
        } else {
            mapOf<String, Any?>("transport" to "network")
        }
        val map = org.autojs.feature.api.HidSettingsResolver.resolve(
            script,
            HidConnectionSettingsStore.loadUser(context),
            HidConnectionSettingsStore.loadPreset(context),
            runCatching {
                org.autojs.feature.cloud.CloudSettings.loadEffective(context).serverUrl
            }.getOrNull(),
        )
        return runtime.featureGlobals.hidEvent.init(map)
    }

    @ScriptFunction
    fun closeUsbDevice(): Boolean = bridge.closeUsbDevice()

    @ScriptFunction
    fun initUsbDeviceByUsb(): Boolean {
        val context = org.autojs.autojs.runtime.ScriptRuntime.applicationContext
        val map = org.autojs.feature.api.HidSettingsResolver.resolve(
            mapOf("transport" to "usb"),
            HidConnectionSettingsStore.loadUser(context),
            HidConnectionSettingsStore.loadPreset(context),
            runCatching {
                org.autojs.feature.cloud.CloudSettings.loadEffective(context).serverUrl
            }.getOrNull(),
        )
        return runtime.featureGlobals.hidEvent.init(map)
    }

    @ScriptFunction
    fun clickPointByUsb(x: Int, y: Int): Boolean = bridge.clickPointByUsb(x, y)

    @ScriptFunction
    fun doubleClickPointByUsb(x: Int, y: Int): Boolean = bridge.doubleClickPointByUsb(x, y)

    @ScriptFunction
    fun pressByUsb(x: Int, y: Int, delayMs: Long): Boolean = bridge.pressByUsb(x, y, delayMs)

    @ScriptFunction
    fun swipeByUsb(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        bridge.swipeByUsb(x1, y1, x2, y2, durationMs)

    @ScriptFunction
    fun multiTouchByUsb(points: List<Any?>, timeoutMs: Long): Boolean =
        bridge.multiTouchByUsb(FeatureJsValues.pointMaps(points), timeoutMs)

    @ScriptFunction
    fun homeByUsb(): Boolean = bridge.homeByUsb()

    @ScriptFunction
    fun backByUsb(): Boolean = bridge.backByUsb()

    @ScriptFunction
    fun recentAppsByUsb(): Boolean = bridge.recentAppsByUsb()

    @ScriptFunction
    fun openNotificationByUsb(): Boolean = bridge.openNotificationByUsb()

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
