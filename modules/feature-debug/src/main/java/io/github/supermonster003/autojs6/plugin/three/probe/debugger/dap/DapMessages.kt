package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The JSON configuration of the DAP codec (roadmap T14): unknown keys are kept in the [JsonObject] trees, nulls are
 * written only where a builder puts them.
 * zh-CN: DAP 编解码的 JSON 配置 (路线图 T14): 未知键保留在 [JsonObject] 树里, 只有构造方法显式放入的 null 才会写出.
 */
internal val DapJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = false
}

/**
 * One decoded message from a DAP client (DAP base protocol: `ProtocolMessage`).
 * zh-CN: 从 DAP 客户端解码出的一条消息 (DAP 基础协议: `ProtocolMessage`).
 */
internal sealed interface DapIncoming {

    /**
     * A request; a missing or null `arguments` becomes an empty object.
     * zh-CN: 请求; 缺少或为 null 的 `arguments` 视为空对象.
     */
    data class Request(val seq: Long, val command: String, val arguments: JsonObject) : DapIncoming

    /**
     * The answer to a reverse request of the adapter (`runInTerminal`, `startDebugging`).
     * zh-CN: 对适配器反向请求 (`runInTerminal`, `startDebugging`) 的应答.
     */
    data class Response(
        val requestSeq: Long,
        val command: String,
        val success: Boolean,
        val message: String?,
        val body: JsonElement?,
    ) : DapIncoming

    /**
     * A request with a usable `seq` whose other fields are wrong; it is answered with an error response.
     * zh-CN: `seq` 可用但其他字段有误的请求; 以错误应答回复.
     */
    data class BadRequest(val seq: Long, val command: String, val reason: String) : DapIncoming

    /**
     * A body that is not a DAP message at all; the session ends (the client does not speak DAP).
     * zh-CN: 根本不是 DAP 消息的正文; 会话结束 (客户端不说 DAP).
     */
    data class Invalid(val reason: String) : DapIncoming

}

/**
 * Turns frame bodies into [DapIncoming] and outgoing objects into frame bodies. Pure functions, no Android types, so
 * JVM tests cover them.
 * zh-CN: 把帧正文解码为 [DapIncoming], 把要发出的对象编码为帧正文. 纯函数, 不涉及 Android 类型, 由 JVM 测试覆盖.
 */
internal object DapCodec {

    fun decode(body: ByteArray): DapIncoming = decodeText(body.toString(Charsets.UTF_8))

    /**
     * Decodes one message body that is already text (a development connection tunnel carries JSON strings).
     * zh-CN: 解码已是文本的一条消息正文 (开发连接隧道传输的是 JSON 字符串).
     */
    fun decodeText(body: String): DapIncoming {
        val element = try {
            DapJson.parseToJsonElement(body)
        } catch (_: IllegalArgumentException) {
            // SerializationException extends IllegalArgumentException. zh-CN: SerializationException 是 IllegalArgumentException 的子类.
            return DapIncoming.Invalid("the message body is not JSON")
        }
        val message = element as? JsonObject ?: return DapIncoming.Invalid("the message body is not a JSON object")
        val type = message.string("type")
        val seq = message.long("seq")
        return when (type) {
            TYPE_REQUEST -> decodeRequest(message, seq)
            TYPE_RESPONSE -> decodeResponse(message)
            TYPE_EVENT -> DapIncoming.Invalid("DAP clients do not send events")
            null -> DapIncoming.Invalid("the message has no string field \"type\"")
            else -> DapIncoming.Invalid("unknown message type")
        }
    }

    private fun decodeRequest(message: JsonObject, seq: Long?): DapIncoming {
        if (seq == null) return DapIncoming.Invalid("a request without an integer \"seq\"")
        val command = message.string("command")
        if (command.isNullOrEmpty()) return DapIncoming.BadRequest(seq, "", "the request has no command")
        return when (val arguments = message["arguments"]) {
            null, JsonNull -> DapIncoming.Request(seq, command, EMPTY)
            is JsonObject -> DapIncoming.Request(seq, command, arguments)
            else -> DapIncoming.BadRequest(seq, command, "\"arguments\" is not an object")
        }
    }

