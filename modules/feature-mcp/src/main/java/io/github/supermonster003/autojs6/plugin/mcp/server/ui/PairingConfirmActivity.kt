package io.github.supermonster003.autojs6.plugin.mcp.server.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import io.github.supermonster003.autojs6.plugin.mcp.server.McpServerPlugin
import io.github.supermonster003.autojs6.plugin.mcp.server.R
import io.github.supermonster003.autojs6.plugin.mcp.server.server.AddressClass
import io.github.supermonster003.autojs6.plugin.mcp.server.server.PairingCoordinator
import io.github.supermonster003.autojs6.plugin.mcp.server.server.PairingRequest

/**
 * The pairing confirmation (roadmap P2.2), restyled to the low-saturation
 * teal Material 3 tool design: a card dialog naming the client, where it
 * connects from and the token tail (or the LAN warning in a tinted box),
 * with full-width allow / deny actions and a live expiry countdown. It
 * closes by itself when the request expires or is settled elsewhere (a
 * notification action, the listener stopping); dismissing it decides
 * nothing, the notification stays available until then. A new request
 * re-uses the activity (`singleTop`) and replaces the dialog.
 * zh-CN: 配对确认 (roadmap P2.2), 按低饱和青绿 Material 3 工具风重做:
 * 卡片弹窗写明客户端、连接来源与令牌尾号 (局域网警告置于 tint 提示框),
 * 允许 / 拒绝为全宽按钮, 附实时过期倒计时. 请求过期或在别处处理 (通知
 * 操作、监听停止) 时自动关闭; 直接关闭不做决定, 通知在过期前仍可用.
 * 新请求复用本 activity (`singleTop`) 并替换弹窗.
 */
class PairingConfirmActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val settled: (String) -> Unit = { fingerprint -> if (fingerprint == shownFingerprint) finish() }
    private var dialog: AlertDialog? = null
    private var shownFingerprint: String? = null
    private lateinit var appearance: HostAppearance
    private val colors get() = PageColors(appearance)

    override fun attachBaseContext(newBase: Context) {
        appearance = HostAppearance.reader(newBase) ?: HostAppearance.fallback(newBase)
        super.attachBaseContext(appearance.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Match the dialog theme to the appearance the card colors are
        // derived from; without this the platform dialog panel could be
        // dark while the title text was the light-mode dark color
        // (low-contrast title on a dark card).
        setTheme(appearance.themeResource)
        super.onCreate(savedInstanceState)
        PairingCoordinator.instance?.addSettledListener(settled)
        render(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        render(intent)
    }

    override fun onDestroy() {
        PairingCoordinator.instance?.removeSettledListener(settled)
        handler.removeCallbacksAndMessages(null)
        dismissQuietly()
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()

    private fun render(intent: android.content.Intent) {
        val fingerprint = intent.getStringExtra(EXTRA_FINGERPRINT)
        val expiresAt = intent.getLongExtra(EXTRA_EXPIRES_AT, 0L)
        val remaining = expiresAt - System.currentTimeMillis()
        if (fingerprint.isNullOrEmpty() || remaining <= 0L) {
            finish()
            return
        }
        handler.removeCallbacksAndMessages(null)
        dismissQuietly()
        shownFingerprint = fingerprint
        val client = intent.getStringExtra(EXTRA_CLIENT_NAME).orEmpty()
        val addressClass = AddressClass.fromId(intent.getStringExtra(EXTRA_ADDRESS_CLASS)) ?: AddressClass.LOOPBACK
        val tokenTail = intent.getStringExtra(EXTRA_TOKEN_TAIL).orEmpty()
        val address = intent.getStringExtra(EXTRA_ADDRESS)
        val lan = addressClass == AddressClass.LAN
        val addressText = when {
            address != null -> getString(R.string.mcp_pairing_address_lan_ip, address)
            lan -> getString(R.string.mcp_pairing_address_lan)
            else -> getString(R.string.mcp_pairing_address_loopback)
        }
        val message = if (address != null) {
            getString(R.string.mcp_pairing_dialog_message_tokenless, client, addressText)
        } else {
            getString(R.string.mcp_pairing_dialog_message, client, addressText, tokenTail)
        }

        val c = colors
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(16))
            // Solid card surface behind the text itself, so title/body
            // contrast never depends on the dialog window panel color.
            background = GradientDrawable().apply {
                setColor(c.surface); cornerRadius = dp(24).toFloat()
            }
        }
        fun text(value: CharSequence, size: Float, color: Int, bold: Boolean = false): TextView =
            TextView(this).apply {
                text = value; textSize = size; setTextColor(color)
                if (bold) setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(4), 0, dp(4))
                box.addView(this, LinearLayout.LayoutParams(-1, -2))
            }
        // Status dot + title row: amber while waiting for the decision.
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c.statusTransient) }
        }, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(10) })
        titleRow.addView(TextView(this).apply {
            text = getString(if (lan) R.string.mcp_pairing_dialog_title_lan else R.string.mcp_pairing_dialog_title)
            textSize = 20f; setTypeface(typeface, Typeface.BOLD); setTextColor(c.text)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(titleRow, LinearLayout.LayoutParams(-1, -2))
        text(getString(R.string.mcp_pairing_client_label), 13f, c.secondary)
        text(client.ifEmpty { addressText }, 18f, c.text, bold = true)
        text(message, 15f, c.secondary)
        if (lan) {
            val warning = TextView(this).apply {
                text = getString(R.string.mcp_pairing_lan_warning)
                textSize = 14f; setTextColor(c.warningText)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    setColor(c.warningContainer); cornerRadius = dp(14).toFloat()
                }
            }
            box.addView(warning, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        val countdown = text("", 13f, c.secondary)
        fun action(titleId: Int, primary: Boolean, onClick: () -> Unit): Button = Button(this).apply {
            setText(titleId); isAllCaps = false; textSize = 16f; minHeight = dp(52)
            setTextColor(if (primary) c.onControl else c.danger)
            background = GradientDrawable().apply {
                setColor(if (primary) c.control else c.surface)
                cornerRadius = dp(14).toFloat()
                if (!primary) setStroke(dp(1), c.danger)
            }
            stateListAnimator = null
            setOnClickListener { onClick() }
            box.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        action(R.string.mcp_pairing_allow, primary = true) { decide(fingerprint, allow = true) }
        action(R.string.mcp_pairing_deny, primary = false) { decide(fingerprint, allow = false) }

        dialog = AlertDialog.Builder(this)
            .setView(box)
            .setOnDismissListener { if (!isFinishing) finish() }
            .create()
            .also { popup ->
                popup.show()
                popup.window?.setBackgroundDrawable(GradientDrawable().apply {
                    setColor(c.surface); cornerRadius = dp(24).toFloat()
                    setStroke(dp(1), c.outline)
                })
            }
        val tick = object : Runnable {
            override fun run() {
                val left = expiresAt - System.currentTimeMillis()
                if (left <= 0L) {
                    finish()
                    return
                }
                countdown.text = getString(R.string.mcp_pairing_expires_in, ((left + 999) / 1000).toInt())
                handler.postDelayed(this, 500)
            }
        }
        handler.post(tick)
    }

    private fun dismissQuietly() {
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        dialog = null
    }

    private fun decide(fingerprint: String, allow: Boolean) {
        PairingCoordinator.instance?.decide(fingerprint, allow)
        finish()
    }

    companion object {

        const val EXTRA_FINGERPRINT = "${McpServerPlugin.PACKAGE_NAME}.extra.FINGERPRINT"
        const val EXTRA_CLIENT_NAME = "${McpServerPlugin.PACKAGE_NAME}.extra.CLIENT_NAME"
        const val EXTRA_ADDRESS_CLASS = "${McpServerPlugin.PACKAGE_NAME}.extra.ADDRESS_CLASS"
        const val EXTRA_ADDRESS = "${McpServerPlugin.PACKAGE_NAME}.extra.ADDRESS"
        const val EXTRA_TOKEN_TAIL = "${McpServerPlugin.PACKAGE_NAME}.extra.TOKEN_TAIL"
        const val EXTRA_EXPIRES_AT = "${McpServerPlugin.PACKAGE_NAME}.extra.EXPIRES_AT"

        fun intent(context: Context, request: PairingRequest, tokenTail: String): android.content.Intent =
            android.content.Intent(context, PairingConfirmActivity::class.java)
                .putExtra(EXTRA_FINGERPRINT, request.client.fingerprint)
                .putExtra(EXTRA_CLIENT_NAME, request.client.name)
                .putExtra(EXTRA_ADDRESS_CLASS, request.client.addressClass.id)
                .putExtra(EXTRA_ADDRESS, request.client.address)
                .putExtra(EXTRA_TOKEN_TAIL, tokenTail)
                .putExtra(EXTRA_EXPIRES_AT, request.expiresAt)
    }
}
