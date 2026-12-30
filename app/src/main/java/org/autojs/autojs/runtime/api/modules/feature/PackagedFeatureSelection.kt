package org.autojs.autojs.runtime.api.modules.feature

import android.content.Context
import org.autojs.feature.api.FeatureGate
import org.autojs.feature.api.ProjectFeatures
import org.autojs.feature.api.ProjectFeaturesParser

/**
 * The OCR/YOLO/HID selection recorded in the packaged app's
 * assets/project/project.json (`features`, written by the builder —
 * the same file [HidConnectionSettingsStore.loadPreset] reads the HID
 * preset from), or null when there is no recorded selection: the
 * host app in development (no packaged project.json, everything the
 * build includes stays available) or a legacy packaged app built by
 * an older builder from an exact-match template (BuildConfig alone
 * decides, as before). See [FeatureGate] and
 * docs/ocr-yolo-hid/PACKAGING.md section 9.
 *
 * Cached per process: the packaged selection cannot change while the
 * app runs.
 */
object PackagedFeatureSelection {

    private const val PROJECT_JSON_ASSET = "project/project.json"

    @Volatile
    private var cached: ProjectFeatures? = null

    @Volatile
    private var loaded = false

    fun load(context: Context): ProjectFeatures? {
        if (loaded) return cached
        synchronized(this) {
            if (loaded) return cached
            cached = runCatching {
                val json = context.assets.open(PROJECT_JSON_ASSET)
                    .bufferedReader().use { it.readText() }
                FeatureGate.packagedSelection(ProjectFeaturesParser.parseProjectJson(json))
            }.getOrNull()
            loaded = true
            return cached
        }
    }
}
