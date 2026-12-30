package com.yuyan.imemodule.ui.fragment

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doOnTextChanged
import com.yuyan.imemodule.R
import com.yuyan.imemodule.database.DataBaseKT
import com.yuyan.imemodule.database.entry.SideSymbol
import com.yuyan.imemodule.keyboard.KeyboardManager
import com.yuyan.imemodule.prefs.InputFeedbacks
import com.yuyan.imemodule.ui.settings.SettingsPage
import com.yuyan.imemodule.ui.settings.SettingsPageFragment
import com.yuyan.imemodule.ui.settings.SidebarPreviewView
import com.yuyan.imemodule.ui.settings.sdp
import splitties.resources.styledDrawable
import kotlin.math.roundToInt

class SidebarSymbolFragment : SettingsPageFragment() {

    private val itemsByType = mutableMapOf<String, MutableList<SideSymbol>>()
    private val dirtyTypes = mutableSetOf<String>()
    private var currentType = TYPE_PINYIN
    private var preview: SidebarPreviewView? = null
    private var rowsHost: LinearLayout? = null
    private var hintView: TextView? = null
    private var draggingRow: View? = null

    override fun onBuildPage(page: SettingsPage) {
        val ctx = requireContext()
        val requestedType = arguments?.getInt("type", 0) ?: 0
        currentType = if (requestedType == 1) TYPE_NUMBER else TYPE_PINYIN
        val dao = DataBaseKT.instance.sideSymbolDao()
        itemsByType[TYPE_PINYIN] = dao.getAllSideSymbolPinyin().toMutableList()
        itemsByType[TYPE_NUMBER] = dao.getAllSideSymbolNumber().toMutableList()

        val previewView = SidebarPreviewView(ctx)
        preview = previewView
        page.sectionTitle(R.string.setting_ime_prefixs)
        page.previewCard(previewView) {
            listOf(
                page.selectionChipsRow(
                    title = R.string.sidebar_symbol_type,
                    getValue = { currentType },
                    setValue = { switchType(it) },
                    options = listOf(TYPE_PINYIN, TYPE_NUMBER),
                    labels = listOf(R.string.sidebar_symbol_pinyin, R.string.sidebar_symbol_number)
                )
            )
        }

        page.sectionTitle(R.string.sidebar_symbol_list_title, action = R.string.add) { addItem() }
        page.card(buildEditor(ctx))
        renderRows()
        updatePreview(restart = true)
    }

    override fun onResume() {
        super.onResume()
        (activity as? AppCompatActivity)?.supportActionBar?.setTitle(R.string.setting_ime_prefixs)
    }

    override fun onPause() {
        super.onPause()
        persist()
    }

