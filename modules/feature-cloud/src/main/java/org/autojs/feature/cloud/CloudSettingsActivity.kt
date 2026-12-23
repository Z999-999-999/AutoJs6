package org.autojs.feature.cloud

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.autojs.feature.api.CloudConnectionSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 云控设置页： host-app drawer entry and packaged-app (inrt) settings
 * entry share this page. Shows connection state, current task and
 * queue, and edits the effective settings (pre-filled from user
 * settings > packaging preset). Manual connect/disconnect here wins
 * over auto-start/boot-start until changed again.
 *
 * Plain Activity + programmatic views (like the feature modules'
 * no-dependency rule); no appcompat needed.
 */
class CloudSettingsActivity : Activity() {

    private lateinit var statusView: TextView
    private lateinit var serverUrlInput: EditText
    private lateinit var tokenInput: EditText
    private lateinit var pairingInput: EditText
    private lateinit var deviceNameInput: EditText
    private lateinit var groupInput: EditText
    private lateinit var heartbeatInput: EditText
    private lateinit var autoStartCheck: CheckBox
    private lateinit var bootStartCheck: CheckBox
    private lateinit var foregroundCheck: CheckBox
    private lateinit var connectButton: Button
    private lateinit var taskListView: LinearLayout
    private lateinit var headerView: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, REFRESH_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "云控"
        CloudRuntime.ensureInitialized(this)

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
        fun check(text: String) = CheckBox(this).apply { this.text = text }

        headerView = TextView(this).apply { textSize = 18f }
        root.addView(headerView)
        statusView = TextView(this).apply { textSize = 16f }
        root.addView(statusView)
        root.addView(label("任务列表（最近接收）"))
        taskListView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(taskListView)

        val settings = CloudSettings.loadEffective(this)
        val preset = CloudSettings.loadPreset(this)
        val user = CloudSettings.loadUser(this)
        root.addView(label(
            when {
                user != null -> "当前设置来源：本机保存（覆盖打包预设）"
                preset != null -> "当前设置来源：打包预设（修改保存后以本机为准）"
                else -> "尚未配置：填写中控地址后连接"
            } + "\n设备 ID：" + CloudSettings.deviceId(this),
        ))

        root.addView(label("中控地址（手机端发起连接）"))
        serverUrlInput = input("ws://172.16.100.211:8766").apply {
            setText(settings.serverUrl)
        }
        root.addView(serverUrlInput)

