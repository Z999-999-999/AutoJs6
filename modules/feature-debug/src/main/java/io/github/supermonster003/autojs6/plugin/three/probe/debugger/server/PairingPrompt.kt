package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap.DapAdmission
import io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap.monotonicMillis
import kotlinx.serialization.Serializable
import java.net.InetAddress

/**
 * One LAN client waiting for the phone (roadmap P3.5): shown by a [PairingPrompter], answered through
 * [DapEndpoint.answerPairing] with the same [id]. [deadlineAt] is wall-clock milliseconds, for the countdown.
 * zh-CN: 一个等待手机确认的局域网客户端 (路线图 P3.5): 由 [PairingPrompter] 显示, 经 [DapEndpoint.answerPairing] 以同一 [id] 回答.
 * [deadlineAt] 是墙钟毫秒, 用于倒计时.
 */
@Serializable
internal data class PairingRequest(val id: Int, val clientName: String, val address: String, val deadlineAt: Long)

/** The three answers of the phone (roadmap D12). zh-CN: 手机上的三种回答 (路线图 D12). */
internal enum class PairingAnswer {
    ALLOW_AND_REMEMBER,
    ALLOW_ONCE,
    DENY,
    ;

    companion object {
        fun of(name: String?): PairingAnswer? = entries.firstOrNull { it.name == name }
    }
}

/**
 * Shows and takes away the phone confirmation (a notification and a confirmation screen in production, a script in
 * tests). Called from transport threads; must not block.
 * zh-CN: 显示与撤下手机上的确认 (正式环境为通知与确认页, 测试中为脚本). 在传输线程上调用; 不得阻塞.
 */
internal interface PairingPrompter {

    fun show(request: PairingRequest)

    /** The request was answered, timed out, or its connection left. zh-CN: 请求已回答, 已超时, 或其连接已离开. */
    fun dismiss(requestId: Int)

}

/**
 * What the endpoint needs for roadmap P3.5. [confirmTimeoutMs] is the 90 s of D12 (tests shrink it).
 * zh-CN: 端点实现路线图 P3.5 所需的部件. [confirmTimeoutMs] 即 D12 的 90 s (测试会调小).
 */
internal class PairingSupport(
    val store: PairingStore,
    val prompter: PairingPrompter,
    val limiter: FailureLimiter = FailureLimiter(::monotonicMillis),
    val confirmTimeoutMs: Long = CONFIRM_TIMEOUT_MS,
    /**
     * Decision T144: the address the endpoint uses for a peer; [PeerAddressOverride] (identity unless a test or the
     * debug-only end-to-end receiver set an alias) by default.
     * zh-CN: 决策 T144: 端点为对端使用的地址; 默认为 [PeerAddressOverride] (除非测试或仅 debug 构建的端到端接收器设了别名, 否则原样返回).
     */
    val peerAddress: (InetAddress) -> InetAddress = PeerAddressOverride::apply,
) {

    companion object {
        const val CONFIRM_TIMEOUT_MS = 90_000L
    }

}

/**
 * Decision T144: lets tests and the debug-only `E2eControlReceiver` make the endpoint see a computer at another address,
 * so that "a pairing key works from a new address" can be checked without a second network path. Release code never sets
 * an alias, so [apply] returns the peer unchanged there.
 * zh-CN: 决策 T144: 让测试与仅 debug 构建的 `E2eControlReceiver` 使端点把某台电脑看作来自另一个地址, 从而不需要第二条网络路径就能检查
 * "配对密钥换了地址仍然有效". 正式代码从不设置别名, 所以 [apply] 在那里原样返回对端地址.
 */
internal object PeerAddressOverride {

    @Volatile
    private var aliases: Map<String, InetAddress> = emptyMap()

    /** Sees [from] as [to] (both numeric addresses). zh-CN: 把 [from] 看作 [to] (都是数字地址). */
    fun set(from: String, to: String) {
        aliases = aliases + (from to InetAddress.getByName(to))
    }

    fun clear() {
        aliases = emptyMap()
    }

    fun apply(peer: InetAddress): InetAddress {
        val current = aliases
        return if (current.isEmpty()) peer else current[DapAdmission.addressText(peer)] ?: peer
    }

}
