package com.yuyan.imemodule.ui.fragment

import android.graphics.Typeface
import android.widget.LinearLayout
import android.widget.TextView
import com.yuyan.imemodule.R
import com.yuyan.imemodule.ui.settings.SettingsPage
import com.yuyan.imemodule.ui.settings.SettingsPageFragment
import com.yuyan.imemodule.ui.settings.sdp

class LicenseFragment : SettingsPageFragment() {
    override fun onBuildPage(page: SettingsPage) {
        val ctx = requireContext()
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.sdp(16), ctx.sdp(16), ctx.sdp(16), ctx.sdp(16))
        }
        column.addView(
            TextView(ctx).apply {
                text = "BSD-3-Clause"
                textSize = 15f
                setTextColor(page.titleColor)
                setTypeface(typeface, Typeface.BOLD)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        column.addView(
            TextView(ctx).apply {
                text = ctx.resources.openRawResource(R.raw.license_bsd3).bufferedReader().use { it.readText() }
                textSize = 13f
                setTextColor(ctx.getColor(R.color.settings_body))
                setLineSpacing(0f, 1.35f)
                setTextIsSelectable(true)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = ctx.sdp(12)
            }
        )
        page.space(8)
        page.card(column)
    }
}
