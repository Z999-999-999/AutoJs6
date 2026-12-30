package org.autojs.feature.ime

import java.io.InputStream

/**
 * Lightweight pinyin candidate engine for the built-in IME's normal mode.
 *
 * Dictionary asset `pinyin_dict.txt`: one line per pinyin key,
 * `nihao<TAB>你好 ...`, candidates pre-sorted by frequency. Generated
 * from open data (see docs/ocr-yolo-hid/IME.md):
 *  - word frequencies: jieba dict (MIT, github.com/fxsjy/jieba)
 *  - character readings: pinyin-data (MIT, github.com/mozillazg/pinyin-data)
 * Single characters are indexed under every reading; words (top ~26k by
 * frequency, 2-4 chars) under their concatenated first-reading pinyin.
 *
 * Lookup is exact-key first, then prefix keys (typing `niha` already
 * offers 你好), which keeps simple typing usable without a segmentation
 * engine. No cloud, no learning, no heavyweight IME framework.
 */
class PinyinEngine private constructor(
    private val keys: List<String>,
    private val candidatesByKey: Map<String, List<String>>,
) {

    val size: Int get() = keys.size

    /**
     * Candidates for a pinyin string (lowercase letters, `v` for ü).
     * Exact matches come first (frequency order), then words whose full
     * pinyin starts with the input, shortest keys first.
     */
    fun candidates(input: String, limit: Int = 50): List<String> {
        val query = input.lowercase().filter { it in 'a'..'z' }
        if (query.isEmpty() || limit <= 0) return emptyList()
        val result = LinkedHashSet<String>()
        candidatesByKey[query]?.let { result.addAll(it) }
        if (result.size < limit) {
            // Prefix scan over the sorted key list starting at the query.
            var index = keys.binarySearch(query)
            if (index < 0) index = -index - 1
            var scanned = 0
            while (index < keys.size && scanned < MAX_PREFIX_KEYS && result.size < limit) {
                val key = keys[index]
                if (!key.startsWith(query)) break
                if (key != query) {
                    for (word in candidatesByKey[key].orEmpty()) {
                        // Prefer multi-char words for prefix completion;
                        // single chars of longer syllables are noise here.
                        if (word.length > 1) result.add(word)
                        if (result.size >= limit) break
                    }
                }
                index++
                scanned++
            }
        }
        return result.take(limit)
    }

    companion object {
        private const val MAX_PREFIX_KEYS = 400

        fun load(input: InputStream): PinyinEngine {
            val map = HashMap<String, List<String>>()
            input.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                val tab = line.indexOf('\t')
                if (tab <= 0) return@forEachLine
                val key = line.substring(0, tab)
                val words = line.substring(tab + 1).split(' ').filter { it.isNotEmpty() }
                if (words.isNotEmpty()) map[key] = words
            }
            return PinyinEngine(map.keys.sorted(), map)
        }

        /** For tests / previews with an in-memory dictionary. */
        fun of(entries: Map<String, List<String>>): PinyinEngine =
            PinyinEngine(entries.keys.sorted(), entries)
    }
}
