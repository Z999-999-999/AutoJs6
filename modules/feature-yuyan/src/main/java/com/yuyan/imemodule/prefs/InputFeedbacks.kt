package com.yuyan.imemodule.prefs

import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import com.yuyan.imemodule.R
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.utils.vibrator

object InputFeedbacks {
    private val soundEnable by AppPrefs.getInstance().internal.keyPressSoundEnable
    private val soundLevel by AppPrefs.getInstance().internal.keyPressSoundLevel
    private val vibrationEnable by AppPrefs.getInstance().internal.keyPressVibrationEnable
    private val vibrationLevel by AppPrefs.getInstance().internal.keyPressVibrationLevel
    private val vibrator = Launcher.instance.context.vibrator
    private val hasAmplitudeControl = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && vibrator.hasAmplitudeControl()

    // 2-6 档位对应弱、较弱、适中、较强、强
    private val vibrationDurations = longArrayOf(10L, 12L, 15L, 18L, 22L)
    private val vibrationAmplitudes = intArrayOf(90, 130, 175, 215, 255)

    private val soundPool: SoundPool by lazy {
        SoundPool.Builder()
            .setMaxStreams(4)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .build()
    }

    private val soundIds: Map<SoundEffect, Int> by lazy {
        val context = Launcher.instance.context
        mapOf(
            SoundEffect.Standard to soundPool.load(context, R.raw.keypress_standard, 1),
            SoundEffect.SpaceBar to soundPool.load(context, R.raw.keypress_space, 1),
            SoundEffect.Delete to soundPool.load(context, R.raw.keypress_delete, 1),
            SoundEffect.Return to soundPool.load(context, R.raw.keypress_return, 1),
        )
    }

    /**
     * 触感反馈：1 跟随系统按键触感、2-6 由弱到强；开关关闭时不振动
     */
    fun hapticFeedback(view: View?) {
        if (!vibrationEnable) return
        when (val level = vibrationLevel.coerceIn(1, 6)) {
            1 -> {
                // 免系统触感开关与 View 开关影响，跟随系统按键触感
                val flags = HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING or
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                val handled = view?.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, flags) ?: false
                if (!handled) vibrate(10L, 128)
            }
            else -> {
                val index = level - 2
                vibrate(vibrationDurations[index], vibrationAmplitudes[index])
            }
        }
    }

    private fun vibrate(duration: Long, amplitude: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val effect = VibrationEffect.createOneShot(
                duration,
                if (hasAmplitudeControl) amplitude else VibrationEffect.DEFAULT_AMPLITUDE
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // 部分 ROM（如 MIUI）按 usage 分流触感强度，走 HARDWARE_FEEDBACK 才不被
                // TOUCH / IME 关闭或「静音震动」过滤，也不会忽略线性马达振幅
                vibrator.vibrate(
                    effect,
                    VibrationAttributes.createForUsage(VibrationAttributes.USAGE_HARDWARE_FEEDBACK)
                )
            } else {
                vibrator.vibrate(effect)
            }
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(duration)
        }
    }

    enum class SoundEffect {
        Standard, SpaceBar, Delete, Return;

        companion object {
            fun fromKeyCode(keyCode: Int): SoundEffect = when (keyCode) {
                KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> Delete
                KeyEvent.KEYCODE_SPACE -> SpaceBar
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Return
                else -> Standard
            }
        }
    }

    fun soundEffect(effect: SoundEffect) {
        if (!soundEnable) return
        val level = soundLevel.coerceIn(0, 100)
        if (level <= 0) return
        val soundId = soundIds[effect] ?: return
        val volume = level / 100f
        soundPool.play(soundId, volume, volume, 1, 0, 1f)
    }

    /**
     * 点击反馈：音效 + 触感，键盘按键、候选词、符号等点击统一走这里
     */
    fun clickFeedback(view: View?, keyCode: Int = KeyEvent.KEYCODE_UNKNOWN) {
        soundEffect(SoundEffect.fromKeyCode(keyCode))
        hapticFeedback(view)
    }

}
