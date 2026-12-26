package org.autojs.autojs.apkbuilder.template

import android.content.Context
import android.util.Log
import org.autojs.autojs.project.ProjectConfig
import org.autojs.autojs.ui.project.FeaturePackagingPrecheck
import org.autojs.autojs6.BuildConfig
import org.autojs.feature.api.Feature
import org.autojs.plugin.apkbuilder.template.ApkBuildProgress
import org.autojs.plugin.apkbuilder.template.ApkBuildResult
import org.autojs.plugin.apkbuilder.template.impl.ApkBuilderTemplateAssets
import org.autojs.plugin.apkbuilder.template.impl.RemoteApkBuildUnsupportedException
import org.autojs.plugin.apkbuilder.template.impl.RemoteApkBuildWorkspace
import org.autojs.plugin.apkbuilder.template.impl.RemoteApkLightweightBuilder
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure feature-template coverage logic (docs/ocr-yolo-hid/PACKAGING.md
 * sections 8-9): a built-in template may package a project only when it
 * contains every ticked (or script-scanned) feature. A superset template
 * (the default full ocr-yolo-hid) is usable for any tick combination
 * because the builder prunes it down to the selection at packaging time
 * (unticked native libraries, model assets and HID permissions /
 * components are removed, and the packaged app gates unticked calls
 * with FEATURE_NOT_INCLUDED); the pruning is reported, never silent.
 *
 * zh-CN: 纯逻辑: 内置模板必须包含全部勾选 (或脚本扫描建议) 的功能才能
 * 打包; 全功能模板是任意勾选的超集, 打包时按勾选裁剪 (删未勾选的
 * native 库、模型 assets 与 HID 权限/组件, 运行时未勾选调用抛
 * FEATURE_NOT_INCLUDED), 裁剪必须明示, 不能静默.
 */
internal object BuiltInTemplatePolicy {

    fun featuresOf(templateId: String): Set<Feature> {
        if (templateId.isBlank() || templateId == "none") return emptySet()
        return templateId.split("-").mapNotNull { part ->
            Feature.entries.firstOrNull { it.id == part.trim().lowercase() }
        }.toSet()
    }

    fun templateIdOf(features: Set<Feature>): String =
        Feature.entries.filter { it in features }.joinToString("-") { it.id }.ifEmpty { "none" }

    /** Ticked/scanned features the template does not contain, in OCR/YOLO/HID order. */
    fun missingFeatures(templateId: String, requested: Set<Feature>): List<Feature> {
        val included = featuresOf(templateId)
        return Feature.entries.filter { it in requested && it !in included }
    }

    fun covers(templateId: String, requested: Set<Feature>): Boolean =
        missingFeatures(templateId, requested).isEmpty()

    /**
     * Non-null when a superset template was pruned down to the request:
     * the success dialog states the output template id instead of
     * warning about a superset package. An exact match (including the
     * full ocr-yolo-hid tick) needs no notice.
     */
    fun pruningNotice(templateId: String, requested: Set<Feature>): String? {
        val included = featuresOf(templateId)
        if (included == requested || !covers(templateId, requested)) return null
        return "Packaged with the built-in $templateId template, pruned to the " +
            "ticked ${templateIdOf(requested)} selection (output template id: " +
            "${templateIdOf(requested)}): unticked " +
            "${templateIdOf(included - requested)} native libraries, model assets " +
            "and permissions were removed, and calling an unticked feature in " +
            "the packaged app fails with FEATURE_NOT_INCLUDED."
    }

    fun missingError(templateId: String, requested: Set<Feature>): String {
        val missing = missingFeatures(templateId, requested)
        return "The built-in APK builder template ($templateId) does not contain " +
            missing.joinToString(", ") { it.displayName } +
            ", which this project ticks or calls (requested template " +
            "${templateIdOf(requested)}). Packaging stopped instead of shipping an app " +
            "without the feature. Rebuild the host with the full template " +
            "(default host build) or install the APK Builder template plugin."
    }
}

