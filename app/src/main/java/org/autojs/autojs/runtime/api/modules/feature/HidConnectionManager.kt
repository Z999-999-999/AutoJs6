package org.autojs.autojs.runtime.api.modules.feature

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.media.MediaDrm
import android.provider.Settings
import java.security.MessageDigest
import androidx.core.app.NotificationCompat
import org.autojs.autojs6.BuildConfig
import org.autojs.feature.api.HidConnectionSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * App-side HID connection control for the settings page / drawer.
 * Uses the same transport implementations and the same process-wide
 * per-transport sessions as script `hidEvent` — USB / WS / BLE each
 * connect, disconnect and reconnect independently and can coexist.
 *
 * A watchdog polls the shared session so cable drops / WS timeouts /
 * BLE disconnects surface immediately: status text, drawer subtitle,
 * a notification, and automatic reconnect with backoff (only for
 * app-initiated connections; manual disconnect disables it).
 */
object HidConnectionManager {

    private val bridge by lazy { FeatureAppWiring.createHidBridge() }

    val isIncluded: Boolean get() = BuildConfig.FEATURE_HID

    @Volatile private var appContext: Context? = null
    // Per-channel desired state: connecting USB must never block,
    // replace or disconnect WS/BLE (and vice versa).
    private val desiredSettings = java.util.concurrent.ConcurrentHashMap<String, HidConnectionSettings>()
    private val manualDisconnects = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val reconnectAttemptsByTransport = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val wasConnectedByTransport = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val reconnectScheduled = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    val reconnectAttempts: Int get() = reconnectAttemptsByTransport.values.sum()
    @Volatile private var watchdogStarted = false
    /** "主控请求连接中/等待确认" while a host-triggered connect runs. */
    @Volatile var hostRequestState: String? = null
        private set
    /** One connect attempt at a time per channel. */
    private val connectInFlight = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicBoolean>()
    private fun inFlight(t: String) = connectInFlight.getOrPut(t) { java.util.concurrent.atomic.AtomicBoolean(false) }

    fun status(): Map<String, Any?> = bridge.status()

    fun isConnected(): Boolean = bridge.isAnyConnected()
    fun isConnected(transport: String): Boolean = bridge.isConnected(transport)
    fun channelStatus(transport: String): Map<String, Any?> = bridge.statusFor(transport)

    /** Stable per-phone identity reported in hello (model + id suffix). */
    fun deviceIdentity(context: Context): String {
        val custom = context.getSharedPreferences("hid_connection", Context.MODE_PRIVATE)
            .getString("deviceLabel", "") ?: ""
        if (custom.isNotBlank()) return custom
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
        val suffix = androidId.takeLast(6)
        // Package-scoped like the cloud deviceId: host app and a
        // packaged cloud client on the same phone must not present
        // the same hello identity, or the host treats them as one
        // session and they kick each other.
        val appTag = context.packageName.substringAfterLast('.')
        return if (suffix.isEmpty()) "${Build.MODEL}-$appTag"
        else "${Build.MODEL}-$suffix-$appTag"
    }

