package org.autojs.autojs.project

import com.google.gson.GsonBuilder
import com.google.gson.annotations.SerializedName
import org.autojs.autojs.annotation.SerializedNameCompatible
import org.autojs.autojs.annotation.SerializedNameCompatible.With
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression test: project.json carries both `useFeatures` (script feature names, a
 * string list) and `features` (the OCR/YOLO/HID selection object). `features` is also
 * an alias of `useFeatures`, and the object shape must not fail the whole parse —
 * it previously made ProjectConfig null and crashed packaged apps on launch.
 *
 * zh-CN:
 *
 * 回归测试: project.json 同时携带 `useFeatures` (脚本功能名, 字符串列表) 与
 * `features` (OCR/YOLO/HID 勾选对象). `features` 同时是 `useFeatures` 的别名,
 * 对象形状不能让整个解析失败 — 此前它使 ProjectConfig 为 null,
 * 打包应用启动即崩溃.
 */
class FuzzyDeserializerTest {

    class Holder {
        @SerializedName("useFeatures")
        @SerializedNameCompatible(with = [With(value = "features")])
        var features: List<String> = emptyList()

        @SerializedName("name")
        var name: String? = null
    }

    private val gson = GsonBuilder()
        .registerTypeAdapter(Holder::class.java, FuzzyDeserializer<Holder>())
        .create()

    @Test
    fun objectShapedAliasFallsBackToCanonicalKey() {
        val json = """{"name": "a", "useFeatures": ["continuation"], "features": {"ocr": {"enabled": false}}}"""
        val holder = gson.fromJson(json, Holder::class.java)
        assertEquals("a", holder.name)
        assertEquals(listOf("continuation"), holder.features)
    }

    @Test
    fun objectShapedAliasAloneKeepsDefault() {
        val json = """{"name": "a", "features": {"ocr": {"enabled": true}}}"""
        val holder = gson.fromJson(json, Holder::class.java)
        assertEquals("a", holder.name)
        assertEquals(emptyList<String>(), holder.features)
    }

    @Test
    fun listShapedAliasStillParses() {
        val json = """{"name": "a", "features": ["continuation"]}"""
        val holder = gson.fromJson(json, Holder::class.java)
        assertEquals(listOf("continuation"), holder.features)
    }
}