/**
 * In-process APK packaging with the inrt Runtime Kit embedded in the host
 * APK under assets/runtime-kit/ (docs/ocr-yolo-hid/PACKAGING.md section 8).
 * The builder implementation is the APK Builder template plugin's own
 * ([RemoteApkLightweightBuilder] and friends, compiled into the app flavor
 * from the plugin sources), fed with the same prepared request the remote
 * client sends over AIDL, so the build page works with no external plugin
 * installed. The external plugin remains the fallback when the host was
 * built with -Pautojs.apkBuilder.includeBuiltInTemplate=false.
 *
 * zh-CN: 本体内置 Runtime Kit (assets/runtime-kit/) 的同进程打包: builder
 * 实现就是模板插件那套 (由 app 风味直接编译插件源码), 输入与远程客户端
 * 经 AIDL 发送的请求相同, 因此打包页不依赖外置插件. 宿主以
 * includeBuiltInTemplate=false 构建时才回退到外置插件.
 */
internal object BuiltInApkBuilder {

    private const val TAG = "BuiltInApkBuilder"

    data class Info(
        val featureTemplateId: String,
        val templateSizeBytes: Long,
        val runtimeKitId: String?,
        /** True when the kit also carries template-obfuscated.apk (antifingerprint switch). */
        val obfuscatedTemplateAvailable: Boolean = false,
    )

    /**
     * The embedded template, or null when this host carries none (opted-out
     * slim build) or the assets are incomplete. Reads runtime-kit.json and
     * probes the template/keystore assets; does not hash the template.
     */
    fun resolve(context: Context): Info? {
        if (!BuildConfig.APK_BUILDER_BUILT_IN_TEMPLATE_INCLUDED) return null
        val appContext = context.applicationContext
        return runCatching {
            val kit = JSONObject(
                appContext.assets.open(ApkBuilderTemplateAssets.RUNTIME_KIT_JSON_ASSET)
                    .use { it.readBytes().toString(Charsets.UTF_8) },
            )
            val template = kit.optJSONObject("template")
            val featureTemplateId = template?.optString("featureTemplateId")
                ?.takeIf { it.isNotBlank() }
                ?: BuildConfig.BUILT_IN_TEMPLATE_FEATURE_ID.takeIf { it.isNotBlank() }
                ?: return null
            // Probe both payloads the builder opens; a missing one means the
            // asset set is incomplete and the plugin fallback should be used.
            appContext.assets.open(ApkBuilderTemplateAssets.TEMPLATE_APK_ASSET).use { }
            appContext.assets.open(ApkBuilderTemplateAssets.DEFAULT_KEY_STORE_ASSET).use { }
            val obfuscatedTemplateAvailable = runCatching {
                appContext.assets.open(ApkBuilderTemplateAssets.TEMPLATE_OBFUSCATED_APK_ASSET).use { }
            }.isSuccess
            Info(
                featureTemplateId = featureTemplateId,
                templateSizeBytes = template?.optLong("sizeBytes", 0L) ?: 0L,
                runtimeKitId = kit.optString("runtimeKitId").takeIf { it.isNotBlank() },
                obfuscatedTemplateAvailable = obfuscatedTemplateAvailable,
            )
        }.onFailure {
            Log.w(TAG, "built-in APK builder template is unavailable", it)
        }.getOrNull()
    }

    fun isAvailable(context: Context): Boolean = resolve(context) != null