    /** Hardware-unique id identical across apps (Widevine hash);
     *  same algorithm as cloud hardwareId so panel merges rows. */
    fun hardwareId(context: Context): String {
        val prefs = context.getSharedPreferences("hid_connection", Context.MODE_PRIVATE)
        prefs.getString("hardwareId2", "")?.takeIf { it.isNotBlank() }?.let { return it }
        val widevine = runCatching {
            val drm = MediaDrm(java.util.UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"))
            try { drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID) }
            finally { drm.release() }
        }.getOrNull()
        val aid = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
        val seed = when {
            aid.isNotBlank() -> "android-id:$aid"
            widevine != null && widevine.isNotEmpty() ->
                "widevine:" + widevine.joinToString("") { "%02x".format(it) }
            else -> "build:${Build.FINGERPRINT}:${Build.MODEL}"
        }
        val id = "hw-" + MessageDigest.getInstance("SHA-256")
            .digest(seed.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(24)
        prefs.edit().putString("hardwareId2", id).apply()
        return id
    }

    fun setDeviceLabel(context: Context, label: String) {
        context.getSharedPreferences("hid_connection", Context.MODE_PRIVATE)
            .edit().putString("deviceLabel", label.trim()).apply()
    }

    fun deviceLabel(context: Context): String =
        context.getSharedPreferences("hid_connection", Context.MODE_PRIVATE)
            .getString("deviceLabel", "") ?: ""

    /** Blocking connect; call off the main thread. */
    fun connect(context: Context, rawSettings: HidConnectionSettings): Boolean {
        // WS with no address: derive from the cloud server address
        // (same host:8765) so the settings page works out of the box.
        val settings = if (rawSettings.transport == "network" &&
            rawSettings.centerUrl.isBlank()
        ) {
            val derived = org.autojs.feature.api.HidSettingsResolver.deriveCenterUrl(
                runCatching {
                    org.autojs.feature.cloud.CloudSettings.loadEffective(context).serverUrl
                }.getOrNull(),
            )
            if (derived != null) rawSettings.copy(centerUrl = derived) else rawSettings
        } else rawSettings
        appContext = context.applicationContext
        desiredSettings[settings.transport] = settings
        manualDisconnects.remove(settings.transport)
        reconnectAttemptsByTransport[settings.transport] = 0
        HidConnectionSettingsStore.saveUser(context, settings)
        val ok = doConnect(context, settings)
        wasConnectedByTransport[settings.transport] = ok
        startWatchdog()
        return ok
    }

    private fun doConnect(context: Context, settings: HidConnectionSettings): Boolean {
        // Already on the requested transport: nothing to do. A live
        // session on a *different* transport must not short-circuit
        // an explicit switch (USB auto-connect used to swallow a
        // manual WS connect click this way).
        val st = bridge.statusFor(settings.transport)
        if (st["connected"] == true) return true
        if (st["reconnecting"] == true) return false
        if (!inFlight(settings.transport).compareAndSet(false, true)) {
            return bridge.isConnected(settings.transport)
        }
        try {
            return doConnectLocked(context, settings)
        } finally {
            inFlight(settings.transport).set(false)
        }
    }

    private fun doConnectLocked(context: Context, settings: HidConnectionSettings): Boolean {
        val map = settings.toConfigMap().toMutableMap()
        val offset = context.getSharedPreferences("hid_offset", Context.MODE_PRIVATE)
        map["offsetX"] = offset.getInt("offsetX", 0)
        map["offsetY"] = offset.getInt("offsetY", 0)
        map["deviceId"] = deviceIdentity(context)
        map["hardwareId"] = hardwareId(context)
        return bridge.connectFromApp(map)
    }

    fun autoConnectEnabled(context: Context): Boolean =
        context.getSharedPreferences("hid_connection", Context.MODE_PRIVATE)
            .getBoolean("autoConnect", true)

    fun setAutoConnectEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences("hid_connection", Context.MODE_PRIVATE)
            .edit().putBoolean("autoConnect", enabled).apply()
    }

    /**
     * Host switched the phone into accessory mode / cable replugged:
     * auto-open the App channel when enabled. First time the system
     * permission dialog shows (等待确认); after the user ticked
     * "default for this accessory" it connects silently.
     */
    fun onAccessoryAttached(context: Context) {
        if (!isIncluded || !autoConnectEnabled(context)) return
        if (isConnected("usb")) return
        // USB auto-connect is independent: a live WS/BLE session is
        // not a reason to skip it, and it must not replace them.
        // Only an explicit manual USB disconnect wins.
        if ("usb" in manualDisconnects) return
        appContext = context.applicationContext
        hostRequestState = "主控请求连接中（等待确认）"
        val settings = HidConnectionSettingsStore.loadEffective(context)
            .copy(transport = "usb")
        desiredSettings["usb"] = settings
        manualDisconnects.remove("usb")
        thread(isDaemon = true, name = "hid-accessory-connect") {
            val ok = runCatching { doConnect(context, settings) }.getOrDefault(false)
            hostRequestState = if (ok) null else "主控请求连接失败：${channelStatus("usb")["error"] ?: ""}"
            wasConnectedByTransport["usb"] = ok
            if (ok) notify(context, "HID 已连接", statusText())
            startWatchdog()
        }
    }

    /** Disconnect one channel only; other channels stay connected. */
    fun disconnect(transport: String): Boolean {
        manualDisconnects.add(transport)
        desiredSettings.remove(transport)
        reconnectAttemptsByTransport[transport] = 0
        wasConnectedByTransport[transport] = false
        return bridge.closeTransport(transport)
    }

