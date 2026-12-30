package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Limits of the DAP base protocol on one connection (roadmap P3.2): a message body is at most 16 MiB, a header line at
 * most 1 KiB and a header at most 16 lines.
 * zh-CN: 单个连接上 DAP 基础协议的上限 (路线图 P3.2): 消息正文最多 16 MiB, 头部单行最多 1 KiB, 头部最多 16 行.
 */
internal object DapWire {

    const val MAX_MESSAGE_BYTES = 16 * 1024 * 1024

    const val MAX_HEADER_LINE_BYTES = 1024

    const val MAX_HEADER_LINES = 16

    const val CONTENT_LENGTH = "Content-Length"

    private const val CRLF = "\r\n"

    /**
     * One encoded frame: `Content-Length: <bytes>` CRLF CRLF, then the UTF-8 body.
     * zh-CN: 编码后的一帧: `Content-Length: <字节数>` CRLF CRLF, 然后是 UTF-8 正文.
     */
    fun encode(body: ByteArray): ByteArray {
        val header = "$CONTENT_LENGTH: ${body.size}$CRLF$CRLF".toByteArray(Charsets.US_ASCII)
        return ByteArray(header.size + body.size).also {
            System.arraycopy(header, 0, it, 0, header.size)
            System.arraycopy(body, 0, it, header.size, body.size)
        }
    }

}

/**
 * A frame that cannot be read. After [Kind.MALFORMED] and [Kind.TOO_LARGE] the stream position is unknown, so the
 * connection ends; [declaredLength] is the announced body length of [Kind.TOO_LARGE].
 * zh-CN: 无法读取的帧. 出现 [Kind.MALFORMED] 与 [Kind.TOO_LARGE] 之后流的位置不可信, 连接随之结束; [declaredLength] 是
 * [Kind.TOO_LARGE] 声明的正文长度.
 */
internal class DapFramingException(val kind: Kind, message: String, val declaredLength: Long = -1L) : IOException(message) {

    enum class Kind {
        /** The header breaks the base protocol. zh-CN: 头部不符合基础协议. */
        MALFORMED,

        /** `Content-Length` above the 16 MiB ceiling. zh-CN: `Content-Length` 超过 16 MiB 上限. */
        TOO_LARGE,

        /** The stream ended inside a frame. zh-CN: 流在帧中间结束. */
        TRUNCATED,
    }

}

/**
 * Reads DAP frames from a client. Header fields other than `Content-Length` are read and ignored, as the specification
 * allows; header lines end with CRLF. [read] returns null when the stream ends between frames.
 * zh-CN: 读取客户端发来的 DAP 帧. `Content-Length` 以外的头字段按规范读取后忽略; 头部每行以 CRLF 结尾. 流在帧之间结束时 [read] 返回 null.
 */
internal class DapFrameReader(input: InputStream, private val maxBodyBytes: Int = DapWire.MAX_MESSAGE_BYTES) {

    private val input: InputStream = input as? BufferedInputStream ?: BufferedInputStream(input, BUFFER_BYTES)

    private val line = ByteArray(DapWire.MAX_HEADER_LINE_BYTES)

    @Throws(IOException::class)
    fun read(): ByteArray? {
        var length = -1L
        var lines = 0
        while (true) {
            val size = readHeaderLine(atFrameStart = lines == 0) ?: return null
            if (size == 0) {
                if (lines == 0) throw DapFramingException(DapFramingException.Kind.MALFORMED, "empty header")
                break
            }
            if (++lines > DapWire.MAX_HEADER_LINES) {
                throw DapFramingException(DapFramingException.Kind.MALFORMED, "more than ${DapWire.MAX_HEADER_LINES} header lines")
            }
            val text = String(line, 0, size, Charsets.US_ASCII)
            val colon = text.indexOf(':')
            if (colon <= 0) throw DapFramingException(DapFramingException.Kind.MALFORMED, "header line without a field name")
            if (!text.substring(0, colon).trim().equals(DapWire.CONTENT_LENGTH, ignoreCase = true)) continue
            val value = text.substring(colon + 1).trim()
            val parsed = value.takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH_DIGITS && it.all(Char::isDigit) }?.toLong()
                ?: throw DapFramingException(DapFramingException.Kind.MALFORMED, "Content-Length is not a byte count")
            if (length >= 0 && length != parsed) {
                throw DapFramingException(DapFramingException.Kind.MALFORMED, "conflicting Content-Length fields")
            }
            length = parsed
        }
        if (length < 0) throw DapFramingException(DapFramingException.Kind.MALFORMED, "missing Content-Length")
        if (length > maxBodyBytes) {
            throw DapFramingException(
                DapFramingException.Kind.TOO_LARGE,
                "a DAP message of $length bytes exceeds the limit of $maxBodyBytes bytes",
                declaredLength = length,
            )
        }
        val body = ByteArray(length.toInt())
        var filled = 0
        while (filled < body.size) {
            val count = input.read(body, filled, body.size - filled)
            if (count < 0) throw DapFramingException(DapFramingException.Kind.TRUNCATED, "the stream ended inside a message body")
            filled += count
        }
        return body
    }

    /**
     * Reads one header line into [line] and returns its length without CRLF, or null at the end of the stream before
     * the first byte of a frame.
     * zh-CN: 把一行头部读入 [line], 返回不含 CRLF 的长度; 在一帧的第一个字节之前遇到流结束时返回 null.
     */
    private fun readHeaderLine(atFrameStart: Boolean): Int? {
        var size = 0
        while (true) {
            val next = input.read()
            if (next < 0) {
                if (atFrameStart && size == 0) return null
                throw DapFramingException(DapFramingException.Kind.TRUNCATED, "the stream ended inside a header")
            }
            if (next == CR) {
                val lf = input.read()
                if (lf < 0) throw DapFramingException(DapFramingException.Kind.TRUNCATED, "the stream ended inside a header")
                if (lf != LF) throw DapFramingException(DapFramingException.Kind.MALFORMED, "a header line ends without CRLF")
                return size
            }
            if (next == LF) throw DapFramingException(DapFramingException.Kind.MALFORMED, "a header line ends without CRLF")
            if (next != TAB && next !in PRINTABLE_ASCII) {
                throw DapFramingException(DapFramingException.Kind.MALFORMED, "a header holds a byte outside printable ASCII")
            }
            if (size >= line.size) {
                throw DapFramingException(DapFramingException.Kind.MALFORMED, "a header line is longer than ${line.size} bytes")
            }
            line[size++] = next.toByte()
        }
    }

    private companion object {

        const val BUFFER_BYTES = 64 * 1024

        const val CR = 13

        const val LF = 10

        const val TAB = 9

        const val MAX_LENGTH_DIGITS = 18

        val PRINTABLE_ASCII = 0x20..0x7E

    }

}
