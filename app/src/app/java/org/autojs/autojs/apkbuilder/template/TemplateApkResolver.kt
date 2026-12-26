package org.autojs.autojs.apkbuilder.template

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.autojs.plugin.apkbuilder.template.ApkBuilderTemplatePluginIds
import org.autojs.plugin.apkbuilder.template.ApkBuilderTemplateProtocol

object TemplateApkResolver {

    private const val TAG = "TemplateApkResolver"

    data class Source(
        val pluginPackageName: String,
        val warnings: List<String>,
        /** True when packaging runs in-process with the embedded Runtime Kit. */
        val builtIn: Boolean = false,
        /** Feature template of the built-in kit (e.g. "ocr-yolo-hid"), when builtIn. */
        val featureTemplateId: String? = null,
    )

    data class Decision(
        val source: Source?,
        val requiresUserConfirmation: Boolean,
        val warnings: List<String>,
        val errors: List<String> = emptyList(),
    ) {
        val canBuild: Boolean get() = source != null && errors.isEmpty()
    }

    @JvmStatic
    fun resolveBlocking(context: Context): Decision = runBlocking(Dispatchers.IO) {
        runCatching { resolve(context) }
            .onFailure { Log.w(TAG, "resolve failed", it) }
            .getOrElse { error ->
                unavailableDecision(
                    warnings = listOfNotNull(error.message),
                    errors = listOfNotNull(error.message),
                )
            }
    }

    suspend fun resolve(context: Context): Decision {
        val appContext = context.applicationContext
        // Built-in template first (docs/ocr-yolo-hid/PACKAGING.md section 8):
        // the host embeds the full ocr-yolo-hid Runtime Kit and packages
        // in-process, so no external APK Builder plugin is required. The
        // plugin below is only the fallback for slim hosts built with
        // -Pautojs.apkBuilder.includeBuiltInTemplate=false.
        BuiltInApkBuilder.resolve(appContext)?.let { info ->
            return Decision(
                source = Source(
                    pluginPackageName = appContext.packageName,
                    warnings = listOf(
                        "Using the built-in ${info.featureTemplateId} APK builder template " +
                            "embedded in AutoJs6; no external plugin is needed.",
                    ),
                    builtIn = true,
                    featureTemplateId = info.featureTemplateId,
                ),
                requiresUserConfirmation = false,
                warnings = emptyList(),
                errors = emptyList(),
            )
        }
        val resolveResult = runCatching {
            ApkBuilderTemplatePluginHost.resolveRemoteBuilder(
                appContext,
                ApkBuilderTemplateProtocol.REMOTE_BUILD_VERSION,
                ApkBuilderTemplatePluginIds.PACKAGE_NAME,
            )
        }.onFailure {
            Log.w(TAG, "remote APK Builder plugin resolution failed", it)
        }
        val resolved = resolveResult.getOrNull() ?: return unavailableDecision(
            warnings = pluginUnavailableWarnings(appContext, resolveResult.exceptionOrNull()),
            errors = listOfNotNull(resolveResult.exceptionOrNull()?.message),
        )

        val warnings = resolved.hostCompatibilityWarnings
            .filter { it.isNotBlank() }
            .distinct()

        return Decision(
            source = Source(
                pluginPackageName = resolved.target.serviceInfo.packageName,
                warnings = warnings,
            ),
            requiresUserConfirmation = warnings.isNotEmpty(),
            warnings = warnings,
            errors = emptyList(),
        )
    }

    private fun unavailableDecision(
        warnings: List<String> = emptyList(),
        errors: List<String> = emptyList(),
    ): Decision {
        val cleanWarnings = warnings.filter { it.isNotBlank() }.distinct()
        val cleanErrors = errors.filter { it.isNotBlank() }.distinct()
        val message = "APK builder is unavailable: this host carries no built-in template and no enabled, official, compatible APK Builder plugin was found."
        return Decision(
            source = null,
            requiresUserConfirmation = false,
            warnings = (cleanWarnings + message).distinct(),
            errors = (cleanErrors + message).distinct(),
        )
    }

    private suspend fun pluginUnavailableWarnings(context: Context, error: Throwable?): List<String> {
        val hostWarnings = runCatching {
            ApkBuilderTemplatePluginHost.unavailableWarnings(context)
        }.onFailure {
            Log.w(TAG, "template plugin availability diagnostics failed", it)
        }.getOrDefault(emptyList())
        return (hostWarnings + listOfNotNull(error?.message))
            .filter { it.isNotBlank() }
            .distinct()
    }

}
