package org.autojs.autojs.runtime.api.modules.feature

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.provider.Settings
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
        return if (suffix.isEmpty()) Build.MODEL else "${Build.MODEL}-$suffix"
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
        val map = settings.toConfigMap().toMutableMap()
        val offset = context.getSharedPreferences("hid_offset", Context.MODE_PRIVATE)
        map["offsetX"] = offset.getInt("offsetX", 0)
        map["offsetY"] = offset.getInt("offsetY", 0)
        map["deviceId"] = deviceIdentity(context)
        return bridge.connectFromApp(map)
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
            s["connecting"] == true -> "连接中…"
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
