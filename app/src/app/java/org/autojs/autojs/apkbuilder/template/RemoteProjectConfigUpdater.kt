package org.autojs.autojs.apkbuilder.template

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import org.autojs.autojs.project.BuildInfo
import org.autojs.autojs.project.ProjectConfig
import java.io.IOException

object RemoteProjectConfigUpdater {

    /**
     * Merges only build metadata returned by the official builder. The original ProjectConfig
     * object retains its fuzzy-schema key map, so AutoJs4/AutoX aliases are preserved on write.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun mergeBuildInfoJson(
        originalProjectConfig: ProjectConfig,
        updatedProjectConfigJson: String,
    ): String {
        val updatedConfig = ProjectConfig.fromJson(updatedProjectConfigJson)
            ?: throw IOException("APK Builder plugin returned an invalid project config.")
        val merged = mergeBuildInfo(originalProjectConfig, updatedConfig.buildInfo)
        return preserveFeatureSelection(merged, updatedProjectConfigJson)
    }

    /**
     * The OCR/YOLO/HID tick selection lives in the `features` object of
     * project.json, which [ProjectConfig] does not model (the key is a
     * legacy alias of the `useFeatures` list), so serialising the
     * original config drops it and the next packaging run starts from
     * "none ticked" again. The builder's updated config carries the
     * selection that was actually packaged; carry that object back
     * into the source project.json verbatim. A non-object `features`
     * (legacy list spelling) is left alone.
     */
    internal fun preserveFeatureSelection(mergedJson: String, updatedProjectConfigJson: String): String {
        val features = runCatching {
            JsonParser.parseString(updatedProjectConfigJson).asJsonObject.get("features")
        }.getOrNull()
        if (features == null || !features.isJsonObject) return mergedJson
        val merged = runCatching { JsonParser.parseString(mergedJson).asJsonObject }.getOrNull()
            ?: return mergedJson
        merged.add("features", features.deepCopy())
        return GsonBuilder().setPrettyPrinting().create().toJson(merged)
    }

    internal fun mergeBuildInfo(
        originalProjectConfig: ProjectConfig,
        updatedBuildInfo: BuildInfo,
    ): String {
        originalProjectConfig.buildInfo.apply {
            buildId = updatedBuildInfo.buildId
            buildNumber = updatedBuildInfo.buildNumber
            buildTime = updatedBuildInfo.buildTime
        }
        return originalProjectConfig.toJson(false)
    }
}
