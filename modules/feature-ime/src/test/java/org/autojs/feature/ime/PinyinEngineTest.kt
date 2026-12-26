package org.autojs.feature.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinyinEngineTest {

    private val engine = PinyinEngine.of(
        mapOf(
            "ni" to listOf("你", "呢", "泥"),
            "nihao" to listOf("你好"),
            "hao" to listOf("好", "号"),
            "hahaha" to listOf("哈哈哈"),
            "xiexie" to listOf("谢谢"),
            "wo" to listOf("我", "握"),
            "women" to listOf("我们"),
        ),
    )

    @Test
    fun exactKeyFirst() {
        assertEquals("你好", engine.candidates("nihao").first())
        assertEquals("哈哈哈", engine.candidates("hahaha").first())
    }

    @Test
    fun prefixCompletionOffersWords() {
        // Typing a partial pinyin already offers the full word.
        assertTrue(engine.candidates("niha").contains("你好"))
        assertTrue(engine.candidates("wom").contains("我们"))
    }

    @Test
    fun singleSyllableKeepsFrequencyOrder() {
        assertEquals(listOf("你", "呢", "泥"), engine.candidates("ni").take(3))
    }

    @Test
    fun emptyAndUnknownInput() {
        assertTrue(engine.candidates("").isEmpty())
        assertTrue(engine.candidates("zzz").isEmpty())
    }

    @Test
    fun loadParsesDictionaryAssetFormat() {
        val loaded = PinyinEngine.load(
            "nihao\t你好\nwo\t我 握\n".byteInputStream(Charsets.UTF_8),
        )
        assertEquals(2, loaded.size)
        assertEquals("你好", loaded.candidates("nihao").first())
    }
}
