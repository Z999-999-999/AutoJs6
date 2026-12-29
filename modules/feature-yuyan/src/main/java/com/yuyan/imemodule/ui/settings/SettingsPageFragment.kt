package com.yuyan.imemodule.ui.settings

import android.content.SharedPreferences
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import com.yuyan.imemodule.R
import com.yuyan.imemodule.prefs.AppPrefs

abstract class SettingsPageFragment : Fragment() {

    protected lateinit var page: SettingsPage
    private var sharedPreferences: SharedPreferences? = null
    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ctx.getColor(R.color.settings_page))
            setPadding(0, 0, 0, ctx.sdp(24))
        }
        val scroll = ScrollView(ctx).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(ctx.getColor(R.color.settings_page))
            addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            view.updatePadding(bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
            insets
        }
        page = SettingsPage(ctx, content)
        return scroll
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        onBuildPage(page)
    }

    protected abstract fun onBuildPage(page: SettingsPage)

    override fun onStart() {
        super.onStart()
        val sp = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            page.refreshBindings()
        }
        sharedPreferences = sp
        prefsListener = listener
        sp.registerOnSharedPreferenceChangeListener(listener)
        page.refreshBindings()
    }

    override fun onStop() {
        if (::page.isInitialized) page.stopPreviews()
        prefsListener?.let { listener ->
            sharedPreferences?.unregisterOnSharedPreferenceChangeListener(listener)
        }
        prefsListener = null
        sharedPreferences = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            AppPrefs.getInstance().syncToDeviceEncryptedStorage()
        }
        super.onStop()
    }
}
