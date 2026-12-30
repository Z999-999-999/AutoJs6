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
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.Switch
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
    private lateinit var autoStartCheck: Switch
    private lateinit var bootStartCheck: Switch
    private lateinit var foregroundCheck: Switch
    private lateinit var connectButton: Button
    private lateinit var taskListView: LinearLayout
    private lateinit var headerView: TextView
    private lateinit var headerSubView: TextView
    private lateinit var connBadge: TextView
    private var drawerConnTag: TextView? = null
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

        // ---- settings drawer: design draft p3 sheet, exact ----
        // Sheet #F7FAF8, top radius28, handle 42x5, title 18 +
        // close ✕, cloud page peeks above (dialog height 88%).
        // Groups are independent white cards; 连接与配对 expanded by
        // default, others folded with right-side status summary.
        val sheetColor = c("#F7FAF8", "#18211D")
        val settingsRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(14))
        }
        // Handle + title + close stay fixed above the scroll area:
        // scrolling the groups must not carry the title away or let
        // content slide under a translucent header.
        val drawerTop = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedTop(sheetColor, dp(28))
            setPadding(dp(14), dp(10), dp(14), 0)
        }
        drawerTop.addView(View(this).apply {
            background = rounded(c("#C3CFC9", "#2B3A34"), dp(999))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(8)
            }
        })
        val drawerHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, 0, dp(8))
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
            text = "✕"
            textSize = 16f
            contentDescription = "关闭云控设置"
            setTextColor(COLOR_SECONDARY)
            background = null
            setPadding(dp(12), dp(4), dp(4), dp(4))
            minHeight = dp(40)
            minimumHeight = dp(40)
            setOnClickListener { settingsDialog?.dismiss() }
        })
        drawerTop.addView(drawerHeader)

        val settings = CloudSettings.loadEffective(this)
        val preset = CloudSettings.loadPreset(this)
        val user = CloudSettings.loadUser(this)

        // Field (design .field): white, 1.5dp #CCD8D2 border,
        // radius14, padding 9/13, 11px teal bold label above value.
        fun field(labelText: String, edit: EditText, mono: Boolean = false) =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(COLOR_CARD)
                    cornerRadius = dp(14).toFloat()
                    setStroke((dp(3) / 2).coerceAtLeast(1), c("#CCD8D2", "#2B3A34"))
                }
                setPadding(dp(13), dp(9), dp(13), dp(9))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(8) }
                addView(TextView(this@CloudSettingsActivity).apply {
                    text = labelText
                    textSize = 11f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(COLOR_ACCENT)
                })
                edit.apply {
                    background = null
                    setPadding(0, dp(2), 0, 0)
                    textSize = if (mono) 13f else 14.5f
                    typeface = if (mono) Typeface.MONOSPACE else Typeface.DEFAULT_BOLD
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                }
                addView(edit)
            }
        fun switchRow(title: String, desc: String, sw: Switch) =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(9), dp(2), dp(9))
                addView(LinearLayout(this@CloudSettingsActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                    )
                    addView(TextView(this@CloudSettingsActivity).apply {
                        text = title; textSize = 14.5f
                        setTextColor(COLOR_PRIMARY)
                    })
                    addView(TextView(this@CloudSettingsActivity).apply {
                        text = desc; textSize = 11.5f
                        setTextColor(COLOR_HINT)
                        setPadding(0, dp(2), 0, 0)
                    })
                })
                sw.apply {
                    // Custom solid track/thumb drawables: the platform
                    // Switch track drawable carries its own alpha, so a
                    // trackTintList of #14746A rendered washed-out pale
                    // teal on device instead of the design's solid teal.
                    thumbTintList = null
                    trackTintList = null
                    fun pill(fill: Int) = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        setColor(fill)
                        cornerRadius = dp(999).toFloat()
                        setSize(dp(52), dp(32))
                    }
                    trackDrawable = StateListDrawable().apply {
                        addState(
                            intArrayOf(android.R.attr.state_checked),
                            pill(c("#14746A", "#2F8A7D")),
                        )
                        addState(intArrayOf(), pill(c("#C3CFC9", "#3A4A44")))
                    }
                    fun knob() = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.WHITE)
                        setStroke(dp(1), c("#B9C8C0", "#54665E"))
                        setSize(dp(26), dp(26))
                    }
                    thumbDrawable = StateListDrawable().apply {
                        addState(intArrayOf(android.R.attr.state_checked), knob())
                        addState(intArrayOf(), knob())
                    }
                    switchMinWidth = dp(52)
                    showText = false
                }
                addView(sw)
            }
        fun drawerButton(text: String) = Button(this).apply {
            this.text = text
            textSize = 14f
            background = rounded(COLOR_INPUT_BG, dp(14))
            setTextColor(COLOR_PRIMARY)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

        // Group card builder: header (title + summary/tag + chevron)
        // + collapsible body. First group radius18, others radius16,
        // border #DDE5E0, header padding 11/14 (design .group/.fold).
        fun group(
            title: String,
            summary: String,
            summaryColor: Int = COLOR_SECONDARY,
            expandedDefault: Boolean = false,
            tag: Boolean = false,
            body: LinearLayout.() -> Unit,
        ) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(COLOR_CARD)
                    cornerRadius = dp(if (expandedDefault) 18 else 16).toFloat()
                    setStroke(dp(1), COLOR_OUTLINE)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(8) }
            }
            val bodyView = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(14), dp(12))
                visibility = if (expandedDefault) View.VISIBLE else View.GONE
            }
            bodyView.body()
            val chevron = TextView(this).apply {
                text = if (expandedDefault) "▾" else "›"
                textSize = 16f
                setTextColor(COLOR_HINT)
                setPadding(dp(8), 0, 0, 0)
            }
            val summaryView = TextView(this).apply {
                text = summary
                textSize = 12f
                if (tag) {
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(COLOR_GREEN)
                    background = rounded(COLOR_GREEN_BG, dp(999))
                    setPadding(dp(8), dp(2), dp(8), dp(2))
                    drawerConnTag = this
                } else {
                    setTextColor(summaryColor)
                }
            }
            var expanded = expandedDefault
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(11), dp(14), dp(11))
                isClickable = true
                isFocusable = true
                contentDescription = "$title，$summary"
                addView(TextView(this@CloudSettingsActivity).apply {
                    text = title
                    textSize = 14.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(COLOR_PRIMARY)
                    layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                    )
                })
                addView(summaryView)
                addView(chevron)
                setOnClickListener {
                    expanded = !expanded
                    bodyView.visibility = if (expanded) View.VISIBLE else View.GONE
                    chevron.text = if (expanded) "▾" else "›"
                }
            }
            card.addView(header)
            card.addView(bodyView)
            settingsRoot.addView(card)
        }

        // ---- 连接与配对 (default expanded, design p3 first group) ----
        group(
            "连接与配对",
            if (CloudRuntime.isConnected) "已连接" else "未连接",
            expandedDefault = true, tag = true,
        ) {
            serverUrlInput = input("ws://中控地址:8766").apply {
                setText(settings.serverUrl)
            }
            addView(field("服务器地址", serverUrlInput, mono = true))
            val pairedOwner = CloudSettings.pairedOwner(this@CloudSettingsActivity)
            val hasDeviceToken =
                CloudSettings.loadDeviceToken(this@CloudSettingsActivity).isNotEmpty()
            addView(label(
                if (hasDeviceToken) {
                    "已配对" + (if (pairedOwner.isNotEmpty()) "（用户 $pairedOwner）" else "") +
                        "，设备令牌自动续期，无需再填配对码"
                } else {
                    "未配对：在中控面板生成配对码后填入"
                },
            ))
            // 配对码与设备名称各占整行: 双列时设备名称被截断
            // (RMO-AN00-b818 少尾号), 整行可完整显示/编辑.
            pairingInput = input("如 AB3K9XYZ").apply { setText(settings.pairingCode) }
            addView(field("配对码", pairingInput, mono = true))
            deviceNameInput = input(
                CloudSettings.defaultDeviceName(this@CloudSettingsActivity),
            ).apply { setText(settings.deviceName) }
            addView(field("设备名称", deviceNameInput))
            autoStartCheck = Switch(this@CloudSettingsActivity).apply {
                isChecked = settings.autoStart
            }
            addView(switchRow("自动连接", "打开应用 / 断线后自动重连", autoStartCheck))
            bootStartCheck = Switch(this@CloudSettingsActivity).apply {
                isChecked = settings.bootStart
            }
            addView(switchRow(
                "开机自启", "重启后自动上线（需自启动权限，首次需手动打开一次应用）",
                bootStartCheck,
            ))
            addView(drawerButton("重新配对（清除本机设备令牌）").apply {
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
            tokenInput = input("令牌（可空）").apply { setText(settings.token) }
            addView(field("高级：旧共享令牌（可空）", tokenInput, mono = true))
        }

        group("任务与下发", "任务列表 · 远程停止开") {
            addView(label(
                "连接后中控可下发 JS 任务在本机串行执行，任务列表在云控页，" +
                    "面板可远程停止；手动断开后自动/开机连接暂停，直到再次手动连接。",
            ))
        }

        group("HID 控制通道", "USB 优先 · WS 备用") {
            addView(label(
                "USB App 通道 / WS 远程 / 蓝牙 BLE 三通道独立，可同时连接、" +
                    "各自断开；脚本可双通道故障转移（USB 优先、WS 备用）。" +
                    "WS 地址留空时自动按云控服务器同主机 8765 推导。",
            ))
            addView(drawerButton("HID 连接设置").apply {
                setOnClickListener {
                    settingsDialog?.dismiss()
                    openInrtPage(
                        "org.autojs.autojs.runtime.api.modules.feature.HidConnectionActivity",
                    )
                }
            })
        }

        val captureGranted = ScreenCapturePreauth.isGranted()
        group(
            "截图与权限",
            if (captureGranted) "截图已授权" else "截图待授权",
            summaryColor = if (captureGranted) COLOR_GREEN
                else Color.parseColor("#B7791F"),
        ) {
            addView(drawerButton("无障碍设置（开启后自动点击/应用跳转更稳）").apply {
                setOnClickListener {
                    settingsDialog?.dismiss()
                    openAccessibilitySettings()
                }
            })
            addView(label(
                "荣耀/华为后台启动抖音等应用可能弹「应用自动跳转」提醒，" +
                    "本应用不能自动点系统弹窗。关闭/放行路径（以系统版本为准）：" +
                    "设置 > 应用 > 应用启动管理，允许本应用自启动/关联启动/后台活动；" +
                    "或 应用信息 > 权限 中允许应用自动跳转。",
            ))
            addView(drawerButton("申请截图权限（下发截图脚本前预授权）").apply {
                setOnClickListener { requestScreenCapturePermission() }
            })
            addView(drawerButton("忽略电池优化（长驻推荐）").apply {
                setOnClickListener { requestIgnoreBatteryOptimizations() }
            })
            foregroundCheck = Switch(this@CloudSettingsActivity).apply {
                isChecked = settings.foregroundService
            }
            addView(switchRow("前台服务保活", "常驻通知，推荐开启", foregroundCheck))
        }

        group(
            "日志与心跳",
            "心跳 ${settings.heartbeatMs / 1000} 秒 · 中文日志",
        ) {
            heartbeatInput = input("5000").apply {
                setText(settings.heartbeatMs.toString())
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
            }
            addView(field("心跳间隔 ms（5000–10000）", heartbeatInput, mono = true))
            addView(drawerButton("日志").apply {
                setOnClickListener {
                    settingsDialog?.dismiss()
                    openInrtPage("org.autojs.autojs.inrt.LogActivity")
                }
            })
        }

        group(
            "高级",
            "设备编号 …" + CloudSettings.hardwareId(this).takeLast(4),
        ) {
            addView(label(
                when {
                    user != null -> "当前设置来源：本机保存（覆盖打包预设）"
                    preset != null -> "当前设置来源：打包预设（修改保存后以本机为准）"
                    else -> "尚未配置：填写中控地址后连接"
                } + "\n设备唯一编号：" + CloudSettings.hardwareId(this@CloudSettingsActivity) +
                    "\n应用连接 ID：" + CloudSettings.deviceId(this@CloudSettingsActivity),
            ))
            groupInput = input("group").apply { setText(settings.group) }
            addView(field("分组（可空，如 douyin-a）", groupInput))
            addView(label("双模式输入法需开启并设为默认，脚本模式不弹键盘"))
            addView(drawerButton("输入法设置").apply {
                setOnClickListener {
                    settingsDialog?.dismiss()
                    openInrtPage(
                        "org.autojs.autojs.runtime.api.modules.feature.ImeSettingsActivity",
                    )
                }
            })
            addView(drawerButton("应用设置").apply {
                setOnClickListener {
                    settingsDialog?.dismiss()
                    openInrtPage("org.autojs.autojs.inrt.SettingsActivity")
                }
            })
        }

        // 常驻底部按钮行 (design p3): 左断开连接白底红字红边
        // flex .62, 右保存并连接青绿实心 flex 1, 间距 9. 不进折叠,
        // 键盘弹起 resize 后仍贴底可见.
        connectButton = Button(this).apply {
            text = "保存并连接"
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = rounded(Color.parseColor("#14746A"), dp(999))
            setPadding(0, dp(12), 0, dp(12))
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
            )
            setOnClickListener { saveAndConnect() }
        }
        val drawerFooter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(c("#F7FAF8", "#18211D"))
            setPadding(dp(14), dp(8), dp(14), dp(14))
            addView(Button(this@CloudSettingsActivity).apply {
                text = "断开连接"
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#B3403A"))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    setColor(COLOR_CARD)
                    cornerRadius = dp(999).toFloat()
                    setStroke((dp(3) / 2).coerceAtLeast(1),
                        Color.parseColor("#E3B8B4"))
                }
                setPadding(0, dp(12), 0, dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.62f,
                ).apply { marginEnd = dp(9) }
                setOnClickListener {
                    CloudRuntime.disconnect(this@CloudSettingsActivity)
                    refreshStatus()
                }
            })
            addView(connectButton)
        }
        settingsDrawerView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(sheetColor)
            addView(drawerTop)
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
            "a11y" to "ic_stat_a11y", "ime" to "ic_stat_kb",
            "capture" to "ic_stat_shot", "battery" to "ic_stat_batt",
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
                "a11y" -> "无障碍状态，双击跳转无障碍设置"
                "ime" -> "输入法状态，双击跳转输入法页"
                "capture" -> "截图权限状态，双击申请截图权限"
                else -> "电池白名单状态，双击去设置"
            }
            cell.setOnLongClickListener {
                val label = when (key) {
                    "cloud" -> "云控连接"; "hid" -> "HID 连接（USB/WS/蓝牙）"
                    "a11y" -> "无障碍（绿=可用，黄=已启用未运行，红=未开启）"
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
            "a11y" -> openAccessibilitySettings()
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
            // Any AutoJs IME (host or packaged client) as default is
            // usable: ime.inputText bridges across packages.
            current.substringAfter('/', "").removePrefix(".").let {
                it == "org.autojs.feature.ime.AutoJsImeService" ||
                    current.endsWith("/org.autojs.feature.ime.AutoJsImeService")
            }
        }.getOrDefault(false)
        val a11y = accessibilityState()
        setChip(
            "a11y",
            ok = a11y["operational"] == true,
            warn = a11y["enabled"] == true || a11y["running"] == true,
        )
        setChip("ime", imeDefault)
        setChip("capture", ScreenCapturePreauth.isGranted())
        val batteryOk = runCatching {
            val pm = getSystemService(android.os.PowerManager::class.java)
            pm?.isIgnoringBatteryOptimizations(packageName) == true
        }.getOrDefault(false)
        setChip("battery", batteryOk)
    }

    /**
     * Accessibility state via the app-layer provider; fallback reads
     * the secure setting directly (provider not wired yet). Green =
     * operational, yellow = enabled but not operational, red = off.
     */
    private fun accessibilityState(): Map<String, Any?> {
        runCatching { FeatureStatusProviders.accessibilityStatus?.invoke() }
            .getOrNull()?.let { return it }
        val enabled = runCatching {
            val services = Settings.Secure.getString(
                contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: ""
            services.split(':').any { it.startsWith("$packageName/") }
        }.getOrDefault(false)
        return mapOf(
            "enabled" to enabled, "running" to false,
            "operational" to false, "malfunctioning" to false,
        )
    }

    /** Opens system accessibility settings; user flips the switch. */
    private fun openAccessibilitySettings() {
        val provider = FeatureStatusProviders.openAccessibilitySettings
        val opened = provider != null &&
            runCatching { provider.invoke(); true }.getOrDefault(false)
        if (!opened) {
            runCatching {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }.onFailure {
                Toast.makeText(this, "无法打开无障碍设置", Toast.LENGTH_SHORT).show()
            }
        }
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
            lines += "连接于 " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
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
        val a11y = accessibilityState()
        if (a11y["operational"] != true) {
            lines += if (a11y["enabled"] == true) {
                "⚠ 无障碍已启用但未运行：自动点击/应用跳转可能受限，双击顶部无障碍图标检查"
            } else {
                "⚠ 无障碍未开启：自动点击/应用跳转可能受限，双击顶部无障碍图标去开启"
            }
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
                    text = "定时 · " + scheduleTypeText(record.task.scheduleType) +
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

    private fun scheduleTypeText(type: String): String = when (type) {
        "once" -> "单次"
        "interval" -> "间隔重复"
        "daily" -> "每天"
        else -> type
    }

    /** Full date + time always (tasks span days; time-only misleads). */
    private fun shortTime(ms: Long): String {
        if (ms <= 0) return "-"
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            .format(Date(ms))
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
        drawerConnTag?.text = if (CloudRuntime.isConnected) "已连接" else "未连接"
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
