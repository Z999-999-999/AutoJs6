package io.github.supermonster003.autojs6.plugin.three.probe.debugger.ui.pairing

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.R
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.DebugAdapterRuntime
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.PairingAnswer
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.PairingRequest

/**
 * Built-in pairing confirmation screen. The upstream plugin renders this with
 * Compose; the built-in module keeps the same intent contract and answer flow
 * with plain Views so the host does not need the plugin's Compose UI stack.
 * zh-CN: 内置配对确认页. 上游插件用 Compose 渲染; 内置模块保持相同的 Intent
 * 契约与回答流程, 改用普通 View, 本体无需引入插件的 Compose UI 栈.
 */
class PairingActivity : Activity() {

    private var requestId = 0
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var countdown: TextView
    private var deadlineAt = 0L

    private val tick = object : Runnable {
        override fun run() {
            if (NotificationPairingPrompter.active.value?.id != requestId) {
                finish()
                return
            }
            val seconds = ((deadlineAt - System.currentTimeMillis() + 999L) / 1_000L).coerceAtLeast(0L)
            countdown.text = getString(R.string.pairing_screen_countdown, seconds.toInt())
            handler.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.filterTouchesWhenObscured = true
        val request = requestOf(intent)
        if (request == null || NotificationPairingPrompter.active.value?.id != request.id) {
            finish()
            return
        }
        requestId = request.id
        deadlineAt = request.deadlineAt
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        val pad = (24 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun text(value: String, size: Float) = TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, 0, 0, pad / 2)
        }
        column.addView(text(getString(R.string.pairing_notification_title), 22f))
        column.addView(text(getString(R.string.pairing_screen_client, request.clientName), 16f))
        column.addView(text(getString(R.string.pairing_screen_address, request.address), 16f))
        column.addView(text(getString(R.string.pairing_screen_warning), 14f))
        countdown = text("", 14f)
        column.addView(countdown)
        fun answerButton(labelRes: Int, answer: PairingAnswer) = Button(this).apply {
            text = getString(labelRes)
            setOnClickListener { answer(answer) }
        }
        column.addView(answerButton(R.string.pairing_action_allow_remember, PairingAnswer.ALLOW_AND_REMEMBER))
        column.addView(answerButton(R.string.pairing_action_allow_once, PairingAnswer.ALLOW_ONCE))
        column.addView(answerButton(R.string.pairing_action_deny, PairingAnswer.DENY))
        setContentView(ScrollView(this).apply { addView(column) })
        handler.post(tick)
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    private fun answer(answer: PairingAnswer) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (answer != PairingAnswer.DENY && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && keyguard?.isKeyguardLocked == true) {
            keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = deliver(answer)
            })
            return
        }
        deliver(answer)
    }

    private fun deliver(answer: PairingAnswer) {
        if (isFinishing || NotificationPairingPrompter.active.value?.id != requestId) return
        DebugAdapterRuntime.get(this).answerPairing(requestId, answer)
        finish()
    }

    internal companion object {

        private const val EXTRA_ID = "requestId"
        private const val EXTRA_CLIENT = "clientName"
        private const val EXTRA_ADDRESS = "address"
        private const val EXTRA_DEADLINE = "deadlineAt"

        fun intent(context: Context, request: PairingRequest): Intent = Intent(context, PairingActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            .putExtra(EXTRA_ID, request.id)
            .putExtra(EXTRA_CLIENT, request.clientName)
            .putExtra(EXTRA_ADDRESS, request.address)
            .putExtra(EXTRA_DEADLINE, request.deadlineAt)

        private fun requestOf(intent: Intent?): PairingRequest? {
            val id = intent?.getIntExtra(EXTRA_ID, 0) ?: 0
            if (id <= 0) return null
            return PairingRequest(
                id,
                intent?.getStringExtra(EXTRA_CLIENT).orEmpty(),
                intent?.getStringExtra(EXTRA_ADDRESS).orEmpty(),
                intent?.getLongExtra(EXTRA_DEADLINE, 0L) ?: 0L,
            )
        }

    }

}
