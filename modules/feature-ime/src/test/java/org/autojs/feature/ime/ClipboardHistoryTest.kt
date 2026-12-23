package org.autojs.feature.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardHistoryTest {

    @Test
    fun addRecordsNewestFirstAndDeduplicates() {
        val history = ClipboardHistory()
        assertTrue(history.add("第一条", 1L))
        assertTrue(history.add("第二条", 2L))
        assertTrue(history.add("第一条", 3L))
        assertEquals(listOf("第一条", "第二条"), history.entries().map { it.text })
        assertFalse(history.add("   ", 4L))
    }

    @Test
    fun pinnedFirstAndSurvivesClearHistory() {
        val history = ClipboardHistory()
        history.add("常用短语", 1L)
        history.add("临时复制", 2L)
        assertTrue(history.setPinned("常用短语", true, 3L))
        assertEquals("常用短语", history.entries().first().text)
        assertTrue(history.clearHistory())
        assertEquals(listOf("常用短语"), history.entries().map { it.text })
    }

    @Test
    fun historyCapTrimsOldestUnpinnedOnly() {
        val history = ClipboardHistory(maxHistory = 3, maxPinned = 2)
        history.add("置顶", 0L)
        history.setPinned("置顶", true, 0L)
        for (i in 1..5) history.add("条目$i", i.toLong())
        val texts = history.entries().map { it.text }
        assertEquals(listOf("置顶", "条目5", "条目4", "条目3"), texts)
    }

    @Test
    fun deleteRemovesEntry() {
        val history = ClipboardHistory()
        history.add("甲", 1L)
        history.add("乙", 2L)
        assertTrue(history.delete("甲"))
        assertFalse(history.delete("甲"))
        assertEquals(listOf("乙"), history.entries().map { it.text })
    }
}
