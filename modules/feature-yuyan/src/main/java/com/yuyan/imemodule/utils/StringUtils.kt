package com.yuyan.imemodule.utils

import com.yuyan.imemodule.data.flower.FlowerTypefaceMode
import com.yuyan.imemodule.data.flower.FlowerTypefaceState
import com.yuyan.imemodule.data.flower.simplified2HotPreset

object StringUtils {
    /**
     * 判断字符串是不是字母
     */
    @JvmStatic
    fun isLetter(str: String?): Boolean {
        if (str.isNullOrEmpty()) return false
        for (c in str) {
            if (c !in 'a'..'z' && c !in 'A'..'Z') return false
        }
        return true
    }

    @JvmStatic
    fun isNumber(str: String?): Boolean {
        if (str.isNullOrBlank()) return false
        var index = 0
        if (str[index] == '+' || str[index] == '-') index++
        while (index < str.length && str[index].isDigit()) index++
        if (index < str.length && str[index] == '.') {
            index++
            while (index < str.length && str[index].isDigit()) index++
        }
        return index == str.length
    }

    /**
     * 全角 -> 半角
     *   0x3000 全角空格  -> 0x20  半角空格
     *   0x3002 全角句号  -> 0xFF61 半角句号
     *   0xFF01..0xFF5E   -> 减 0xFEE0（= 0xFF01 - 0x21）到 0x21..0x7E
     */
    private fun sbc2dbc(c: Char): Char = when (c.code) {
        0x3000            -> ' '
        0x3002            -> '\uFF61'
        in 0xFF01..0xFF5E -> (c.code - 0xFEE0).toChar()
        else              -> c
    }

    @JvmStatic
    fun sbc2dbcCase(src: String?): String? {
        if (src.isNullOrEmpty()) return src
        val out = CharArray(src.length)
        var changed = false
        for (i in src.indices) {
            val n = sbc2dbc(src[i])
            if (n != src[i]) changed = true
            out[i] = n
        }
        return if (changed) String(out) else src
    }

    fun isDBCSymbol(src: String?): Boolean {
        if (src == null || src.length != 1) return false
        val c = src[0]
        return c.code in 0x20..0x7E && !c.isLetterOrDigit()
    }

    /**
     * 字符串转花漾字
     */
    fun converted2FlowerTypeface(src: String): String {
        val mode = FlowerTypefaceState.currentMode() ?: return src
        return when (mode) {
            FlowerTypefaceMode.Mars -> convertMars(src)
            FlowerTypefaceMode.FlowerVine     -> insertBetween(src, "ζั͡", "ั͡", "ั͡✾")
            FlowerTypefaceMode.Messy          -> insertBetween(src, "҉҉҉", "҉҉҉", "҉҉҉")
            FlowerTypefaceMode.Germinate      -> insertBetween(src, "ོ", "ོ", "ོ")
            FlowerTypefaceMode.Fog            -> insertBetween(src, "҈҈҈҈", "҈҈҈҈", "҈҈҈҈")
            FlowerTypefaceMode.ProhibitAccess -> insertBetween(src, "", "⃠", "⃠")
            FlowerTypefaceMode.Grass          -> insertBetween(src, "҈҈҈", "҈҈҈", "҈҈҈")
            FlowerTypefaceMode.Wind           -> insertBetween(src, "=͟͟͞͞", "=͟͟͞͞", "")
        }
    }

    private fun convertMars(src: String): String {
        if (src.isEmpty()) return src
        val out = CharArray(src.length)
        for (i in src.indices) {
            val c = src[i]
            out[i] = simplified2HotPreset[c] ?: c
        }
        return String(out)
    }

    private fun insertBetween(src: String, prefix: String, sep: String, suffix: String): String {
        if (src.isEmpty()) return prefix + suffix
        val capacity = prefix.length + suffix.length + src.length + (src.length - 1) * sep.length
        return buildString(capacity) {
            append(prefix)
            for (i in src.indices) {
                if (i > 0) append(sep)
                append(src[i])
            }
            append(suffix)
        }
    }
}
