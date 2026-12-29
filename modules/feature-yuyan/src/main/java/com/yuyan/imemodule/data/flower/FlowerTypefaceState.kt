package com.yuyan.imemodule.data.flower

import com.yuyan.imemodule.prefs.AppPrefs

/** 花漾字的运行时开关与当前类型；进程重启后回到关闭状态。 */
object FlowerTypefaceState {
    @Volatile
    private var enabled = false

    @Volatile
    private var mode = FlowerTypefaceMode.Mars

    fun isEnabled(): Boolean = enabled

    fun currentMode(): FlowerTypefaceMode? = if (enabled) mode else null

    fun enable() {
        mode = AppPrefs.getInstance().internal.flowerTypefaceDefault.getValue()
        enabled = true
    }

    fun disable() {
        enabled = false
    }

    fun select(mode: FlowerTypefaceMode) {
        this.mode = mode
        AppPrefs.getInstance().internal.flowerTypefaceDefault.setValue(mode)
    }
}
