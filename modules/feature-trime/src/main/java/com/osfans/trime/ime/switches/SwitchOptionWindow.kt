/*
 * SPDX-FileCopyrightText: 2015 - 2026 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.ime.switches

import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.osfans.trime.R
import com.osfans.trime.core.RimeApi
import com.osfans.trime.core.RimeConfig
import com.osfans.trime.core.RimeMessage
import com.osfans.trime.core.SchemaItem
import com.osfans.trime.daemon.RimeSession
import com.osfans.trime.daemon.launchOnReady
import com.osfans.trime.data.theme.Theme
import com.osfans.trime.data.theme.ThemeScope
import com.osfans.trime.data.theme.model.LiquidKeyboard
import com.osfans.trime.ime.bar.ui.ToolButton
import com.osfans.trime.ime.broadcast.InputBroadcastReceiver
import com.osfans.trime.ime.clipboard.ClipboardWindow
import com.osfans.trime.ime.core.TrimeInputMethodService
import com.osfans.trime.ime.dialog.EnabledSchemaPickerDialog
import com.osfans.trime.ime.keyboard.KeyboardWindow
import com.osfans.trime.ime.symbol.LiquidWindow
import com.osfans.trime.ime.window.BoardWindow
import com.osfans.trime.ime.window.BoardWindowManager
import com.osfans.trime.ui.main.settings.ThemePickerDialog
import com.osfans.trime.util.AppUtils
import kotlinx.coroutines.launch
import org.kodein.di.DI
import org.kodein.di.instance
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.core.add
import splitties.views.dsl.recyclerview.recyclerView
import splitties.views.recyclerview.gridLayoutManager

/**
 * Expand panel opened from the toolbar "..." button.
 *
 * Two tabs like mainstream IMEs: 常用功能 (clipboard / emoji / editor /
 * symbols / number / layout switch / settings) and 键盘设置 (theme, schema,
 * virtual keyboard, config update plus the schema switches). Entries are
 * white rounded cards in a 4-column grid instead of one mixed switch list.
 */
