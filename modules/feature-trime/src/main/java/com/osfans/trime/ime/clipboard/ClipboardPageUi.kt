/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.clipboard

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.osfans.trime.ime.symbol.SpacesItemDecoration
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.recyclerview.recyclerView

class ClipboardPageUi(override val ctx: Context) : Ui {
    val recyclerView = recyclerView {
        addItemDecoration(SpacesItemDecoration(dp(4)))
    }

    /** Shown while the page has no entries (was a blank panel). */
    val emptyView = TextView(ctx).apply {
        text = "暂无内容\n复制文字后会出现在这里"
        gravity = Gravity.CENTER
        textSize = 14f
        setLineSpacing(0f, 1.4f)
        visibility = View.GONE
    }

    fun setEmpty(empty: Boolean, collection: Boolean = false) {
        if (collection) {
            emptyView.text = "收藏夹暂无内容\n在剪贴板条目菜单里点收藏"
        }
        emptyView.visibility = if (empty) View.VISIBLE else View.GONE
        recyclerView.visibility = if (empty) View.GONE else View.VISIBLE
    }

    override val root = view(::FrameLayout) {
        add(recyclerView, lParams(matchParent, matchParent))
        add(emptyView, lParams(matchParent, matchParent))
    }
}
