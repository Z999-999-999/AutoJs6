package org.autojs.feature.api

/**
 * Static script scan used to pre-check features in the packaging UI.
 *
 * Looks for the script API entry points — `ocr.`, `yolov8Api.`, `hidEvent.`,
 * `bleEvent.` (plus bracket access like `ocr["newOcr"]`) — in JS sources,
 * ignoring line/block comments and string/template literals so mentions in
 * comments or log text do not cause false pre-checks.
 *
 * This is a heuristic, deliberately biased toward over-checking:
 * - It can only suggest turning a feature ON (see
 *   [ProjectFeatures.mergedWithSuggestion]); the user can uncheck.
 * - Dynamic access (`eval`, aliased globals, `globalThis["oc" + "r"]`)
 *   cannot be detected and is reported as a warning instead.
 * - `features.isAvailable("ocr")` alone does NOT pre-check OCR: guarding a
 *   call is not the same as needing the feature.
 *
 * Pure JVM logic, no Android dependencies; unit-testable on the host.
 */

/** One piece of evidence: where a feature entry point was seen. */
data class ScanEvidence(
    val feature: Feature,
    val fileName: String,
    /** 1-based line number. */
    val line: Int,
    /** Trimmed source line, truncated for display. */
    val snippet: String,
    /** Matched entry point, e.g. "yolov8Api.". */
    val matched: String,
)

data class FeatureScanResult(
    /** Suggested selection (defaults for sub-options; see [suggested]). */
    val suggested: ProjectFeatures,
    val evidence: List<ScanEvidence> = emptyList(),
    /** Non-fatal notes for the UI, e.g. dynamic access or unknown transport. */
    val warnings: List<String> = emptyList(),
) {
    fun evidenceFor(feature: Feature): List<ScanEvidence> =
        evidence.filter { it.feature == feature }
}

object FeatureScanner {

    private data class EntryPoint(
        val feature: Feature,
        val name: String,
        val pattern: Regex,
    )

    // Word-boundary + member access, so `myocr.` / `ocr2.` do not match and
    // a bare `ocr` variable reference does not pre-check the feature.
    private val entryPoints: List<EntryPoint> = listOf(
        EntryPoint(Feature.OCR, "ocr", Regex("""\bocr\s*(?:\.|\[)""")),
        EntryPoint(Feature.YOLO, "yolov8Api", Regex("""\byolov8Api\s*(?:\.|\[)""")),
        EntryPoint(Feature.HID, "hidEvent", Regex("""\bhidEvent\s*(?:\.|\[)""")),
        EntryPoint(Feature.HID, "bleEvent", Regex("""\bbleEvent\s*(?:\.|\[)""")),
    )

    // Transport literals are read from the ORIGINAL source (strings intact):
    //   hidEvent.init({ "transport": "usb", ... }) / transport: 'network'
    private val transportLiteral = Regex(
        """["']?transport["']?\s*:\s*["'](ble|usb|network)["']"""
    )

    // USB/BLE compatibility aliases also imply a transport.
    private val usbAlias = Regex("""\b\w+ByUsb\s*\(""")
    private val bleAlias = Regex("""\bbleEvent\s*(?:\.|\[)""")

    private val dynamicAccess = Regex("""\b(eval|Function)\s*\(|globalThis\s*\[""")

    /** Scans one script. [fileName] is only used for evidence display. */
    fun scan(source: String, fileName: String = "<script>"): FeatureScanResult =
        scanAll(mapOf(fileName to source))

