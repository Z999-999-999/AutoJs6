package org.autojs.feature.api

/**
 * Feature selection shared by host-app development and single-APK packaging.
 *
 * Persisted in `project.json` under the `features` key; the JSON shape is
 * defined by `schemas/project-features.schema.json`:
 *
 * ```json
 * {
 *   "features": {
 *     "ocr":  { "enabled": true,  "modelTier": "small", "embedModel": true },
 *     "yolo": { "enabled": true,  "family": "yolov8", "variant": "s",
 *               "embedModel": true, "modelDir": "models/yolo" },
 *     "hid":  { "enabled": false, "transports": ["ble"] }
 *   }
 * }
 * ```
 *
 * Semantics (single APK, built-in only — no script-APK + plugin-APK split):
 * - A feature that is not enabled is not packaged at all: no code, no native
 *   libraries, no model assets, no related manifest permissions. Script calls
 *   into it fail with [FeatureNotIncludedException] (see [FeatureRegistry]).
 * - The same selection drives the host app build and the packaged `inrt`
 *   template choice ([templateId] picks one of the 8 prebuilt templates).
 *
 * This file is pure JVM logic with a hand-written minimal JSON parser so it
 * can be unit-tested without Android / org.json stubs and reused by the
 * packaging UI, the template picker and CI verification alike.
 */

enum class OcrModelTier(val id: String) {
    TINY("tiny"), SMALL("small"), MEDIUM("medium");

    companion object {
        fun fromId(id: String): OcrModelTier? = entries.firstOrNull { it.id == id }
    }
}

enum class YoloFamily(val id: String) {
    /** Default: existing user weights are YOLOv8s NCNN (param + bin). */
    YOLOV8("yolov8"),

    /** Reserved profile extension; decoder output shape is compatible. */
    YOLO11("yolo11"),

    /** Future optional upgrade; not the first-release default. */
    YOLO26("yolo26");

    companion object {
        fun fromId(id: String): YoloFamily? = entries.firstOrNull { it.id == id }
    }
}

enum class YoloVariant(val id: String) {
    N("n"), S("s"), M("m"), L("l"), X("x");

    companion object {
        fun fromId(id: String): YoloVariant? = entries.firstOrNull { it.id == id }
    }
}

/**
 * HID transports selectable at packaging time. Mirrors
 * `org.autojs.feature.hid.HidTransportType` without depending on that module
 * (feature-api must stay dependency-free so it is always packaged).
 *
 * - [BLE]: BLE HID peripheral (e.g. ESP32-S3) + GATT command channel.
 * - [USB]: USB-attached host (Ubuntu box over USB OTG / AOA) emulating
 *   keyboard/mouse/digitizer for the phone.
 * - [NETWORK]: WebSocket to a remote HID host; for when phone and host are
 *   not on the same LAN / not USB-attached.
 */
enum class HidTransportKind(val id: String) {
    BLE("ble"), USB("usb"), NETWORK("network");

    companion object {
        fun fromId(id: String): HidTransportKind? = entries.firstOrNull { it.id == id }
    }
}

data class OcrFeature(
    val enabled: Boolean = false,
    /** PP-OCRv6 tier; default small FP16 (size/accuracy balance). */
    val modelTier: OcrModelTier = OcrModelTier.SMALL,
    /** true: model in APK assets (offline); false: external dir at runtime. */
    val embedModel: Boolean = true,
)

data class YoloFeature(
    val enabled: Boolean = false,
    val family: YoloFamily = YoloFamily.YOLOV8,
    val variant: YoloVariant = YoloVariant.S,
    val embedModel: Boolean = true,
    /** Optional project-relative model dir, e.g. "models/yolo". */
    val modelDir: String? = null,
)

data class HidFeature(
    val enabled: Boolean = false,
    val transports: List<HidTransportKind> = listOf(HidTransportKind.BLE),
)

