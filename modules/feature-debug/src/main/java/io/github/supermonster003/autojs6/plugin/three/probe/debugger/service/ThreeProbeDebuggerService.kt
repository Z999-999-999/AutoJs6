package io.github.supermonster003.autojs6.plugin.three.probe.debugger.service

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.ControlPlaneException
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.DebugAdapterRuntime
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.HostCallerVerifier
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.ServerSettingsStore
import org.autojs.plugin.common.api.PluginInfo
import org.autojs.plugin.debug.adapter.api.DebugAdapterCapabilityKeys
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract
import org.autojs.plugin.debug.adapter.api.IDebugAdapterCallback
import org.autojs.plugin.debug.adapter.api.IDebugAdapterPlugin
import org.autojs.plugin.debug.adapter.api.IDebugAdapterSession
import org.autojs.plugin.debug.adapter.api.IDebugHostBroker

/**
 * Answers `org.autojs.plugin.DEBUG_ADAPTER` (category `debug-adapter`) in the `:debug_adapter` process, guarded by
 * `org.autojs.permission.PLUGIN`, through the host contract `libs/debug-adapter-api.aar` (roadmap P2.1, decision T40).
 * From roadmap P3.1 on `getCapabilities` carries the T74 keys and `openServer` hands the host broker to
 * [DebugAdapterRuntime], which runs the listener in this process (decisions T94 - T99). Only the installed same-signer
 * AutoJs6 host may open a server (roadmap T24); `getInfo` and `getCapabilities` stay open to Plugin Center discovery.
 * zh-CN: 在 `:debug_adapter` 进程中响应 `org.autojs.plugin.DEBUG_ADAPTER` (category `debug-adapter`), 受
 * `org.autojs.permission.PLUGIN` 保护, 使用宿主契约 `libs/debug-adapter-api.aar` (路线图 P2.1, 决策 T40). 路线图 P3.1 起
 * `getCapabilities` 带上 T74 的能力键, `openServer` 把宿主代理交给 [DebugAdapterRuntime], 由它在本进程中运行监听 (决策 T94 - T99).
 * 只有已安装且签名相同的 AutoJs6 宿主可以打开服务 (路线图 T24); `getInfo` 与 `getCapabilities` 仍对插件中心的发现开放.
 */
class ThreeProbeDebuggerService : Service() {

    private val verifier by lazy { HostCallerVerifier(this) }

    private val binder = object : IDebugAdapterPlugin.Stub() {

        override fun getInfo(): PluginInfo = pluginRuntimeFields().toPluginInfo()

        override fun getCapabilities(): Bundle = pluginRuntimeFields().capabilities().apply {
            putBoolean(DebugAdapterCapabilityKeys.USER_STOPPED, ServerSettingsStore(this@ThreeProbeDebuggerService).userStopped)
        }

        override fun openServer(config: Bundle?, broker: IDebugHostBroker?, callback: IDebugAdapterCallback?): IDebugAdapterSession {
            val uid = verifier.enforceHost()
            if (broker == null) {
                throw ControlPlaneException(DebugAdapterContract.ERROR_INVALID_CONFIG, "openServer needs the host broker")
            }
            return DebugAdapterRuntime.get(this@ThreeProbeDebuggerService).openSession(config, broker, callback, uid, verifier)
        }

    }

    override fun onBind(intent: Intent?): IBinder = binder

}
