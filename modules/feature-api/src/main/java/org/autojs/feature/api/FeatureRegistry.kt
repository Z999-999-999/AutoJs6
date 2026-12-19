package org.autojs.feature.api

/**
 * Built-in feature packs that can be selected for the host app and for
 * packaged single-APK apps. The script API surface (ocr / yolov8Api /
 * hidEvent / bleEvent) always exists; when a feature is not packaged,
 * calls fail with [FeatureNotIncludedException] instead of a missing
 * symbol error.
 */
enum class Feature(val id: String, val displayName: String) {
    OCR("ocr", "OCR"),
    YOLO("yolo", "YOLO"),
    HID("hid", "HID"),
}

class FeatureNotIncludedException(val feature: Feature) :
    IllegalStateException(
        "FEATURE_NOT_INCLUDED: ${feature.displayName} is not included in this build. " +
            "Enable it in the feature selection when developing or packaging the app."
    )

object FeatureRegistry {
    private val available = mutableSetOf<Feature>()

    fun register(feature: Feature) {
        available += feature
    }

    fun isAvailable(feature: Feature): Boolean = feature in available

    fun isAvailable(id: String): Boolean =
        Feature.entries.firstOrNull { it.id == id }?.let { isAvailable(it) } ?: false

    fun require(feature: Feature) {
        if (!isAvailable(feature)) throw FeatureNotIncludedException(feature)
    }
}