data class ProjectFeatures(
    val ocr: OcrFeature = OcrFeature(),
    val yolo: YoloFeature = YoloFeature(),
    val hid: HidFeature = HidFeature(),
) {
    fun isEnabled(feature: Feature): Boolean = when (feature) {
        Feature.OCR -> ocr.enabled
        Feature.YOLO -> yolo.enabled
        Feature.HID -> hid.enabled
    }

    fun enabledFeatures(): Set<Feature> =
        Feature.entries.filter { isEnabled(it) }.toSet()

    /**
     * One of the 8 prebuilt inrt templates: "none", "ocr", "yolo", "hid",
     * "ocr-yolo", "ocr-hid", "yolo-hid", "ocr-yolo-hid".
     * Order is fixed (ocr, yolo, hid) so ids are stable for CI artifacts.
     */
    fun templateId(): String {
        val parts = buildList {
            if (ocr.enabled) add("ocr")
            if (yolo.enabled) add("yolo")
            if (hid.enabled) add("hid")
        }
        return if (parts.isEmpty()) "none" else parts.joinToString("-")
    }

    /** NCNN runtime is shared: packaged iff OCR or YOLO is enabled. */
    val needsNcnnRuntime: Boolean get() = ocr.enabled || yolo.enabled

    /**
     * Manifest permissions/features this selection adds on top of the base
     * template. Bluetooth permissions appear ONLY when HID is enabled with
     * the BLE transport; a USB-only or network-only HID build must not
     * declare them. See docs/ocr-yolo-hid/PACKAGING.md for the full table.
     */
    fun additionalPermissions(): List<String> = buildList {
        if (hid.enabled && HidTransportKind.BLE in hid.transports) {
            // Android 12+ runtime permissions; pre-12 uses BLUETOOTH /
            // BLUETOOTH_ADMIN + ACCESS_FINE_LOCATION for scanning.
            add("android.permission.BLUETOOTH_SCAN")
            add("android.permission.BLUETOOTH_CONNECT")
        }
        if (hid.enabled && HidTransportKind.NETWORK in hid.transports) {
            add("android.permission.INTERNET")
            add("android.permission.ACCESS_NETWORK_STATE")
        }
        // OCR/YOLO add no permissions: screen capture reuses the host's
        // existing accessibility / MediaProjection flow.
    }

    /** `<uses-feature>` entries this selection adds (all `required=false`). */
    fun additionalUsesFeatures(): List<String> = buildList {
        if (hid.enabled && HidTransportKind.BLE in hid.transports) {
            add("android.hardware.bluetooth_le")
        }
        if (hid.enabled && HidTransportKind.USB in hid.transports) {
            add("android.hardware.usb.host")
        }
    }

    /**
     * Union with a scanner suggestion: only ever turns features ON (a scan
     * can miss dynamic calls, so it must never silently uncheck a feature
     * the user selected). Explicit sub-options from `this` win; sub-options
     * from [suggested] are used only for features newly turned on.
     */
    fun mergedWithSuggestion(suggested: ProjectFeatures): ProjectFeatures =
        ProjectFeatures(
            ocr = when {
                ocr.enabled -> ocr
                suggested.ocr.enabled -> suggested.ocr
                else -> ocr
            },
            yolo = when {
                yolo.enabled -> yolo
                suggested.yolo.enabled -> suggested.yolo
                else -> yolo
            },
            hid = when {
                hid.enabled -> hid.copy(
                    transports = (hid.transports + suggested.hid.transports).distinct()
                )
                suggested.hid.enabled -> suggested.hid
                else -> hid
            },
        )

    /** Serializes the `features` object (not the whole project.json). */
    fun toJson(): String = buildString {
        append("{\n")
        append("  \"ocr\": {\"enabled\": ${ocr.enabled}, ")
        append("\"modelTier\": \"${ocr.modelTier.id}\", ")
        append("\"embedModel\": ${ocr.embedModel}},\n")
        append("  \"yolo\": {\"enabled\": ${yolo.enabled}, ")
        append("\"family\": \"${yolo.family.id}\", ")
        append("\"variant\": \"${yolo.variant.id}\", ")
        append("\"embedModel\": ${yolo.embedModel}")
        yolo.modelDir?.let { append(", \"modelDir\": \"${escapeJson(it)}\"") }
        append("},\n")
        append("  \"hid\": {\"enabled\": ${hid.enabled}, \"transports\": [")
        append(hid.transports.joinToString(", ") { "\"${it.id}\"" })
        append("]}\n}")
    }

    companion object {
        val NONE = ProjectFeatures()
        val ALL = ProjectFeatures(
            ocr = OcrFeature(enabled = true),
            yolo = YoloFeature(enabled = true),
            hid = HidFeature(enabled = true),
        )

        /** All 8 template combinations, in templateId order. */
        fun allTemplates(): List<ProjectFeatures> = (0..7).map { mask ->
            ProjectFeatures(
                ocr = OcrFeature(enabled = mask and 1 != 0),
                yolo = YoloFeature(enabled = mask and 2 != 0),
                hid = HidFeature(enabled = mask and 4 != 0),
            )
        }
    }
}

