package org.autojs.autojs.runtime.api.modules.feature

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.autojs.feature.ime.ImeController

/**
 * 输入法设置页 (drawer + packaged-app settings share this page).
 *
 * The built-in dual-mode IME only needs a one-time system setup:
 * enable it and set it as the default input method. After that,
 * scripts toggle script mode themselves (ime.setScriptMode) and
 * script stop restores normal mode — no per-run settings trip and
 * nothing to forget to switch back.
 */
class ImeSettingsActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var scriptModeSwitch: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "输入法"

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun label(text: String, size: Float = 14f) = TextView(this).apply {
            this.text = text
            textSize = size
            setPadding(0, pad / 2, 0, pad / 4)
        }

        statusView = TextView(this).apply { textSize = 16f }
        root.addView(statusView)

        root.addView(
            label(
                "${ImeController.displayName(this)}是双模式输入法：正常模式是简单拼音键盘，" +
                    "平时打字用；脚本模式不弹键盘，脚本通过 ime.inputText() " +
                    "直接输入，脚本结束自动恢复正常模式。\n\n" +
                    "首次使用只需在系统设置里开启并设为默认输入法一次，" +
                    "之后跑脚本不用再切换，也不会忘记切回来。",
            ),
        )

        root.addView(label("【启用输入法】", 16f))
        root.addView(Button(this).apply {
            text = "① 去系统设置开启输入法"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        })
        root.addView(Button(this).apply {
            text = "② 选择默认输入法"
            setOnClickListener {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        })

        root.addView(label("【脚本模式】不弹键盘", 16f))
        scriptModeSwitch = Switch(this).apply {
            text = "脚本模式"
            setOnCheckedChangeListener { _, checked ->
                if (checked != ImeController.isScriptMode()) {
                    ImeController.setScriptMode(checked)
                    refresh()
                }
            }
        }
        root.addView(scriptModeSwitch)
        root.addView(
            label(
                "脚本里用 ime.setScriptMode(true) 开启、" +
                    "ime.inputText(\"哈哈哈\") 输入、ime.pressEnter() 发送；" +
                    "脚本停止或异常时自动恢复正常模式。",
            ),
        )

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        statusView.text = "当前状态：${ImeController.statusText(this)}"
        if (scriptModeSwitch.isChecked != ImeController.isScriptMode()) {
            scriptModeSwitch.isChecked = ImeController.isScriptMode()
        }
    }
}
