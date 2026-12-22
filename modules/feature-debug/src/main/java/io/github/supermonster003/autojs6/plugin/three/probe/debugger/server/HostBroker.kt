package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract
import org.autojs.plugin.debug.adapter.api.IDebugHostBroker

/**
 * What the host broker announced in `getBrokerInfo()` (debug adapter protocol v1, "Broker info"). Missing ceilings
 * fall back to the contract ceilings, and a host value above a contract ceiling is cut to it, so the plugin never
 * relies on more than version 1 promises.
 * zh-CN: 宿主代理在 `getBrokerInfo()` 中声明的内容 (调试适配器协议 v1, "Broker info"). 缺少的上限回退到契约上限, 宿主给出的值超过契约上限时
 * 截到契约上限, 插件不依赖超出版本 1 承诺的东西.
 */
internal data class BrokerInfo(
    val contractVersion: Int = DebugAdapterContract.CONTRACT_VERSION,
    val brokerId: String? = null,
    val hostVersionCode: Long = 0L,
    val hostVersionName: String? = null,
    val methods: Set<String> = emptySet(),
    val engines: Set<String> = emptySet(),
    val features: Set<String> = emptySet(),
    val exceptionFilters: List<String> = emptyList(),
    val evaluateContexts: Set<String> = emptySet(),
    val maxSessions: Int = DebugAdapterContract.MAX_SESSIONS,
    val maxConcurrentCalls: Int = DebugAdapterContract.MAX_CONCURRENT_CALLS_PER_SESSION,
    val maxInlineJsonBytes: Int = DebugAdapterContract.MAX_INLINE_JSON_BYTES,
    val maxPayloadBytes: Int = DebugAdapterContract.MAX_PAYLOAD_BYTES,
) {

    fun supports(method: String): Boolean = method in methods

    fun hasFeature(feature: String): Boolean = feature in features

    companion object {

        /**
         * Reads a `getBrokerInfo()` Bundle; a missing `contractVersion` counts as version 1 (decision T95).
         * zh-CN: 读取 `getBrokerInfo()` 的 Bundle; 缺少 `contractVersion` 时视为版本 1 (决策 T95).
         */
        fun from(bundle: Bundle?): BrokerInfo {
            if (bundle == null) return BrokerInfo()
            return BrokerInfo(
                contractVersion = bundle.intOr(DebugAdapterContract.KEY_CONTRACT_VERSION, DebugAdapterContract.CONTRACT_VERSION),
                brokerId = bundle.getString(DebugAdapterContract.KEY_BROKER_ID),
                hostVersionCode = bundle.longOr(DebugAdapterContract.KEY_BROKER_HOST_VERSION_CODE, 0L),
                hostVersionName = bundle.getString(DebugAdapterContract.KEY_BROKER_HOST_VERSION_NAME),
                methods = bundle.getStringArray(DebugAdapterContract.KEY_BROKER_METHODS).orEmpty().toSet(),
                engines = bundle.getStringArray(DebugAdapterContract.KEY_BROKER_ENGINES).orEmpty().toSet(),
                features = bundle.getStringArray(DebugAdapterContract.KEY_BROKER_FEATURES).orEmpty().toSet(),
                exceptionFilters = bundle.getStringArray(DebugAdapterContract.KEY_BROKER_EXCEPTION_FILTERS).orEmpty().toList(),
                evaluateContexts = bundle.getStringArray(DebugAdapterContract.KEY_BROKER_EVALUATE_CONTEXTS).orEmpty().toSet(),
                maxSessions = bundle.ceiling(DebugAdapterContract.KEY_BROKER_MAX_SESSIONS, DebugAdapterContract.MAX_SESSIONS),
                maxConcurrentCalls = bundle.ceiling(DebugAdapterContract.KEY_BROKER_MAX_CONCURRENT_CALLS, DebugAdapterContract.MAX_CONCURRENT_CALLS_PER_SESSION),
                maxInlineJsonBytes = bundle.ceiling(DebugAdapterContract.KEY_BROKER_MAX_INLINE_JSON_BYTES, DebugAdapterContract.MAX_INLINE_JSON_BYTES),
                maxPayloadBytes = bundle.ceiling(DebugAdapterContract.KEY_BROKER_MAX_PAYLOAD_BYTES, DebugAdapterContract.MAX_PAYLOAD_BYTES),
            )
        }

        private fun Bundle.intOr(key: String, fallback: Int): Int {
            @Suppress("DEPRECATION")
            return (get(key) as? Number)?.toInt() ?: fallback
        }

        private fun Bundle.longOr(key: String, fallback: Long): Long {
            @Suppress("DEPRECATION")
            return (get(key) as? Number)?.toLong() ?: fallback
        }

        private fun Bundle.ceiling(key: String, contractCeiling: Int): Int {
            val value = intOr(key, contractCeiling)
            return if (value <= 0) contractCeiling else minOf(value, contractCeiling)
        }

    }

}

