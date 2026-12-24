package org.autojs.autojs.runtime.api.modules.feature

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.autojs.feature.api.HidConnectionSettings
import kotlin.concurrent.thread

/**
 * HID 连接设置页: host app drawer entry and packaged-app (inrt)
 * settings entry share this page. All three transports are
 * phone-initiated, so the mode/address is chosen here on the phone:
 * USB App 通道 / WS 远程 / 蓝牙 BLE, with connect/disconnect and live
 * status. Settings persist (SharedPreferences) and become the
 * defaults for script `hidEvent.init()` without arguments.
 */
class HidConnectionActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var transportSpinner: Spinner
    private lateinit var urlInput: EditText
    private lateinit var tokenInput: EditText
    private lateinit var deviceInput: EditText
    private lateinit var connectButton: Button

    private val transports = listOf("usb", "network", "ble")
    private val transportLabels = listOf("USB App 通道", "WS 远程", "蓝牙 BLE")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "HID 连接"

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun label(text: String) = TextView(this).apply {
            this.text = text
            textSize = 14f
            setPadding(0, pad / 2, 0, pad / 4)
        }
        fun input(hint: String) = EditText(this).apply {
            this.hint = hint
            setSingleLine(true)
        }

        statusView = TextView(this).apply { textSize = 16f }
        root.addView(statusView)

        if (!HidConnectionManager.isIncluded) {
            statusView.text = "此应用未包含 HID 功能（打包时未勾选 HID）"
            setContentView(ScrollView(this).apply { addView(root) })
            return
        }

        val settings = HidConnectionSettingsStore.loadEffective(this)
        val preset = HidConnectionSettingsStore.loadPreset(this)
        val user = HidConnectionSettingsStore.loadUser(this)

        root.addView(label("【连接方式】"))
        root.addView(label("连接模式（手机端发起连接）"))
        transportSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@HidConnectionActivity,
                android.R.layout.simple_spinner_dropdown_item,
                transportLabels,
            )
            setSelection(transports.indexOf(settings.transport).coerceAtLeast(0))
        }
        root.addView(transportSpinner)

        root.addView(label("WS 中控地址（WS 远程模式）"))
        urlInput = input("ws://172.16.100.211:8765").apply { setText(settings.centerUrl) }
        root.addView(urlInput)

        root.addView(label("Token（WS 远程模式，可空）"))
        tokenInput = input("token").apply { setText(settings.token) }
        root.addView(tokenInput)

        root.addView(label("蓝牙设备名（蓝牙 BLE 模式）"))
        deviceInput = input("设备名").apply { setText(settings.deviceName) }
        root.addView(deviceInput)

        val hint = TextView(this).apply {
            text = buildString {
                append("USB 模式连接时会弹出配件权限框，请在手机上点允许（勾选默认后自动打开）。")
                append("\n脚本 hidEvent.init() 不传参时使用这里的设置；脚本显式传参优先。")
                if (preset != null && user == null) {
                    append("\n当前为打包预设值，修改保存后以本机设置为准。")
                }
            }
            textSize = 13f
            setPadding(0, pad / 2, 0, pad / 2)
        }
        root.addView(hint)

        root.addView(label("【连接操作】"))
        connectButton = Button(this).apply {
            text = "连接"
            setOnClickListener { onConnectClicked() }
        }
        root.addView(connectButton)

        root.addView(Button(this).apply {
            text = "断开"
            setOnClickListener {
                thread {
                    HidConnectionManager.disconnect()
                    runOnUiThread { refreshStatus() }
                }
            }
        })

        root.addView(label("【设备标识与自动连接】"))
        root.addView(label("本机设备名（上报主控区分设备，可空=型号+标识）"))
        val deviceLabelInput = input(HidConnectionManager.deviceIdentity(this)).apply {
            setText(HidConnectionManager.deviceLabel(this@HidConnectionActivity))
        }
        root.addView(deviceLabelInput)

        val autoConnectCheck = android.widget.CheckBox(this).apply {
            text = "主控请求时自动连接 App 通道（USB 配件接入自动连）"
            isChecked = HidConnectionManager.autoConnectEnabled(this@HidConnectionActivity)
            setOnCheckedChangeListener { _, checked ->
                HidConnectionManager.setAutoConnectEnabled(this@HidConnectionActivity, checked)
            }
        }
        root.addView(autoConnectCheck)

        root.addView(Button(this).apply {
            text = "保存设置"
            setOnClickListener {
                HidConnectionSettingsStore.saveUser(this@HidConnectionActivity, currentSettings())
                HidConnectionManager.setDeviceLabel(
                    this@HidConnectionActivity, deviceLabelInput.text.toString())
                Toast.makeText(this@HidConnectionActivity, "已保存", Toast.LENGTH_SHORT).show()
                refreshStatus()
            }
        })

        setContentView(ScrollView(this).apply { addView(root) })
        refreshStatus()
    }

    private val refreshHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (HidConnectionManager.isIncluded) refreshStatus()
            refreshHandler.postDelayed(this, 1_000)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::statusView.isInitialized && HidConnectionManager.isIncluded) refreshStatus()
        refreshHandler.postDelayed(refreshRunnable, 1_000)
    }

    override fun onPause() {
        refreshHandler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    private fun currentSettings(): HidConnectionSettings = HidConnectionSettings(
        transport = transports[transportSpinner.selectedItemPosition],
        centerUrl = urlInput.text.toString().trim(),
        token = tokenInput.text.toString().trim(),
        deviceName = deviceInput.text.toString().trim(),
    )

    private fun onConnectClicked() {
        val settings = currentSettings()
        // BLE scan/connect are runtime permissions on Android 12+; the
        // transport itself only fails readably, so ask here where there
        // is an Activity. Granting resumes the connect automatically.
        if (settings.transport == "ble" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val missing = listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), REQUEST_BLE_PERMISSIONS)
                Toast.makeText(this, "请先允许蓝牙扫描/连接权限", Toast.LENGTH_LONG).show()
                return
            }
        }
        connectButton.isEnabled = false
        statusView.text = if (settings.transport == "usb") {
            "连接中…（等待手机确认配件权限弹窗）"
        } else {
            "连接中…"
        }
        thread {
            val ok = runCatching { HidConnectionManager.connect(this, settings) }
                .getOrDefault(false)
            runOnUiThread {
                connectButton.isEnabled = true
                if (!ok) {
                    Toast.makeText(
                        this,
                        "连接失败：${HidConnectionManager.status()["error"] ?: "未知错误"}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
                refreshStatus()
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_BLE_PERMISSIONS) return
        if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
            onConnectClicked()
        } else {
            Toast.makeText(this, "蓝牙权限未允许，无法连接 BLE HID", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshStatus() {
        statusView.text = "状态：${HidConnectionManager.statusText()}"
        if (::connectButton.isInitialized) {
            connectButton.visibility =
                if (HidConnectionManager.isConnected()) View.GONE else View.VISIBLE
        }
    }

    private companion object {
        const val REQUEST_BLE_PERMISSIONS = 1001
    }
}
