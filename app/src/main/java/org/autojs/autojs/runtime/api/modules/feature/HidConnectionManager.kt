package org.autojs.autojs.runtime.api.modules.feature

import android.content.Context
import org.autojs.autojs6.BuildConfig
import org.autojs.feature.api.HidConnectionSettings

/**
 * App-side HID connection control for the settings page / drawer.
 * Uses the same transport implementations and the same process-wide
 * session slot as script `hidEvent` — no second connection stack.
 */
object HidConnectionManager {

    private val bridge by lazy { FeatureAppWiring.createHidBridge() }

    val isIncluded: Boolean get() = BuildConfig.FEATURE_HID

    fun status(): Map<String, Any?> = bridge.status()

    fun isConnected(): Boolean = bridge.isConnected()

    /** Blocking connect; call off the main thread. */
    fun connect(context: Context, settings: HidConnectionSettings): Boolean {
        HidConnectionSettingsStore.saveUser(context, settings)
        val map = settings.toConfigMap().toMutableMap()
        // Persisted setOffset applies to app-side connects too.
        val offset = context.getSharedPreferences("hid_offset", Context.MODE_PRIVATE)
        map["offsetX"] = offset.getInt("offsetX", 0)
        map["offsetY"] = offset.getInt("offsetY", 0)
        return bridge.connectFromApp(map)
    }

    fun disconnect(): Boolean = bridge.close()

    fun statusText(): String {
        if (!isIncluded) return "未包含 HID 功能"
        val s = status()
        return when {
            s["connecting"] == true -> "连接中…"
            s["connected"] == true -> "已连接（${transportLabel(s["transport"] as? String)}）"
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
