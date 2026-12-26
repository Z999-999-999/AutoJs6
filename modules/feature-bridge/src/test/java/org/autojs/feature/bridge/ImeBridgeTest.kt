package org.autojs.feature.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImeBridgeTest {

    private class FakeImeProvider : ImeProvider {
        var scriptMode = false
        var defaultIme = true
        var error: String? = null
        val committed = mutableListOf<String>()
        var enterCount = 0

        override fun setScriptMode(enabled: Boolean): Boolean {
            scriptMode = enabled
            return true
        }

        override fun isScriptMode(): Boolean = scriptMode
        override fun isDefaultIme(): Boolean = defaultIme
        override fun inputText(text: String): Boolean {
            committed += text
            return true
        }

        override fun pressEnter(): Boolean {
            enterCount++
            return true
        }

        override fun pressDelete(): Boolean = true
        override fun pressKey(keyCode: Int): Boolean = true
        override fun clearText(): Boolean = true
        override fun getErrorMsg(): String? = error
    }

    @Test
    fun scriptStopRestoresNormalMode() {
        val provider = FakeImeProvider()
        val globals = FeatureBridge.Globals(FeatureBridgeConfig(imeProvider = provider))
        assertTrue(globals.ime.setScriptMode(true))
        assertTrue(provider.scriptMode)
        globals.onScriptStop()
        assertFalse(provider.scriptMode)
    }

    @Test
    fun scriptStopDoesNotTouchModeItDidNotSet() {
        val provider = FakeImeProvider()
        provider.scriptMode = true // enabled from the app drawer
        val globals = FeatureBridge.Globals(FeatureBridgeConfig(imeProvider = provider))
        globals.onScriptStop()
        assertTrue(provider.scriptMode)
    }

    @Test
    fun inputAndEnterForward() {
        val provider = FakeImeProvider()
        val ime = ImeBridge(FeatureBridgeConfig(imeProvider = provider))
        assertTrue(ime.inputText("哈哈哈"))
        assertTrue(ime.pressEnter())
        assertEquals(listOf("哈哈哈"), provider.committed)
        assertEquals(1, provider.enterCount)
    }

    @Test
    fun missingProviderReportsError() {
        val ime = ImeBridge(FeatureBridgeConfig())
        assertFalse(ime.inputText("x"))
        assertTrue(ime.getErrorMsg()!!.contains("IME_PROVIDER_MISSING"))
    }
}
