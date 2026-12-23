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
 *     "hid":  { "enabled": false, "transports": ["ble", "usb", "network"] },
 *     "cloud": { "enabled": false, "preset": {
 *       "serverUrl": "ws://172.16.100.211:8766", "token": "...",
 *       "deviceName": "荣耀-01", "group": "douyin-a",
 *       "autoStart": true, "bootStart": true,
 *       "foregroundService": true, "heartbeatMs": 15000 } }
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
 * Decision (2026-12-21, updated same day): [BLE], [USB] direct and
 * [NETWORK] (WebSocket) are all implemented and all default. All
 * transports share the same `hidEvent` script API; only the transport
 * value changes.
 * - [BLE]: GATT client to a BLE HID box / hid-host serve-ble.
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
    val transports: List<HidTransportKind> = listOf(HidTransportKind.BLE, HidTransportKind.USB, HidTransportKind.NETWORK),
    /**
     * Packaging-time HID connection preset (default mode / WS address /
     * token / BLE name) written into project.json `features.hid.preset`.
     * The packaged app uses it as its initial HID settings; in-app user
     * changes override it, script init arguments override both.
     */
    val preset: HidConnectionSettings? = null,
)

data class CloudFeature(
    val enabled: Boolean = false,
    /**
     * Packaging-time cloud-control preset (center address / token /
     * device name / group / auto-start switches) written into
     * project.json `features.cloud.preset`. The packaged app uses it
     * as its initial cloud settings; in-app user changes override it.
     * See docs/ocr-yolo-hid/CLOUD-CONTROL-DESIGN.md section 3.
     */
    val preset: CloudConnectionSettings? = null,
)

