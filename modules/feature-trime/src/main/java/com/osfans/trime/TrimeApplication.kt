package com.osfans.trime

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.preference.PreferenceManager
import com.osfans.trime.data.db.ClipboardHelper
import com.osfans.trime.data.db.CollectionHelper
import com.osfans.trime.data.prefs.AppPrefs
import com.osfans.trime.data.theme.ThemeManager
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.plus
import timber.log.Timber
import java.io.File

/** Vendored Trime runtime holder: initialized by host IME service, not an Application. */
class TrimeApplication private constructor(context: Context) {
    val applicationContext: Context = context.applicationContext
    val coroutineScope = MainScope() + CoroutineName("TrimeApplication")
    var isDirectBootMode = false
        private set
    val directBootAwareContext: Context
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isDirectBootMode) {
            applicationContext.createDeviceProtectedStorageContext()
        } else applicationContext
    val externalFilesDir: File
        get() = with(directBootAwareContext) { getExternalFilesDir(null) ?: filesDir }

    companion object {
        private var instance: TrimeApplication? = null
        private var lastPid: Int? = null
        const val PERMISSION_TEST_INPUT_METHOD = "android.permission.READ_INPUT_STATE"
        fun getInstance() = instance ?: throw IllegalStateException("Trime not initialized")
        fun getLastPid() = lastPid
        @Synchronized
        fun init(context: Context): TrimeApplication {
            instance?.let { return it }
            val app = TrimeApplication(context)
            instance = app
            runCatching {
                if (Timber.treeCount == 0) {
                    Timber.plant(object : Timber.Tree() {
                        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                            if (priority < Log.INFO) return
                            Log.println(priority, "Trime", message)
                        }
                    })
                }
                runCatching { Class.forName("splitties.init.AppCtxKt").getMethod("injectAsAppCtx", Context::class.java).invoke(null, app.applicationContext) }
                val ctx = app.directBootAwareContext
                val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
                val appPrefs = AppPrefs.initDefault(prefs)
                appPrefs.internal.pid.apply { lastPid = getValue(); setValue(Process.myPid()) }
                runCatching { appPrefs.profile.dataStorageMode.setValue(com.osfans.trime.core.data.DataStorageMode.APP_STORAGE) }
                ClipboardHelper.init(ctx)
                CollectionHelper.init(ctx)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    AppPrefs.defaultInstance().syncToDeviceEncryptedStorage()
                    ThemeManager.syncToDeviceEncryptedStorage()
                }
            }.onFailure { Log.e("Trime", "init failed", it) }
            return app
        }
    }
}
