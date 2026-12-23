package org.autojs.feature.api

/**
 * Cloud-control （云控） settings chosen in the app (drawer entry in the
 * host app, settings entry in packaged apps) or preset at packaging
 * time (`features.cloud.preset` in project.json, see
 * docs/ocr-yolo-hid/CLOUD-CONTROL-DESIGN.md section 3).
 *
 * The phone is always the connection initiator: it dials the control
 * center's WebSocket endpoint ([serverUrl], default port 8766) and
 * registers itself; the center only listens and assigns tasks.
 *
 * Resolution priority mirrors HID: in-app user settings > packaging
 * preset > built-in defaults. There is no script-argument layer for
 * cloud (scripts run *inside* cloud tasks, they do not configure the
 * connection), so unlike [HidSettingsResolver] the merge is whole-object.
 */
data class CloudConnectionSettings(
    /** WebSocket endpoint of the control center, e.g. ws://172.16.100.211:8766 */
    val serverUrl: String = "",
    /** Handshake token, sent as `?token=` on the connect URL. Empty = no token (trusted LAN only). */
    val token: String = "",
    /** Display name reported at registration; empty = device model + id suffix. */
    val deviceName: String = "",
    /** Single group label for batch assignment, e.g. "douyin-a". Empty = ungrouped. */
    val group: String = "",
    /** Connect automatically when the app process starts. */
    val autoStart: Boolean = true,
    /** Connect automatically after device boot (BOOT_COMPLETED). */
    val bootStart: Boolean = true,
    /**
     * Run inside a foreground service with a persistent notification.
     * False degrades to a plain background connection that the system /
     * OEM may kill (the center will see frequent offline flaps).
     */
    val foregroundService: Boolean = true,
    /** Application-level ping interval; the center marks the device offline after ~3 missed beats. */
    val heartbeatMs: Long = DEFAULT_HEARTBEAT_MS,
    /** One-time pairing code (配对码); exchanged for a device token on first register, then cleared. Last param keeps Java positional callers compatible. */
    val pairingCode: String = "",
) {
    /** Java callers (BuildActivity) predate pairingCode; Kotlin defaults are invisible to Java. */
    constructor(
        serverUrl: String, token: String, deviceName: String, group: String,
        autoStart: Boolean, bootStart: Boolean, foregroundService: Boolean,
        heartbeatMs: Long,
    ) : this(
        serverUrl, token, deviceName, group,
        autoStart, bootStart, foregroundService, heartbeatMs, "",
    )

    /** True when there is somewhere to connect to. */
    val isConfigured: Boolean get() = serverUrl.isNotBlank()

    fun toConfigMap(): Map<String, Any?> = linkedMapOf(
        "serverUrl" to serverUrl,
        "token" to token,
        "pairingCode" to pairingCode,
        "deviceName" to deviceName,
        "group" to group,
        "autoStart" to autoStart,
        "bootStart" to bootStart,
        "foregroundService" to foregroundService,
        "heartbeatMs" to heartbeatMs,
    )

    companion object {
        const val DEFAULT_HEARTBEAT_MS: Long = 15_000
        const val MIN_HEARTBEAT_MS: Long = 5_000
        const val MAX_HEARTBEAT_MS: Long = 120_000

        /** Default cloud WS port on the control center (HID WS stays on 8765). */
        const val DEFAULT_PORT: Int = 8766

        val DEFAULT = CloudConnectionSettings()

        fun fromMap(map: Map<String, Any?>): CloudConnectionSettings = CloudConnectionSettings(
            serverUrl = map["serverUrl"] as? String ?: "",
            token = map["token"] as? String ?: "",
            pairingCode = map["pairingCode"] as? String ?: "",
            deviceName = map["deviceName"] as? String ?: "",
            group = map["group"] as? String ?: "",
            autoStart = map["autoStart"] as? Boolean ?: true,
            bootStart = map["bootStart"] as? Boolean ?: true,
            foregroundService = map["foregroundService"] as? Boolean ?: true,
            heartbeatMs = ((map["heartbeatMs"] as? Number)?.toLong() ?: DEFAULT_HEARTBEAT_MS)
                .coerceIn(MIN_HEARTBEAT_MS, MAX_HEARTBEAT_MS),
        )
    }
}

object CloudSettingsResolver {

    /**
     * Effective settings: user settings saved in the app win over the
     * packaging preset, which wins over built-in defaults (cloud off
     * until a serverUrl exists). Same whole-object priority the HID
     * settings page uses; the settings page pre-fills from the preset
     * so saving never silently drops preset fields.
     */
    fun resolve(
        user: CloudConnectionSettings?,
        preset: CloudConnectionSettings?,
    ): CloudConnectionSettings = user ?: preset ?: CloudConnectionSettings.DEFAULT
}
