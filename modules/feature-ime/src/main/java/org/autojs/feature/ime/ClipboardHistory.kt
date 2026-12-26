package org.autojs.feature.ime

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Clipboard history for the IME's normal mode, Sogou-style: every text
 * copied while this IME is the default is recorded, the user can tap an
 * entry in the clipboard panel to commit it, pin frequent phrases so
 * they survive history trimming/clearing, delete single entries, or
 * clear the (unpinned) history.
 *
 * Pure list logic lives in [ClipboardHistory] (unit-testable);
 * [ClipboardStore] persists it to SharedPreferences as JSON.
 */
data class ClipboardEntry(
    val text: String,
    val pinned: Boolean,
    val timeMs: Long,
)

class ClipboardHistory(
    private val maxHistory: Int = MAX_HISTORY,
    private val maxPinned: Int = MAX_PINNED,
) {
    private val items = mutableListOf<ClipboardEntry>()

    /** Pinned first (newest pin first), then history newest first. */
    fun entries(): List<ClipboardEntry> =
        items.sortedWith(
            compareByDescending<ClipboardEntry> { it.pinned }
                .thenByDescending { it.timeMs },
        )

    /**
     * Records a copied text. Blank text is ignored; copying an existing
     * entry moves it to the front (keeping its pin). Returns true when
     * the history changed.
     */
    fun add(text: String, nowMs: Long): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val existing = items.firstOrNull { it.text == trimmed }
        if (existing != null && existing.timeMs == nowMs) return false
        items.removeAll { it.text == trimmed }
        items.add(ClipboardEntry(trimmed, existing?.pinned ?: false, nowMs))
        trim()
        return true
    }

    fun setPinned(text: String, pinned: Boolean, nowMs: Long): Boolean {
        val index = items.indexOfFirst { it.text == text }
        if (index < 0) return false
        if (pinned && items.count { it.pinned } >= maxPinned &&
            !items[index].pinned
        ) {
            return false
        }
        items[index] = items[index].copy(pinned = pinned, timeMs = nowMs)
        trim()
        return true
    }

    fun delete(text: String): Boolean = items.removeAll { it.text == text }

    /** Clears unpinned history; pinned phrases are kept. */
    fun clearHistory(): Boolean = items.removeAll { !it.pinned }

    fun restore(saved: List<ClipboardEntry>) {
        items.clear()
        items.addAll(saved)
        trim()
    }

    private fun trim() {
        val history = items.filter { !it.pinned }
            .sortedByDescending { it.timeMs }
        if (history.size > maxHistory) {
            val drop = history.drop(maxHistory).map { it.text }.toSet()
            items.removeAll { !it.pinned && it.text in drop }
        }
        val pinned = items.filter { it.pinned }
            .sortedByDescending { it.timeMs }
        if (pinned.size > maxPinned) {
            val drop = pinned.drop(maxPinned).map { it.text }.toSet()
            items.removeAll { it.pinned && it.text in drop }
        }
    }

    companion object {
        const val MAX_HISTORY = 50
        const val MAX_PINNED = 50
    }
}

/** SharedPreferences persistence for [ClipboardHistory]. */
class ClipboardStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val history = ClipboardHistory()

    init {
        runCatching {
            val raw = prefs.getString(KEY, null) ?: return@runCatching
            val array = JSONArray(raw)
            val saved = mutableListOf<ClipboardEntry>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                saved.add(
                    ClipboardEntry(
                        text = obj.getString("t"),
                        pinned = obj.optBoolean("p", false),
                        timeMs = obj.optLong("ts", 0L),
                    ),
                )
            }
            history.restore(saved)
        }
    }

    fun save() {
        val array = JSONArray()
        for (entry in history.entries()) {
            array.put(
                JSONObject()
                    .put("t", entry.text)
                    .put("p", entry.pinned)
                    .put("ts", entry.timeMs),
            )
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    companion object {
        private const val PREFS = "autojs_ime_clipboard"
        private const val KEY = "entries"
    }
}