    @Throws(Exception::class)
    fun buildBlocking(
        context: Context,
        projectConfig: ProjectConfig,
        outApk: File,
        cancelSignal: AtomicBoolean?,
        progressListener: RemoteApkBuildClient.ProgressListener?,
        info: Info,
    ): RemoteApkBuildClient.BuildOutcome {
        val appContext = context.applicationContext

        // Feature coverage first: never silently ship a packaged app that
        // lacks a ticked feature (PACKAGING.md section 8). Script-called
        // but unticked features are warned about by the build-page
        // precheck dialog; the configured selection is what gets pruned
        // to, so it is what coverage is checked against.
        val requested = projectConfig.sourcePath
            ?.takeIf { it.isNotBlank() }
            ?.let { FeaturePackagingPrecheck.check(File(it)).configured.enabledFeatures() }
            ?: emptySet()
        if (!BuiltInTemplatePolicy.covers(info.featureTemplateId, requested)) {
            return RemoteApkBuildClient.BuildOutcome(
                status = ApkBuildResult.STATUS_UNSUPPORTED,
                errors = listOf(BuiltInTemplatePolicy.missingError(info.featureTemplateId, requested)),
            )
        }
        // Antifingerprint switch on but this host's kit has no obfuscated
        // template: fail loudly instead of silently packaging plain.
        if (projectConfig.isObfuscatedTemplateEnabled && !info.obfuscatedTemplateAvailable) {
            return RemoteApkBuildClient.BuildOutcome(
                status = ApkBuildResult.STATUS_UNSUPPORTED,
                errors = listOf(
                    "The antifingerprint (obfuscated template) switch is on, but this " +
                        "AutoJs6 build does not embed template-obfuscated.apk. Update " +
                        "AutoJs6 or turn the switch off; packaging stopped instead of " +
                        "silently using the plain template.",
                ),
            )
        }
        val pruningNotice = BuiltInTemplatePolicy.pruningNotice(info.featureTemplateId, requested)

        progressListener?.onProgress(
            ApkBuildProgress(
                step = ApkBuildProgress.STEP_PREPARE,
                title = context.getString(org.autojs.autojs6.R.string.text_preparing_workspace),
                detail = projectConfig.sourcePath,
            ),
        )
        val prepared = RemoteApkBuildRequestPreparer.prepare(
            context = appContext,
            projectConfig = projectConfig,
            outputFileName = outApk.name,
            cancelSignal = cancelSignal,
            progressListener = progressListener?.let { listener ->
                { progress: ApkBuildProgress -> listener.onProgress(progress) }
            },
        )
        try {
            val cancel = cancelSignal ?: AtomicBoolean(false)
            // The workspace (and the built APK inside it) is deleted on
            // close, so the staged publish below runs inside the use block.
            val output = RemoteApkBuildWorkspace.prepare(appContext, prepared.request, cancel).use { workspace ->
                val built = RemoteApkLightweightBuilder(
                    context = appContext,
                    request = prepared.request,
                    workspace = workspace,
                    cancelSignal = cancel,
                    progress = { progress -> progressListener?.onProgress(progress) },
                ).build()
                // Same staged publish + identity/signature validation as the
                // remote path: the caller's output is untouched on failure.
                progressListener?.onProgress(
                    ApkBuildProgress(
                        step = ApkBuildProgress.STEP_SIGN,
                        title = context.getString(org.autojs.autojs6.R.string.text_writing_signed_apk),
                        detail = outApk.path,
                    ),
                )
                FileInputStream(built.apkFile).use { input ->
                    RemoteBuildOutputTransport.copyToFile(
                        input = input,
                        outputFile = outApk,
                        declaredSizeBytes = built.apkFile.length(),
                        expectedSha256 = built.sha256,
                        isCancelled = { cancel.get() },
                        validateTemporaryFile = { temporaryFile ->
                            RemoteBuildApkValidator.validate(
                                context,
                                temporaryFile,
                                RemoteBuildExpectedApkIdentity(
                                    packageName = projectConfig.packageName,
                                    versionName = projectConfig.versionName,
                                    versionCode = projectConfig.versionCode.toLong(),
                                    signerCertificateSha256 = prepared.expectedSignerCertificateSha256,
                                ),
                            )
                        },
                    )
                }
                built
            }
            progressListener?.onProgress(
                ApkBuildProgress(
                    step = ApkBuildProgress.STEP_SIGN,
                    title = context.getString(org.autojs.autojs6.R.string.text_sign_completed),
                    detail = outApk.path,
                ),
            )
            val warnings = (prepared.warnings + output.warnings)
                .filter { it.isNotBlank() }
                .distinct()
            return RemoteApkBuildClient.BuildOutcome(
                status = ApkBuildResult.STATUS_OK,
                warnings = warnings,
                updatedProjectConfigJson = output.updatedProjectConfigJson,
                notices = prepared.notices + listOfNotNull(pruningNotice),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: RemoteApkBuildUnsupportedException) {
            return RemoteApkBuildClient.BuildOutcome(
                status = ApkBuildResult.STATUS_UNSUPPORTED,
                warnings = prepared.warnings,
                errors = listOfNotNull(error.message),
                notices = prepared.notices,
            )
        } finally {
            prepared.cleanup()
        }
    }
}