data class ProjectFeatures(
    val ocr: OcrFeature = OcrFeature(),
    val yolo: YoloFeature = YoloFeature(),
    val hid: HidFeature = HidFeature(),
    val cloud: CloudFeature = CloudFeature(),
) {
    fun isEnabled(feature: Feature): Boolean = when (feature) {
        Feature.OCR -> ocr.enabled
        Feature.YOLO -> yolo.enabled
        Feature.HID -> hid.enabled
        Feature.CLOUD -> cloud.enabled
    }

    fun enabledFeatures(): Set<Feature> =
        Feature.entries.filter { isEnabled(it) }.toSet()

    /**
     * One of the 16 prebuilt inrt templates: "none", "ocr", ...,
     * "ocr-yolo-hid", ..., "ocr-yolo-hid-cloud" (cloud added in the
     * cloud-control MVP; the previous 8 ids are unchanged).
     * Order is fixed (ocr, yolo, hid, cloud) so ids are stable for CI artifacts.
     */
    fun templateId(): String {
        val parts = buildList {
            if (ocr.enabled) add("ocr")
            if (yolo.enabled) add("yolo")
            if (hid.enabled) add("hid")
            if (cloud.enabled) add("cloud")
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
        if (cloud.enabled) {
            // Cloud control: WS long connection + foreground service +
            // boot start + wake lock during tasks. These are also in
            // the base template manifest (shared with other runtime
            // features), so pruning an unticked cloud removes the cloud
            // components, not these shared permissions.
            add("android.permission.INTERNET")
            add("android.permission.ACCESS_NETWORK_STATE")
            add("android.permission.FOREGROUND_SERVICE")
            add("android.permission.FOREGROUND_SERVICE_SPECIAL_USE")
            add("android.permission.RECEIVE_BOOT_COMPLETED")
            add("android.permission.WAKE_LOCK")
            add("android.permission.POST_NOTIFICATIONS")
        }
        // OCR/YOLO add no permissions: screen capture reuses the host's
        // existing accessibility / MediaProjection flow.
    }

    /** `<uses-feature>` entries this selection adds (all `required=false`). */
    fun additionalUsesFeatures(): List<String> = buildList {
        if (hid.enabled && HidTransportKind.BLE in hid.transports) {
            add("android.hardware.bluetooth_le")
        }
        // USB accessory mode: the phone is not the USB host, so no
        // android.hardware.usb.host feature is declared (matches the
        // usb manifest fragment).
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
                    transports = (hid.transports + suggested.hid.transports).distinct(),
                    preset = hid.preset ?: suggested.hid.preset,
                )
                suggested.hid.enabled -> suggested.hid
                else -> hid
            },
            // The script scanner never suggests cloud (cloud.* in a
            // local script does not mean the package should become a
            // cloud node), so this only preserves an explicit tick.
            cloud = when {
                cloud.enabled -> cloud.copy(preset = cloud.preset ?: suggested.cloud.preset)
                suggested.cloud.enabled -> suggested.cloud
                else -> cloud
            },
        )

    /**
     * Copy with the tick switches set explicitly (build-page tick
     * controls), preserving every sub-option (model tier, embed flags,
     * HID transports, cloud preset). Unlike [mergedWithSuggestion] this
     * may also turn a feature OFF, because it carries the user's own
     * tick choice.
     */
    fun withEnabled(
        ocrEnabled: Boolean,
        yoloEnabled: Boolean,
        hidEnabled: Boolean,
        cloudEnabled: Boolean,
    ): ProjectFeatures =
        copy(
            ocr = ocr.copy(enabled = ocrEnabled),
            yolo = yolo.copy(enabled = yoloEnabled),
            hid = hid.copy(enabled = hidEnabled),
            cloud = cloud.copy(enabled = cloudEnabled),
        )

    /** Three-tick form kept for callers that predate the cloud tick; cloud keeps its current state. */
    fun withEnabled(ocrEnabled: Boolean, yoloEnabled: Boolean, hidEnabled: Boolean): ProjectFeatures =
        withEnabled(ocrEnabled, yoloEnabled, hidEnabled, cloud.enabled)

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
        append("]")
        hid.preset?.let { preset ->
            append(", \"preset\": {\"transport\": \"${escapeJson(preset.transport)}\"")
            append(", \"centerUrl\": \"${escapeJson(preset.centerUrl)}\"")
            append(", \"token\": \"${escapeJson(preset.token)}\"")
            append(", \"deviceName\": \"${escapeJson(preset.deviceName)}\"")
            append(", \"timeout\": ${preset.timeoutMs}}")
        }
        append("},\n")
        append("  \"cloud\": {\"enabled\": ${cloud.enabled}")
        cloud.preset?.let { preset ->
            append(", \"preset\": {\"serverUrl\": \"${escapeJson(preset.serverUrl)}\"")
            append(", \"token\": \"${escapeJson(preset.token)}\"")
            append(", \"deviceName\": \"${escapeJson(preset.deviceName)}\"")
            append(", \"group\": \"${escapeJson(preset.group)}\"")
            append(", \"autoStart\": ${preset.autoStart}")
            append(", \"bootStart\": ${preset.bootStart}")
            append(", \"foregroundService\": ${preset.foregroundService}")
            append(", \"heartbeatMs\": ${preset.heartbeatMs}}")
        }
        append("}\n}")
    }

    companion object {
        val NONE = ProjectFeatures()
        val ALL = ProjectFeatures(
            ocr = OcrFeature(enabled = true),
            yolo = YoloFeature(enabled = true),
            hid = HidFeature(enabled = true),
            cloud = CloudFeature(enabled = true),
        )

        /** All 16 template combinations, in templateId order. */
        fun allTemplates(): List<ProjectFeatures> = (0..15).map { mask ->
            ProjectFeatures(
                ocr = OcrFeature(enabled = mask and 1 != 0),
                yolo = YoloFeature(enabled = mask and 2 != 0),
                hid = HidFeature(enabled = mask and 4 != 0),
                cloud = CloudFeature(enabled = mask and 8 != 0),
            )
        }
    }
}