/**
 * The host broker of one `openServer` call: the Binder, what it announced and its death link. The plugin never calls
 * `destroy`; the host destroys the broker when the plugin dies (debug adapter protocol v1, "Lifecycle").
 * zh-CN: 一次 `openServer` 的宿主代理: Binder, 它的声明与死亡监听. 插件从不调用 `destroy`; 插件死亡时由宿主销毁代理
 * (调试适配器协议 v1, "Lifecycle").
 */
internal class HostBroker private constructor(
    val remote: IDebugHostBroker,
    val info: BrokerInfo,
) {

    private val lock = Any()

    private var recipient: IBinder.DeathRecipient? = null

    val isAlive: Boolean get() = remote.asBinder().isBinderAlive

    /**
     * Calls [onDeath] once when the host process dies; false when it is already dead.
     * zh-CN: 宿主进程死亡时调用一次 [onDeath]; 已经死亡时返回 false.
     */
    fun watchDeath(onDeath: () -> Unit): Boolean = synchronized(lock) {
        if (recipient != null) return true
        val deathRecipient = IBinder.DeathRecipient {
            synchronized(lock) { recipient = null }
            onDeath()
        }
        return try {
            remote.asBinder().linkToDeath(deathRecipient, 0)
            recipient = deathRecipient
            true
        } catch (_: RemoteException) {
            false
        }
    }

    /**
     * Drops the death link; the broker itself stays with the host.
     * zh-CN: 解除死亡监听; 代理本身仍归宿主所有.
     */
    fun release() {
        val deathRecipient = synchronized(lock) { recipient.also { recipient = null } } ?: return
        runCatching { remote.asBinder().unlinkToDeath(deathRecipient, 0) }
    }

    companion object {

        private const val TAG = "ProbeHostBroker"

        /**
         * Reads the broker info and checks its contract version; throws [ControlPlaneException] with
         * `unsupported_contract` for a version outside the supported range and `internal` when the host cannot answer.
         * zh-CN: 读取代理信息并检查其契约版本; 版本不在支持范围内时抛出 `unsupported_contract`, 宿主无法应答时抛出 `internal`
         * ([ControlPlaneException]).
         */
        fun connect(remote: IDebugHostBroker): HostBroker {
            val bundle = try {
                remote.brokerInfo
            } catch (error: RemoteException) {
                Log.w(TAG, "getBrokerInfo failed (${error.javaClass.simpleName})")
                throw ControlPlaneException(DebugAdapterContract.ERROR_INTERNAL, "the host broker did not answer getBrokerInfo")
            } catch (error: RuntimeException) {
                Log.w(TAG, "getBrokerInfo failed (${error.javaClass.simpleName})")
                throw ControlPlaneException(DebugAdapterContract.ERROR_INTERNAL, "the host broker failed in getBrokerInfo")
            }
            val info = BrokerInfo.from(bundle)
            if (!ServerConfigRules.contractSupported(info.contractVersion)) {
                throw ControlPlaneException(
                    DebugAdapterContract.ERROR_UNSUPPORTED_CONTRACT,
                    "the host broker speaks contract version ${info.contractVersion}; this plugin supports " +
                        "${DebugAdapterContract.MIN_CONTRACT_VERSION} - ${DebugAdapterContract.MAX_CONTRACT_VERSION}",
                )
            }
            return HostBroker(remote, info)
        }

    }

}
