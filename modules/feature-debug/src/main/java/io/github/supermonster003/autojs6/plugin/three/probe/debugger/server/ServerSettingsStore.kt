package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract
import java.io.File
import java.io.IOException

/**
 * The listener settings saved by the plugin (the values a missing `openServer` key falls back to) and the user's stop
 * intent behind `debugAdapterUserStopped`. Both live in small JSON files written through [AtomicFile], because the
 * `:debug_adapter` process reads them and the settings screen of roadmap P4.2 writes them from the default process;
 * every read goes to the file, nothing is cached across processes. A missing or unreadable file means the defaults.
 * zh-CN: 插件保存的监听设置 (`openServer` 缺少某键时回退到的值) 与 `debugAdapterUserStopped` 背后的用户停止意图. 两者都放在经
 * [AtomicFile] 写入的小 JSON 文件里: `:debug_adapter` 进程读取, 路线图 P4.2 的设置界面在默认进程写入; 每次都读文件, 不跨进程缓存.
 * 文件缺失或无法读取时使用默认值.
 */
internal class ServerSettingsStore(private val directory: File) {

    constructor(context: Context) : this(context.applicationContext.filesDir)

    private val settingsFile = AtomicFile(File(directory, SETTINGS_FILE))

    private val lifecycleFile = AtomicFile(File(directory, LIFECYCLE_FILE))

    /**
     * The saved listener settings; label and start reason are never saved.
     * zh-CN: 已保存的监听设置; 标签与启动原因不保存.
     */
    fun load(): ServerConfig {
        val stored = read(settingsFile, StoredSettings.serializer()) ?: return ServerConfig()
        return ServerConfig(
            dapPort = stored.dapPort,
            relayPort = stored.relayPort,
            bindScope = stored.bindScope,
            tokenMode = stored.tokenMode,
        )
    }

    fun save(config: ServerConfig) {
        val stored = StoredSettings(config.dapPort, config.relayPort, config.bindScope, config.tokenMode)
        write(settingsFile, JSON.encodeToString(StoredSettings.serializer(), stored))
    }

    /**
     * True after the user stopped the listener (`user_request`), until it reaches `running` again (decision T97).
     * zh-CN: 用户停止监听 (`user_request`) 之后为 true, 直到监听再次进入 `running` (决策 T97).
     */
    var userStopped: Boolean
        get() = read(lifecycleFile, StoredLifecycle.serializer())?.userStopped ?: false
        set(value) {
            if (userStopped == value) return
            write(lifecycleFile, JSON.encodeToString(StoredLifecycle.serializer(), StoredLifecycle(value)))
        }

    private fun <T> read(file: AtomicFile, serializer: kotlinx.serialization.KSerializer<T>): T? {
        if (!file.baseFile.exists()) return null
        return try {
            JSON.decodeFromString(serializer, file.readFully().toString(Charsets.UTF_8))
        } catch (error: Exception) {
            // Never log the content. zh-CN: 不记录文件内容.
            Log.w(TAG, "Ignoring the unreadable ${file.baseFile.name} (${error.javaClass.simpleName})")
            null
        }
    }

    private fun write(file: AtomicFile, text: String) {
        val stream = try {
            file.startWrite()
        } catch (error: IOException) {
            Log.w(TAG, "Cannot write ${file.baseFile.name} (${error.javaClass.simpleName})")
            return
        }
        try {
            stream.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (error: IOException) {
            file.failWrite(stream)
            Log.w(TAG, "Cannot write ${file.baseFile.name} (${error.javaClass.simpleName})")
        }
    }

    @Serializable
    private class StoredSettings(
        val dapPort: Int = DebugAdapterContract.DEFAULT_DAP_PORT,
        val relayPort: Int = DebugAdapterContract.DEFAULT_RELAY_PORT,
        val bindScope: String = DebugAdapterContract.BIND_SCOPE_LOOPBACK,
        val tokenMode: Boolean = false,
    )

    @Serializable
    private class StoredLifecycle(val userStopped: Boolean = false)

    internal companion object {

        const val SETTINGS_FILE = "server-settings.json"

        const val LIFECYCLE_FILE = "server-lifecycle.json"

        private const val TAG = "ProbeServerSettings"

        private val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    }

}
