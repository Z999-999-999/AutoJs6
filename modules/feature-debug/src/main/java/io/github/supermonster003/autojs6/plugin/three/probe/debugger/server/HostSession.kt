package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import android.os.Bundle
import android.os.DeadObjectException
import android.os.RemoteException
import android.util.Log
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.ServerBundles.toBundle
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract
import org.autojs.plugin.debug.adapter.api.IDebugAdapterCallback
import org.autojs.plugin.debug.adapter.api.IDebugAdapterSession
import org.autojs.plugin.debug.adapter.api.IDebugHostBroker

/**
 * The session Binder of one `openServer` call. Every method first checks that the caller is still the host UID that
 * opened it (roadmap T24); the work happens in [DebugAdapterRuntime].
 * zh-CN: 一次 `openServer` 调用的会话 Binder. 每个方法先检查调用方仍是打开它的宿主 UID (路线图 T24); 具体工作由 [DebugAdapterRuntime] 完成.
 */
internal class HostSession(
    private val runtime: DebugAdapterRuntime,
    val remoteBroker: IDebugHostBroker,
    callback: IDebugAdapterCallback?,
    private val ownerUid: Int,
    private val verifier: HostCallerVerifier?,
    /**
     * The configuration in effect for this session; written under the runtime lock.
     * zh-CN: 本会话生效的配置; 在运行时的锁内写入.
     */
    @Volatile var config: ServerConfig,
    /**
     * An `invalid_config` detail found while reading the `openServer` Bundle; the listener then fails right away.
     * zh-CN: 读取 `openServer` Bundle 时发现的 `invalid_config` 详情; 此时监听立即失败.
     */
    @Volatile var pendingProblem: String?,
    /**
     * The values the host gave in `openServer` and `updateConfig`, merged; the saved settings under them change when
     * the user edits them on the phone (roadmap P4.2, decision T147). Written under the runtime lock.
     * zh-CN: 宿主在 `openServer` 与 `updateConfig` 中给出的值 (合并后); 其下的已保存设置会在用户于手机上修改时变化 (路线图 P4.2, 决策 T147).
     * 在运行时的锁内写入.
     */
    @Volatile var overrides: ServerConfigOverrides = ServerConfigOverrides(),
) : IDebugAdapterSession.Stub(), TunnelPeer {

    @Volatile
    var callback: IDebugAdapterCallback? = callback
        private set

    /**
     * The connected broker, set on the lifecycle thread once `getBrokerInfo` answered.
     * zh-CN: 已连接的代理, `getBrokerInfo` 应答后在生命周期线程上设置.
     */
    @Volatile
    var broker: HostBroker? = null

    @Volatile
    var isOpen: Boolean = true
        private set

    val isHostAlive: Boolean get() = remoteBroker.asBinder().isBinderAlive

    override fun getStatus(): Bundle {
        verify()
        return runtime.statusFor(this).toBundle()
    }

    override fun updateConfig(config: Bundle?) {
        verify()
        runtime.updateSession(this, ServerBundles.overrides(config))
    }

    override fun sendTunnelFrame(frame: Bundle?) {
        verify()
        runtime.onTunnelFrame(this, frame)
    }

    override fun stop(reason: Bundle?) {
        verify()
        val (code, message) = ServerBundles.reasonCode(reason)
        runtime.stopFromHost(this, code, message)
    }

    override fun close() {
        verify()
        runtime.closeSession(this)
    }

    fun publishStatus(status: ServerStatus) {
        if (!isOpen) return
        val target = callback ?: return
        try {
            target.onStatus(status.toBundle())
        } catch (error: RemoteException) {
            Log.w(TAG, "Status not delivered to the host (${error.javaClass.simpleName})")
        } catch (error: RuntimeException) {
            Log.w(TAG, "Status not delivered to the host (${error.javaClass.simpleName})")
        }
    }

    fun publishEvent(event: Bundle) {
        if (!isOpen) return
        val target = callback ?: return
        try {
            target.onEvent(event)
        } catch (error: RemoteException) {
            Log.w(TAG, "Event not delivered to the host (${error.javaClass.simpleName})")
        } catch (error: RuntimeException) {
            Log.w(TAG, "Event not delivered to the host (${error.javaClass.simpleName})")
        }
    }

    override val isAlive: Boolean get() = isOpen && callback?.asBinder()?.isBinderAlive == true

    /**
     * Sends one tunnel frame (oneway). A failed small transaction to a host that is still alive means its oneway buffer
     * is full ([TunnelDelivery.BUSY]): Android reports that as [DeadObjectException] too.
     * zh-CN: 发送一个隧道帧 (oneway). 发给仍然存活的宿主的小事务失败, 说明它的 oneway 缓冲区已满 ([TunnelDelivery.BUSY]): Android 对此同样报
     * [DeadObjectException].
     */
    override fun postTunnelFrame(frame: Bundle): TunnelDelivery {
        if (!isOpen) return TunnelDelivery.GONE
        val target = callback ?: return TunnelDelivery.GONE
        return try {
            target.onTunnelFrame(frame)
            TunnelDelivery.DELIVERED
        } catch (_: DeadObjectException) {
            if (isOpen && target.asBinder().isBinderAlive) TunnelDelivery.BUSY else TunnelDelivery.GONE
        } catch (error: RemoteException) {
            if (isOpen && target.asBinder().isBinderAlive) {
                TunnelDelivery.BUSY
            } else {
                Log.w(TAG, "Tunnel frame not delivered to the host (${error.javaClass.simpleName})")
                TunnelDelivery.GONE
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Tunnel frame not delivered to the host (${error.javaClass.simpleName})")
            TunnelDelivery.GONE
        }
    }

    /**
     * Ends this session's link to the runtime: no more callbacks, the broker death link is dropped.
     * zh-CN: 结束本会话与运行时的联系: 不再回调, 解除代理的死亡监听.
     */
    fun detach() {
        isOpen = false
        callback = null
        broker?.release()
    }

    private fun verify() {
        verifier?.enforceSessionOwner(ownerUid)
    }

    private companion object {
        const val TAG = "ProbeHostSession"
    }

}

/**
 * The session returned when `openServer` cannot even begin (an unsupported contract version): it answers the same
 * `failed` snapshot until the host closes it and keeps neither the broker nor the callback.
 * zh-CN: `openServer` 根本无法开始 (契约版本不支持) 时返回的会话: 在宿主关闭之前一直返回同一个 `failed` 快照, 不持有代理与回调.
 */
internal class FailedSession(val snapshot: ServerStatus) : IDebugAdapterSession.Stub() {

    override fun getStatus(): Bundle = snapshot.toBundle()

    override fun updateConfig(config: Bundle?) = Unit

    override fun sendTunnelFrame(frame: Bundle?) = Unit

    override fun stop(reason: Bundle?) = Unit

    override fun close() = Unit

    companion object {

        fun unsupportedContract(detail: String): FailedSession = FailedSession(
            ServerStatus(state = DebugAdapterContract.STATE_FAILED).withError(DebugAdapterContract.ERROR_UNSUPPORTED_CONTRACT, detail),
        )

    }

}
