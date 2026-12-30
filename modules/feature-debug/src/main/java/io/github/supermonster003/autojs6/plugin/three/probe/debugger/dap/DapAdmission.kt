package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import java.net.InetAddress

/**
 * How a DAP connection was let in (roadmap P3.5, D12, T24, T73). The endpoint decides it when the connection arrives:
 * a development connection tunnel, and 127.0.0.1 while the token mode is off, are [Trusted]; with the token mode on
 * every TCP connection is [Token]; otherwise a connection from another address is [Lan] and needs, at its `launch` /
 * `attach`, the pairing key of a paired record or the phone's confirmation (decision T144).
 * zh-CN: DAP 连接的准入方式 (路线图 P3.5, D12, T24, T73). 端点在连接到达时决定: 开发连接隧道, 以及令牌模式关闭时的 127.0.0.1 为
 * [Trusted]; 令牌模式开启时每个 TCP 连接都是 [Token]; 否则来自其他地址的连接为 [Lan], 在 `launch` / `attach` 时需要已配对记录的配对密钥
 * 或手机确认 (决策 T144).
 */
internal sealed class DapAdmission {

    /** The peer's address, null for a tunnel. zh-CN: 对端地址, 隧道为 null. */
    abstract val address: String?

    object Trusted : DapAdmission() {
        override val address: String? = null
    }

    /** Token mode off, a peer other than 127.0.0.1. zh-CN: 令牌模式关闭, 对端不是 127.0.0.1. */
    data class Lan(override val address: String) : DapAdmission()

    /** Token mode on: `launch` / `attach` must carry the token. zh-CN: 令牌模式开启: `launch` / `attach` 必须带令牌. */
    data class Token(override val address: String) : DapAdmission()

    companion object {

        /** The `launch` / `attach` argument of the token (appendix D). zh-CN: 令牌所在的 `launch` / `attach` 参数 (附录 D). */
        const val TOKEN_ARGUMENT = "token"

        /**
         * The `launch` / `attach` argument of the pairing key a LAN client got from "allow and remember" (decision T144,
         * appendix D).
         * zh-CN: 局域网客户端经 "允许并记住" 得到的配对密钥所在的 `launch` / `attach` 参数 (决策 T144, 附录 D).
         */
        const val PAIRING_KEY_ARGUMENT = "pairingKey"

        /**
         * The `launch` / `attach` argument by which a front end says it saves the pairing key itself (the VSCode
         * extension, the JetBrains plugin); without it the key is also printed for the user to copy (decision T144, Q131).
         * zh-CN: 前端用以声明自己保存配对密钥的 `launch` / `attach` 参数 (VSCode 扩展, JetBrains 插件); 没有它时密钥还会打印出来供用户抄写
         * (决策 T144, Q131).
         */
        const val SAVES_PAIRING_KEY_ARGUMENT = "savesPairingKey"

        /** The admission of a TCP peer at [peer]. zh-CN: 来自 [peer] 的 TCP 对端的准入方式. */
        fun of(peer: InetAddress, tokenMode: Boolean): DapAdmission {
            val address = addressText(peer)
            return when {
                tokenMode -> Token(address)
                peer.isLoopbackAddress -> Trusted
                else -> Lan(address)
            }
        }

        /** The text form of [peer] used for pairing records and rate limits. zh-CN: 配对记录与限速所用的 [peer] 文本形式. */
        fun addressText(peer: InetAddress): String = peer.hostAddress ?: peer.toString()

        /**
         * Q137 A (T179): the address a tunnel session lets in at the relay, from the `tunnelPeerAddress` of its `open`
         * frame; null without one, for anything but an IP literal (never resolved through DNS), and for a loopback or
         * wildcard address (the computer then comes over `adb forward` and the loopback rule applies).
         * zh-CN: Q137 A (T179): 隧道会话在中继放行的地址, 取自其 `open` 帧的 `tunnelPeerAddress`; 没有该键, 不是 IP 字面量 (从不经 DNS 解析),
         * 以及回环或通配地址时为 null (此时电脑经 `adb forward` 而来, 适用回环规则).
         */
        fun tunnelPeerAddress(text: String?): String? {
            val literal = text?.trim()?.takeIf { isIpLiteral(it) } ?: return null
            val address = try {
                InetAddress.getByName(literal)
            } catch (_: Exception) {
                return null
            }
            return if (address.isLoopbackAddress || address.isAnyLocalAddress) null else addressText(address)
        }

        // A dotted quad with every part up to 255, or text with a colon that `InetAddress` reads as an IPv6 literal, so
        // `getByName` never falls back to a name lookup. zh-CN: 每段不超过 255 的点分四段, 或含冒号, 由 `InetAddress` 按 IPv6 字面量
        // 解析的文本, 这样 `getByName` 不会退回名称查询.
        private fun isIpLiteral(text: String): Boolean = when {
            text.isEmpty() || text.length > MAX_ADDRESS_LENGTH -> false
            ':' in text -> IPV6_LITERAL.matches(text)
            else -> IPV4_LITERAL.matchEntire(text)?.groupValues?.drop(1)?.all { it.toInt() <= 255 } == true
        }

        private const val MAX_ADDRESS_LENGTH = 100

        private val IPV4_LITERAL = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

        private val IPV6_LITERAL = Regex("""^[0-9A-Fa-f:.]+(%[0-9A-Za-z_.-]+)?$""")

    }

}
