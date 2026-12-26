package org.autojs.autojs.runtime.api.modules.feature

import org.autojs.autojs.runtime.ScriptRuntime
import org.autojs.autojs.runtime.api.modules.ScriptFunction
import org.autojs.autojs.runtime.api.modules.ScriptModule

/**
 * The `hidEvent` global: thin KSP binding over FeatureBridge's HidBridge
 * (modules/feature-bridge). Every method forwards 1:1 to
 * `runtime.featureGlobals.hidEvent`; only JS-value conversion happens here
 * (see FeatureJsValues). Un-ticked builds throw FEATURE_NOT_INCLUDED from
 * the bridge on init; actions before init return false + getErrorMsg().
 *
 * dollarPrefix = false: the script surface is exactly `hidEvent`
 * (no `$hidEvent`), matching SCRIPT-API-SPEC.
 */
@ScriptModule(name = "hidEvent", dollarPrefix = false)
class HidEventModule(private val runtime: ScriptRuntime) {

    private val bridge get() = runtime.featureGlobals.hidEvent

    /** No-arg init: use the in-app HID connection settings. */
    @ScriptFunction
    fun init(): Boolean = init(emptyMap())

    @ScriptFunction
    fun init(config: Map<String, Any?>): Boolean {
        val context = org.autojs.autojs.runtime.ScriptRuntime.applicationContext
        // Priority: script arguments > in-app user settings > packaging preset.
        val map = org.autojs.feature.api.HidSettingsResolver.resolve(
            FeatureJsValues.configMap(config),
            HidConnectionSettingsStore.loadUser(context),
            HidConnectionSettingsStore.loadPreset(context),
            runCatching {
                org.autojs.feature.cloud.CloudSettings.loadEffective(context).serverUrl
            }.getOrNull(),
        ).toMutableMap()
        if ((map["deviceId"] as? String).isNullOrBlank()) {
            map["deviceId"] = HidConnectionManager.deviceIdentity(context)
        }
        if ((map["hardwareId"] as? String).isNullOrBlank()) {
            map["hardwareId"] = HidConnectionManager.hardwareId(context)
        }
        // Persisted setOffset micro-adjustment applies unless the script
        // explicitly passes offsetX/offsetY in init config.
        if ("offsetX" !in map && "offsetY" !in map) {
            val prefs = offsetPrefs()
            map["offsetX"] = prefs.getInt("offsetX", 0)
            map["offsetY"] = prefs.getInt("offsetY", 0)
        }
        return bridge.init(map)
    }

    /**
     * Fixed pixel offset micro-adjustment (set_offset style). Persisted
     * across scripts/restarts; hidEvent.setOffset(0, 0) clears it.
     */
    @ScriptFunction
    fun setOffset(offsetX: Int, offsetY: Int): Boolean {
        offsetPrefs().edit().putInt("offsetX", offsetX)
            .putInt("offsetY", offsetY).apply()
        return bridge.setOffset(offsetX, offsetY)
    }

    private fun offsetPrefs() =
        org.autojs.autojs.runtime.ScriptRuntime.applicationContext
            .getSharedPreferences("hid_offset", android.content.Context.MODE_PRIVATE)

    @ScriptFunction
    fun isConnected(): Boolean = bridge.isConnected()

    /** Per-channel check: "usb" | "network" | "ble", independent of others. */
    @ScriptFunction
    fun isConnected(transport: String): Boolean = bridge.isConnected(transport)

    /** Per-channel status map (connected/reconnecting/peer/error/...). */
    @ScriptFunction
    fun getChannelStatus(transport: String): Map<String, Any?> = bridge.statusFor(transport)

    @ScriptFunction
    fun getErrorMsg(): String? = bridge.getErrorMsg()

    /** Close the active channel only; other channels stay connected. */
    @ScriptFunction
    fun close(): Boolean = bridge.close()

    /** Close one named channel only: "usb" | "network" | "ble". */
    @ScriptFunction
    fun close(transport: String): Boolean = bridge.closeTransport(transport)

    @ScriptFunction
    fun clickPoint(x: Int, y: Int): Boolean = bridge.clickPoint(x, y)

    @ScriptFunction
    fun doubleClickPoint(x: Int, y: Int): Boolean = bridge.doubleClickPoint(x, y)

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

    // ---- compatibility aliases (SCRIPT-API-SPEC section 4) -----------------

    @ScriptFunction
    fun setHidCenter(url: String): Boolean = bridge.setHidCenter(url)

    @ScriptFunction
    fun initUsbDevice(): Boolean {
        // Legacy alias, same settings merge as init(): token/timeout come
        // from in-app settings / packaging preset; setHidCenter(url), when
        // given, wins as the script-side centerUrl.
        val url = bridge.hidCenterUrl()
        return if (url.isNotBlank()) {
            init(mapOf("transport" to "network", "centerUrl" to url))
        } else {
            init(mapOf("transport" to "network"))
        }
    }

    @ScriptFunction
    fun closeUsbDevice(): Boolean = bridge.closeUsbDevice()

    @ScriptFunction
    fun initUsbDeviceByUsb(): Boolean = init(mapOf("transport" to "usb"))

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
}
