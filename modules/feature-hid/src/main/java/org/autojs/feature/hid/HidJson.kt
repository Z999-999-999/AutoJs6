package org.autojs.feature.hid

/**
 * Wire protocol shared by the phone script side and the Ubuntu HID host
 * (AOA HID over USB). One JSON object per WebSocket text frame on
 * the network transport, per NDJSON line on the USB direct transport.
 *
 * Command:  {"id":1,"cmd":"click","x":500,"y":800}
 * Response: {"id":1,"ok":true}
 *           {"id":1,"ok":false,"error":"HID_...: ..."}
 *
 * Pure logic, no Android / third-party JSON dependency, so it is unit
 * testable on the JVM. Coordinates are screen pixels; the host converts
 * them to the Digitizer logical range using the hello screen size.
 */
object HidJson {

    const val PROTOCOL_VERSION = 1

    data class HidResponse(
        val id: Long?,
        val ok: Boolean,
        val error: String?,
        /** Optional "type" field, e.g. "pong" / "hello" / "event". */
        val type: String?,
        val raw: String,
    )

    // ---- command builders -------------------------------------------------

    fun hello(
        id: Long,
        screenWidth: Int,
        screenHeight: Int,
        orientation: Int,
        deviceId: String,
    ): String = hello(
        id,
        HidScreenInfo(screenWidth, screenHeight, rotation = orientation),
        deviceId,
    )

    /**
     * Hello with full display geometry for host-side auto-calibration.
     * screenWidth/screenHeight are the REAL display size (screenReal=true);
     * density/insets/rotation let the host sanity-check and remap on
     * rotation instead of trusting a manual --screen-width/height.
     */
    fun hello(id: Long, info: HidScreenInfo, deviceId: String, offsetX: Int = 0, offsetY: Int = 0, hardwareId: String = ""): String = buildString {
        val o = info.oriented()
        append("{\"id\":").append(id)
        append(",\"cmd\":\"hello\"")
        append(",\"protocol\":").append(PROTOCOL_VERSION)
        appendScreenFields(o)
        append(",\"offsetX\":").append(offsetX)
        append(",\"offsetY\":").append(offsetY)
        append(",\"deviceId\":").append(quote(deviceId))
        if (hardwareId.isNotBlank()) append(",\"hardwareId\":").append(quote(hardwareId))
        append('}')
    }

    /** Screen size / rotation changed after connect; host remaps coordinates. */
    fun screen(id: Long, screenWidth: Int, screenHeight: Int, orientation: Int): String =
        screen(id, HidScreenInfo(screenWidth, screenHeight, rotation = orientation))

    fun screen(id: Long, info: HidScreenInfo): String = buildString {
        append("{\"id\":").append(id).append(",\"cmd\":\"screen\"")
        appendScreenFields(info.oriented())
        append('}')
    }

    private fun StringBuilder.appendScreenFields(info: HidScreenInfo) {
        append(",\"screenWidth\":").append(info.width)
        append(",\"screenHeight\":").append(info.height)
        append(",\"screenReal\":true")
        append(",\"densityDpi\":").append(info.densityDpi)
        append(",\"statusBarHeight\":").append(info.statusBarHeight)
        append(",\"navigationBarHeight\":").append(info.navigationBarHeight)
        append(",\"rotation\":").append(info.rotation)
        append(",\"orientation\":").append(info.rotation)
    }

    /** Fixed pixel offset micro-adjustment, applied host-side to all coords. */
    fun setOffset(id: Long, offsetX: Int, offsetY: Int): String =
        "{\"id\":$id,\"cmd\":\"setOffset\",\"offsetX\":$offsetX,\"offsetY\":$offsetY}"

    fun click(id: Long, x: Int, y: Int): String =
        "{\"id\":$id,\"cmd\":\"click\",\"x\":$x,\"y\":$y}"

    fun doubleClick(id: Long, x: Int, y: Int): String =
        "{\"id\":$id,\"cmd\":\"doubleClick\",\"x\":$x,\"y\":$y}"

    fun press(id: Long, x: Int, y: Int, durationMs: Long): String =
        "{\"id\":$id,\"cmd\":\"press\",\"x\":$x,\"y\":$y,\"duration\":$durationMs}"

    fun swipe(id: Long, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): String =
        "{\"id\":$id,\"cmd\":\"swipe\",\"x1\":$x1,\"y1\":$y1,\"x2\":$x2,\"y2\":$y2,\"duration\":$durationMs}"

