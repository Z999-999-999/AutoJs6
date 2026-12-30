package io.github.supermonster003.autojs6.plugin.mcp.server.ui

import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import io.github.supermonster003.autojs6.plugin.mcp.server.R

/**
 * The bundled changelog as plain Views on [SettingsPageActivity] (the plugin
 * APK renders this page with Compose; the built-in module carries no Compose
 * for one page). One collapsible card per version, newest expanded, in the
 * same low-saturation teal tool style as the settings page. Only the
 * English and Simplified Chinese changelogs are bundled; other locales fall
 * back to English through [loadReleaseHistory].
 * zh-CN: 内置更新日志以纯 View 渲染在 [SettingsPageActivity] 上 (插件 APK
 * 用 Compose 渲染此页; 内置模块不为一页引入 Compose). 每版本一张可折叠
 * 卡片, 最新版展开, 与设置页同一低饱和青绿工具风. 只打包英文与简体中文
 * 更新日志; 其他语言经 [loadReleaseHistory] 回退英文.
 */
class ReleaseHistoryActivity : SettingsPageActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page(getString(R.string.mcp_settings_release_history))
        label(getString(R.string.mcp_app_name), content, 14f).setTextColor(secondary)
        val candidates = ReleaseHistoryAssetPolicy.candidatesFor(resources.configuration.locales[0])
        val entries = loadReleaseHistory(candidates) { path ->
            assets.open(path).use { stream -> stream.readBytes().toString(Charsets.UTF_8) }
        }
        if (entries.isEmpty()) {
            label(getString(R.string.mcp_settings_release_history_load_failed), content)
            return
        }
        entries.forEachIndexed { index, entry ->
            val body = collapsibleCardText(entry.version, expanded = index == 0)
            entry.date?.let { label(it, body, 13f).setTextColor(secondary) }
            entry.groups.forEach { group ->
                group.tag?.let { tag ->
                    label(tag, body, 13f).apply {
                        setTypeface(typeface, Typeface.BOLD)
                        setTextColor(controlColor)
                    }
                }
                group.items.forEach { item -> label("\u2022  $item", body, 15f) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (appearanceChanged()) recreate()
    }

    /** [collapsibleCard] with a literal title (version strings are not resources). */
    private fun collapsibleCardText(title: String, expanded: Boolean): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(surface); cornerRadius = dp(20).toFloat()
            }
        }
        content.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val chevron = TextView(this).apply {
            textSize = 18f; setTextColor(secondary); gravity = android.view.Gravity.CENTER
            minWidth = dp(48); minHeight = dp(48)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            addView(TextView(this@ReleaseHistoryActivity).apply {
                text = title; textSize = 17f
                setTypeface(typeface, Typeface.BOLD); setTextColor(controlColor)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(chevron)
        }
        var open = expanded
        fun applyState() {
            body.visibility = if (open) View.VISIBLE else View.GONE
            chevron.text = if (open) "\u25be" else "\u25b8"
        }
        applyState()
        header.setOnClickListener { open = !open; applyState() }
        box.addView(header, LinearLayout.LayoutParams(-1, -2))
        box.addView(body, LinearLayout.LayoutParams(-1, -2))
        return body
    }
}
