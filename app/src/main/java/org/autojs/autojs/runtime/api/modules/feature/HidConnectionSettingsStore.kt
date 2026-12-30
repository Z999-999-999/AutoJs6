package org.autojs.autojs.runtime.api.modules.feature

import android.content.Context
import org.autojs.feature.api.HidConnectionSettings
import org.autojs.feature.api.ProjectFeaturesParser

/**
 * Persistence for the in-app HID connection settings (drawer entry in
 * the host app, settings entry in packaged apps) plus the packaging
 * preset baked into the packaged app's assets project.json.
 *
 * Priority: script init arguments > user settings saved here >
 * packaging preset (features.hid.preset) > built-in defaults.
 */
object HidConnectionSettingsStore {

    private const val PREFS = "hid_connection"
    private const val KEY_SAVED = "saved"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** User settings, or null when the user never saved any. */
    fun loadUser(context: Context): HidConnectionSettings? {
        val p = prefs(context)
        if (!p.getBoolean(KEY_SAVED, false)) return null
        return HidConnectionSettings(
            transport = p.getString("transport", "usb") ?: "usb",
            centerUrl = p.getString("centerUrl", "") ?: "",
            token = p.getString("token", "") ?: "",
            deviceName = p.getString("deviceName", "") ?: "",
            timeoutMs = p.getLong("timeoutMs", 15_000),
        )
    }

    fun saveUser(context: Context, settings: HidConnectionSettings) {
        prefs(context).edit()
            .putBoolean(KEY_SAVED, true)
            .putString("transport", settings.transport)
            .putString("centerUrl", settings.centerUrl)
            .putString("token", settings.token)
            .putString("deviceName", settings.deviceName)
            .putLong("timeoutMs", settings.timeoutMs)
            .apply()
    }

    /**
     * Packaging preset from assets/project/project.json
     * (features.hid.preset), written by the build page. Null in the
     * host app / when no preset was packaged.
     */
    fun loadPreset(context: Context): HidConnectionSettings? = runCatching {
        val json = context.assets.open("project/project.json")
            .bufferedReader().use { it.readText() }
        ProjectFeaturesParser.parseProjectJson(json).features.hid.preset
    }.getOrNull()

    /** Effective settings shown in the UI: user > preset > default. */
    fun loadEffective(context: Context): HidConnectionSettings =
        loadUser(context) ?: loadPreset(context) ?: HidConnectionSettings.DEFAULT
}