        val pairedOwner = CloudSettings.pairedOwner(this)
        val hasDeviceToken = CloudSettings.loadDeviceToken(this).isNotEmpty()
        root.addView(label(
            if (hasDeviceToken) {
                "已配对" + (if (pairedOwner.isNotEmpty()) "（用户 $pairedOwner）" else "") +
                    "，设备 token 自动续期，无需再填配对码"
            } else {
                "未配对：在中控面板生成配对码后填入"
            },
        ))
        root.addView(label("配对码（首次配对/换用户后台时填）"))
        pairingInput = input("如 AB3K9XYZ").apply { setText(settings.pairingCode) }
        root.addView(pairingInput)
        root.addView(Button(this).apply {
            text = "重新配对（清除本机设备 token）"
            setOnClickListener {
                CloudSettings.clearDeviceToken(this@CloudSettingsActivity)
                pairingInput.setText("")
                Toast.makeText(
                    this@CloudSettingsActivity,
                    "已清除，填新地址+配对码后保存并连接",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        })

        root.addView(label("高级：旧共享 Token（可空，兼容旧方式）"))
        tokenInput = input("token").apply { setText(settings.token) }
        root.addView(tokenInput)

        root.addView(label("设备名（可空，默认型号+后缀）"))
        deviceNameInput = input(CloudSettings.defaultDeviceName(this)).apply {
            setText(settings.deviceName)
        }
        root.addView(deviceNameInput)

        root.addView(label("分组（可空，如 douyin-a）"))
        groupInput = input("group").apply { setText(settings.group) }
        root.addView(groupInput)

        root.addView(label("心跳间隔 ms（5000–120000，默认 15000）"))
        heartbeatInput = input("15000").apply {
            setText(settings.heartbeatMs.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        root.addView(heartbeatInput)

        autoStartCheck = check("应用启动自动连接").apply { isChecked = settings.autoStart }
        root.addView(autoStartCheck)
        bootStartCheck = check("开机自动连接（首次安装需手动打开一次应用）").apply {
            isChecked = settings.bootStart
        }
        root.addView(bootStartCheck)
        foregroundCheck = check("前台服务保活（常驻通知，推荐）").apply {
            isChecked = settings.foregroundService
        }
        root.addView(foregroundCheck)

        connectButton = Button(this).apply {
            text = "保存并连接"
            setOnClickListener { saveAndConnect() }
        }
        root.addView(connectButton)
        root.addView(Button(this).apply {
            text = "断开连接"
            setOnClickListener {
                CloudRuntime.disconnect(this@CloudSettingsActivity)
                refreshStatus()
            }
        })

        root.addView(Button(this).apply {
            text = "忽略电池优化（长驻推荐）"
            setOnClickListener { requestIgnoreBatteryOptimizations() }
        })

        root.addView(label(
            "说明：连接后中控可下发 JS 任务在本机串行执行；" +
                "手动断开后自动/开机连接暂停，直到再次手动连接。",
        ))

        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        })
        requestNotificationPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        handler.post(refreshRunnable)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    private fun refreshStatus() {
        val task = CloudRuntime.currentTask()
        val since = CloudRuntime.connectedSinceMs
        val sinceText = if (CloudRuntime.isConnected && since > 0) {
            "\n连接于 " + SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(since))
        } else {
            ""
        }
        val taskText = when {
            task != null -> "\n当前任务：${task.task.name}（${task.task.taskId}）" +
                (task.progress?.let { " · ${(it * 100).toInt()}%" } ?: "")
            CloudRuntime.queuedCount() > 0 -> "\n排队任务：${CloudRuntime.queuedCount()} 个"
            else -> ""
        }
        val errorText = CloudRuntime.lastError?.let { "\n最近错误：$it" } ?: ""
        statusView.text = "状态：" + CloudRuntime.statusText() + sinceText + taskText + errorText
        val settingsNow = CloudSettings.loadEffective(this)
        val deviceLabel = settingsNow.deviceName.ifBlank {
            CloudSettings.defaultDeviceName(this)
        }
        headerView.text = deviceLabel + " · " + CloudSettings.deviceId(this) +
            " · " + if (CloudRuntime.isConnected) "网络正常" else "未连接"
        renderTaskList()
    }

    private fun renderTaskList() {
        val records = CloudRuntime.taskRecords().take(30)
        taskListView.removeAllViews()
        if (records.isEmpty()) {
            taskListView.addView(TextView(this).apply {
                text = "暂无任务，中控下发后显示在这里"
                textSize = 14f
            })
            return
        }
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        fun timeText(ms: Long) = if (ms > 0) fmt.format(Date(ms)) else "-"
        for (record in records) {
            val icon = when (record.status) {
                CloudTaskQueue.Status.SUCCEEDED -> "✓ 成功"
                CloudTaskQueue.Status.FAILED, CloudTaskQueue.Status.TIMEOUT -> "✗ 失败"
                CloudTaskQueue.Status.RUNNING -> "▶ 运行中"
                CloudTaskQueue.Status.QUEUED -> "… 等待中"
                CloudTaskQueue.Status.STOPPED -> "■ 已停止"
            }
            val scheduleText = if (record.task.scheduleType.isNotEmpty()) {
                "\n定时：" + record.task.scheduleType +
                    (if (record.task.scheduleEnabled) "（启用）" else "（停用）") +
                    " · 下次 " + timeText(record.task.scheduleNextRunAt)
            } else {
                ""
            }
            taskListView.addView(TextView(this).apply {
                text = record.task.name + "  " + icon +
                    "\n任务ID：" + record.task.taskId +
                    "\n接收 " + timeText(record.enqueuedAtMs) +
                    " · 开始 " + timeText(record.startedAtMs) +
                    " · 结束 " + timeText(record.finishedAtMs) +
                    scheduleText
                textSize = 14f
                setPadding(0, 8, 0, 8)
            })
        }
    }

    private fun saveAndConnect() {
        // Always save + (re)connect with the fields as shown, even
        // while reconnecting with stale settings.
        var serverUrl = serverUrlInput.text.toString().trim()
            .replace("：", ":").replace("。", ".").replace("，", ",")
            .replace(" ", "")
        if (serverUrl.isNotEmpty() && !serverUrl.contains("://")) {
            serverUrl = "ws://$serverUrl"
        }
        serverUrlInput.setText(serverUrl)
        if (serverUrl.isEmpty()) {
            Toast.makeText(this, "请先填写中控地址", Toast.LENGTH_SHORT).show()
            return
        }
        val heartbeatMs = heartbeatInput.text.toString().toLongOrNull()
            ?.coerceIn(
                CloudConnectionSettings.MIN_HEARTBEAT_MS,
                CloudConnectionSettings.MAX_HEARTBEAT_MS,
            )
            ?: CloudConnectionSettings.DEFAULT_HEARTBEAT_MS
        CloudSettings.saveUser(
            this,
            CloudConnectionSettings(
                serverUrl = serverUrl,
                token = tokenInput.text.toString().trim(),
                pairingCode = pairingInput.text.toString().trim().uppercase(),
                deviceName = deviceNameInput.text.toString().trim(),
                group = groupInput.text.toString().trim(),
                autoStart = autoStartCheck.isChecked,
                bootStart = bootStartCheck.isChecked,
                foregroundService = foregroundCheck.isChecked,
                heartbeatMs = heartbeatMs,
            ),
        )
        CloudRuntime.connect(this)
        refreshStatus()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    private fun requestIgnoreBatteryOptimizations() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName"),
                ),
            )
        }.onFailure {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    companion object {
        private const val REFRESH_MS = 1_000L
    }
}
