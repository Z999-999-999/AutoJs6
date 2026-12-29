package com.yuyan.imemodule.ui.fragment

import androidx.appcompat.app.AppCompatActivity
import com.yuyan.imemodule.R
import com.yuyan.imemodule.keyboard.KeyboardManager
import com.yuyan.imemodule.prefs.AppPrefs
import com.yuyan.imemodule.prefs.InputFeedbacks
import com.yuyan.imemodule.ui.settings.SettingsPage
import com.yuyan.imemodule.ui.settings.SettingsPageFragment

class KeyboardFeedbacksFragment : SettingsPageFragment() {

    override fun onBuildPage(page: SettingsPage) {
        val prefs = AppPrefs.getInstance().internal

        page.sectionTitle(R.string.button_sound_volume)
        page.card(
            page.switchRow(
                title = R.string.button_sound_volume, pref = prefs.keyPressSoundEnable,
                onAfterChange = { enabled ->
                    if (enabled) InputFeedbacks.soundEffect(InputFeedbacks.SoundEffect.Standard)
                }
            ),
            page.sliderRow(
                title = R.string.sound_level, pref = prefs.keyPressSoundLevel, min = 0, max = 100,
                tickLabels = resources.getStringArray(R.array.sound_labels),
                enableWhen = { prefs.keyPressSoundEnable.getValue() },
                onCommit = {
                    if (prefs.keyPressSoundEnable.getValue()) {
                        InputFeedbacks.soundEffect(InputFeedbacks.SoundEffect.Standard)
                    }
                }
            )
        )

        page.sectionTitle(R.string.button_vibration_amplitude)
        page.card(
            page.switchRow(
                title = R.string.button_vibration_amplitude,
                pref = prefs.keyPressVibrationEnable,
                onAfterChange = { enabled ->
                    if (enabled) InputFeedbacks.hapticFeedback(page.root)
                }
            ),
            page.sliderRow(
                title = R.string.vibration_level, pref = prefs.keyPressVibrationLevel, min = 1, max = 6,
                tickLabels = resources.getStringArray(R.array.vibrate_labels),
                enableWhen = { prefs.keyPressVibrationEnable.getValue() },
                onCommit = { InputFeedbacks.hapticFeedback(page.root) }
            )
        )
    }

    override fun onResume() {
        super.onResume()
        (activity as AppCompatActivity).supportActionBar?.setTitle(R.string.keyboard_feedback)
    }

    override fun onStop() {
        super.onStop()
        KeyboardManager.instance.clearKeyboard()
    }
}