class SwitchOptionWindow(di: DI) :
    BoardWindow.BarBoardWindow(di),
    InputBroadcastReceiver {
    private val service: TrimeInputMethodService by instance()
    private val rime: RimeSession by instance()
    private val scope: ThemeScope by instance()
    private val windowManager: BoardWindowManager by instance()
    private val keyboardWindow: KeyboardWindow by instance()
    private val liquidWindow: LiquidWindow by instance()
    private val theme: Theme get() = scope.theme

    private var showSettingsTab = false
    private var customEntries: List<SwitchOptionEntry> = emptyList()
    private lateinit var commonTab: TextView
    private lateinit var settingsTab: TextView

    private val commonEntries by lazy {
        listOf(
            SwitchOptionEntry.Static("剪贴板", R.drawable.ic_clipboard_24, SwitchOptionEntry.Static.Type.Clipboard),
            SwitchOptionEntry.Static("表情", 0, SwitchOptionEntry.Static.Type.Emoji, "🙂"),
            SwitchOptionEntry.Static("编辑", R.drawable.ic_baseline_edit_24, SwitchOptionEntry.Static.Type.Editor),
            SwitchOptionEntry.Static("符号", 0, SwitchOptionEntry.Static.Type.Symbols, "符"),
            SwitchOptionEntry.Static("数字", R.drawable.ic_baseline_numbers_24, SwitchOptionEntry.Static.Type.Number),
            SwitchOptionEntry.Static("九键", R.drawable.ic_baseline_keyboard_24, SwitchOptionEntry.Static.Type.LayoutT9),
            SwitchOptionEntry.Static("26键", R.drawable.ic_baseline_keyboard_24, SwitchOptionEntry.Static.Type.Layout26),
            SwitchOptionEntry.Static("更多设置", R.drawable.ic_baseline_settings_24, SwitchOptionEntry.Static.Type.Settings),
        )
    }

    private val settingEntries by lazy {
        listOf(
            SwitchOptionEntry.Static(
                context.getString(R.string.theme),
                R.drawable.ic_baseline_color_lens_24,
                SwitchOptionEntry.Static.Type.ThemeList,
            ),
            SwitchOptionEntry.Static(
                context.getString(R.string.schemata),
                R.drawable.ic_round_view_list_24,
                SwitchOptionEntry.Static.Type.SchemaList,
            ),
            SwitchOptionEntry.Static(
                context.getString(R.string.virtual_keyboard),
                R.drawable.ic_baseline_keyboard_24,
                SwitchOptionEntry.Static.Type.Keyboard,
            ),
            SwitchOptionEntry.Static(
                context.getString(R.string.update_config),
                R.drawable.ic_baseline_sync_24,
                SwitchOptionEntry.Static.Type.UpdateConfig,
            ),
        )
    }

    var popupMenu: PopupMenu? = null

    private val saveOptions by lazy {
        RimeConfig.openConfig("default").use {
            it.getList("switcher/save_options", RimeConfig::getString).toSet()
        }
    }

    private suspend fun RimeApi.applyOption(option: String, value: Boolean) {
        setRuntimeOption(option, value)
        if (option in saveOptions) {
            RimeConfig.openUserConfig("user").use {
                it.setBool("var/option/$option", value)
            }
        }
    }

    private fun showDialog(builder: suspend (RimeApi) -> Dialog) {
        rime.launchOnReady { api ->
            service.lifecycleScope.launch {
                service.showDialog(builder(api))
            }
        }
    }

    private fun openKeyboard(name: String) {
        keyboardWindow.switchKeyboard(name)
        windowManager.attachWindow(KeyboardWindow)
    }

    private fun openEmoji() {
        val tags = theme.liquidKeyboard.getTagList()
        val index = tags.indexOfFirst {
            it.type == LiquidKeyboard.DataType.EMOJI || it.label.contains("表情")
        }
        if (index >= 0) {
            windowManager.attachWindow(LiquidWindow)
            liquidWindow.setDataByIndex(index)
        } else {
            windowManager.attachWindow(LiquidWindow)
        }
    }

    private val adapter: SwitchOptionAdapter by lazy {
        object : SwitchOptionAdapter() {
            override val scope: ThemeScope = this@SwitchOptionWindow.scope

            override fun onItemClick(
                view: View,
                entry: SwitchOptionEntry,
            ) {
                when (entry) {
                    is SwitchOptionEntry.Static -> when (entry.type) {
                        SwitchOptionEntry.Static.Type.Clipboard ->
                            windowManager.attachWindow(ClipboardWindow(di))

                        SwitchOptionEntry.Static.Type.Emoji -> openEmoji()

                        SwitchOptionEntry.Static.Type.Editor -> openKeyboard("editor")

                        SwitchOptionEntry.Static.Type.Symbols -> openKeyboard("symbols")

                        SwitchOptionEntry.Static.Type.Number -> openKeyboard("number")

                        SwitchOptionEntry.Static.Type.LayoutT9 -> {
                            rime.launchOnReady { it.selectSchema("t9") }
                            windowManager.attachWindow(KeyboardWindow)
                        }

                        SwitchOptionEntry.Static.Type.Layout26 -> {
                            rime.launchOnReady { it.selectSchema("pinyin_simp") }
                            windowManager.attachWindow(KeyboardWindow)
                        }

                        SwitchOptionEntry.Static.Type.Settings ->
                            AppUtils.launchMainActivity(context)

                        SwitchOptionEntry.Static.Type.SchemaList -> showDialog { r ->
                            EnabledSchemaPickerDialog.build(r, service.lifecycleScope, context) {
                                setNegativeButton(R.string.enable_schemata) { _, _ ->
                                    AppUtils.launchMainToSchemaList(context)
                                }
                            }
                        }

                        SwitchOptionEntry.Static.Type.UpdateConfig -> rime.launchOnReady { r ->
                            r.updateConfig()
                            service.lifecycleScope.launch {
                                Toast.makeText(service, R.string.done, Toast.LENGTH_SHORT).show()
                            }
                        }

                        SwitchOptionEntry.Static.Type.Keyboard -> AppUtils.launchMainToKeyboard(context)

                        SwitchOptionEntry.Static.Type.ThemeList -> showDialog { r ->
                            ThemePickerDialog.build(service.lifecycleScope, context) {
                                r.commitComposition()
                            }
                        }
                    }

                    is SwitchOptionEntry.Custom -> {
                        val options = entry.switch.options
                        if (options.isEmpty()) {
                            rime.launchOnReady {
                                val oldValue = it.getRuntimeOption(entry.switch.name)
                                it.applyOption(entry.switch.name, !oldValue)
                            }
                        } else {
                            val popup = PopupMenu(context, view)
                            val menu = popup.menu
                            entry.switch.states.forEachIndexed { i, state ->
                                menu.add(0, 0, 0, state).apply {
                                    setOnMenuItemClickListener {
                                        rime.launchOnReady {
                                            options.forEachIndexed { j, option ->
                                                it.applyOption(option, i == j)
                                            }
                                        }
                                        true
                                    }
                                }
                            }
                            popupMenu?.dismiss()
                            popupMenu = popup
                            popup.show()
                        }
                    }
                }
            }
        }
    }

    private fun tabBackground(selected: Boolean): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = context.dp(18).toFloat()
            setColor(if (selected) Color.parseColor("#14746A") else Color.TRANSPARENT)
        }

    private fun makeTab(text: String, settings: Boolean): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 15f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setOnClickListener {
                showSettingsTab = settings
                refreshTabs()
                submitEntries()
            }
        }

    private fun refreshTabs() {
        if (!::commonTab.isInitialized) return
        commonTab.background = tabBackground(!showSettingsTab)
        commonTab.setTextColor(if (!showSettingsTab) Color.WHITE else scope.colors.keyTextColor)
        settingsTab.background = tabBackground(showSettingsTab)
        settingsTab.setTextColor(if (showSettingsTab) Color.WHITE else scope.colors.keyTextColor)
    }

    private fun submitEntries() {
        adapter.submitList(
            if (showSettingsTab) settingEntries + customEntries else commonEntries,
        )
    }

    val view by lazy {
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(scope.colors.keyboardBackColor)
            val tabRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(context.dp(16), context.dp(10), context.dp(16), context.dp(4))
                commonTab = makeTab("常用功能", false)
                settingsTab = makeTab("键盘设置", true)
                addView(
                    commonTab,
                    LinearLayout.LayoutParams(0, context.dp(38), 1f),
                )
                addView(
                    settingsTab,
                    LinearLayout.LayoutParams(0, context.dp(38), 1f),
                )
            }
            addView(
                tabRow,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            val grid = context.recyclerView {
                layoutManager = gridLayoutManager(4)
                adapter = this@SwitchOptionWindow.adapter
                setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(8))
            }
            addView(
                grid,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            refreshTabs()
        }
    }

    private fun updateSchemaOptionEntries() {
        val switches = rime.run { schemaCached }.switches
        customEntries = switches.mapNotNull { SwitchOptionEntry.fromSwitch(rime, it) }
        if (viewCreated) submitEntries()
    }

    override fun onRimeSchemaUpdated(schema: SchemaItem) {
        updateSchemaOptionEntries()
    }

    override fun onRimeOptionUpdated(value: RimeMessage.OptionMessage.Data) {
        updateSchemaOptionEntries()
    }

    private var viewCreated = false

    override fun onCreateView(): View {
        viewCreated = true
        submitEntries()
        return view
    }

    override fun refreshColors() {
        if (!viewCreated) return
        (view.getChildAt(1) as? androidx.recyclerview.widget.RecyclerView)
            ?.let { (it.adapter as? SwitchOptionAdapter)?.refreshColors() }
        view.setBackgroundColor(scope.colors.keyboardBackColor)
        refreshTabs()
        settingsButton.refreshColors()
    }

    private val settingsButton by lazy {
        ToolButton(context, R.drawable.ic_baseline_settings_24, scope).apply {
            setOnClickListener { AppUtils.launchMainActivity(context) }
        }
    }

    private val barExternalView by lazy {
        context.constraintLayout {
            val size = dp(theme.style.run { candidateViewHeight + commentHeight })
            add(
                settingsButton,
                lParams(size, size) {
                    endOfParent()
                },
            )
        }
    }

    override fun onCreateBarView() = barExternalView

    override fun onAttached() {
        showSettingsTab = false
        if (viewCreated) {
            refreshTabs()
            submitEntries()
        }
        rime.launchOnReady { api ->
            val data = api.currentSchema().switches
            service.lifecycleScope.launch {
                customEntries = data.mapNotNull { SwitchOptionEntry.fromSwitch(rime, it) }
                if (showSettingsTab) submitEntries()
            }
        }
    }

    override fun onDetached() {
        popupMenu?.dismiss()
        popupMenu = null
    }
}
