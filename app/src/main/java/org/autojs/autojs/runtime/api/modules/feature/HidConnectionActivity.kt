package org.autojs.autojs.runtime.api.modules.feature

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.autojs.feature.api.HidConnectionSettings
import kotlin.concurrent.thread

/**
 * HID 连接设置页 (设计稿 p5, 低饱和青绿 Material3): host app drawer
 * entry and packaged-app (inrt) settings entry share this page.
 * USB App 通道 / WS 远程 / 蓝牙 BLE 分段选择, 每通道独立状态+时长+
 * 断开原因, 禁用写明原因. All logic/IDs preserved: settings persist
 * and become defaults for script `hidEvent.init()` without arguments;
 * script explicit params win. No AOA activation/injection from here
 * beyond the existing connect flow.
 */
class HidConnectionActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var urlInput: EditText
    private lateinit var tokenInput: EditText
    private lateinit var deviceInput: EditText
    private lateinit var connectButton: Button
    private lateinit var disconnectButton: Button
    private lateinit var connectHint: TextView
    private var selectedTransport: String = "usb"
    private val segmentButtons = mutableMapOf<String, Button>()
    private val channelViews = mutableMapOf<String, TextView>()
    private val fieldGroups = mutableMapOf<String, LinearLayout>()

    private val transports = listOf("usb", "network", "ble")
    private val transportLabels = listOf("USB 直连", "WS 远程", "蓝牙 BLE")

    // ---- design tokens (same palette as cloud page, dark-aware) ----
    private val night: Boolean
        get() = (resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private fun c(light: String, dark: String): Int =
        Color.parseColor(if (night) dark else light)
    private val colBg get() = c("#F1F5F2", "#101714")
    private val colCard get() = c("#FFFFFF", "#18211D")
    private val colPrimary get() = c("#17211E", "#E6EFEB")
    private val colSecondary get() = c("#5D6D67", "#9DB0A8")
    private val colHint get() = c("#7A877F", "#7E9189")
    private val colInput get() = c("#E3EAE6", "#22302A")
    private val colAccent get() = c("#14746A", "#5FB8AA")
    private val colAccentDark get() = c("#0D5C54", "#5FB8AA")
    private val colSelected get() = c("#D7EBE5", "#1E3833")
    private val colGreen get() = c("#2E7D4F", "#7BC796")
    private val colAmber get() = c("#B7791F", "#E0B45C")
    private val colRed get() = c("#B3403A", "#E08A84")
    private val colRedBg get() = c("#F6E0DE", "#3A2422")

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, radiusPx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = radiusPx.toFloat()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "HID 连接"

        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(colBg)
        }
        fun titleView(text: String, sub: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), 0, 0, dp(8))
            addView(TextView(this@HidConnectionActivity).apply {
                this.text = text; textSize = 20f
                typeface = Typeface.DEFAULT_BOLD; setTextColor(colPrimary)
            })
            addView(TextView(this@HidConnectionActivity).apply {
                this.text = sub; textSize = 12f; setTextColor(colSecondary)
                setPadding(0, dp(2), 0, 0)
            })
        }
        fun card(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(colCard, dp(18))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }
        fun section(text: String) = TextView(this).apply {
            this.text = text; textSize = 15f
            typeface = Typeface.DEFAULT_BOLD; setTextColor(colPrimary)
            setPadding(dp(4), dp(8), 0, dp(8))
        }
        fun label(text: String) = TextView(this).apply {
            this.text = text; textSize = 13f; setTextColor(colSecondary)
            setPadding(dp(4), dp(10), 0, dp(6))
        }
        fun hint(text: String) = TextView(this).apply {
            this.text = text; textSize = 12f; setTextColor(colHint)
            setLineSpacing(0f, 1.3f); setPadding(dp(4), dp(6), dp(4), dp(2))
        }
        fun input(hintText: String) = EditText(this).apply {
            hint = hintText; setSingleLine(true); textSize = 15f
            setTextColor(colPrimary); setHintTextColor(colHint)
            background = rounded(colInput, dp(14))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        fun primaryButton(text: String) = Button(this).apply {
            this.text = text; textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE); background = rounded(colAccent, dp(999))
            setPadding(0, dp(12), 0, dp(12)); minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        fun ghostButton(text: String, danger: Boolean = false) = Button(this).apply {
            this.text = text; textSize = 15f
            setTextColor(if (danger) colRed else colAccentDark)
            background = rounded(if (danger) colRedBg else colSelected, dp(999))
            setPadding(0, dp(12), 0, dp(12)); minHeight = dp(48)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        root.addView(titleView("HID 连接", "键盘鼠标与触摸注入 · 手机端发起连接"))

        // ---- status card: overall + per-channel rows ----
        val statusCard = card()
        statusView = TextView(this).apply {
            textSize = 15f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(colPrimary)
        }
        statusCard.addView(statusView)
        for ((i, t) in transports.withIndex()) {
            val row = TextView(this).apply {
                textSize = 13f; setTextColor(colSecondary)
                setPadding(0, dp(6), 0, 0)
                contentDescription = "${transportLabels[i]}通道状态"
            }
            channelViews[t] = row
            statusCard.addView(row)
        }
        root.addView(statusCard)

        if (!HidConnectionManager.isIncluded) {
            statusView.text = "此应用未包含 HID 功能（打包时未勾选 HID）"
            setContentView(ScrollView(this).apply {
                setBackgroundColor(colBg); addView(root)
            })
            return
        }

        val settings = HidConnectionSettingsStore.loadEffective(this)
        val preset = HidConnectionSettingsStore.loadPreset(this)
        val user = HidConnectionSettingsStore.loadUser(this)
        selectedTransport = settings.transport.takeIf { it in transports } ?: "usb"

        // ---- 连接方式: segmented USB / WS / 蓝牙 ----
        root.addView(section("连接方式"))
        val modeCard = card()
        val segment = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(colInput, dp(999))
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        for ((i, t) in transports.withIndex()) {
            val btn = Button(this).apply {
                text = transportLabels[i]; textSize = 13f
                minHeight = dp(40); minimumHeight = dp(40)
                setPadding(dp(4), dp(8), dp(4), dp(8))
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                )
                contentDescription = "选择${transportLabels[i]}"
                setOnClickListener { selectTransport(t) }
            }
            segmentButtons[t] = btn
            segment.addView(btn)
        }
        modeCard.addView(segment)

        // per-mode fields, only the selected mode's group shows
        val usbGroup = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        usbGroup.addView(hint(
            "USB App 通道走数据线 bulk 通道，与 HID 注入是两回事；" +
                "连接时会弹出配件权限框，请在手机上点允许（勾选默认后自动打开）。"))
        fieldGroups["usb"] = usbGroup; modeCard.addView(usbGroup)

        val wsGroup = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wsGroup.addView(label("WS 中控地址（WS 远程模式）"))
        urlInput = input("ws://172.16.100.211:8765").apply { setText(settings.centerUrl) }
        wsGroup.addView(urlInput)
        wsGroup.addView(label("令牌 Token（WS 远程模式，可空）"))
        tokenInput = input("token").apply {
            setText(settings.token)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        wsGroup.addView(tokenInput)
        fieldGroups["network"] = wsGroup; modeCard.addView(wsGroup)

        val bleGroup = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bleGroup.addView(label("蓝牙设备名（蓝牙 BLE 模式）"))
        deviceInput = input("设备名").apply { setText(settings.deviceName) }
        bleGroup.addView(deviceInput)
        bleGroup.addView(hint("蓝牙需在真机旁配对 BLE HID 盒/主控，未配对时连接会失败并显示原因。"))
        fieldGroups["ble"] = bleGroup; modeCard.addView(bleGroup)

        modeCard.addView(hint(buildString {
            append("脚本 hidEvent.init() 不传参时使用这里的设置；脚本显式传参优先。")
            append("\n优先级：脚本传参 > 本机设置 > 打包预设。")
            if (preset != null && user == null) {
                append("\n当前为打包预设值，修改保存后以本机设置为准。")
            }
        }))
        root.addView(modeCard)

        // ---- 连接操作 ----
        root.addView(section("连接操作"))
        val opCard = card()
        connectButton = primaryButton("连接").apply {
            setOnClickListener { onConnectClicked() }
        }
        opCard.addView(connectButton)
        disconnectButton = ghostButton("断开连接", danger = true).apply {
            setOnClickListener {
                thread {
                    HidConnectionManager.disconnect()
                    runOnUiThread { refreshStatus() }
                }
            }
        }
        opCard.addView(disconnectButton)
        connectHint = hint("")
        opCard.addView(connectHint)
        root.addView(opCard)

        // ---- 设备标识与自动连接 ----
        root.addView(section("设备标识与自动连接"))
        val idCard = card()
        idCard.addView(label("本机设备名（上报主控区分设备，可空=型号+标识）"))
        val deviceLabelInput = input(HidConnectionManager.deviceIdentity(this)).apply {
            setText(HidConnectionManager.deviceLabel(this@HidConnectionActivity))
        }
        idCard.addView(deviceLabelInput)
        idCard.addView(hint("设备唯一编号 …" +
            HidConnectionManager.hardwareId(this).takeLast(8) +
            "（与云控编号同源，面板同一物理设备只显示一行）"))
        val autoConnectCheck = CheckBox(this).apply {
            text = "主控请求时自动连接 App 通道（USB 配件接入自动连）"
            textSize = 14f; setTextColor(colPrimary)
            setPadding(dp(4), dp(10), 0, dp(6))
            isChecked = HidConnectionManager.autoConnectEnabled(this@HidConnectionActivity)
            setOnCheckedChangeListener { _, checked ->
                HidConnectionManager.setAutoConnectEnabled(this@HidConnectionActivity, checked)
            }
        }
        idCard.addView(autoConnectCheck)
        idCard.addView(ghostButton("保存设置").apply {
            setOnClickListener {
                HidConnectionSettingsStore.saveUser(this@HidConnectionActivity, currentSettings())
                HidConnectionManager.setDeviceLabel(
                    this@HidConnectionActivity, deviceLabelInput.text.toString())
                Toast.makeText(this@HidConnectionActivity, "已保存", Toast.LENGTH_SHORT).show()
                refreshStatus()
            }
        })
        root.addView(idCard)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(colBg); addView(root)
        })
        selectTransport(selectedTransport)
        refreshStatus()
    }

    private fun selectTransport(t: String) {
        selectedTransport = t
        for ((key, btn) in segmentButtons) {
            val on = key == t
            btn.background = rounded(if (on) colCard else Color.TRANSPARENT, dp(999))
            btn.setTextColor(if (on) colAccentDark else colSecondary)
            btn.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        for ((key, group) in fieldGroups) {
            group.visibility = if (key == t) View.VISIBLE else View.GONE
        }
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
        transport = selectedTransport,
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
        val text = "状态：${HidConnectionManager.statusText()}"
        if (statusView.text.toString() != text) statusView.text = text
        val s = runCatching { HidConnectionManager.status() }.getOrDefault(emptyMap())
        val active = s["transport"] as? String
        val connected = s["connected"] == true
        val reconnecting = s["reconnecting"] == true || s["connecting"] == true
        val connectedAt = (s["connectedAtMs"] as? Number)?.toLong() ?: 0
        for ((i, t) in transports.withIndex()) {
            val row = channelViews[t] ?: continue
            val (dot, state, color) = when {
                t == active && connected -> {
                    val dur = if (connectedAt > 0) {
                        val sec = (System.currentTimeMillis() - connectedAt) / 1000
                        " · 已连接 ${sec / 3600}时${sec % 3600 / 60}分${sec % 60}秒"
                    } else ""
                    Triple("●", "已连接$dur", colGreen)
                }
                t == active && reconnecting ->
                    Triple("●", "连接/重连中…", colAmber)
                t == active && s["error"] != null ->
                    Triple("●", "未连接：${s["error"]}", colRed)
                else -> Triple("○", "未连接（同一时刻一条通道）", colSecondary)
            }
            val line = "$dot ${transportLabels[i]}：$state"
            if (row.text.toString() != line) {
                row.text = line
                row.setTextColor(color)
            }
        }
        if (::connectButton.isInitialized) {
            // Disabled controls state their reason (connectHint).
            connectButton.isEnabled = !connected
            connectButton.alpha = if (connected) 0.45f else 1f
            disconnectButton.isEnabled = connected || reconnecting
            disconnectButton.alpha = if (connected || reconnecting) 1f else 0.45f
            val hintText = when {
                connected -> "已连接：切换通道或重新连接前请先断开。"
                reconnecting -> "正在连接/重连中，可点「断开连接」取消。"
                else -> "未连接：选好连接方式后点「连接」；「断开连接」在未连接时不可用。"
            }
            if (::connectHint.isInitialized &&
                connectHint.text.toString() != hintText) {
                connectHint.text = hintText
            }
        }
    }

    private companion object {
        const val REQUEST_BLE_PERMISSIONS = 1001
    }
}