    private fun buildEditor(ctx: Context): View {
        val editor = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.sdp(16), ctx.sdp(12), ctx.sdp(16), ctx.sdp(6))
        }
        header.addView(
            columnLabel(ctx, R.string.skb_prefix_show_tips),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        header.addView(
            columnLabel(ctx, R.string.skb_prefix_commit_tips),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f).apply {
                leftMargin = ctx.sdp(8)
            }
        )
        header.addView(View(ctx), LinearLayout.LayoutParams(ctx.sdp(56), 1))
        editor.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        editor.addView(divider(ctx))

        val host = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        rowsHost = host
        editor.addView(host, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val hint = TextView(ctx).apply {
            text = ctx.getString(R.string.sidebar_symbol_edit_hint)
            textSize = 12f
            setTextColor(ctx.getColor(R.color.settings_label))
            setPadding(ctx.sdp(16), ctx.sdp(8), ctx.sdp(16), ctx.sdp(12))
        }
        hintView = hint
        editor.addView(hint, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return editor
    }

    private fun columnLabel(ctx: Context, res: Int): TextView = TextView(ctx).apply {
        text = ctx.getString(res)
        textSize = 12f
        setTextColor(ctx.getColor(R.color.settings_label))
    }

    private fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(ctx.getColor(R.color.settings_separator))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            (ctx.resources.displayMetrics.density * 0.5f).roundToInt().coerceAtLeast(1)
        ).apply {
            leftMargin = ctx.sdp(16)
            rightMargin = ctx.sdp(16)
        }
    }

    private fun renderRows(focusKey: Boolean = false) {
        val host = rowsHost ?: return
        val ctx = requireContext()
        host.removeAllViews()
        draggingRow = null
        val list = currentItems()
        if (list.isEmpty()) {
            hintView?.visibility = View.GONE
            host.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.sidebar_symbol_empty)
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(ctx.getColor(R.color.settings_label))
                setPadding(ctx.sdp(16), ctx.sdp(20), ctx.sdp(16), ctx.sdp(20))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            return
        }
        hintView?.visibility = View.VISIBLE
        list.forEach { item ->
            host.addView(createRow(item), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        updateRowDividers()
        if (focusKey) {
            host.getChildAt(list.lastIndex)
                ?.findViewWithTag<EditText>(TAG_KEY)
                ?.let { field ->
                    field.requestFocus()
                    field.setSelection(field.text.length)
                }
        }
    }

    private fun createRow(item: SideSymbol): View {
        val ctx = requireContext()
        val wrapper = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.sdp(16), ctx.sdp(8), ctx.sdp(16), ctx.sdp(8))
        }
        val keyField = createField(ctx, item.symbolKey).apply {
            tag = TAG_KEY
            hint = ctx.getString(R.string.skb_prefix_show_tips)
        }
        keyField.doOnTextChanged { text, _, _, _ ->
            val value = text?.toString().orEmpty()
            if (item.symbolKey != value) {
                item.symbolKey = value
                onEdited()
            }
        }
        val valueField = createField(ctx, item.symbolValue).apply {
            tag = TAG_VALUE
            hint = ctx.getString(R.string.skb_prefix_commit_tips)
        }
        valueField.doOnTextChanged { text, _, _, _ ->
            val value = text?.toString().orEmpty()
            if (item.symbolValue != value) {
                item.symbolValue = value
                onEdited()
            }
        }
        row.addView(keyField, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(valueField, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply {
            leftMargin = ctx.sdp(8)
        })

        val handle = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_menu_menu)
            setColorFilter(ctx.getColor(R.color.settings_label))
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(ctx.sdp(26), ctx.sdp(26)).apply {
                leftMargin = ctx.sdp(4)
            }
            background = ctx.styledDrawable(android.R.attr.selectableItemBackgroundBorderless)
            contentDescription = ctx.getString(R.string.sidebar_symbol_edit_hint)
        }
        row.addView(handle)

        val delete = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_menu_delete)
            setColorFilter(ctx.getColor(R.color.settings_label))
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(ctx.sdp(24), ctx.sdp(24)).apply {
                leftMargin = ctx.sdp(2)
            }
            background = ctx.styledDrawable(android.R.attr.selectableItemBackgroundBorderless)
            contentDescription = ctx.getString(R.string.delete)
            setOnClickListener { deleteItem(item) }
        }
        row.addView(delete)

        attachDrag(handle, wrapper)
        wrapper.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        wrapper.addView(divider(ctx))
        return wrapper
    }

    private fun createField(ctx: Context, initial: String): EditText = EditText(ctx).apply {
        setText(initial)
        textSize = 15f
        setTextColor(ctx.getColor(R.color.settings_title))
        setHintTextColor(ctx.getColor(R.color.settings_label))
        background = ContextCompat.getDrawable(ctx, R.drawable.settings_field_bg)
        isSingleLine = true
        gravity = Gravity.CENTER
        minimumHeight = ctx.sdp(38)
        setPadding(ctx.sdp(8), ctx.sdp(8), ctx.sdp(8), ctx.sdp(8))
        includeFontPadding = false
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_NEXT
    }

    private fun attachDrag(handle: View, wrapper: View) {
        handle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    draggingRow = wrapper
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    wrapper.alpha = 0.7f
                    InputFeedbacks.hapticFeedback(v)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    moveDraggedRow(event.rawY, v)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    draggingRow?.alpha = 1f
                    draggingRow = null
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> false
            }
        }
    }

    private fun moveDraggedRow(rawY: Float, handle: View) {
        val host = rowsHost ?: return
        val dragged = draggingRow ?: return
        val index = host.indexOfChild(dragged)
        if (index < 0) return
        val location = IntArray(2)
        if (index > 0) {
            val previous = host.getChildAt(index - 1)
            previous.getLocationOnScreen(location)
            if (rawY < location[1] + previous.height / 2f) {
                swapRows(host, index, index - 1)
                InputFeedbacks.hapticFeedback(handle)
                return
            }
        }
        if (index < host.childCount - 1) {
            val next = host.getChildAt(index + 1)
            next.getLocationOnScreen(location)
            if (rawY > location[1] + next.height / 2f) {
                swapRows(host, index, index + 1)
                InputFeedbacks.hapticFeedback(handle)
            }
        }
    }

    private fun swapRows(host: LinearLayout, from: Int, to: Int) {
        val list = currentItems()
        if (from !in list.indices || to !in list.indices) return
        val item = list.removeAt(from)
        list.add(to, item)
        // 只移动相邻行，避免把正在接收触摸事件的拖动手柄从父布局移除
        val neighbor = host.getChildAt(to) ?: return
        host.removeViewAt(to)
        host.addView(neighbor, from)
        updateRowDividers()
        markDirty()
        updatePreview(restart = true)
    }

    private fun updateRowDividers() {
        val host = rowsHost ?: return
        val count = host.childCount
        for (index in 0 until count) {
            val wrapper = host.getChildAt(index) as? LinearLayout ?: continue
            val divider = wrapper.getChildAt(wrapper.childCount - 1)
            divider?.visibility = if (index == count - 1) View.GONE else View.VISIBLE
        }
    }

    private fun deleteItem(item: SideSymbol) {
        val list = currentItems()
        val index = list.indexOfFirst { it === item }
        if (index < 0) return
        list.removeAt(index)
        markDirty()
        renderRows()
        updatePreview(restart = true)
    }

    private fun addItem() {
        currentItems().add(SideSymbol("", "", currentType))
        markDirty()
        renderRows(focusKey = true)
        updatePreview(restart = true)
    }

    private fun switchType(type: String) {
        if (currentType == type) return
        currentType = type
        renderRows()
        updatePreview(restart = true)
    }

    private fun currentItems(): MutableList<SideSymbol> =
        itemsByType.getOrPut(currentType) { mutableListOf() }

    private fun markDirty() {
        dirtyTypes.add(currentType)
    }

    private fun onEdited() {
        markDirty()
        updatePreview(restart = false)
    }

    private fun updatePreview(restart: Boolean) {
        val view = preview ?: return
        view.isNumberType = currentType == TYPE_NUMBER
        view.entries = currentItems().map { it.symbolKey to it.symbolValue }
        if (restart) view.restart()
    }

    private fun persist() {
        if (dirtyTypes.isEmpty()) return
        val dao = DataBaseKT.instance.sideSymbolDao()
        dirtyTypes.forEach { type ->
            dao.deleteAll(type)
            val symbols = itemsByType[type].orEmpty().filter { it.symbolKey.isNotBlank() }
            if (symbols.isNotEmpty()) dao.insertAll(symbols)
        }
        dirtyTypes.clear()
        KeyboardManager.instance.clearKeyboard()
    }

    private companion object {
        const val TYPE_PINYIN = "pinyin"
        const val TYPE_NUMBER = "number"
        const val TAG_KEY = "sidebar_key"
        const val TAG_VALUE = "sidebar_value"
    }
}