    /** Scans a whole project: file name -> source text. */
    fun scanAll(sources: Map<String, String>): FeatureScanResult {
        val evidence = mutableListOf<ScanEvidence>()
        val warnings = mutableListOf<String>()
        val transports = linkedSetOf<HidTransportKind>()
        var hidTransportKnown = false

        for ((fileName, source) in sources) {
            val codeOnly = stripCommentsAndStrings(source)
            val originalLines = source.lines()
            val codeLines = codeOnly.lines()

            for ((index, line) in codeLines.withIndex()) {
                for (entry in entryPoints) {
                    val match = entry.pattern.find(line) ?: continue
                    evidence += ScanEvidence(
                        feature = entry.feature,
                        fileName = fileName,
                        line = index + 1,
                        snippet = originalLines.getOrNull(index)
                            ?.trim()?.take(120).orEmpty(),
                        matched = match.value.trim(),
                    )
                }
            }

            if (dynamicAccess.containsMatchIn(codeOnly)) {
                warnings += "$fileName: dynamic code access (eval/Function/" +
                    "globalThis[...]) detected; feature pre-check may miss " +
                    "calls — verify the selection manually."
            }

            // Transport inference only matters if HID ends up suggested.
            for (match in transportLiteral.findAll(source)) {
                HidTransportKind.fromId(match.groupValues[1])?.let {
                    transports += it
                    hidTransportKnown = true
                }
            }
            if (usbAlias.containsMatchIn(codeOnly)) {
                transports += HidTransportKind.USB
                hidTransportKnown = true
            }
            if (bleAlias.containsMatchIn(codeOnly)) {
                transports += HidTransportKind.BLE
                hidTransportKnown = true
            }
        }

        val found = evidence.map { it.feature }.toSet()
        val hidEnabled = Feature.HID in found
        if (hidEnabled && !hidTransportKnown) {
            warnings += "HID is used but no transport literal " +
                "(transport: \"ble\"|\"usb\"|\"network\") was found; " +
                "defaulting to ble+usb+network — confirm the transport before packaging."
        }

        val suggested = ProjectFeatures(
            ocr = OcrFeature(enabled = Feature.OCR in found),
            yolo = YoloFeature(enabled = Feature.YOLO in found),
            hid = HidFeature(
                enabled = hidEnabled,
                transports = if (transports.isEmpty()) {
                    listOf(HidTransportKind.BLE, HidTransportKind.USB, HidTransportKind.NETWORK)
                } else {
                    transports.toList()
                },
            ),
        )
        return FeatureScanResult(
            suggested = suggested,
            evidence = evidence,
            warnings = warnings,
        )
    }

    /**
     * Replaces comment and string/template literal content with spaces,
     * preserving line breaks (and therefore line numbers and columns).
     * Handles `//`, `/* */`, `'...'`, `"..."`, `` `...` `` (template
     * `${...}` expressions are blanked too — entry points inside them are
     * rare and the bias is documented in the class KDoc) and backslash
     * escapes. Regex literals are not parsed; a `/` starting a regex that
     * contains `//` could blank the rest of a line — acceptable for a
     * pre-check heuristic, and the user can always check manually.
     */
    internal fun stripCommentsAndStrings(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        while (i < n) {
            val c = source[i]
            val next = if (i + 1 < n) source[i + 1] else ' '
            when {
                c == '/' && next == '/' -> {
                    while (i < n && source[i] != '\n') {
                        out.append(' ')
                        i++
                    }
                }
                c == '/' && next == '*' -> {
                    out.append("  ")
                    i += 2
                    while (i < n && !(source[i] == '*' && i + 1 < n && source[i + 1] == '/')) {
                        out.append(if (source[i] == '\n') '\n' else ' ')
                        i++
                    }
                    if (i < n) {
                        out.append("  ")
                        i += 2
                    }
                }
                c == '\'' || c == '"' || c == '`' -> {
                    val quote = c
                    out.append(' ')
                    i++
                    while (i < n && source[i] != quote) {
                        if (source[i] == '\\' && i + 1 < n) {
                            out.append("  ")
                            i += 2
                        } else {
                            out.append(if (source[i] == '\n') '\n' else ' ')
                            i++
                        }
                    }
                    if (i < n) {
                        out.append(' ')
                        i++
                    }
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }
}