/** A non-fatal problem found while parsing; parsing falls back to defaults. */
data class FeatureConfigIssue(val path: String, val message: String)

data class ProjectFeaturesParseResult(
    val features: ProjectFeatures,
    val issues: List<FeatureConfigIssue> = emptyList(),
) {
    val isClean: Boolean get() = issues.isEmpty()
}

object ProjectFeaturesParser {

    /**
     * Parses a whole `project.json` document and extracts `features`.
     * A missing `features` key means "nothing selected" (legacy projects).
     * Malformed JSON or wrong types never throw: they yield defaults plus
     * [FeatureConfigIssue]s so the packaging UI can show what was ignored.
     */
    fun parseProjectJson(json: String): ProjectFeaturesParseResult {
        val root = try {
            MiniJson.parse(json)
        } catch (e: MiniJson.ParseException) {
            return ProjectFeaturesParseResult(
                ProjectFeatures.NONE,
                listOf(FeatureConfigIssue("$", "invalid JSON: ${e.message}")),
            )
        }
        val rootObj = root as? Map<*, *>
            ?: return ProjectFeaturesParseResult(
                ProjectFeatures.NONE,
                listOf(FeatureConfigIssue("$", "project.json root is not an object")),
            )
        val featuresNode = rootObj["features"]
            ?: return ProjectFeaturesParseResult(ProjectFeatures.NONE)
        return parseFeaturesNode(featuresNode, "features")
    }

    /** Parses just the `features` object JSON text. */
    fun parseFeaturesJson(json: String): ProjectFeaturesParseResult {
        val node = try {
            MiniJson.parse(json)
        } catch (e: MiniJson.ParseException) {
            return ProjectFeaturesParseResult(
                ProjectFeatures.NONE,
                listOf(FeatureConfigIssue("features", "invalid JSON: ${e.message}")),
            )
        }
        return parseFeaturesNode(node, "features")
    }

    private fun parseFeaturesNode(
        node: Any?,
        path: String,
    ): ProjectFeaturesParseResult {
        val obj = node as? Map<*, *>
            ?: return ProjectFeaturesParseResult(
                ProjectFeatures.NONE,
                listOf(FeatureConfigIssue(path, "features is not an object")),
            )
        val issues = mutableListOf<FeatureConfigIssue>()
        for (key in obj.keys) {
            if (key !in setOf("ocr", "yolo", "hid")) {
                issues += FeatureConfigIssue("$path.$key", "unknown feature, ignored")
            }
        }
        return ProjectFeaturesParseResult(
            features = ProjectFeatures(
                ocr = parseOcr(obj["ocr"], "$path.ocr", issues),
                yolo = parseYolo(obj["yolo"], "$path.yolo", issues),
                hid = parseHid(obj["hid"], "$path.hid", issues),
            ),
            issues = issues,
        )
    }

