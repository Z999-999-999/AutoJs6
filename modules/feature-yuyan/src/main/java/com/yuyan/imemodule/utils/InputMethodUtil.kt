package com.yuyan.imemodule.utils

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.yuyan.imemodule.application.Launcher
import com.yuyan.imemodule.service.ImeService

object InputMethodUtil {

    @JvmField
    val serviceName: String = ImeService::class.java.name

    /**
     * 宿主 AutoJs6 声明的输入法服务是子类 AutoJsImeService（类名不变保系统设置与
     * 跨包桥），不是语燕原 ImeService。启用/选中判定必须两个类名都认，
     * 否则永远判定未启用，设置页被 SetupActivity 向导拦截（真机已复现）。
     */
    private val serviceNames: Set<String> = setOf(
        serviceName,
        "org.autojs.feature.ime.AutoJsImeService",
    )

    @JvmField
    val componentName: String =
        ComponentName(Launcher.instance.context, ImeService::class.java).flattenToShortString()

    private val componentNames: Set<String>
        get() = serviceNames.mapTo(mutableSetOf()) {
            ComponentName(Launcher.instance.context.packageName, it).flattenToShortString()
        }

    fun isEnabled(): Boolean {
        return Launcher.instance.context.inputMethodManager.enabledInputMethodList.any {
            it.packageName == Launcher.instance.context.packageName && it.serviceName in serviceNames
        }
    }

    fun isSelected(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Launcher.instance.context.inputMethodManager.currentInputMethodInfo?.let {
                it.packageName == Launcher.instance.context.packageName && it.serviceName in serviceNames
            } ?: false
        } else {
            getSecureSettings(Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.let { it in componentNames } ?: false
        }
    }

    fun startSettingsActivity(context: Context) =
        context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })

    fun showPicker() = Launcher.instance.context.inputMethodManager.showInputMethodPicker()
}