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
 * session slot as script `hidEvent` — no second connection stack.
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
    @Volatile private var desiredSettings: HidConnectionSettings? = null
    @Volatile private var manualDisconnect = false
    @Volatile var reconnectAttempts: Int = 0
        private set
    @Volatile private var wasConnected = false
    @Volatile private var watchdogStarted = false
    /** "主控请求连接中/等待确认" while a host-triggered connect runs. */
    @Volatile var hostRequestState: String? = null
        private set
    /** One connect attempt at a time (manual / auto / watchdog). */
    private val connectInFlight =
        java.util.concurrent.atomic.AtomicBoolean(false)

    fun status(): Map<String, Any?> = bridge.status()

    fun isConnected(): Boolean = bridge.isConnected()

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
        val aid = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
        val widevine = if (aid.isBlank()) runCatching {
            val drm = MediaDrm(java.util.UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"))
            try { drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID) }
            finally { drm.release() }
        }.getOrNull() else null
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
    fun connect(context: Context, settings: HidConnectionSettings): Boolean {
        appContext = context.applicationContext
        desiredSettings = settings
        manualDisconnect = false
        reconnectAttempts = 0
        HidConnectionSettingsStore.saveUser(context, settings)
        val ok = doConnect(context, settings)
        wasConnected = ok
        startWatchdog()
        return ok
    }

    private fun doConnect(context: Context, settings: HidConnectionSettings): Boolean {
        // Already on the requested transport: nothing to do. A live
        // session on a *different* transport must not short-circuit
        // an explicit switch (USB auto-connect used to swallow a
        // manual WS connect click this way).
        val st = bridge.status()
        if (st["connected"] == true && st["transport"] == settings.transport) return true
        if (st["reconnecting"] == true && st["transport"] == settings.transport) return false
        if (!connectInFlight.compareAndSet(false, true)) {
            // Another attempt (auto-connect / manual / watchdog) is
            // already opening the channel; do not race openAccessory.
            return bridge.isConnected()
        }
        try {
            return doConnectLocked(context, settings)
        } finally {
            connectInFlight.set(false)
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
        if (isConnected()) return
        // Never hijack an explicit user choice: manual disconnect, or
        // WS/BLE selected in settings, wins over accessory auto-connect.
        // Re-enumeration used to overwrite desiredSettings with USB and
        // resurrect connections the user had just switched away from.
        if (manualDisconnect) return
        val desired = desiredSettings
        if (desired != null && desired.transport != "usb") return
        appContext = context.applicationContext
        hostRequestState = "主控请求连接中（等待确认）"
        val settings = HidConnectionSettingsStore.loadEffective(context)
            .copy(transport = "usb")
        desiredSettings = settings
        manualDisconnect = false
        thread(isDaemon = true, name = "hid-accessory-connect") {
            val ok = runCatching { doConnect(context, settings) }.getOrDefault(false)
            hostRequestState = if (ok) null else "主控请求连接失败：${status()["error"] ?: ""}"
            wasConnected = ok
            if (ok) notify(context, "HID 已连接", statusText())
            startWatchdog()
        }
    }

    fun disconnect(): Boolean {
        manualDisconnect = true
        desiredSettings = null
        reconnectAttempts = 0
        wasConnected = false
        return bridge.close()
    }

    private fun startWatchdog() {
        if (watchdogStarted) return
        watchdogStarted = true
        thread(isDaemon = true, name = "hid-watchdog") {
            var backoffMs = 2_000L
            while (true) {
                Thread.sleep(2_000)
                val context = appContext ?: continue
                val settings = desiredSettings ?: continue
                if (manualDisconnect) continue
                if (bridge.status()["reconnecting"] == true) {
                    // Transport-internal reconnect owns recovery; a
                    // watchdog-created second session would orphan it.
                    continue
                }
                val connected = bridge.isConnected()
                if (connected) {
                    if (!wasConnected) {
                        notify(context, "HID 已连接", statusText())
                    }
                    wasConnected = true
                    reconnectAttempts = 0
                    backoffMs = 2_000
                    continue
                }
                if (wasConnected) {
                    wasConnected = false
                    notify(context, "HID 已断开", disconnectText())
                }
                // Auto-reconnect with backoff: USB replug / WS drop / BLE.
                reconnectAttempts++
                Thread.sleep(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000)
                if (manualDisconnect || desiredSettings == null) continue
                if (runCatching { doConnect(context, settings) }.getOrDefault(false)) {
                    wasConnected = true
                    notify(context, "HID 已重连", statusText())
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

    fun disconnectText(): String {
        val s = status()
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
        val s = status()
        return when {
            hostRequestState != null && s["connected"] != true -> hostRequestState!!
            s["connecting"] == true -> "连接中…"
            s["reconnecting"] == true ->
                "${transportLabel(s["transport"] as? String)} 重连中…"
            s["connected"] == true -> {
                val connectedAt = (s["connectedAtMs"] as? Number)?.toLong() ?: 0
                val duration = if (connectedAt > 0) {
                    val sec = (System.currentTimeMillis() - connectedAt) / 1000
                    " · ${sec / 3600}h${sec % 3600 / 60}m${sec % 60}s"
                } else {
                    ""
                }
                "${transportLabel(s["transport"] as? String)} 已连接 · ${s["peer"]}$duration"
            }
            reconnectAttempts > 0 && !manualDisconnect ->
                "${disconnectText()} · 重连中（第 $reconnectAttempts 次）"
            (s["lastDisconnectAtMs"] as? Number)?.toLong()?.let { it > 0 } == true ->
                disconnectText()
            s["error"] != null -> "未连接：${s["error"]}"
            else -> "未连接"
        }
    }

    fun transportLabel(transport: String?): String = when (transport) {
        "usb" -> "USB App 通道"
        "network" -> "WS 远程"
        "ble" -> "蓝牙 BLE"
        else -> transport ?: "-"
    }
}