    private fun parseOcr(
        node: Any?,
        path: String,
        issues: MutableList<FeatureConfigIssue>,
    ): OcrFeature {
        val obj = featureObject(node, path, issues) ?: return OcrFeature()
        checkUnknownKeys(obj, setOf("enabled", "modelTier", "embedModel"), path, issues)
        val tierId = optString(obj, "modelTier", path, issues)
        val tier = tierId?.let {
            OcrModelTier.fromId(it) ?: run {
                issues += FeatureConfigIssue(
                    "$path.modelTier",
                    "unknown modelTier \"$it\" (tiny|small|medium), using small",
                )
                OcrModelTier.SMALL
            }
        } ?: OcrModelTier.SMALL
        return OcrFeature(
            enabled = optBoolean(obj, "enabled", path, issues) ?: false,
            modelTier = tier,
            embedModel = optBoolean(obj, "embedModel", path, issues) ?: true,
        )
    }

    private fun parseYolo(
        node: Any?,
        path: String,
        issues: MutableList<FeatureConfigIssue>,
    ): YoloFeature {
        val obj = featureObject(node, path, issues) ?: return YoloFeature()
        checkUnknownKeys(
            obj,
            setOf("enabled", "family", "variant", "embedModel", "modelDir"),
            path,
            issues,
        )
        val familyId = optString(obj, "family", path, issues)
        val family = familyId?.let {
            YoloFamily.fromId(it) ?: run {
                issues += FeatureConfigIssue(
                    "$path.family",
                    "unknown family \"$it\" (yolov8|yolo11|yolo26), using yolov8",
                )
                YoloFamily.YOLOV8
            }
        } ?: YoloFamily.YOLOV8
        val variantId = optString(obj, "variant", path, issues)
        val variant = variantId?.let {
            YoloVariant.fromId(it) ?: run {
                issues += FeatureConfigIssue(
                    "$path.variant",
                    "unknown variant \"$it\" (n|s|m|l|x), using s",
                )
                YoloVariant.S
            }
        } ?: YoloVariant.S
        return YoloFeature(
            enabled = optBoolean(obj, "enabled", path, issues) ?: false,
            family = family,
            variant = variant,
            embedModel = optBoolean(obj, "embedModel", path, issues) ?: true,
            modelDir = optString(obj, "modelDir", path, issues),
        )
    }

    private fun parseHid(
        node: Any?,
        path: String,
        issues: MutableList<FeatureConfigIssue>,
    ): HidFeature {
        val obj = featureObject(node, path, issues) ?: return HidFeature()
        checkUnknownKeys(obj, setOf("enabled", "transports"), path, issues)
        val enabled = optBoolean(obj, "enabled", path, issues) ?: false
        val rawTransports = obj["transports"]
        val transports: List<HidTransportKind> = when {
            rawTransports == null -> listOf(HidTransportKind.BLE)
            rawTransports is List<*> -> {
                val parsed = rawTransports.mapNotNull { item ->
                    val id = item as? String
                    val kind = id?.let { HidTransportKind.fromId(it) }
                    if (kind == null) {
                        issues += FeatureConfigIssue(
                            "$path.transports",
                            "unknown transport \"$item\" (ble|usb|network), ignored",
                        )
                    }
                    kind
                }.distinct()
                if (parsed.isEmpty()) {
                    issues += FeatureConfigIssue(
                        "$path.transports",
                        "no valid transport, using [ble]",
                    )
                    listOf(HidTransportKind.BLE)
                } else {
                    parsed
                }
            }
            else -> {
                issues += FeatureConfigIssue(
                    "$path.transports",
                    "transports is not an array, using [ble]",
                )
                listOf(HidTransportKind.BLE)
            }
        }
        return HidFeature(enabled = enabled, transports = transports)
    }

    private fun featureObject(
        node: Any?,
        path: String,
        issues: MutableList<FeatureConfigIssue>,
    ): Map<*, *>? = when {
        node == null -> null
        node is Map<*, *> -> node
        else -> {
            issues += FeatureConfigIssue(path, "feature config is not an object, ignored")
            null
        }
    }