    private fun decodeResponse(message: JsonObject): DapIncoming {
        val requestSeq = message.long("request_seq") ?: return DapIncoming.Invalid("a response without an integer \"request_seq\"")
        return DapIncoming.Response(
            requestSeq = requestSeq,
            command = message.string("command").orEmpty(),
            success = message.boolean("success") ?: false,
            message = message.string("message"),
            body = message["body"],
        )
    }

    /**
     * Encodes [message] with [seq] as its first field.
     * zh-CN: 编码 [message], 并把 [seq] 作为第一个字段.
     */
    fun encode(message: JsonObject, seq: Long): ByteArray = encodeText(message, seq).toByteArray(Charsets.UTF_8)

    fun encodeText(message: JsonObject, seq: Long): String {
        val numbered = buildJsonObject {
            put("seq", seq)
            for ((key, value) in message) if (key != "seq") put(key, value)
        }
        return DapJson.encodeToString(JsonObject.serializer(), numbered)
    }

    const val TYPE_REQUEST = "request"

    const val TYPE_RESPONSE = "response"

    const val TYPE_EVENT = "event"

    val EMPTY = JsonObject(emptyMap())

}

/**
 * An error answer of the adapter: `message` carries [code] (short and stable), `body.error` the human text (DAP
 * `ErrorResponse` with a `Message`). Ids are listed in `docs/dev/dap-server.md`.
 * zh-CN: 适配器的错误应答: `message` 放 [code] (简短且稳定), `body.error` 放给人看的文字 (DAP `ErrorResponse` 与 `Message`). 编号见
 * `docs/dev/dap-server.md`.
 */
internal data class DapError(val id: Int, val code: String, val text: String, val showUser: Boolean = true) {

    companion object {

        const val ID_NOT_INITIALIZED = 1000
        const val ID_UNSUPPORTED_REQUEST = 1001
        const val ID_TOO_MANY_SESSIONS = 1002
        const val ID_HOST_UNAVAILABLE = 1003
        const val ID_INVALID_REQUEST = 1004
        const val ID_ALREADY_INITIALIZED = 1005
        const val ID_NOT_SUPPORTED_YET = 1006
        const val ID_SESSION_ENDING = 1007

        // Roadmap P3.5. zh-CN: 路线图 P3.5.
        const val ID_PAIRING_REFUSED = 1008
        const val ID_PAIRING_PENDING = 1009
        const val ID_TOKEN_REQUIRED = 1010
        const val ID_TOKEN_REJECTED = 1011

        // Decision T144 (Q122 B). zh-CN: 决策 T144 (Q122 B).
        const val ID_PAIRING_REQUIRED = 1012

        const val CODE_NOT_INITIALIZED = "not_initialized"
        const val CODE_UNSUPPORTED_REQUEST = "unsupported_request"
        const val CODE_TOO_MANY_SESSIONS = "too_many_sessions"
        const val CODE_HOST_UNAVAILABLE = "host_unavailable"
        const val CODE_INVALID_REQUEST = "invalid_request"
        const val CODE_ALREADY_INITIALIZED = "already_initialized"
        const val CODE_NOT_SUPPORTED_YET = "not_supported_yet"
        const val CODE_SESSION_ENDING = "session_ending"
        const val CODE_PAIRING_REFUSED = "pairing_refused"
        const val CODE_PAIRING_PENDING = "pairing_pending"
        const val CODE_TOKEN_REQUIRED = "token_required"
        const val CODE_TOKEN_REJECTED = "token_rejected"
        const val CODE_PAIRING_REQUIRED = "pairing_required"

    }

}

/**
 * Builders of outgoing messages without `seq`; [DapLink.send] numbers them.
 * zh-CN: 不带 `seq` 的待发消息构造方法; 由 [DapLink.send] 编号.
 */
internal object DapOut {

