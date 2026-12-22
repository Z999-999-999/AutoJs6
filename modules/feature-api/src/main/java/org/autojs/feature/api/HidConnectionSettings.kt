package org.autojs.feature.api

/**
 * HID connection settings chosen in the app (drawer / packaged-app
 * settings) or preset at packaging time. All three transports are
 * phone-initiated: the phone connects out to the host (USB accessory
 * bulk channel, WebSocket, or BLE GATT), so the mode/address must be
 * settable on the phone, not only in script code.
 *
 * Resolution priority for `hidEvent.init(...)`:
 * script arguments > in-app user settings > packaging preset.
 */
data class HidConnectionSettings(
    /** "usb" | "network" | "ble" */
    val transport: String = "usb",
    /** WS host URL for transport=network, e.g. ws://172.16.100.211:8765 */
    val centerUrl: String = "",
    val token: String = "",
    /** BLE device name for transport=ble. */
    val deviceName: String = "",
    val timeoutMs: Long = 15_000,
) {
    fun toConfigMap(): Map<String, Any?> = linkedMapOf(
        "transport" to transport,
        "centerUrl" to centerUrl,
        "token" to token,
        "deviceName" to deviceName,
        "timeout" to timeoutMs,
    )

    companion object {
        val DEFAULT = HidConnectionSettings()
        val TRANSPORTS = listOf("usb", "network", "ble")

        fun fromMap(map: Map<String, Any?>): HidConnectionSettings = HidConnectionSettings(
            transport = (map["transport"] as? String)?.lowercase()
                ?.takeIf { it in TRANSPORTS } ?: "usb",
            centerUrl = map["centerUrl"] as? String ?: "",
            token = map["token"] as? String ?: "",
            deviceName = map["deviceName"] as? String ?: "",
            timeoutMs = (map["timeout"] as? Number)?.toLong()
                ?: (map["timeoutMs"] as? Number)?.toLong() ?: 15_000,
        )
    }
}

object HidSettingsResolver {

    /**
     * Merges a script `hidEvent.init({...})` map over the in-app user
     * settings over the packaging preset. A key present (and, for
     * strings, non-blank) in the script map always wins; missing keys
     * fall back to [user], then [preset], then built-in defaults.
     * Returns a plain config map for the bridge.
     */
    fun resolve(
        script: Map<String, Any?>,
        user: HidConnectionSettings?,
        preset: HidConnectionSettings?,
    ): Map<String, Any?> {
        val base = (preset ?: HidConnectionSettings.DEFAULT).toConfigMap().toMutableMap()
        user?.let { base.putAll(it.toConfigMap()) }
        for ((key, value) in script) {
            if (value == null) continue
            if (value is String && value.isBlank() && key in base) continue
            base[key] = value
        }
        return base
    }
}