/** A non-fatal problem found while parsing; parsing falls back to defaults. */
data class FeatureConfigIssue(val path: String, val message: String)

data class ProjectFeaturesParseResult(
    val features: ProjectFeatures,
    val issues: List<FeatureConfigIssue> = emptyList(),
    /**
     * Whether the document actually carried a `features` key. The
     * packaging UI treats a missing key as "nothing selected", but the
     * packaged-app runtime gate must tell the two apart: a packaged
     * project.json without the key (built by an older builder from an
     * exact-match template) means "no selection recorded, trust
     * BuildConfig", while a present key with everything off means the
     * user ticked nothing and every feature is gated off.
     */
    val hasFeaturesKey: Boolean = false,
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
        return parseFeaturesNode(featuresNode, "features").copy(hasFeaturesKey = true)
    }

    /** Parses just the `features` object JSON text. */
    fun parseFeaturesJson(json: String): ProjectFeaturesParseResult {
        val node = try {
            MiniJson.parse(json)
        } catch (e: MiniJson.ParseException) {
            return ProjectFeaturesParseResult(
                ProjectFeatures.NONE,
                listOf(FeatureConfigIssue("features", "invalid JSON: ${e.message}")),
                hasFeaturesKey = true,
            )
        }
        return parseFeaturesNode(node, "features").copy(hasFeaturesKey = true)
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
            if (key !in setOf("ocr", "yolo", "hid", "cloud")) {
                issues += FeatureConfigIssue("$path.$key", "unknown feature, ignored")
            }
        }
        return ProjectFeaturesParseResult(
            features = ProjectFeatures(
                ocr = parseOcr(obj["ocr"], "$path.ocr", issues),
                yolo = parseYolo(obj["yolo"], "$path.yolo", issues),
                hid = parseHid(obj["hid"], "$path.hid", issues),
                cloud = parseCloud(obj["cloud"], "$path.cloud", issues),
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
        checkUnknownKeys(obj, setOf("enabled", "transports", "preset"), path, issues)
        val enabled = optBoolean(obj, "enabled", path, issues) ?: false
        val rawTransports = obj["transports"]
        val transports: List<HidTransportKind> = when {
            rawTransports == null -> listOf(HidTransportKind.BLE, HidTransportKind.USB, HidTransportKind.NETWORK)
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
                        "no valid transport, using [ble, usb, network]",
                    )
                    listOf(HidTransportKind.BLE, HidTransportKind.USB, HidTransportKind.NETWORK)
                } else {
                    parsed
                }
            }
            else -> {
                issues += FeatureConfigIssue(
                    "$path.transports",
                    "transports is not an array, using [ble, usb, network]",
                )
                listOf(HidTransportKind.BLE, HidTransportKind.USB, HidTransportKind.NETWORK)
            }
        }
        return HidFeature(enabled = enabled, transports = transports, preset = parseHidPreset(obj["preset"], "$path.preset", issues))
    }

    private fun parseHidPreset(
        node: Any?,
        path: String,
        issues: MutableList<FeatureConfigIssue>,
    ): HidConnectionSettings? {
        if (node == null) return null
        val obj = node as? Map<*, *> ?: run {
            issues += FeatureConfigIssue(path, "preset is not an object, ignored")
            return null
        }
        checkUnknownKeys(obj, setOf("transport", "centerUrl", "token", "deviceName", "timeout"), path, issues)
        val transport = optString(obj, "transport", path, issues)?.lowercase()
        if (transport != null && transport !in HidConnectionSettings.TRANSPORTS) {
            issues += FeatureConfigIssue(
                "$path.transport",
                "unknown transport \"$transport\" (usb|network|ble), using usb",
            )
        }
        return HidConnectionSettings(
            transport = transport?.takeIf { it in HidConnectionSettings.TRANSPORTS } ?: "usb",
            centerUrl = optString(obj, "centerUrl", path, issues) ?: "",
            token = optString(obj, "token", path, issues) ?: "",
            deviceName = optString(obj, "deviceName", path, issues) ?: "",
            timeoutMs = (obj["timeout"] as? Number)?.toLong() ?: 15_000,
        )
    }

    private fun parseCloud(
        node: Any?,
        path: String,
        issues: MutableList<FeatureConfigIssue>,
    ): CloudFeature {
        val obj = featureObject(node, path, issues) ?: return CloudFeature()
        checkUnknownKeys(obj, setOf("enabled", "preset"), path, issues)
        return CloudFeature(
            enabled = optBoolean(obj, "enabled", path, issues) ?: false,
            preset = parseCloudPreset(obj["preset"], "$path.preset", issues),
        )
    }

    private fun parseCloudPreset(
        node: Any?,
        path: String,
        issues: MutableList<FeatureConfigIssue>,
    ): CloudConnectionSettings? {
        if (node == null) return null
        val obj = node as? Map<*, *> ?: run {
            issues += FeatureConfigIssue(path, "preset is not an object, ignored")
            return null
        }
        checkUnknownKeys(
            obj,
            setOf(
                "serverUrl", "token", "deviceName", "group",
                "autoStart", "bootStart", "foregroundService", "heartbeatMs",
            ),
            path,
            issues,
        )
        val heartbeatMs = (obj["heartbeatMs"] as? Number)?.toLong()
            ?: CloudConnectionSettings.DEFAULT_HEARTBEAT_MS
        if (heartbeatMs !in CloudConnectionSettings.MIN_HEARTBEAT_MS..CloudConnectionSettings.MAX_HEARTBEAT_MS) {
            issues += FeatureConfigIssue(
                "$path.heartbeatMs",
                "heartbeatMs $heartbeatMs out of range " +
                    "${CloudConnectionSettings.MIN_HEARTBEAT_MS}..${CloudConnectionSettings.MAX_HEARTBEAT_MS}, clamped",
            )
        }
        return CloudConnectionSettings(
            serverUrl = optString(obj, "serverUrl", path, issues) ?: "",
            token = optString(obj, "token", path, issues) ?: "",
            deviceName = optString(obj, "deviceName", path, issues) ?: "",
            group = optString(obj, "group", path, issues) ?: "",
            autoStart = optBoolean(obj, "autoStart", path, issues) ?: true,
            bootStart = optBoolean(obj, "bootStart", path, issues) ?: true,
            foregroundService = optBoolean(obj, "foregroundService", path, issues) ?: true,
            heartbeatMs = heartbeatMs.coerceIn(
                CloudConnectionSettings.MIN_HEARTBEAT_MS,
                CloudConnectionSettings.MAX_HEARTBEAT_MS,
            ),
        )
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
/**
 * Surgical write-back of the `features` selection into a whole
 * `project.json` document (the build page's one-click "tick the missing
 * features" action, PACKAGING.md section 8). Only the `features` value
 * span is replaced (or the key inserted); every other byte is preserved,
 * because a parse -> re-serialize round trip would rewrite integers such
 * as versionCode as 1.0 and drop key order/formatting. Returns null for
 * malformed JSON or a non-object root so the caller can hide the action
 * instead of risking a corrupted project.json.
 * zh-CN: 把 features 勾选手术式写回整个 project.json (打包页一键补勾,
 * PACKAGING.md 第 8 节). 只替换 features 的值域 (或插入该键), 其余字节
 * 原样保留; 整文件 parse 再序列化会把 versionCode 等整数写成 1.0 并丢
 * 键序与格式. JSON 非法或根非对象时返回 null, 调用方据此隐藏该操作,
 * 绝不写坏 project.json.
 */
object ProjectFeaturesJsonWriter {

    fun mergeIntoProjectJson(json: String?, features: ProjectFeatures): String? {
        val indented = features.toJson().replace("\n", "\n  ")
        if (json.isNullOrBlank()) {
            return "{\n  \"features\": $indented\n}\n"
        }
        val root = try {
            MiniJson.parse(json)
        } catch (e: MiniJson.ParseException) {
            return null
        }
        if (root !is Map<*, *>) return null
        val span = findFeaturesValueSpan(json) ?: return insertFeatures(json, indented)
        return json.substring(0, span.first) + indented + json.substring(span.last + 1)
    }

    /** Inserts `"features": ...` as the last root key. */
    private fun insertFeatures(json: String, indented: String): String? {
        val close = json.indexOfLast { !it.isWhitespace() }
        if (close < 0 || json[close] != '}') return null
        val open = json.indexOfFirst { !it.isWhitespace() }
        if (open < 0 || json[open] != '{') return null
        val inner = json.substring(open + 1, close)
        return if (inner.isBlank()) {
            json.substring(0, open + 1) + "\n  \"features\": " + indented + "\n" +
                json.substring(close)
        } else {
            var last = close - 1
            while (last > open && json[last].isWhitespace()) last--
            json.substring(0, last + 1) + ",\n  \"features\": " + indented + "\n" +
                json.substring(close)
        }
    }

    /**
     * Char span [first, last] of the root `features` value, or null when
     * the key is absent. String/escape aware; the document was already
     * validated by [MiniJson], so scanning may assume well-formed JSON.
     */
    private fun findFeaturesValueSpan(json: String): IntRange? {
        var i = skipWs(json, 0)
        if (i >= json.length || json[i] != '{') return null
        i++
        while (true) {
            i = skipWs(json, i)
            if (i >= json.length || json[i] == '}') return null
            val (key, afterKey) = readString(json, i) ?: return null
            i = skipWs(json, afterKey)
            if (i >= json.length || json[i] != ':') return null
            val valueStart = skipWs(json, i + 1)
            val valueEnd = skipValue(json, valueStart) ?: return null
            if (key == "features") return valueStart until valueEnd
            i = skipWs(json, valueEnd)
            if (i < json.length && json[i] == ',') i++ else return null
        }
    }

    private fun skipWs(json: String, from: Int): Int {
        var i = from
        while (i < json.length && json[i].isWhitespace()) i++
        return i
    }

    /** Decoded string and the index just past its closing quote. */
    private fun readString(json: String, from: Int): Pair<String, Int>? {
        if (from >= json.length || json[from] != '"') return null
        val out = StringBuilder()
        var i = from + 1
        while (i < json.length) {
            when (val c = json[i]) {
                '"' -> return out.toString() to i + 1
                '\\' -> {
                    if (i + 1 >= json.length) return null
                    when (val e = json[i + 1]) {
                        'u' -> {
                            if (i + 5 >= json.length) return null
                            val hex = json.substring(i + 2, i + 6)
                            out.append(hex.toIntOrNull(16)?.toChar() ?: return null)
                            i += 6
                        }
                        else -> {
                            out.append(
                                when (e) {
                                    'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'
                                    'b' -> '\b'; 'f' -> '\u000C'; else -> e
                                }
                            )
                            i += 2
                        }
                    }
                }
                else -> { out.append(c); i++ }
            }
        }
        return null
    }

    /** Index just past the JSON value starting at [from]. */
    private fun skipValue(json: String, from: Int): Int? {
        if (from >= json.length) return null
        return when (json[from]) {
            '"' -> readString(json, from)?.second
            '{', '[' -> {
                var depth = 0
                var i = from
                while (i < json.length) {
                    when (json[i]) {
                        '"' -> i = readString(json, i)?.second ?: return null
                        '{', '[' -> { depth++; i++ }
                        '}', ']' -> { depth--; i++; if (depth == 0) return i }
                        else -> i++
                    }
                }
                null
            }
            else -> {
                var i = from
                while (i < json.length && json[i] !in ",}] \t\n\r") i++
                if (i == from) null else i
            }
        }
    }
}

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
