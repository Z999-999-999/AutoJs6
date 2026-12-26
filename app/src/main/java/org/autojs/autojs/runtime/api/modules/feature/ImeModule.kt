package org.autojs.autojs.runtime.api.modules.feature

import org.autojs.autojs.runtime.ScriptRuntime
import org.autojs.autojs.runtime.api.modules.ScriptFunction
import org.autojs.autojs.runtime.api.modules.ScriptModule

/**
 * The `ime` global: thin KSP binding over FeatureBridge's ImeBridge
 * (modules/feature-bridge) backed by the built-in dual-mode IME
 * (modules/feature-ime, always packaged).
 *
 * Normal mode is the built-in Trime keyboard; script mode pops up no
 * keyboard and the script injects text directly. Script stop restores
 * normal mode automatically (FeatureBridge.Globals.onScriptStop).
 *
 * dollarPrefix = false: the script surface is exactly `ime`.
 */
@ScriptModule(name = "ime", dollarPrefix = false)
class ImeModule(private val runtime: ScriptRuntime) {

    private val bridge get() = runtime.featureGlobals.ime

    /** true = script mode (no keyboard popup), false = normal Trime keyboard. */
    @ScriptFunction
    fun setScriptMode(enabled: Boolean): Boolean = bridge.setScriptMode(enabled)

    @ScriptFunction
    fun isScriptMode(): Boolean = bridge.isScriptMode()

    /** True when any AutoJs IME is the system default (inputText bridges across packages). */
    @ScriptFunction
    fun isDefaultIme(): Boolean = bridge.isDefaultIme()

    /** Commit text directly into the focused input field. */
    @ScriptFunction
    fun inputText(text: String): Boolean = bridge.inputText(text)

    /** Editor action （发送/搜索/完成） first, ENTER key event fallback. */
    @ScriptFunction
    fun pressEnter(): Boolean = bridge.pressEnter()

    @ScriptFunction
    fun pressDelete(): Boolean = bridge.pressDelete()

    @ScriptFunction
    fun pressBackspace(): Boolean = bridge.pressBackspace()

    /** Raw Android key code, e.g. 66 = ENTER, 67 = DEL. */
    @ScriptFunction
    fun pressKey(keyCode: Int): Boolean = bridge.pressKey(keyCode)

    /** Clear all text in the focused input field. */
    @ScriptFunction
    fun clearText(): Boolean = bridge.clearText()

    @ScriptFunction
    fun getErrorMsg(): String? = bridge.getErrorMsg()
}