    fun multiTouch(id: Long, points: List<HidTouchPoint>, timeoutMs: Long): String = buildString {
        append("{\"id\":").append(id).append(",\"cmd\":\"multiTouch\",\"points\":[")
        points.forEachIndexed { index, p ->
            if (index > 0) append(',')
            append("{\"action\":").append(p.action)
            append(",\"x\":").append(p.x)
            append(",\"y\":").append(p.y)
            append(",\"pointer\":").append(p.pointer)
            append(",\"delay\":").append(p.delayMs)
            append('}')
        }
        append("],\"timeout\":").append(timeoutMs).append('}')
    }

    fun touchDown(id: Long, x: Int, y: Int): String =
        "{\"id\":$id,\"cmd\":\"touchDown\",\"x\":$x,\"y\":$y}"

    fun touchMove(id: Long, x: Int, y: Int): String =
        "{\"id\":$id,\"cmd\":\"touchMove\",\"x\":$x,\"y\":$y}"

    fun touchUp(id: Long, x: Int, y: Int): String =
        "{\"id\":$id,\"cmd\":\"touchUp\",\"x\":$x,\"y\":$y}"

    /** Named system key: home / back / recents / notification. */
    fun keyNamed(id: Long, key: String): String =
        "{\"id\":$id,\"cmd\":\"key\",\"modifier\":\"\",\"key\":${quote(key)}}"

    /** HID keyboard usage id, modifier as e.g. "" / "ctrl" / "ctrl+shift". */
    fun keyCode(id: Long, modifier: String, keyCode: Int): String =
        "{\"id\":$id,\"cmd\":\"key\",\"modifier\":${quote(modifier)},\"keyCode\":$keyCode}"

    fun keyChar(id: Long, modifier: String, char: String): String =
        "{\"id\":$id,\"cmd\":\"key\",\"modifier\":${quote(modifier)},\"char\":${quote(char)}}"

    fun stopAll(id: Long): String = "{\"id\":$id,\"cmd\":\"stopAll\"}"

    fun ping(id: Long): String = "{\"id\":$id,\"cmd\":\"ping\"}"

    // ---- response parsing -------------------------------------------------

    /**
     * Parses a host response. Returns null when the frame is not a JSON
     * object at all; a missing "ok" is treated as ok=false so a malformed
     * ACK never looks like success.
     */
    fun parseResponse(raw: String): HidResponse? {
        val text = raw.trim()
        if (!text.startsWith("{") || !text.endsWith("}")) return null
        return HidResponse(
            id = extractLong(text, "id"),
            ok = extractBoolean(text, "ok") ?: false,
            error = extractString(text, "error"),
            type = extractString(text, "type"),
            raw = raw,
        )
    }

    fun extractLong(json: String, field: String): Long? {
        val at = fieldValueStart(json, field) ?: return null
        var end = at
        if (end < json.length && json[end] == '-') end++
        val digitsStart = end
        while (end < json.length && json[end].isDigit()) end++
        if (end == digitsStart) return null
        return json.substring(at, end).toLongOrNull()
    }

    fun extractBoolean(json: String, field: String): Boolean? {
        val at = fieldValueStart(json, field) ?: return null
        return when {
            json.startsWith("true", at) -> true
            json.startsWith("false", at) -> false
            else -> null
        }
    }

    fun extractString(json: String, field: String): String? {
        val at = fieldValueStart(json, field) ?: return null
        if (at >= json.length || json[at] != '"') return null
        val out = StringBuilder()
        var i = at + 1
        while (i < json.length) {
            val c = json[i]
            when {
                c == '"' -> return out.toString()
                c == '\\' && i + 1 < json.length -> {
                    when (val esc = json[i + 1]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            val hex = json.substring(i + 2, minOf(i + 6, json.length))
                            val code = hex.toIntOrNull(16)
                            if (code != null && hex.length == 4) {
                                out.append(code.toChar()); i += 4
                            } else {
                                out.append('u')
                            }
                        }
                        else -> out.append(esc)
                    }
                    i += 2
                }
                else -> {
                    out.append(c); i++
                }
            }
        }
        return null // unterminated string
    }

    /** Index of the first value character for "field":, or null. */
    private fun fieldValueStart(json: String, field: String): Int? {
        val key = "\"$field\""
        var from = 0
        while (true) {
            val at = json.indexOf(key, from)
            if (at < 0) return null
            var i = at + key.length
            while (i < json.length && json[i].isWhitespace()) i++
            if (i < json.length && json[i] == ':') {
                i++
                while (i < json.length && json[i].isWhitespace()) i++
                return i
            }
            from = at + key.length
        }
    }

    fun quote(value: String): String = buildString(value.length + 2) {
        append('"')
        for (c in value) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) {
                    append("\\u").append(c.code.toString(16).padStart(4, '0'))
                } else {
                    append(c)
                }
            }
        }
        append('"')
    }
}
