package org.autojs.feature.cloud

import android.content.Context
import android.os.Build
import android.media.MediaDrm
import android.provider.Settings
import org.autojs.feature.api.CloudConnectionSettings
import org.autojs.feature.api.CloudSettingsResolver
import org.autojs.feature.api.ProjectFeaturesParser
import java.security.MessageDigest

/**
 * Persistence for the in-app cloud-control settings (drawer entry in
 * the host app, settings entry in packaged apps) plus the packaging
 * preset baked into the packaged app's assets project.json.
 * Mirrors HidConnectionSettingsStore.
 *
 * Priority: user settings saved here > packaging preset
 * (features.cloud.preset) > built-in defaults (no serverUrl = off).
 */
object CloudSettings {

    private const val PREFS = "cloud_control"
    private const val KEY_SAVED = "saved"
    private const val KEY_MANUAL_STOP = "manualStop"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** User settings, or null when the user never saved any. */
    fun loadUser(context: Context): CloudConnectionSettings? {
        val p = prefs(context)
        if (!p.getBoolean(KEY_SAVED, false)) return null
        return CloudConnectionSettings(
            serverUrl = p.getString("serverUrl", "") ?: "",
            token = p.getString("token", "") ?: "",
            pairingCode = p.getString("pairingCode", "") ?: "",
            deviceName = p.getString("deviceName", "") ?: "",
            group = p.getString("group", "") ?: "",
            autoStart = p.getBoolean("autoStart", true),
            bootStart = p.getBoolean("bootStart", true),
            foregroundService = p.getBoolean("foregroundService", true),
            heartbeatMs = p.getLong("heartbeatMs", CloudConnectionSettings.DEFAULT_HEARTBEAT_MS)
                .coerceIn(
                    CloudConnectionSettings.MIN_HEARTBEAT_MS,
                    CloudConnectionSettings.MAX_HEARTBEAT_MS,
                ),
        )
    }

    fun saveUser(context: Context, settings: CloudConnectionSettings) {
        prefs(context).edit()
            .putBoolean(KEY_SAVED, true)
            .putString("serverUrl", settings.serverUrl.trim())
            .putString("token", settings.token.trim())
            .putString("pairingCode", settings.pairingCode.trim().uppercase())
            .putString("deviceName", settings.deviceName.trim())
            .putString("group", settings.group.trim())
            .putBoolean("autoStart", settings.autoStart)
            .putBoolean("bootStart", settings.bootStart)
            .putBoolean("foregroundService", settings.foregroundService)
            .putLong("heartbeatMs", settings.heartbeatMs)
            .apply()
    }

    /**
     * Packaging preset from assets/project/project.json
     * (features.cloud.preset), written by the build page. Null in the
     * host app / when no preset was packaged.
     */
    fun loadPreset(context: Context): CloudConnectionSettings? = runCatching {
        val json = context.assets.open("project/project.json")
            .bufferedReader().use { it.readText() }
        ProjectFeaturesParser.parseProjectJson(json).features.cloud.preset
    }.getOrNull()

    /** Effective settings shown in the UI and used to connect: user > preset > default. */
    fun loadEffective(context: Context): CloudConnectionSettings =
        CloudSettingsResolver.resolve(loadUser(context), loadPreset(context))

    /**
     * True after the user manually disconnected in the settings page /
     * drawer. Auto-start and boot-start respect it until the user
     * connects again manually, so "disconnect" is not undone by the
     * next process start.
     */
    /** Per-device token minted by pairing; auto-renewed, never hand-typed. */
    fun loadDeviceToken(context: Context): String =
        prefs(context).getString("deviceToken", "") ?: ""

    fun saveDeviceToken(context: Context, token: String, owner: String,
                        expiresAtMs: Long) {
        prefs(context).edit()
            .putString("deviceToken", token)
            .putString("pairedOwner", owner)
            .putLong("deviceTokenExpiresAt", expiresAtMs)
            .putString("pairingCode", "")
            .apply()
    }

    fun clearDeviceToken(context: Context) {
        prefs(context).edit().remove("deviceToken")
            .remove("pairedOwner").remove("deviceTokenExpiresAt").apply()
    }

    fun pairedOwner(context: Context): String =
        prefs(context).getString("pairedOwner", "") ?: ""

    fun deviceTokenExpiresAt(context: Context): Long =
        prefs(context).getLong("deviceTokenExpiresAt", 0L)

    fun isManualStop(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MANUAL_STOP, false)

    fun setManualStop(context: Context, stopped: Boolean) {
        prefs(context).edit().putBoolean(KEY_MANUAL_STOP, stopped).apply()
    }

    /**
     * Stable device identity reported at registration: SHA-256 of
     * ANDROID_ID (stable per app-signing-key + device, no permission
     * needed), truncated. The raw ANDROID_ID never leaves the phone.
     * Falls back to model + install-time seed when ANDROID_ID is
     * unavailable (rare OEM / emulator cases).
     */
    fun deviceId(context: Context): String {
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
        // Include packageName: host app and a packaged cloud app on
        // the same phone (same signing key => same ANDROID_ID) are
        // distinct logical devices; sharing one deviceId made the
        // two sessions replace each other in a reconnect loop while
        // the panel showed the device online.
        val seed = if (androidId.isNotBlank()) {
            "android-id:$androidId:${context.packageName}"
        } else {
            val p = prefs(context)
            var fallback = p.getString("deviceIdSeed", "") ?: ""
            if (fallback.isEmpty()) {
                fallback = java.util.UUID.randomUUID().toString()
                p.edit().putString("deviceIdSeed", fallback).apply()
            }
            "install:$fallback"
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(seed.toByteArray(Charsets.UTF_8))
        return "dev-" + digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    /**
     * Hardware-unique id, identical for every app on this phone:
     * SHA-256 of the Widevine DRM deviceUniqueId (cross-app, no
     * permission). Falls back to ANDROID_ID without package name
     * (same for same-signing-key apps), then build fingerprint.
     * Only the hash leaves the phone.
     */
    fun hardwareId(context: Context): String {
        prefs(context).getString("hardwareId2", "")?.takeIf { it.isNotBlank() }
            ?.let { return it }
        val widevine = runCatching {
            val drm = MediaDrm(java.util.UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"))
            try { drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID) }
            finally { drm.release() }
        }.getOrNull()
        // ANDROID_ID (no package) preferred: identical for apps
        // signed with same key; Widevine id is per-app on HONOR.
        val aid = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
        val seed = when {
            aid.isNotBlank() -> "android-id:$aid"
            widevine != null && widevine.isNotEmpty() ->
                "widevine:" + widevine.joinToString("") { "%02x".format(it) }
            else -> "build:${Build.FINGERPRINT}:${Build.MODEL}"
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(seed.toByteArray(Charsets.UTF_8))
        val id = "hw-" + digest.joinToString("") { "%02x".format(it) }.take(24)
        prefs(context).edit().putString("hardwareId2", id).apply()
        return id
    }

    /** Display name when the user/preset did not set one: model + id suffix. */
    fun defaultDeviceName(context: Context): String =
        "${Build.MODEL}-${deviceId(context).takeLast(6)}"
}
