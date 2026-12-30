package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import android.content.Context
import android.os.Bundle
import android.util.Log
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap.DapServerEndpoint
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.ServerBundles.toBundle
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.ui.notify.PauseNotifier
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.ui.pairing.NotificationPairingPrompter
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract
import org.autojs.plugin.debug.adapter.api.IDebugAdapterCallback
import org.autojs.plugin.debug.adapter.api.IDebugAdapterSession
import org.autojs.plugin.debug.adapter.api.IDebugHostBroker
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The listener of the `:debug_adapter` process and its host session (roadmap P3.1, debug adapter protocol v1, "State
 * Machine"). One host session at a time; every state change and every callback runs on one lifecycle thread, so the
 * host sees the snapshots in order: `stopped -> starting -> running -> stopping -> stopped`, `starting -> failed`, and
 * `running -> stopping -> starting -> running` for a configuration change. When the host dies the listener stays up
 * with `statusHostAvailable = false` until the next `openServer` brings a new broker.
 * zh-CN: `:debug_adapter` 进程的监听器及其宿主会话 (路线图 P3.1, 调试适配器协议 v1, "State Machine"). 同一时间只有一个宿主会话; 所有状态
 * 变化与回调都在同一个生命周期线程上执行, 宿主按顺序看到快照: `stopped -> starting -> running -> stopping -> stopped`,
 * `starting -> failed`, 配置改变时 `running -> stopping -> starting -> running`. 宿主死亡后监听保持运行, `statusHostAvailable = false`,
 * 直到下一次 `openServer` 带来新代理.
 */
internal class DebugAdapterRuntime internal constructor(
    private val settings: ServerSettingsStore,
    private val foreground: ForegroundHost,
    private val endpointFactory: DapEndpointFactory,
    /**
     * The paired computers (roadmap P3.5) behind `statusPairedClientCount` and revocation; null in tests of earlier
     * stages (count 0).
     * zh-CN: 已配对的电脑 (路线图 P3.5), 用于 `statusPairedClientCount` 与撤销; 早期阶段的测试中为 null (计数为 0).
     */
    private val pairingStore: PairingStore? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /**
     * Receives every published snapshot on the lifecycle thread (the foreground service, tests).
     * zh-CN: 在生命周期线程上接收每个发布的快照 (前台服务, 测试).
     */
    fun interface StatusObserver {
        fun onStatus(status: ServerStatus)
    }

    private val lock = Any()

    private val lifecycle: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "probe-lifecycle").apply { isDaemon = true }
    }

    private val observers = CopyOnWriteArraySet<StatusObserver>()

    /**
     * Roadmap P4.1 - P4.3 (decision T145): receives every [RuntimeSnapshot] on the lifecycle thread (the screens'
     * bridge, the pause notification).
     * zh-CN: 路线图 P4.1 - P4.3 (决策 T145): 在生命周期线程上接收每个 [RuntimeSnapshot] (界面桥接, 暂停通知).
     */
    fun interface SnapshotObserver {
        fun onSnapshot(snapshot: RuntimeSnapshot)
    }

    private val snapshotObservers = CopyOnWriteArraySet<SnapshotObserver>()

    /** Lifecycle thread only; the paired computers, read again when they change. zh-CN: 仅在生命周期线程上访问; 已配对的电脑, 变化时重新读取. */
    private var pairedCache: List<PairedClient>? = null

    /** Guarded by [lock]. zh-CN: 受 [lock] 保护. */
    private var session: HostSession? = null

    @Volatile
    private var status = ServerStatus()

    /** Lifecycle thread only. zh-CN: 仅在生命周期线程上访问. */
    private var endpoint: DapEndpoint? = null

    /** Lifecycle thread only. zh-CN: 仅在生命周期线程上访问. */
    private var listenerConfig: ServerConfig? = null

    /** Lifecycle thread only; tells callbacks of a closed endpoint apart. zh-CN: 仅在生命周期线程上访问; 用于区分已关闭端点的回调. */
    private var generation = 0

    val currentStatus: ServerStatus get() = status

    fun addStatusObserver(observer: StatusObserver) {
        observers += observer
    }

    fun removeStatusObserver(observer: StatusObserver) {
        observers -= observer
    }

    /** Adds [observer] and hands it the current snapshot. zh-CN: 添加 [observer] 并交给它当前快照. */
    fun addSnapshotObserver(observer: SnapshotObserver) {
        snapshotObservers += observer
        post { if (observer in snapshotObservers) deliver(observer, snapshot()) }
    }

    fun removeSnapshotObserver(observer: SnapshotObserver) {
        snapshotObservers -= observer
    }

    /**
     * Roadmap P4.2 (decision T147): the user saved the listener settings on the phone. The current host session takes
     * them under the host's own values; a changed port, scope or token mode restarts a running listener, a failed one
     * tries again. [onDone] gets true when a running listener was restarted, on the lifecycle thread.
     * zh-CN: 路线图 P4.2 (决策 T147): 用户在手机上保存了监听设置. 当前宿主会话在宿主自己的值之下采用它们; 端口, 范围或令牌模式变化时重启运行中的
     * 监听, 失败的监听重试. 运行中的监听被重启时 [onDone] 收到 true, 在生命周期线程上调用.
     */
    fun reloadSettings(onDone: (Boolean) -> Unit = {}) = post {
        val target = currentSession()?.takeIf { isCurrent(it) }
        if (target == null) {
            onDone(false)
            return@post
        }
        val next = target.overrides.applyTo(settings.load())
        if (ServerConfigRules.problem(next) != null) {
            onDone(false)
            return@post
        }
        val restarts = endpoint != null && listenerConfig?.sameListener(next) == false
        synchronized(lock) {
            target.config = next
            target.pendingProblem = null
        }
        applyConfig(target)
        onDone(restarts)
    }

    /**
     * Roadmap P4.3 (decision T149): the "Continue" action of a pause notification.
     * zh-CN: 路线图 P4.3 (决策 T149): 暂停通知的 "继续" 按钮.
     */
    fun continueThread(sessionId: Int, threadId: Int) = post { endpoint?.continueThread(sessionId, threadId) }

    /**
     * Roadmap P4.2 (decision T147): a new pairing token; sessions already let in by the old token stay, new connections
     * need the new one. [onDone] runs on the lifecycle thread.
     * zh-CN: 路线图 P4.2 (决策 T147): 生成新的配对令牌; 已凭旧令牌放行的会话保留, 新连接需要新令牌. [onDone] 在生命周期线程上执行.
     */
    fun rotateToken(onDone: () -> Unit = {}) = post {
        pairingStore?.rotateToken()
        onDone()
    }

    /**
     * `IDebugAdapterPlugin.openServer` after the caller check. An unsupported contract version returns a [FailedSession]
     * that keeps nothing; a second call while a session with a live host is open throws `already_open` (decision T96).
     * zh-CN: 调用方检查通过后的 `IDebugAdapterPlugin.openServer`. 契约版本不支持时返回不持有任何东西的 [FailedSession]; 已有宿主存活的会话时
     * 再次调用抛出 `already_open` (决策 T96).
     */
    fun openSession(
        config: Bundle?,
        remoteBroker: IDebugHostBroker,
        callback: IDebugAdapterCallback?,
        ownerUid: Int,
        verifier: HostCallerVerifier?,
    ): IDebugAdapterSession {
        val version = try {
            ServerBundles.contractVersion(config)
        } catch (error: ControlPlaneException) {
            return failedSession(callback, error.detail)
        }
        if (!ServerConfigRules.contractSupported(version)) {
            return failedSession(
                callback,
                "the host speaks contract version $version; this plugin supports " +
                    "${DebugAdapterContract.MIN_CONTRACT_VERSION} - ${DebugAdapterContract.MAX_CONTRACT_VERSION}",
            )
        }
        var problem: String? = null
        val overrides = try {
            ServerBundles.overrides(config)
        } catch (error: ControlPlaneException) {
            problem = error.detail
            ServerConfigOverrides()
        }
        val effective = overrides.applyTo(settings.load())
        val opened = HostSession(this, remoteBroker, callback, ownerUid, verifier, effective, problem, overrides)
        val previous = synchronized(lock) {
            val current = session
            if (current != null && current.isOpen && current.isHostAlive) {
                throw IllegalStateException("${DebugAdapterContract.ERROR_ALREADY_OPEN}: a debug adapter session is already open")
            }
            session = opened
            current
        }
        previous?.detach()
        post { adopt(opened) }
        return opened
    }

    /**
     * The snapshot a session's `getStatus` answers: the live one for the current session, `stopped` for any other.
     * zh-CN: 会话的 `getStatus` 返回的快照: 当前会话得到实时快照, 其他会话得到 `stopped`.
     */
    fun statusFor(session: HostSession): ServerStatus = if (isCurrent(session)) status else ServerStatus()

    /**
     * `updateConfig`: merges [overrides] into the session configuration and throws `invalid_config` without touching
     * the listener when the result breaks a rule (decision T96). A changed port, bind scope or token mode restarts a
     * running listener (`config_changed`), a failed listener tries again, a stopped one only keeps the values.
     * zh-CN: `updateConfig`: 把 [overrides] 合并进会话配置, 结果违反规则时抛出 `invalid_config` 且不动监听 (决策 T96). 端口, 监听范围或令牌模式
     * 改变时重启运行中的监听 (`config_changed`), 失败的监听重试一次, 已停止的只保存配置.
     */
    fun updateSession(target: HostSession, overrides: ServerConfigOverrides) {
        synchronized(lock) {
            if (session !== target || !target.isOpen) {
                throw IllegalStateException("${DebugAdapterContract.ERROR_INTERNAL}: the debug adapter session is closed")
            }
            target.config = ServerConfigRules.requireValid(overrides.applyTo(target.config))
            target.overrides = target.overrides.then(overrides)
            target.pendingProblem = null
        }
        post { applyConfig(target) }
    }

    /**
     * `stop(reason)`: the listener goes to `stopped` and the session stays; `user_request` also records the user's stop
     * (decision T97). Returns once the listener is down.
     * zh-CN: `stop(reason)`: 监听进入 `stopped`, 会话保留; `user_request` 同时记录用户的停止 (决策 T97). 监听关闭后才返回.
     */
    fun stopFromHost(target: HostSession, reasonCode: String, message: String?) {
        await(
            lifecycle.submit {
                if (!isCurrent(target)) return@submit
                if (reasonCode == DebugAdapterContract.REASON_USER_REQUEST) settings.userStopped = true
                stopListener(reasonCode, message, final = true)
            },
        )
    }

    /**
     * `close()`: stops the listener if needed and releases the broker and the callback. Returns once done.
     * zh-CN: `close()`: 必要时停止监听, 并释放代理与回调. 完成后才返回.
     */
    fun closeSession(target: HostSession) {
        await(
            lifecycle.submit {
                if (isCurrent(target)) stopListener(DebugAdapterContract.REASON_HOST_SHUTDOWN, null, final = true)
                synchronized(lock) { if (session === target) session = null }
                target.detach()
            },
        )
    }

    /**
     * The Stop action of the notification: the user's stop (decision T97), reported to the host as `user_request`.
     * zh-CN: 通知上的停止按钮: 用户的停止 (决策 T97), 以 `user_request` 报告给宿主.
     */
    fun userStop() {
        post {
            settings.userStopped = true
            stopListener(DebugAdapterContract.REASON_USER_REQUEST, USER_STOP_DETAIL, final = true)
        }
    }

    /**
     * A tunnel frame of a development connection (roadmap P3.6): frames go to the running endpoint in arrival order on
     * the lifecycle thread; without a running listener an `open` or `message` frame is answered with a `close` frame
     * (`internal`). Frames of a host session that is no longer current are dropped, and so are frames without a tunnel
     * id or kind.
     * zh-CN: 开发连接的隧道帧 (路线图 P3.6): 在生命周期线程上按到达顺序交给运行中的端点; 监听未运行时, 对 `open` 或 `message` 帧回一个
     * `close` 帧 (`internal`). 已不是当前宿主会话发来的帧, 以及缺少隧道 id 或类型的帧, 一律丢弃.
     */
    fun onTunnelFrame(target: HostSession, frame: Bundle?) {
        val parsed = ServerBundles.tunnelFrame(frame) ?: return
        post {
            if (!isCurrent(target)) return@post
            val current = endpoint
            when {
                current != null -> current.onTunnelFrame(parsed, target)
                parsed.kind == DebugAdapterContract.TUNNEL_FRAME_CLOSE -> Unit
                else -> target.postTunnelFrame(ServerBundles.tunnelClose(parsed.tunnelId, DebugAdapterContract.ERROR_INTERNAL, TUNNEL_NO_LISTENER_DETAIL))
            }
        }
    }

    /**
     * Test hook: closes the listener and the lifecycle thread of a runtime the test created.
     * zh-CN: 测试钩子: 关闭测试创建的运行时的监听与生命周期线程.
     */
    internal fun shutdown() {
        await(
            lifecycle.submit {
                runCatching { endpoint?.close() }
                endpoint = null
                listenerConfig = null
                val current = synchronized(lock) { session.also { session = null } }
                current?.detach()
            },
        )
        lifecycle.shutdownNow()
    }

    // Lifecycle thread. zh-CN: 以下在生命周期线程上执行.

    private fun adopt(target: HostSession) {
        if (!isCurrent(target)) return
        val broker = try {
            HostBroker.connect(target.remoteBroker)
        } catch (error: ControlPlaneException) {
            stopListener(DebugAdapterContract.REASON_HOST_SHUTDOWN, null, final = false)
            enterStarting(target.config)
            fail(error.code, error.detail)
            return
        }
        target.broker = broker
        val watched = broker.watchDeath { post { onHostDied(target) } }
        status = status.copy(hostAvailable = watched)
        val config = target.config
        val problem = target.pendingProblem ?: ServerConfigRules.problem(config)
        val current = endpoint
        when {
            problem != null -> {
                stopListener(DebugAdapterContract.REASON_CONFIG_CHANGED, null, final = false)
                enterStarting(config)
                fail(DebugAdapterContract.ERROR_INVALID_CONFIG, problem)
            }
            current != null && listenerConfig?.sameListener(config) == true -> {
                listenerConfig = config
                current.attachHost(broker)
                status = if (status.lastErrorCode == DebugAdapterContract.REASON_HOST_DIED) {
                    status.copy(lastErrorCode = null, lastError = null)
                } else {
                    status
                }
                publish()
            }
            current != null -> {
                stopListener(DebugAdapterContract.REASON_CONFIG_CHANGED, null, final = false)
                start(config, broker)
            }
            else -> start(config, broker)
        }
        if (!watched) onHostDied(target)
    }

    private fun applyConfig(target: HostSession) {
        if (!isCurrent(target)) return
        val config = target.config
        val current = endpoint
        when {
            current != null && listenerConfig?.sameListener(config) == true -> {
                listenerConfig = config
                publish()
            }
            current != null -> {
                stopListener(DebugAdapterContract.REASON_CONFIG_CHANGED, null, final = false)
                start(config, target.broker)
            }
            status.state == DebugAdapterContract.STATE_FAILED && target.broker != null -> start(config, target.broker)
            else -> publish()
        }
    }

    private fun start(config: ServerConfig, broker: HostBroker?) {
        enterStarting(config)
        ServerConfigRules.problem(config)?.let { problem ->
            fail(DebugAdapterContract.ERROR_INVALID_CONFIG, problem)
            return
        }
        val opened = try {
            generation += 1
            endpointFactory.open(config, broker, listenerFor(generation))
        } catch (error: IOException) {
            val address = LoopbackListener.bindAddress(config.bindScope).hostAddress
            fail(LoopbackListener.failureCode(error), "cannot listen on $address:${config.dapPort} (${describe(error)})")
            return
        } catch (error: RuntimeException) {
            Log.w(TAG, "Opening the listener failed (${error.javaClass.simpleName})")
            fail(DebugAdapterContract.ERROR_INTERNAL, "cannot open the listener (${describe(error)})")
            return
        }
        endpoint = opened
        listenerConfig = config
        status = ServerStatus(
            state = DebugAdapterContract.STATE_RUNNING,
            dapPort = opened.dapPort,
            relayPort = opened.relayPort,
            bindScope = config.bindScope,
            tokenMode = config.tokenMode,
            endpoints = ServerStatus.endpointsOf(config.bindScope, opened.dapPort),
            pairedClientCount = pairedCount(),
            activeSessionCount = opened.activeSessionCount,
            startedAt = clock(),
            hostAvailable = status.hostAvailable,
        )
        settings.userStopped = false
        // The status is already `running` when the service reads it. zh-CN: 服务读取状态时它已经是 `running`.
        val warning = foreground.enter()
        publish()
        warning?.let { publishEvent(ServerBundles.adapterEvent(DebugAdapterContract.EVENT_WARNING, it, timestamp = clock())) }
    }

    private fun enterStarting(config: ServerConfig) {
        status = status.copy(
            state = DebugAdapterContract.STATE_STARTING,
            dapPort = 0,
            relayPort = 0,
            bindScope = config.bindScope,
            tokenMode = config.tokenMode,
            endpoints = emptyList(),
            activeSessionCount = 0,
            startedAt = 0L,
        )
        publish()
    }

    private fun fail(code: String, detail: String) {
        Log.w(TAG, "The listener failed: $code")
        status = status.copy(
            state = DebugAdapterContract.STATE_FAILED,
            dapPort = 0,
            relayPort = 0,
            endpoints = emptyList(),
            activeSessionCount = 0,
            startedAt = 0L,
        ).withError(code, detail)
        publish()
    }

    /**
     * Closes the endpoint (`stopping`); [final] then reports `stopped` with [reasonCode], otherwise a start follows.
     * zh-CN: 关闭端点 (`stopping`); [final] 为 true 时随后报告带 [reasonCode] 的 `stopped`, 否则接着启动.
     */
    private fun stopListener(reasonCode: String, message: String?, final: Boolean) {
        val current = endpoint
        if (current != null) {
            status = status.copy(state = DebugAdapterContract.STATE_STOPPING).withError(reasonCode, message)
            publish()
            runCatching { current.close() }.onFailure { Log.w(TAG, "Closing the listener failed (${it.javaClass.simpleName})") }
            endpoint = null
            listenerConfig = null
            generation += 1
        }
        if (final) {
            status = ServerStatus(
                state = DebugAdapterContract.STATE_STOPPED,
                bindScope = status.bindScope,
                tokenMode = status.tokenMode,
                hostAvailable = status.hostAvailable,
            ).withError(reasonCode, message)
            publish()
        }
    }

    private fun onHostDied(target: HostSession) {
        if (!isCurrent(target)) return
        if (!status.hostAvailable && status.lastErrorCode == DebugAdapterContract.REASON_HOST_DIED) return
        Log.w(TAG, "The host died; keeping the listener up")
        status = status.copy(hostAvailable = false).withError(DebugAdapterContract.REASON_HOST_DIED, HOST_DIED_DETAIL)
        endpoint?.detachHost(DebugAdapterContract.REASON_HOST_DIED)
        publish()
    }

    private fun listenerFor(endpointGeneration: Int) = object : EndpointListener {

        override fun onSessionCountChanged(count: Int) {
            post {
                if (generation != endpointGeneration || !status.isRunning || status.activeSessionCount == count) return@post
                status = status.copy(activeSessionCount = count)
                publish()
            }
        }

        override fun onAdapterEvent(event: Bundle) {
            post {
                if (generation == endpointGeneration) publishEvent(event)
            }
        }

        override fun onPairedClientsChanged() {
            post {
                pairedCache = null
                if (generation != endpointGeneration || !status.isRunning) {
                    publishSnapshot()
                    return@post
                }
                val count = pairedCount()
                if (status.pairedClientCount == count) {
                    publishSnapshot()
                    return@post
                }
                status = status.copy(pairedClientCount = count)
                publish()
            }
        }

        override fun onSessionsChanged() {
            post {
                if (generation == endpointGeneration) publishSnapshot()
            }
        }

    }

    private fun pairedCount(): Int = paired().size

    /** Lifecycle thread only. zh-CN: 仅在生命周期线程上调用. */
    private fun paired(): List<PairedClient> = pairedCache ?: (pairingStore?.clients().orEmpty()).also { pairedCache = it }

    /**
     * Roadmap P3.5: the phone's answer to a pairing request, from the notification or the confirmation screen.
     * zh-CN: 路线图 P3.5: 手机对配对请求的回答, 来自通知或确认页.
     */
    fun answerPairing(requestId: Int, answer: PairingAnswer?) = post { endpoint?.answerPairing(requestId, answer) }

    /** Roadmap P3.5: the paired computers (the management screen of P4.2). zh-CN: 路线图 P3.5: 已配对的电脑 (P4.2 的管理界面). */
    fun pairedClients(): List<PairedClient> = pairingStore?.clients().orEmpty()

    /**
     * Roadmap P3.5: forgets the paired computer [id]; its open sessions end and it has to be confirmed again.
     * zh-CN: 路线图 P3.5: 忘掉已配对的电脑 [id]; 它打开的会话结束, 之后需要重新确认.
     */
    fun revokePairedClient(id: String) = post {
        val record = pairingStore?.revoke(id) ?: return@post
        pairedCache = null
        val running = endpoint
        if (running != null) {
            running.revokeClient(record)
        } else if (status.pairedClientCount != pairedCount()) {
            status = status.copy(pairedClientCount = pairedCount())
            publish()
        } else {
            publishSnapshot()
        }
    }

    private fun publish() {
        val snapshot = status
        currentSession()?.publishStatus(snapshot)
        for (observer in observers) {
            try {
                observer.onStatus(snapshot)
            } catch (error: RuntimeException) {
                Log.w(TAG, "A status observer failed (${error.javaClass.simpleName})")
            }
        }
        publishSnapshot()
    }

    /** Lifecycle thread only. zh-CN: 仅在生命周期线程上调用. */
    private fun snapshot(): RuntimeSnapshot =
        RuntimeSnapshot.of(status, currentSession() != null, endpoint?.sessionSnapshots().orEmpty(), paired(), endpoint?.pendingPairing())

    /** Lifecycle thread only. zh-CN: 仅在生命周期线程上调用. */
    private fun publishSnapshot() {
        if (snapshotObservers.isEmpty()) return
        val snapshot = snapshot()
        for (observer in snapshotObservers) deliver(observer, snapshot)
    }

    private fun deliver(observer: SnapshotObserver, snapshot: RuntimeSnapshot) {
        try {
            observer.onSnapshot(snapshot)
        } catch (error: RuntimeException) {
            Log.w(TAG, "A snapshot observer failed (${error.javaClass.simpleName})")
        }
    }

    private fun publishEvent(event: Bundle) {
        currentSession()?.publishEvent(event)
    }

    // Any thread. zh-CN: 以下可在任意线程调用.

    private fun currentSession(): HostSession? = synchronized(lock) { session }

    private fun isCurrent(target: HostSession): Boolean = synchronized(lock) { session === target } && target.isOpen

    private fun failedSession(callback: IDebugAdapterCallback?, detail: String): IDebugAdapterSession {
        Log.w(TAG, "openServer refused: ${DebugAdapterContract.ERROR_UNSUPPORTED_CONTRACT}")
        val failed = FailedSession.unsupportedContract(detail)
        try {
            callback?.onStatus(failed.snapshot.toBundle())
        } catch (error: Exception) {
            Log.w(TAG, "Status not delivered to the host (${error.javaClass.simpleName})")
        }
        return failed
    }

    private fun post(task: () -> Unit) {
        try {
            lifecycle.execute(task)
        } catch (_: RejectedExecutionException) {
            // Only a runtime a test shut down. zh-CN: 只有测试关闭的运行时会走到这里.
        }
    }

    private fun await(future: Future<*>) {
        try {
            future.get(LIFECYCLE_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            Log.w(TAG, "The lifecycle thread did not finish within $LIFECYCLE_WAIT_MS ms")
        } catch (error: ExecutionException) {
            Log.w(TAG, "A lifecycle task failed (${error.cause?.javaClass?.simpleName})")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {

        private const val TAG = "ProbeRuntime"

        private const val LIFECYCLE_WAIT_MS = 5_000L

        const val HOST_DIED_DETAIL = "the AutoJs6 host process died; the listener stays up until the host opens it again"

        const val USER_STOP_DETAIL = "stopped from the notification of 3-Probe Debugger"

        const val TUNNEL_NO_LISTENER_DETAIL = "the DAP listener of 3-Probe Debugger is not running"

        @Volatile
        private var instance: DebugAdapterRuntime? = null

        /**
         * The runtime of this process (the `:debug_adapter` process in production).
         * zh-CN: 本进程的运行时 (正式运行时在 `:debug_adapter` 进程).
         */
        fun get(context: Context): DebugAdapterRuntime = instance ?: synchronized(this) {
            instance ?: run {
                val store = PairingStore(context)
                DebugAdapterRuntime(
                    settings = ServerSettingsStore(context),
                    foreground = ServiceForegroundHost(context),
                    endpointFactory = DapServerEndpoint.factory(pairing = PairingSupport(store, NotificationPairingPrompter(context))),
                    pairingStore = store,
                ).also { runtime ->
                    // Roadmap P4.3 (decision T149): the pause notifications follow every snapshot.
                    // zh-CN: 路线图 P4.3 (决策 T149): 暂停通知跟随每个快照.
                    runtime.addSnapshotObserver(PauseNotifier(context))
                }
            }.also { instance = it }
        }

        private fun describe(error: Throwable): String {
            val message = error.message?.let { truncateUtf8(it, 512) }
            return if (message.isNullOrBlank()) error.javaClass.simpleName else "${error.javaClass.simpleName}: $message"
        }

    }

}