    private fun checkUnknownKeys(
        obj: Map<*, *>,
        allowed: Set<String>,
        path: String,
        issues: MutableList<FeatureConfigIssue>,
    ) {
        for (key in obj.keys) {
            if (key !in allowed) {
                issues += FeatureConfigIssue("$path.$key", "unknown key, ignored")
            }
        }
    }

    private fun optBoolean(
        obj: Map<*, *>,
        key: String,
        path: String,
        issues: MutableList<FeatureConfigIssue>,
    ): Boolean? {
        val value = obj[key] ?: return null
        return value as? Boolean ?: run {
            issues += FeatureConfigIssue("$path.$key", "expected boolean, ignored")
            null
        }
    }

    private fun optString(
        obj: Map<*, *>,
        key: String,
        path: String,
        issues: MutableList<FeatureConfigIssue>,
    ): String? {
        val value = obj[key] ?: return null
        return value as? String ?: run {
            issues += FeatureConfigIssue("$path.$key", "expected string, ignored")
            null
        }
    }
}

private fun escapeJson(value: String): String = buildString {
    for (c in value) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
    }
}

/**
 * Minimal JSON parser (objects, arrays, strings with escapes, numbers,
 * booleans, null) — just enough for project.json, no external dependency.
 * Numbers are returned as [Double]; duplicate keys keep the last value.
 */
internal object MiniJson {

    class ParseException(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val cursor = Cursor(text)
        cursor.skipWhitespace()
        val value = cursor.readValue()
        cursor.skipWhitespace()
        if (!cursor.atEnd()) throw ParseException("trailing content at ${cursor.pos}")
        return value
    }

    private class Cursor(private val text: String) {
        var pos: Int = 0
            private set

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length && text[pos] in " \t\r\n") pos++
        }

        private fun fail(message: String): Nothing =
            throw ParseException("$message at $pos")

        private fun peek(): Char = if (atEnd()) fail("unexpected end") else text[pos]

        fun readValue(): Any? = when (peek()) {
            '{' -> readObject()
            '[' -> readArray()
            '"' -> readString()
            't' -> readLiteral("true", true)
            'f' -> readLiteral("false", false)
            'n' -> readLiteral("null", null)
            else -> readNumber()
        }

        private fun readLiteral(word: String, value: Any?): Any? {
            if (!text.startsWith(word, pos)) fail("invalid literal")
            pos += word.length
            return value
        }

        private fun readObject(): Map<String, Any?> {
            pos++ // '{'
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (!atEnd() && text[pos] == '}') {
                pos++
                return result
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("expected object key")
                val key = readString()
                skipWhitespace()
                if (peek() != ':') fail("expected ':'")
                pos++
                skipWhitespace()
                result[key] = readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return result
                    }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun readArray(): List<Any?> {
            pos++ // '['
            val result = mutableListOf<Any?>()
            skipWhitespace()
            if (!atEnd() && text[pos] == ']') {
                pos++
                return result
            }
            while (true) {
                skipWhitespace()
                result += readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return result
                    }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun readString(): String {
            pos++ // opening quote
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) fail("unterminated string")
                when (val c = text[pos++]) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (atEnd()) fail("unterminated escape")
                        when (val e = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) fail("bad \\u escape")
                                val hex = text.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: fail("bad \\u escape")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> fail("unknown escape \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun readNumber(): Double {
            val start = pos
            if (!atEnd() && text[pos] == '-') pos++
            while (!atEnd() && text[pos].isDigit()) pos++
            if (!atEnd() && text[pos] == '.') {
                pos++
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            if (!atEnd() && (text[pos] == 'e' || text[pos] == 'E')) {
                pos++
                if (!atEnd() && (text[pos] == '+' || text[pos] == '-')) pos++
                while (!atEnd() && text[pos].isDigit()) pos++
            }
            if (pos == start) fail("invalid value")
            return text.substring(start, pos).toDoubleOrNull()
                ?: fail("invalid number")
        }
    }
}