    /** Disconnect every channel (legacy callers). */
    fun disconnect(): Boolean {
        var ok = true
        for (t in listOf("usb", "network", "ble")) {
            if (isConnected(t) || desiredSettings.containsKey(t)) ok = disconnect(t) && ok
        }
        return ok
    }

    private fun startWatchdog() {
        if (watchdogStarted) return
        watchdogStarted = true
        thread(isDaemon = true, name = "hid-watchdog") {
            val backoffByTransport = mutableMapOf<String, Long>()
            while (true) {
                Thread.sleep(2_000)
                val context = appContext ?: continue
                // Each desired channel recovers on its own schedule;
                // one channel reconnecting never blocks the others.
                for ((transport, settings) in desiredSettings.entries.toList()) {
                    if (transport in manualDisconnects) continue
                    if (bridge.statusFor(transport)["reconnecting"] == true) continue
                    if (bridge.isConnected(transport)) {
                        if (wasConnectedByTransport[transport] != true) {
                            notify(context, "HID 已连接", statusText())
                        }
                        wasConnectedByTransport[transport] = true
                        reconnectAttemptsByTransport[transport] = 0
                        backoffByTransport[transport] = 2_000
                        continue
                    }
                    if (wasConnectedByTransport[transport] == true) {
                        wasConnectedByTransport[transport] = false
                        notify(context, "HID 已断开", "${transportLabel(transport)} ${disconnectText(transport)}")
                    }
                    val attempts = (reconnectAttemptsByTransport[transport] ?: 0) + 1
                    reconnectAttemptsByTransport[transport] = attempts
                    val backoff = backoffByTransport[transport] ?: 2_000L
                    backoffByTransport[transport] = (backoff * 2).coerceAtMost(30_000)
                    if (!reconnectScheduled.add(transport)) continue
                    thread(isDaemon = true, name = "hid-reconnect-$transport") {
                      try {
                        Thread.sleep(backoff)
                        if (transport in manualDisconnects || !desiredSettings.containsKey(transport)) return@thread
                        if (runCatching { doConnect(context, settings) }.getOrDefault(false)) {
                            wasConnectedByTransport[transport] = true
                            notify(context, "HID 已重连", statusText())
                        }
                      } finally { reconnectScheduled.remove(transport) }
                    }
                }
            }
        }
    }

    private fun notify(context: Context, title: String, text: String) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(
                    NotificationChannel("hid_connection", "HID 连接", NotificationManager.IMPORTANCE_DEFAULT),
                )
            }
            val notification = NotificationCompat.Builder(context, "hid_connection")
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .build()
            manager.notify(8348, notification)
        }
    }

    fun disconnectText(transport: String? = null): String {
        val s = if (transport != null) channelStatus(transport) else status()
        val at = (s["lastDisconnectAtMs"] as? Number)?.toLong() ?: 0
        val time = if (at > 0) {
            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(at))
        } else {
            ""
        }
        val reason = (s["lastDisconnectReason"] as? String) ?: (s["error"] as? String) ?: ""
        return "已断开 $time $reason".trim()
    }

    fun statusText(): String {
        if (!isIncluded) return "未包含 HID 功能"
        val parts = listOf("usb", "network", "ble").mapNotNull { t ->
            val s = channelStatus(t)
            when {
                s["connected"] == true -> {
                    val connectedAt = (s["connectedAtMs"] as? Number)?.toLong() ?: 0
                    val duration = if (connectedAt > 0) {
                        val sec = (System.currentTimeMillis() - connectedAt) / 1000
                        " · ${sec / 3600}时${sec % 3600 / 60}分${sec % 60}秒"
                    } else ""
                    "${transportLabel(t)} 已连接$duration"
                }
                s["connecting"] == true -> "${transportLabel(t)} 连接中…"
                s["reconnecting"] == true -> "${transportLabel(t)} 重连中…"
                else -> null
            }
        }
        if (parts.isNotEmpty()) return parts.joinToString("；")
        if (hostRequestState != null) return hostRequestState!!
        val attempts = reconnectAttempts
        if (attempts > 0 && desiredSettings.isNotEmpty()) {
            return "已断开 · 重连中（第 $attempts 次）"
        }
        return "未连接"
    }

    fun transportLabel(transport: String?): String = when (transport) {
        "usb" -> "USB App 通道"
        "network" -> "WS 远程"
        "ble" -> "蓝牙 BLE"
        else -> transport ?: "-"
    }
}