    fun response(request: DapIncoming.Request, body: JsonObject? = null): JsonObject = buildJsonObject {
        put("type", DapCodec.TYPE_RESPONSE)
        put("request_seq", request.seq)
        put("success", true)
        put("command", request.command)
        body?.let { put("body", it) }
    }

    fun error(requestSeq: Long, command: String, error: DapError): JsonObject = buildJsonObject {
        put("type", DapCodec.TYPE_RESPONSE)
        put("request_seq", requestSeq)
        put("success", false)
        put("command", command)
        put("message", error.code)
        put(
            "body",
            buildJsonObject {
                put(
                    "error",
                    buildJsonObject {
                        put("id", error.id)
                        // DAP reads `{name}` in `format` as a variable; the adapter's texts contain no braces.
                        // zh-CN: DAP 把 `format` 里的 `{name}` 当作变量; 适配器的文案不含花括号.
                        put("format", error.text)
                        put("showUser", error.showUser)
                    },
                )
            },
        )
    }

    fun error(request: DapIncoming.Request, error: DapError): JsonObject = error(request.seq, request.command, error)

    fun event(event: String, body: JsonObject? = null): JsonObject = buildJsonObject {
        put("type", DapCodec.TYPE_EVENT)
        put("event", event)
        body?.let { put("body", it) }
    }

    /**
     * An `output` event; [text] gets a trailing line break when it has none.
     * zh-CN: `output` 事件; [text] 末尾没有换行时补上.
     */
    fun output(category: String, text: String): JsonObject = event(
        EVENT_OUTPUT,
        buildJsonObject {
            put("category", category)
            put("output", if (text.endsWith('\n')) text else "$text\n")
        },
    )

    fun terminated(): JsonObject = event(EVENT_TERMINATED)

    /**
     * A reverse request of the adapter (roadmap P3.8: `startDebugging`); the client answers with a response whose
     * `request_seq` is the `seq` [DapLink.sendNumbered] returned.
     * zh-CN: 适配器的反向请求 (路线图 P3.8: `startDebugging`); 客户端的应答以 [DapLink.sendNumbered] 返回的 `seq` 作为 `request_seq`.
     */
    fun request(command: String, arguments: JsonObject): JsonObject = buildJsonObject {
        put("type", DapCodec.TYPE_REQUEST)
        put("command", command)
        put("arguments", arguments)
    }

    const val EVENT_OUTPUT = "output"

    const val EVENT_TERMINATED = "terminated"

    const val CATEGORY_IMPORTANT = "important"

    const val CATEGORY_CONSOLE = "console"

}

// Typed reads of JSON trees; a value of another type counts as missing.
// zh-CN: JSON 树的按类型读取; 类型不符的值视为缺失.

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/**
 * An integer, also when written as a whole decimal (`60000.0`, `6e4`; decision T302, gap G1): clients built on LSP4J
 * (Gson) read a `startDebugging` configuration into Java maps and send its integers back as decimals. Fractions and
 * numbers outside the Long range still count as another type.
 * zh-CN: 整数, 写成整值小数 (`60000.0`, `6e4`) 时也算 (决策 T302, 缺口 G1): 基于 LSP4J (Gson) 的客户端把 `startDebugging` 的配置读成 Java Map,
 * 回传时整数变成小数. 非整值与超出 Long 范围的数仍视为类型不符.
 */
internal fun JsonObject.long(key: String): Long? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive.isString || primitive is JsonNull) return null
    val content = primitive.content
    return content.toLongOrNull() ?: wholeDecimal(content)
}

private fun wholeDecimal(content: String): Long? {
    val number = content.toBigDecimalOrNull() ?: return null
    if (number.signum() != 0 && number.stripTrailingZeros().scale() > 0) return null
    return try {
        number.longValueExact()
    } catch (e: ArithmeticException) {
        null
    }
}

internal fun JsonObject.int(key: String): Int? = long(key)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

internal fun JsonObject.boolean(key: String): Boolean? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    return primitive.booleanOrNull
}

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray
