package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import kotlinx.serialization.json.JsonObject
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract

/**
 * What the client announced in `initialize` (DAP `InitializeRequestArguments`). Missing flags take the DAP defaults:
 * lines and columns start at 1, paths are native paths, optional client features are off.
 * zh-CN: 客户端在 `initialize` 中声明的内容 (DAP `InitializeRequestArguments`). 缺少的标志取 DAP 默认值: 行号与列号从 1 开始, 路径是本机路径,
 * 客户端的可选特性关闭.
 */
internal data class DapClientInfo(
    val clientId: String? = null,
    val clientName: String? = null,
    val adapterId: String? = null,
    val locale: String? = null,
    val linesStartAt1: Boolean = true,
    val columnsStartAt1: Boolean = true,
    val pathFormat: String = PATH_FORMAT_PATH,
    val supportsVariableType: Boolean = false,
    val supportsVariablePaging: Boolean = false,
    val supportsRunInTerminalRequest: Boolean = false,
    val supportsProgressReporting: Boolean = false,
    val supportsInvalidatedEvent: Boolean = false,
    val supportsStartDebuggingRequest: Boolean = false,
) {

    /**
     * The name the broker sees as `requestClientName`: the client name, else its id, at most 256 UTF-8 bytes.
     * zh-CN: 代理看到的 `requestClientName`: 客户端名称, 没有时用其 id, 最多 256 个 UTF-8 字节.
     */
    val brokerClientName: String?
        get() = (clientName ?: clientId)?.let { truncateUtf8(it, DebugAdapterContract.MAX_CLIENT_NAME_BYTES) }

    companion object {

        const val PATH_FORMAT_PATH = "path"

        const val PATH_FORMAT_URI = "uri"

        /**
         * Longest text kept from a client-provided name or tag.
         * zh-CN: 客户端提供的名称或标记最多保留的字符数.
         */
        const val MAX_TEXT_CHARS = 256

        fun from(arguments: JsonObject): DapClientInfo = DapClientInfo(
            clientId = arguments.text("clientID"),
            clientName = arguments.text("clientName"),
            adapterId = arguments.text("adapterID"),
            locale = arguments.text("locale"),
            linesStartAt1 = arguments.boolean("linesStartAt1") ?: true,
            columnsStartAt1 = arguments.boolean("columnsStartAt1") ?: true,
            pathFormat = if (arguments.string("pathFormat") == PATH_FORMAT_URI) PATH_FORMAT_URI else PATH_FORMAT_PATH,
            supportsVariableType = arguments.boolean("supportsVariableType") ?: false,
            supportsVariablePaging = arguments.boolean("supportsVariablePaging") ?: false,
            supportsRunInTerminalRequest = arguments.boolean("supportsRunInTerminalRequest") ?: false,
            supportsProgressReporting = arguments.boolean("supportsProgressReporting") ?: false,
            supportsInvalidatedEvent = arguments.boolean("supportsInvalidatedEvent") ?: false,
            supportsStartDebuggingRequest = arguments.boolean("supportsStartDebuggingRequest") ?: false,
        )

        private fun JsonObject.text(key: String): String? =
            string(key)?.filterNot(Char::isISOControl)?.trim()?.take(MAX_TEXT_CHARS)?.takeIf(String::isNotEmpty)

        /**
         * Cuts [text] to at most [maxBytes] UTF-8 bytes without splitting a character.
         * zh-CN: 把 [text] 截到最多 [maxBytes] 个 UTF-8 字节, 不切开字符.
         */
        fun truncateUtf8(text: String, maxBytes: Int): String {
            var bytes = 0
            var index = 0
            while (index < text.length) {
                val codePoint = text.codePointAt(index)
                val size = when {
                    codePoint < 0x80 -> 1
                    codePoint < 0x800 -> 2
                    codePoint < 0x10000 -> 3
                    else -> 4
                }
                if (bytes + size > maxBytes) break
                bytes += size
                index += Character.charCount(codePoint)
            }
            return text.substring(0, index)
        }

    }

}
