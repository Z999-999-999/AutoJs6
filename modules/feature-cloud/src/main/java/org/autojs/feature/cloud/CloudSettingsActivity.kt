package org.autojs.feature.cloud

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.autojs.feature.api.CloudConnectionSettings
import org.autojs.feature.api.FeatureStatusProviders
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
    private lateinit var headerSubView: TextView
    private lateinit var connBadge: TextView
    private lateinit var taskCountView: TextView
    private lateinit var settingsDrawerView: LinearLayout
    private var settingsDialog: Dialog? = null
    private var lastListSignature: String = ""
    private val statusDots = mutableMapOf<String, View>()
    private val statusSuffixes = mutableMapOf<String, TextView>()
    private val chipLastTapMs = mutableMapOf<String, Long>()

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

        val pad = dp(16)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
            setBackgroundColor(COLOR_BG)
        }
        fun label(text: String) = TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(COLOR_SECONDARY)
            setPadding(dp(4), dp(14), 0, dp(6))
        }
        fun input(hint: String) = EditText(this).apply {
            this.hint = hint
            setSingleLine(true)
            textSize = 15f
            setTextColor(COLOR_PRIMARY)
            setHintTextColor(COLOR_HINT)
            background = rounded(COLOR_INPUT_BG, dp(14))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        fun check(text: String) = CheckBox(this).apply {
            this.text = text
            textSize = 15f
            setTextColor(COLOR_PRIMARY)
            setPadding(dp(4), dp(8), 0, dp(8))
        }
        fun sectionTitle(text: String, summary: String = "") = TextView(this).apply {
            tag = "section:$text"
            this.text = text
            // summary shown on the folded header (design p3): 不展开
            // 也知道配了什么. Stored in contentDescription, rendered
            // by the fold logic below.
            contentDescription = summary
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(COLOR_PRIMARY)
            background = rounded(COLOR_CARD, dp(16))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        // ---- header: title + overflow (⋮) to app settings / log ----
        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, 0, dp(6))
        }
        headerBar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
            )
            addView(TextView(this@CloudSettingsActivity).apply {
                text = "云控"
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(COLOR_PRIMARY)
            })
            addView(TextView(this@CloudSettingsActivity).apply {
                text = "双击顶部状态区进入设置"
                textSize = 11.5f
                setTextColor(COLOR_SECONDARY)
            })
        })
        headerBar.addView(Button(this).apply {
            text = "⚙ 设置"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = rounded(COLOR_ACCENT, dp(999))
            setPadding(dp(14), dp(4), dp(14), dp(4))
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { showSettingsDrawer() }
        })
        root.addView(headerBar)
        root.addView(buildStatusChipsBar())
        root.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(8),
            )
        })

        // ---- status card ----
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(COLOR_DEVICE_BG, dp(18))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            elevation = dp(2).toFloat()
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerView = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#EAF4F0"))
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
            )
        }
        connBadge = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        headerRow.addView(headerView)
        headerRow.addView(connBadge)
        statusCard.addView(headerRow)
        headerSubView = TextView(this).apply {
            textSize = 11f
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.parseColor("#9FC6BC"))
            setPadding(0, dp(4), 0, 0)
        }
        statusCard.addView(headerSubView)
        statusView = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#D7EBE5"))
            setLineSpacing(0f, 1.2f)
            setPadding(0, dp(4), 0, 0)
        }
        statusCard.addView(statusView)
        root.addView(statusCard)

        // ---- task header row: title + count + settings (drawer) ----
        val taskHeaderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(10), 0, dp(6))
        }
        taskHeaderRow.addView(TextView(this).apply {
            text = "任务"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(COLOR_PRIMARY)
        })
        taskCountView = TextView(this).apply {
            textSize = 13f
            setTextColor(COLOR_SECONDARY)
            setPadding(dp(8), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
            )
        }
        taskHeaderRow.addView(taskCountView)
        root.addView(taskHeaderRow)

        // Task list scrolls in the remaining space; the status card
        // above stays fixed however many tasks arrive.
        taskListView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, pad)
        }
        root.addView(ScrollView(this).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
            )
            addView(taskListView)
        })

        // ---- settings live in a bottom drawer, off the main page ----
        val settingsRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedTop(COLOR_BG, dp(28))
            setPadding(pad, dp(10), pad, pad * 2)
        }
        // grab handle
        settingsRoot.addView(View(this).apply {
            background = rounded(COLOR_GRAY_BG, dp(999))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(6)
            }
        })
        val drawerHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        drawerHeader.addView(TextView(this).apply {
            text = "云控设置"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(COLOR_PRIMARY)
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
            )
        })
        drawerHeader.addView(Button(this).apply {
            text = "关闭"
            textSize = 14f
            setTextColor(COLOR_SECONDARY)
            background = rounded(COLOR_INPUT_BG, dp(999))
            setPadding(dp(16), dp(6), dp(16), dp(6))
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { settingsDialog?.dismiss() }
        })
        settingsRoot.addView(drawerHeader)
        // From here on, "root" additions for settings go to the drawer.

        val settings = CloudSettings.loadEffective(this)
        val preset = CloudSettings.loadPreset(this)
        val user = CloudSettings.loadUser(this)
        settingsRoot.addView(label(
            when {
                user != null -> "当前设置来源：本机保存（覆盖打包预设）"
                preset != null -> "当前设置来源：打包预设（修改保存后以本机为准）"
                else -> "尚未配置：填写中控地址后连接"
            } + "\n设备唯一编号：" + CloudSettings.hardwareId(this) + "\n应用连接 ID：" + CloudSettings.deviceId(this),
        ))

        settingsRoot.addView(sectionTitle("连接与配对", "地址 + 配对码"))
        settingsRoot.addView(label("中控地址（手机端发起连接）"))
        serverUrlInput = input("ws://172.16.100.211:8766").apply {
            setText(settings.serverUrl)
        }
        settingsRoot.addView(serverUrlInput)

        val pairedOwner = CloudSettings.pairedOwner(this)
        val hasDeviceToken = CloudSettings.loadDeviceToken(this).isNotEmpty()
        settingsRoot.addView(label(
            if (hasDeviceToken) {
                "已配对" + (if (pairedOwner.isNotEmpty()) "（用户 $pairedOwner）" else "") +
                    "，设备 token 自动续期，无需再填配对码"
            } else {
                "未配对：在中控面板生成配对码后填入"
            },
        ))
        settingsRoot.addView(label("配对码（首次配对/换用户后台时填）"))
        pairingInput = input("如 AB3K9XYZ").apply { setText(settings.pairingCode) }
        settingsRoot.addView(pairingInput)
        settingsRoot.addView(Button(this).apply {
            text = "重新配对（清除本机设备 token）"
            background = rounded(COLOR_INPUT_BG, dp(14))
            setTextColor(COLOR_PRIMARY)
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

        settingsRoot.addView(label("高级：旧共享 Token（可空，兼容旧方式）"))
        tokenInput = input("token").apply { setText(settings.token) }
        settingsRoot.addView(tokenInput)

        settingsRoot.addView(sectionTitle("设备标识", "名称 · 分组 · 编号"))
        settingsRoot.addView(label("设备名（可空，默认型号+后缀）"))
        deviceNameInput = input(CloudSettings.defaultDeviceName(this)).apply {
            setText(settings.deviceName)
        }
        settingsRoot.addView(deviceNameInput)

        settingsRoot.addView(label("分组（可空，如 douyin-a）"))
        groupInput = input("group").apply { setText(settings.group) }
        settingsRoot.addView(groupInput)

        settingsRoot.addView(sectionTitle("自动连接与保活", "心跳 5 秒 · 前台保活"))
        settingsRoot.addView(label("心跳间隔 ms（5000–120000，默认 5000）"))
        heartbeatInput = input("5000").apply {
            setText(settings.heartbeatMs.toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        settingsRoot.addView(heartbeatInput)

        autoStartCheck = check("应用启动自动连接").apply { isChecked = settings.autoStart }
        settingsRoot.addView(autoStartCheck)
        bootStartCheck = check("开机自动连接（首次安装需手动打开一次应用）").apply {
            isChecked = settings.bootStart
        }
        settingsRoot.addView(bootStartCheck)
        foregroundCheck = check("前台服务保活（常驻通知，推荐）").apply {
            isChecked = settings.foregroundService
        }
        settingsRoot.addView(foregroundCheck)

        settingsRoot.addView(sectionTitle("权限", "截图 · 电池白名单"))
        settingsRoot.addView(Button(this).apply {
            text = "申请截图权限（下发截图脚本前预授权）"
            background = rounded(COLOR_INPUT_BG, dp(14))
            setTextColor(COLOR_PRIMARY)
            setOnClickListener { requestScreenCapturePermission() }
        })

        settingsRoot.addView(Button(this).apply {
            text = "忽略电池优化（长驻推荐）"
            background = rounded(COLOR_INPUT_BG, dp(14))
            setTextColor(COLOR_PRIMARY)
            setOnClickListener { requestIgnoreBatteryOptimizations() }
        })

        settingsRoot.addView(sectionTitle("HID 连接", "USB / WS / 蓝牙"))
        settingsRoot.addView(label("USB App 通道 / WS 远程 / 蓝牙 BLE 三种模式，同一时刻一条通道；脚本可双通道故障转移"))
        settingsRoot.addView(Button(this).apply {
            text = "HID 连接设置"
            background = rounded(COLOR_INPUT_BG, dp(14))
            setTextColor(COLOR_PRIMARY)
            setOnClickListener {
                settingsDialog?.dismiss()
                openInrtPage("org.autojs.autojs.runtime.api.modules.feature.HidConnectionActivity")
            }
        })

        settingsRoot.addView(sectionTitle("输入法", "26 / 9 键 · 剪贴板 · 脚本模式"))
        settingsRoot.addView(label("双模式输入法需开启并设为默认，脚本模式不弹键盘"))
        settingsRoot.addView(Button(this).apply {
            text = "输入法设置"
            background = rounded(COLOR_INPUT_BG, dp(14))
            setTextColor(COLOR_PRIMARY)
            setOnClickListener {
                settingsDialog?.dismiss()
                openInrtPage("org.autojs.autojs.runtime.api.modules.feature.ImeSettingsActivity")
            }
        })

        settingsRoot.addView(sectionTitle("其他", "应用设置 · 日志"))
        settingsRoot.addView(Button(this).apply {
            text = "应用设置"
            background = rounded(COLOR_INPUT_BG, dp(14))
            setTextColor(COLOR_PRIMARY)
            setOnClickListener {
                settingsDialog?.dismiss()
                openInrtPage("org.autojs.autojs.inrt.SettingsActivity")
            }
        })
        settingsRoot.addView(Button(this).apply {
            text = "日志"
            background = rounded(COLOR_INPUT_BG, dp(14))
            setTextColor(COLOR_PRIMARY)
            setOnClickListener {
                settingsDialog?.dismiss()
                openInrtPage("org.autojs.autojs.inrt.LogActivity")
            }
        })

        settingsRoot.addView(label(
            "说明：连接后中控可下发 JS 任务在本机串行执行；" +
                "手动断开后自动/开机连接暂停，直到再次手动连接。",
        ))

        // 一级菜单(类型)默认折叠: 点标题展开/收起二级内容;
        // 连接与配对默认展开(最常用), 其余默认折叠不全部展开.
        run {
            var currentTitle: TextView? = null
            var currentGroup = mutableListOf<View>()
            fun flush() {
                val title = currentTitle ?: return
                val group = currentGroup.toList()
                val expandedDefault = (title.tag as? String)?.contains("连接与配对") == true
                var expanded = expandedDefault
                fun render() {
                    val base = (title.tag as String).removePrefix("section:")
                    val summary = title.contentDescription?.toString().orEmpty()
                    title.text = (if (expanded) "▾ " else "▸ ") + base +
                        if (!expanded && summary.isNotEmpty()) "    $summary" else ""
                    group.forEach { it.visibility = if (expanded) View.VISIBLE else View.GONE }
                }
                title.setOnClickListener { expanded = !expanded; render() }
                render()
            }
            for (i in 0 until settingsRoot.childCount) {
                val child = settingsRoot.getChildAt(i)
                val tag = child.tag as? String
                if (tag != null && tag.startsWith("section:")) {
                    flush()
                    currentTitle = child as TextView
                    currentGroup = mutableListOf()
                } else if (currentTitle != null) {
                    currentGroup.add(child)
                }
            }
            flush()
        }

        // 常驻底部操作栏: 保存并连接/断开不进折叠分组、不随滚动,
        // 键盘弹起时抽屉 resize 后仍贴底可见, 填完配对码直接点.
        connectButton = Button(this).apply {
            text = "保存并连接"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = rounded(COLOR_ACCENT, dp(999))
            setPadding(0, dp(14), 0, dp(14))
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
            )
            setOnClickListener { saveAndConnect() }
        }
        val drawerFooter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(COLOR_CARD)
            setPadding(pad, dp(10), pad, dp(14))
            addView(connectButton)
            addView(Button(this@CloudSettingsActivity).apply {
                text = "断开连接"
                background = rounded(COLOR_RED_BG, dp(999))
                setTextColor(COLOR_RED)
                setPadding(dp(18), dp(14), dp(18), dp(14))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { leftMargin = dp(10) }
                setOnClickListener {
                    CloudRuntime.disconnect(this@CloudSettingsActivity)
                    refreshStatus()
                }
            })
        }
        settingsDrawerView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ScrollView(this@CloudSettingsActivity).apply {
                isFillViewport = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
                )
                addView(settingsRoot)
            })
            addView(drawerFooter)
        }
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        )
        setContentView(root)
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

    /** Opens an inrt page by class name (feature module cannot depend on app). */
    private fun openInrtPage(className: String) {
        runCatching {
            startActivity(Intent().setClassName(packageName, className))
        }.onFailure {
            Toast.makeText(this, "无法打开该页面", Toast.LENGTH_SHORT).show()
        }
    }



    // ---- top status strip: design draft p2 .statstrip, exact ----
    // White radius18 card, 1dp #DDE5E0 border, padding 11/18dp, five
    // 23dp line icons (vector drawables from design ICONS paths,
    // stroke 1.8, #2C3A35) evenly spaced, no labels, no filled
    // circles. Status dot: 10dp, 2dp white border, absolute at icon
    // bottom-right outside (right:-4, bottom:-2). Double-tap jumps,
    // long-press explains. HID USB/WS suffix small below the icon.
    private fun buildStatusChipsBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(COLOR_CARD)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), COLOR_OUTLINE)
            }
            setPadding(dp(18), dp(11), dp(18), dp(11))
        }
        val items = listOf(
            "cloud" to "ic_stat_cloud", "hid" to "ic_stat_usb",
            "ime" to "ic_stat_kb", "capture" to "ic_stat_shot",
            "battery" to "ic_stat_batt",
        )
        for ((key, drawableName) in items) {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                )
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    val now = System.currentTimeMillis()
                    val last = chipLastTapMs[key] ?: 0L
                    if (now - last < 450) {
                        chipLastTapMs[key] = 0L
                        jumpToSetting(key)
                    } else {
                        chipLastTapMs[key] = now
                        Toast.makeText(
                            this@CloudSettingsActivity,
                            "双击跳转设置 · 长按看说明",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
            cell.contentDescription = when (key) {
                "cloud" -> "云控连接状态，双击跳转云控设置"
                "hid" -> "HID 连接状态，双击跳转 HID 连接页"
                "ime" -> "输入法状态，双击跳转输入法页"
                "capture" -> "截图权限状态，双击申请截图权限"
                else -> "电池白名单状态，双击去设置"
            }
            cell.setOnLongClickListener {
                val label = when (key) {
                    "cloud" -> "云控连接"; "hid" -> "HID 连接（USB/WS/蓝牙）"
                    "ime" -> "输入法（需设为默认）"; "capture" -> "截图权限"
                    else -> "电池白名单（忽略电池优化）"
                }
                Toast.makeText(
                    this@CloudSettingsActivity,
                    "$label：绿点正常，黄点待命/重连，红点未开启，双击跳转设置",
                    Toast.LENGTH_LONG,
                ).show()
                true
            }
            // Icon frame 27x25dp: 23dp icon at top-left, 10dp dot
            // overlapping its bottom-right corner, extending 4dp
            // right and 2dp below the icon (design right:-4,bottom:-2).
            val frame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(27), dp(25))
            }
            val iconRes = resources.getIdentifier(
                drawableName, "drawable", packageName,
            )
            frame.addView(ImageView(this).apply {
                if (iconRes != 0) setImageResource(iconRes)
                if (night) setColorFilter(Color.parseColor("#E6EFEB"))
                layoutParams = FrameLayout.LayoutParams(dp(23), dp(23)).apply {
                    gravity = Gravity.TOP or Gravity.START
                }
            })
            val dot = View(this).apply {
                background = statusDotDrawable(Color.parseColor("#C94A42"))
                layoutParams = FrameLayout.LayoutParams(dp(10), dp(10)).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                }
            }
            frame.addView(dot)
            statusDots[key] = dot
            cell.addView(frame)
            // Reserved 12dp row: HID suffix (USB/WS/蓝牙) sits below
            // the icon without shifting icon/dot; empty for others.
            val suffix = TextView(this).apply {
                textSize = 9f
                setTextColor(COLOR_SECONDARY)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(12),
                )
            }
            statusSuffixes[key] = suffix
            cell.addView(suffix)
            bar.addView(cell)
        }
        return bar
    }

    private fun statusDotDrawable(color: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(dp(2), COLOR_CARD)
        }

    private fun jumpToSetting(key: String) {
        when (key) {
            "cloud" -> showSettingsDrawer()
            "hid" -> openInrtPage(
                "org.autojs.autojs.runtime.api.modules.feature.HidConnectionActivity",
            )
            "ime" -> openInrtPage(
                "org.autojs.autojs.runtime.api.modules.feature.ImeSettingsActivity",
            )
            "capture" -> requestScreenCapturePermission()
            "battery" -> requestIgnoreBatteryOptimizations()
        }
    }

    private fun setChip(key: String, ok: Boolean, warn: Boolean = false, suffix: String = "") {
        val dot = statusDots[key] ?: return
        // Design dot colors: green #2E9E5B, yellow #E0A81E, red #C94A42.
        val color = when {
            ok -> Color.parseColor("#2E9E5B")
            warn -> Color.parseColor("#E0A81E")
            else -> Color.parseColor("#C94A42")
        }
        dot.background = statusDotDrawable(color)
        statusSuffixes[key]?.text = suffix.removePrefix("·")
    }

    private fun refreshStatusChips(cloudConnected: Boolean) {
        setChip("cloud", cloudConnected)
        // HID multi-mode: one live transport at a time; show which one,
        // amber while reconnecting, red when none. Sub-dots in status text.
        val hid = runCatching { FeatureStatusProviders.hidStatus?.invoke() }.getOrNull()
        val hidConnected = hid?.get("connected") == true
        val hidReconnecting = hid?.get("reconnecting") == true
        val transport = hid?.get("transport") as? String
        val transportName = when (transport) {
            "usb" -> "USB"; "network" -> "WS"; "ble" -> "蓝牙"; else -> ""
        }
        setChip(
            "hid", hidConnected, warn = hidReconnecting,
            suffix = if (transportName.isNotEmpty() && (hidConnected || hidReconnecting)) {
                "·$transportName"
            } else "",
        )
        val imeDefault = runCatching {
            val current = Settings.Secure.getString(
                contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD,
            ) ?: ""
            current.startsWith(packageName + "/")
        }.getOrDefault(false)
        setChip("ime", imeDefault)
        setChip("capture", ScreenCapturePreauth.isGranted())
        val batteryOk = runCatching {
            val pm = getSystemService(android.os.PowerManager::class.java)
            pm?.isIgnoringBatteryOptimizations(packageName) == true
        }.getOrDefault(false)
        setChip("battery", batteryOk)
    }

    private fun requestScreenCapturePermission() {
        settingsDialog?.dismiss()
        ScreenCapturePreauth.request(this) { granted, error ->
            runOnUiThread {
                Toast.makeText(
                    this,
                    when {
                        granted -> "截图权限已授权，下发截图脚本可直接截图"
                        error != null -> "截图权限申请失败：$error"
                        else -> "截图权限未授权"
                    },
                    Toast.LENGTH_LONG,
                ).show()
                refreshStatus()
            }
        }
        refreshStatus()
    }

    private fun refreshStatus() {
        val task = CloudRuntime.currentTask()
        val since = CloudRuntime.connectedSinceMs
        val connected = CloudRuntime.isConnected
        val settingsNow = CloudSettings.loadEffective(this)
        headerView.text = settingsNow.deviceName.ifBlank {
            CloudSettings.defaultDeviceName(this)
        }
        headerSubView.text = buildString {
            append("编号 …").append(CloudSettings.hardwareId(this@CloudSettingsActivity).takeLast(8))
            if (settingsNow.group.isNotBlank()) append("  ·  分组 ").append(settingsNow.group)
            val owner = CloudSettings.pairedOwner(this@CloudSettingsActivity)
            if (owner.isNotBlank()) append("  ·  用户 ").append(owner)
        }
        connBadge.text = if (connected) "● 已连接" else "● 未连接"
        connBadge.setTextColor(
            if (connected) Color.parseColor("#7BC796")
            else Color.parseColor("#E0B45C"),
        )
        connBadge.background = rounded(
            Color.parseColor(if (connected) "#1E4D43" else "#4A3D1E"), dp(999),
        )
        val lines = mutableListOf<String>()
        if (connected && since > 0) {
            lines += "连接于 " + SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                .format(Date(since)) + " · " + CloudRuntime.statusText()
        } else {
            lines += CloudRuntime.statusText()
        }
        when {
            task != null -> lines += "正在执行：" + task.task.name +
                (task.progress?.let { "（${(it * 100).toInt()}%）" } ?: "")
            CloudRuntime.queuedCount() > 0 ->
                lines += "排队等待：" + CloudRuntime.queuedCount() + " 个任务"
        }
        CloudRuntime.lastError?.let { lines += "最近错误：$it" }
        statusView.text = lines.joinToString("\n")
        refreshStatusChips(connected)
        renderTaskList()
    }

    private fun renderTaskList() {
        val records = CloudRuntime.taskRecords().take(30)
        taskCountView.text = if (records.isEmpty()) "" else "共 ${records.size} 条"
        val signature = records.joinToString("|") {
            it.task.taskId + ":" + it.status + ":" + it.finishedAtMs
        }
        if (signature == lastListSignature && taskListView.childCount > 0) return
        lastListSignature = signature
        taskListView.removeAllViews()
        if (records.isEmpty()) {
            taskListView.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = rounded(COLOR_CARD, dp(18))
                setPadding(dp(18), dp(28), dp(18), dp(28))
                addView(TextView(this@CloudSettingsActivity).apply {
                    text = "暂无任务"
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(COLOR_PRIMARY)
                    gravity = Gravity.CENTER
                })
                addView(TextView(this@CloudSettingsActivity).apply {
                    text = "中控下发任务后会显示在这里"
                    textSize = 13f
                    setTextColor(COLOR_SECONDARY)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, 0)
                })
            })
            return
        }
        for (record in records) {
            val (badgeText, badgeColor, badgeBg) = when (record.status) {
                CloudTaskQueue.Status.SUCCEEDED ->
                    Triple("成功", COLOR_GREEN, COLOR_GREEN_BG)
                CloudTaskQueue.Status.FAILED, CloudTaskQueue.Status.TIMEOUT ->
                    Triple("失败", COLOR_RED, COLOR_RED_BG)
                CloudTaskQueue.Status.RUNNING ->
                    Triple("运行中", COLOR_ACCENT_DARK, COLOR_SELECTED_BG)
                CloudTaskQueue.Status.QUEUED ->
                    Triple("等待中", COLOR_SECONDARY, COLOR_GRAY_BG)
                CloudTaskQueue.Status.STOPPED ->
                    Triple("已停止", COLOR_SECONDARY, COLOR_GRAY_BG)
            }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(COLOR_CARD, dp(18))
                setPadding(dp(16), dp(14), dp(16), dp(14))
                elevation = dp(1).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(10) }
            }
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(TextView(this).apply {
                text = record.task.name
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(COLOR_PRIMARY)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                )
            })
            titleRow.addView(TextView(this).apply {
                text = badgeText
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(badgeColor)
                background = rounded(badgeBg, dp(999))
                setPadding(dp(10), dp(3), dp(10), dp(3))
            })
            card.addView(titleRow)
            card.addView(TextView(this).apply {
                text = timeLine(record)
                textSize = 13f
                setTextColor(COLOR_SECONDARY)
                setPadding(0, dp(6), 0, 0)
            })
            if (record.task.scheduleType.isNotEmpty()) {
                card.addView(TextView(this).apply {
                    text = "定时 · " + record.task.scheduleType +
                        (if (record.task.scheduleEnabled) " · 已启用" else " · 已停用") +
                        " · 下次 " + shortTime(record.task.scheduleNextRunAt)
                    textSize = 13f
                    setTextColor(COLOR_ACCENT_DARK)
                    setPadding(0, dp(4), 0, 0)
                })
            }
            card.addView(TextView(this).apply {
                text = "ID " + record.task.taskId
                textSize = 11f
                setTextColor(COLOR_HINT)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setPadding(0, dp(6), 0, 0)
            })
            taskListView.addView(card)
        }
    }

    private fun shortTime(ms: Long): String {
        if (ms <= 0) return "-"
        val now = java.util.Calendar.getInstance()
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        val sameDay = now.get(java.util.Calendar.YEAR) == cal.get(java.util.Calendar.YEAR) &&
            now.get(java.util.Calendar.DAY_OF_YEAR) == cal.get(java.util.Calendar.DAY_OF_YEAR)
        val pattern = if (sameDay) "HH:mm:ss" else "MM-dd HH:mm"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ms))
    }

    private fun timeLine(record: CloudTaskQueue.Record): String {
        val parts = mutableListOf<String>()
        parts += "接收 " + shortTime(record.enqueuedAtMs)
        if (record.startedAtMs > 0) parts += "开始 " + shortTime(record.startedAtMs)
        if (record.finishedAtMs > 0) {
            parts += "结束 " + shortTime(record.finishedAtMs)
            if (record.startedAtMs > 0) {
                val sec = (record.finishedAtMs - record.startedAtMs) / 1000
                parts += if (sec >= 60) "用时 ${sec / 60}分${sec % 60}秒" else "用时 ${sec}秒"
            }
        }
        return parts.joinToString("  ·  ")
    }

    private fun showSettingsDrawer() {
        val dialog = settingsDialog ?: Dialog(this).also {
            it.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            settingsDialog = it
        }
        (settingsDrawerView.parent as? android.view.ViewGroup)
            ?.removeView(settingsDrawerView)
        dialog.setContentView(settingsDrawerView)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setGravity(Gravity.BOTTOM)
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.88f).toInt(),
            )
            setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
            )
        }
        dialog.show()
        // slide up
        settingsDrawerView.post {
            val h = settingsDrawerView.height.toFloat()
            settingsDrawerView.translationY = h
            settingsDrawerView.animate().translationY(0f).setDuration(260).start()
        }
    }

    private fun roundedTop(color: Int, radiusPx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            val r = radiusPx.toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusPx: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = radiusPx.toFloat()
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
        settingsDialog?.dismiss()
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

    // Design tokens (低饱和青绿 Material3, 设计稿 p2/p3): one palette
    // for cloud page + settings drawer, dark variant from same roles
    // so 深色模式不崩、不白底刺眼. Other pages untouched.
    private val night: Boolean
        get() = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    private fun c(light: String, dark: String): Int =
        Color.parseColor(if (night) dark else light)
    private val COLOR_BG get() = c("#F1F5F2", "#101714")
    private val COLOR_CARD get() = c("#FFFFFF", "#18211D")
    private val COLOR_PRIMARY get() = c("#17211E", "#E6EFEB")
    private val COLOR_SECONDARY get() = c("#5D6D67", "#9DB0A8")
    private val COLOR_HINT get() = c("#7A877F", "#7E9189")
    private val COLOR_INPUT_BG get() = c("#E3EAE6", "#22302A")
    private val COLOR_ACCENT get() = c("#14746A", "#5FB8AA")
    private val COLOR_ACCENT_DARK get() = c("#0D5C54", "#5FB8AA")
    private val COLOR_SELECTED_BG get() = c("#D7EBE5", "#1E3833")
    private val COLOR_DEVICE_BG get() = c("#0F3D37", "#0F3D37")
    private val COLOR_GREEN get() = c("#2E7D4F", "#7BC796")
    private val COLOR_GREEN_BG get() = c("#D9EFE0", "#1E3833")
    private val COLOR_RED get() = c("#B3403A", "#E08A84")
    private val COLOR_RED_BG get() = c("#F6E0DE", "#3A2422")
    private val COLOR_BLUE_BG get() = c("#D7EBE5", "#1E3833")
    private val COLOR_GRAY_BG get() = c("#E7ECE9", "#22302A")
    private val COLOR_AMBER get() = c("#B7791F", "#E0B45C")
    private val COLOR_AMBER_BG get() = c("#FBEECD", "#38301E")
    private val COLOR_OUTLINE get() = c("#DDE5E0", "#2B3A34")
}
