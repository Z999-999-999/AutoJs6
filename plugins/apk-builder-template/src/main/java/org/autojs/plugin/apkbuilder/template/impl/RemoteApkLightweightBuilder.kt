package org.autojs.plugin.apkbuilder.template.impl

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.Log
import com.reandroid.arsc.chunk.TableBlock
import com.mcal.apksigner.ApkSigner
import org.autojs.plugin.apkbuilder.template.ApkBuildProgress
import org.autojs.plugin.apkbuilder.template.ApkBuildRequest
import org.autojs.plugin.apkbuilder.template.ApkBuildRequestExtraKeys
import zhao.arsceditor.ResDecoder.ARSCDecoder
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import org.json.JSONObject

class RemoteApkLightweightBuilder(
    context: Context,
    private val request: ApkBuildRequest,
    private val workspace: RemoteApkBuildWorkspace,
    private val cancelSignal: AtomicBoolean,
    private val progress: (ApkBuildProgress) -> Unit,
) {

    private val appContext = context.applicationContext

    data class Output(
        val apkFile: File,
        val outputFileName: String,
        val sha256: String,
        val updatedProjectConfigJson: String,
        val warnings: ArrayList<String>,
        val extras: Bundle,
    )

    fun build(): Output {
        val projectConfig = parseProjectConfig()
        val obfuscatedTemplate = parseObfuscatedTemplate(projectConfig)
        val featureSelection = parseFeatureSelection()
        val pruningPlan = featureSelection?.let { selection ->
            FeatureTemplatePruning.plan(
                enabled = selection.enabled,
                hidBleTransport = selection.hidBleTransport,
                projectDeclaredPermissions = projectConfig.permissions.orEmpty(),
            )
        }
        val buildDir = File(workspace.root, "apk-workspace")
        val outputApk = File(workspace.root, sanitizeOutputFileName(request.outputFileName))

        ensureActive()
        progress(ApkBuildProgress(ApkBuildProgress.STEP_PREPARE, "Extracting template APK", buildDir.path))
        unzipTemplate(buildDir, obfuscatedTemplate)

        ensureActive()
        progress(ApkBuildProgress(ApkBuildProgress.STEP_BUILD, "Copying remote build inputs", null))
        copyRemoteBuildInputs(buildDir, projectConfig)

        ensureActive()
        progress(ApkBuildProgress(ApkBuildProgress.STEP_BUILD, "Configuring AndroidManifest.xml", projectConfig.packageName))
        configureManifest(buildDir, projectConfig, pruningPlan)

        ensureActive()
        progress(ApkBuildProgress(ApkBuildProgress.STEP_BUILD, "Pruning native libraries", null))
        pruneNativeLibrariesByAbiPolicy(buildDir, projectConfig.abis)

        ensureActive()
        progress(ApkBuildProgress(ApkBuildProgress.STEP_BUILD, "Pruning unticked features", pruningPlan?.templateId))
        pruneUntickedFeatures(buildDir, pruningPlan)

        ensureActive()
        progress(ApkBuildProgress(ApkBuildProgress.STEP_BUILD, "Copying project files", workspace.sourcePath.path))
        val updatedProjectConfigJson = updateProjectBuildInfo(projectConfig, featureSelection)
        copyProjectAssets(buildDir, projectConfig, updatedProjectConfigJson)

        ensureActive()
        progress(ApkBuildProgress(ApkBuildProgress.STEP_BUILD, "Replacing app icon", null))
        replaceAppIconIfProvided(buildDir)

        ensureActive()
        progress(ApkBuildProgress(ApkBuildProgress.STEP_BUILD, "Rewriting resources.arsc", projectConfig.packageName))
        rewriteResourcesArsc(buildDir, projectConfig.packageName)

        repackageAndSign(buildDir, outputApk, projectConfig)

        ensureActive()
        val outputSha256 = sha256(outputApk)
        return Output(
            apkFile = outputApk,
            outputFileName = outputApk.name,
            sha256 = outputSha256,
            updatedProjectConfigJson = updatedProjectConfigJson,
            warnings = arrayListOf(
                "Remote APK build currently uses a lightweight plugin-side builder.",
            ).apply {
                if (obfuscatedTemplate) {
                    add(
                        "Packaged with the R8-obfuscated template (antifingerprint): " +
                            "class names are obfuscated; scripts referencing AutoJs6 " +
                            "classes by name (importClass) will not resolve.",
                    )
                }
                pruningPlan?.takeIf { it.prunesAnything }?.let { plan ->
                    add(
                        "Template pruned to the ticked feature selection " +
                            "(output template id: ${plan.templateId}); unticked native " +
                            "libraries, model assets and HID permissions/components were removed.",
                    )
                }
            },
            extras = Bundle().apply {
                putString("builder", "lightweight")
                putString("workspace", workspace.root.path)
                putString("projectSource", workspace.sourcePath.path)
                pruningPlan?.let { putString("featureTemplateId", it.templateId) }
            },
        )
    }

    private fun parseProjectConfig(): RemoteProjectConfig {
        val json = JSONObject(request.projectConfigJson ?: throw IOException("Project config JSON is missing."))
        if (workspace.sourceKind == ApkBuildRequestExtraKeys.SOURCE_KIND_FILE) {
            json.put(KEY_MAIN, DEFAULT_MAIN_SCRIPT)
        }

        val name = json.optString(KEY_NAME).takeIf { it.isNotBlank() } ?: throw IOException("Project name is missing.")
        val packageName = json.optString(KEY_PACKAGE_NAME).takeIf { it.isNotBlank() }
            ?: throw IOException("Project packageName is missing.")
        val versionName = json.optString(KEY_VERSION_NAME).takeIf { it.isNotBlank() }
            ?: throw IOException("Project versionName is missing.")
        val versionCode = json.optInt(KEY_VERSION_CODE, -1).takeIf { it > 0 }
            ?: throw IOException("Project versionCode is missing.")
        val mainScript = json.optString(KEY_MAIN).takeIf { it.isNotBlank() } ?: DEFAULT_MAIN_SCRIPT
        val abis = parseStringArray(json, KEY_ABIS)
        val libs = parseStringArray(json, KEY_LIBS).orEmpty()
        val permissions = parseStringArray(json, KEY_PERMISSIONS)
        val signatureScheme = json.optString(KEY_SIGNATURE_SCHEME).takeIf { it.isNotBlank() } ?: DEFAULT_SIGNATURE_SCHEME
        val launchConfig = json.optJSONObject(KEY_LAUNCH_CONFIG)
        val splashVisible = launchConfig?.optBoolean(KEY_SPLASH_VISIBLE, true) ?: true

        if (!PACKAGE_NAME_PATTERN.matches(packageName)) {
            throw IOException("Invalid project packageName: $packageName")
        }

        return RemoteProjectConfig(
            json = json,
            name = name,
            packageName = packageName,
            versionName = versionName,
            versionCode = versionCode,
            mainScript = mainScript,
            abis = abis,
            libs = libs,
            permissions = permissions,
            signatureScheme = signatureScheme,
            splashVisible = splashVisible,
        )
    }

    private fun parseStringArray(json: JSONObject, key: String): List<String>? {
        if (!json.has(key) || json.isNull(key)) {
            return null
        }
        val array = json.optJSONArray(key) ?: return null
        return buildList {
            for (index in 0 until array.length()) {
                array.optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }

    /**
     * The antifingerprint switch (project.json
     * `antifingerprint.obfuscatedTemplate`, default off): package from
     * the R8-obfuscated twin template instead of the plain one. Read
     * from the request project config, which the host serializes from
     * the modeled ProjectConfig field; older hosts never send it and
     * keep packaging the plain template exactly as before.
     */
    private fun parseObfuscatedTemplate(projectConfig: RemoteProjectConfig): Boolean =
        projectConfig.json.optJSONObject(KEY_ANTIFINGERPRINT)
            ?.optBoolean(KEY_OBFUSCATED_TEMPLATE, false)
            ?: false

    private fun unzipTemplate(targetDir: File, obfuscatedTemplate: Boolean) {
        if (targetDir.exists()) {
            targetDir.deleteRecursively()
        }
        if (!targetDir.mkdirs()) {
            throw IOException("Failed to create APK build directory: ${targetDir.path}")
        }
        val templateAsset = if (obfuscatedTemplate) {
            ApkBuilderTemplateAssets.TEMPLATE_OBFUSCATED_APK_ASSET
        } else {
            TEMPLATE_APK_ASSET
        }
        val templateStream = try {
            appContext.assets.open(templateAsset)
        } catch (error: IOException) {
            // Never silently fall back to the plain template: the user
            // explicitly asked for reduced fingerprinting.
            throw IOException(
                if (obfuscatedTemplate) {
                    "The obfuscated template is not available in this Runtime Kit " +
                        "($templateAsset missing). Update AutoJs6 / the APK Builder " +
                        "template plugin, or turn off the antifingerprint switch."
                } else {
                    "Template APK asset is missing: $templateAsset"
                },
                error,
            )
        }
        ZipInputStream(templateStream.buffered(BUFFER_SIZE)).use { zip ->
            val canonicalRoot = targetDir.canonicalFile
            while (true) {
                val entry = zip.nextEntry ?: break
                extractZipEntry(zip, entry, canonicalRoot)
                zip.closeEntry()
            }
        }
    }

    private fun copyRemoteBuildInputs(buildDir: File, projectConfig: RemoteProjectConfig) {
        val requiredLibs = resolveRequiredHostNativeLibraries(projectConfig)
        val abis = projectConfig.abis.orEmpty().distinct()
        val archiveFile = workspace.nativeLibrariesArchiveFile

        if (archiveFile != null) {
            unzipBuildInputsArchive(archiveFile, buildDir)
        }

        if (requiredLibs.isEmpty() || abis.isEmpty()) {
            return
        }

        if (archiveFile == null) {
            throw RemoteApkBuildUnsupportedException(
                "Remote APK build requires native libraries, but the host did not provide a build input archive."
            )
        }

        val missing = buildList {
            abis.forEach { abi ->
                requiredLibs.forEach { soName ->
                    if (!File(buildDir, "lib/$abi/$soName").isFile) {
                        add("$abi/$soName")
                    }
                }
            }
        }
        if (missing.isNotEmpty()) {
            throw RemoteApkBuildUnsupportedException(
                "Remote APK build cannot find required host native libraries: ${missing.joinToString(", ")}"
            )
        }
    }

    private fun resolveRequiredHostNativeLibraries(projectConfig: RemoteProjectConfig): List<String> {
        val selectedLibs = projectConfig.libs.toSet()
        return (DEFAULT_NATIVE_LIBRARIES + selectedLibs.flatMap { BUILTIN_NATIVE_LIBRARIES_BY_LABEL[it].orEmpty() })
            .distinct()
    }

    private fun unzipBuildInputsArchive(zipFile: File, buildDir: File) {
        RemoteZipExtractor.extract(
            archiveFile = zipFile,
            targetDir = buildDir,
            budget = RemoteBuildBudgets.NATIVE_LIBRARIES_ARCHIVE_ZIP,
            isCancelled = cancelSignal::get,
            cleanupTargetOnFailure = false,
            entryValidator = ::validateBuildInputEntry,
        )
    }

    private fun validateBuildInputEntry(name: String, isDirectory: Boolean) {
        val segments = name.split('/')
        when (segments.firstOrNull()) {
            "lib" -> {
                if (isDirectory) {
                    return
                }
                if (segments.size != 3 || !segments[2].endsWith(".so")) {
                    throw IOException("Unexpected native library archive entry: $name")
                }
            }
            "assets" -> Unit
            else -> throw IOException("Unexpected remote build input archive entry: $name")
        }
    }

    private fun extractZipEntry(zip: ZipInputStream, entry: ZipEntry, root: File) {
        ensureActive()
        val name = entry.name.replace('\\', '/')
        if (name.isBlank() || name.startsWith('/') || name.split('/').any { it == ".." }) {
            throw IOException("Unsafe template APK entry: ${entry.name}")
        }
        val out = File(root, name).canonicalFile
        if (!out.path.startsWith(root.path + File.separator) && out.path != root.path) {
            throw IOException("Template APK entry escapes build directory: ${entry.name}")
        }
        if (entry.isDirectory) {
            if (!out.exists() && !out.mkdirs()) {
                throw IOException("Failed to create APK directory: ${out.path}")
            }
            return
        }
        out.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("Failed to create APK parent directory: ${parent.path}")
            }
        }
        FileOutputStream(out, false).use { output ->
            zip.copyTo(output, BUFFER_SIZE)
            output.flush()
        }
    }

    private fun configureManifest(
        buildDir: File,
        projectConfig: RemoteProjectConfig,
        pruningPlan: FeatureTemplatePruning.Plan?,
    ) {
        val manifestFile = File(buildDir, "AndroidManifest.xml")
        val editor = RemoteApkManifestEditor(FileInputStream(manifestFile))
            .setAppName(projectConfig.name)
            .setPackageName(projectConfig.packageName)
            .setVersionName(projectConfig.versionName)
            .setVersionCode(projectConfig.versionCode)
            .setPermissions(projectConfig.permissions)
            .removeManifestEntries(
                pruningPlan?.removePermissions,
                pruningPlan?.removeUsesFeatures,
                pruningPlan?.removeComponents,
            )

        if (!projectConfig.splashVisible) {
            resolveSplashThemeReplacement(buildDir)?.let { (splashThemeId, noSplashThemeId) ->
                editor.setSplashThemeReplacement(splashThemeId, noSplashThemeId)
            }
        }
        if (projectConfig.libs.contains(LIB_EMBEDDED_NODE_JS)) {
            editor
                .addEmbeddedNodeScriptServiceIfMissing()
                .addEmbeddedNodeForegroundServicePermissionsIfMissing()
        }

        editor.commit().writeTo(FileOutputStream(manifestFile, false))
    }

    private fun resolveSplashThemeReplacement(buildDir: File): Pair<Int, Int>? {
        return runCatching {
            val tableBlock = TableBlock.load(File(buildDir, "resources.arsc"))
            val packageBlock = tableBlock.getOrCreatePackage(0x7f, ApkBuilderTemplateAssets.TEMPLATE_PACKAGE_NAME).also {
                tableBlock.currentPackage = it
            }
            val splashThemeId = packageBlock.getEntry("", "style", "AppTheme.Splash")?.resourceId ?: 0
            val noSplashThemeId = packageBlock.getEntry("", "style", "AppTheme.SevereTransparent")?.resourceId ?: 0
            if (splashThemeId != 0 && noSplashThemeId != 0) {
                splashThemeId to noSplashThemeId
            } else {
                null
            }
        }.onFailure {
            Log.w(TAG, "Failed to resolve remote splash theme replacement.", it)
        }.getOrNull()
    }

    private fun updateProjectBuildInfo(
        projectConfig: RemoteProjectConfig,
        featureSelection: FeatureSelection?,
    ): String {
        val build = projectConfig.json.optJSONObject(KEY_BUILD) ?: JSONObject().also {
            projectConfig.json.put(KEY_BUILD, it)
        }
        val nextNumber = RemoteBuildInfoPolicy.nextBuildNumber(
            sourceKind = workspace.sourceKind,
            currentBuildNumber = build.optLong(KEY_BUILD_NUMBER, 0L),
            versionCode = projectConfig.versionCode,
        )
        val buildTime = System.currentTimeMillis()
        build.put(KEY_BUILD_ID, generateBuildId(nextNumber, buildTime))
        build.put(KEY_BUILD_NUMBER, nextNumber)
        build.put(KEY_BUILD_TIME, buildTime)
        projectConfig.json.put(KEY_MAIN, projectConfig.mainScript)
        // The packaged app gates OCR/YOLO/HID on this selection (assets/
        // project/project.json, intersected with the template BuildConfig),
        // and the HID preset is read from it too. The request config
        // serialization does not carry the features object, so write the
        // exact selection that was pruned to; without a selection extra
        // (older host) the packaged config stays as it was.
        featureSelection?.let { projectConfig.json.put(KEY_FEATURES, it.json) }
        // The antifingerprint switch is a packaging-time choice, not a
        // runtime one: strip it from the packaged project.json so the
        // output does not advertise that it was obfuscated on purpose.
        // The source project keeps it (the host merges only build info
        // back into the original config).
        projectConfig.json.remove(KEY_ANTIFINGERPRINT)
        return projectConfig.json.toString(2)
    }

    private fun copyProjectAssets(
        buildDir: File,
        projectConfig: RemoteProjectConfig,
        projectConfigJson: String,
    ) {
        val projectAssetsDir = File(buildDir, "assets/project")
        if (projectAssetsDir.exists()) {
            projectAssetsDir.deleteRecursively()
        }
        if (!projectAssetsDir.mkdirs()) {
            throw IOException("Failed to create project assets directory: ${projectAssetsDir.path}")
        }
        val scriptEncryptor = createScriptEncryptor(projectConfig)

        when (workspace.sourceKind) {
            ApkBuildRequestExtraKeys.SOURCE_KIND_DIRECTORY -> copyDirectoryContents(workspace.sourcePath, projectAssetsDir, scriptEncryptor)
            ApkBuildRequestExtraKeys.SOURCE_KIND_FILE -> copyProjectFile(
                workspace.sourcePath,
                File(projectAssetsDir, DEFAULT_MAIN_SCRIPT),
                scriptEncryptor,
            )
            else -> throw IOException("Unsupported project source kind: ${workspace.sourceKind}")
        }

        File(projectAssetsDir, CONFIG_FILE_NAME).writeText(projectConfigJson, Charsets.UTF_8)
    }

    private fun createScriptEncryptor(projectConfig: RemoteProjectConfig): RemoteScriptEncryptor {
        val buildId = projectConfig.json
            .optJSONObject(KEY_BUILD)
            ?.optString(KEY_BUILD_ID)
            ?.takeIf { it.isNotBlank() }
            ?: throw IOException("Project build id is missing.")
        val key = md5(projectConfig.packageName + projectConfig.versionName + projectConfig.mainScript)
        val initVector = md5(buildId + projectConfig.name).take(16)
        return RemoteScriptEncryptor(key, initVector)
    }

    /**
     * The ticked OCR/YOLO/HID selection the host sent as the
     * [ApkBuildRequestExtraKeys.FEATURE_SELECTION_JSON] extra (the
     * project.json `features` object), or null when the host did not
     * send one (older host: package the template exactly as before, no
     * pruning and no features written into the packaged project.json).
     * A malformed extra is a build error rather than a silent superset:
     * shipping unticked native libraries/permissions unnoticed is the
     * failure this selection exists to prevent.
     */
    private fun parseFeatureSelection(): FeatureSelection? {
        val raw = request.extras
            ?.getString(ApkBuildRequestExtraKeys.FEATURE_SELECTION_JSON)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val json = try {
            JSONObject(raw)
        } catch (error: Exception) {
            throw IOException("Invalid feature selection in build request: ${error.message}")
        }
        fun enabled(featureId: String): Boolean =
            json.optJSONObject(featureId)?.optBoolean(KEY_ENABLED, false) ?: false
        val transports = json.optJSONObject(FeatureTemplatePruning.HID)
            ?.optJSONArray(KEY_TRANSPORTS)
            ?.let { array -> (0 until array.length()).map { array.optString(it) } }
            .orEmpty()
        return FeatureSelection(
            json = json,
            enabled = FeatureTemplatePruning.FEATURE_IDS.filter { enabled(it) },
            // No transports list means the default selection (ble included),
            // matching ProjectFeaturesParser.
            hidBleTransport = transports.isEmpty() || "ble" in transports,
        )
    }

    /**
     * Removes the unticked features' bulky / permission-bearing parts
     * from the unpacked template (docs/ocr-yolo-hid/PACKAGING.md
     * section 9): the shared NCNN library when neither OCR nor YOLO is
     * ticked, and the OCR model assets whenever OCR is unticked.
     * Manifest entries are removed in [configureManifest]. Runs before
     * the project assets are copied in, so project files (including a
     * project-supplied model under assets/project/) are never pruned.
     * Repackaging (with its existing alignment) and signing afterwards
     * are unchanged.
     */
    private fun pruneUntickedFeatures(buildDir: File, plan: FeatureTemplatePruning.Plan?) {
        plan ?: return
        if (plan.removeNcnnLibrary) {
            File(buildDir, "lib").listFiles()?.forEach { abiDir ->
                ensureActive()
                val library = File(abiDir, FeatureTemplatePruning.NCNN_LIBRARY)
                if (library.isFile && !library.delete()) {
                    throw IOException("Failed to prune unticked native library: ${library.path}")
                }
            }
        }
        if (plan.removeOcrModelAssets) {
            ensureActive()
            val modelDir = File(buildDir, FeatureTemplatePruning.OCR_MODEL_ASSETS_DIR)
            if (modelDir.exists() && !modelDir.deleteRecursively()) {
                throw IOException("Failed to prune unticked OCR model assets: ${modelDir.path}")
            }
        }
    }

    private fun pruneNativeLibrariesByAbiPolicy(buildDir: File, abis: List<String>?) {
        if (abis.isNullOrEmpty()) {
            return
        }
        val libRoot = File(buildDir, "lib")
        if (!libRoot.isDirectory) {
            return
        }
        val allowedAbis = abis.toSet()
        // A per-ABI host embeds a template slimmed to the host ABI
        // (docs/ocr-yolo-hid/PACKAGING.md section 8); selecting a target
        // ABI the template does not carry must fail loudly instead of
        // silently shipping a packaged app without native libraries.
        val templateAbis = libRoot.listFiles()
            ?.filter { it.isDirectory }
            ?.map { it.name }
            ?.toSet()
            .orEmpty()
        val missingAbis = allowedAbis - templateAbis
        if (missingAbis.isNotEmpty()) {
            throw RemoteApkBuildUnsupportedException(
                "The built-in template only contains native libraries for " +
                    "${templateAbis.sorted().joinToString(", ")}, but the project selects " +
                    "${missingAbis.sorted().joinToString(", ")}. Package with the universal " +
                    "AutoJs6 host or the host build matching the target ABI."
            )
        }
        libRoot.listFiles()?.forEach { abiDir ->
            ensureActive()
            if (!abiDir.isDirectory || abiDir.name in allowedAbis) {
                return@forEach
            }
            if (!abiDir.deleteRecursively()) {
                throw IOException("Failed to delete unused ABI directory: ${abiDir.path}")
            }
        }
    }

    private fun replaceAppIconIfProvided(buildDir: File) {
        val iconFile = request.extras
            ?.getString(ApkBuildRequestExtraKeys.ICON_PATH)
            ?.takeIf { it.isNotBlank() }
            ?.let(::resolveProjectArchiveEntry)
            ?.takeIf { it.isFile }
            ?: return

        val resourcesArsc = File(buildDir, "resources.arsc")
        val tableBlock = TableBlock.load(resourcesArsc)
        val packageBlock = tableBlock.getOrCreatePackage(0x7f, ApkBuilderTemplateAssets.TEMPLATE_PACKAGE_NAME).also {
            tableBlock.currentPackage = it
        }
        val iconPath = packageBlock
            .getOrCreate("", ICON_RES_DIR, ICON_NAME)
            .resValue
            .decodeValue()
        val targetIconFile = File(buildDir, iconPath).also { file ->
            file.parentFile?.let { parent ->
                if (!parent.exists() && !parent.mkdirs()) {
                    throw IOException("Failed to create icon parent directory: ${parent.path}")
                }
            }
        }
        val bitmap = BitmapFactory.decodeFile(iconFile.path)
            ?: throw IOException("Failed to decode remote project icon: ${iconFile.path}")
        FileOutputStream(targetIconFile, false).use { output ->
            if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)) {
                throw IOException("Failed to write remote app icon: ${targetIconFile.path}")
            }
            output.flush()
        }
        Log.d(TAG, "Remote APK icon replaced: ${iconFile.path} -> ${targetIconFile.path}")
    }

    private fun resolveProjectArchiveEntry(relativePath: String): File {
        val normalized = relativePath.replace('\\', '/')
        if (normalized.isBlank() || normalized.startsWith('/') || normalized.split('/').any { it == ".." }) {
            throw IOException("Unsafe project archive path: $relativePath")
        }
        val canonicalRoot = workspace.projectRoot.canonicalFile
        val resolved = File(canonicalRoot, normalized).canonicalFile
        if (!resolved.path.startsWith(canonicalRoot.path + File.separator) && resolved.path != canonicalRoot.path) {
            throw IOException("Project archive path escapes workspace: $relativePath")
        }
        return resolved
    }

    private fun copyDirectoryContents(
        sourceDir: File,
        targetDir: File,
        scriptEncryptor: RemoteScriptEncryptor,
    ) {
        sourceDir.listFiles()?.forEach { child ->
            val target = File(targetDir, child.name)
            if (child.isDirectory) {
                if (!target.mkdirs() && !target.isDirectory) {
                    throw IOException("Failed to create project assets directory: ${target.path}")
                }
                copyDirectoryContents(child, target, scriptEncryptor)
            } else if (child.isFile) {
                copyProjectFile(child, target, scriptEncryptor)
            }
        }
    }

    private fun copyProjectFile(
        source: File,
        target: File,
        scriptEncryptor: RemoteScriptEncryptor,
    ) {
        ensureActive()
        if (scriptEncryptor.isJavaScriptFileName(target.name)) {
            scriptEncryptor.encryptFile(source, target)
        } else {
            copyFile(source, target)
        }
    }

    private fun copyFile(source: File, target: File) {
        ensureActive()
        target.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("Failed to create parent directory: ${parent.path}")
            }
        }
        FileInputStream(source).use { input ->
            FileOutputStream(target, false).use { output ->
                input.copyTo(output, BUFFER_SIZE)
                output.flush()
            }
        }
    }

    private fun rewriteResourcesArsc(buildDir: File, packageName: String) {
        val oldArsc = File(buildDir, "resources.arsc")
        val newArsc = File(buildDir, "resources.arsc.new")
        BufferedInputStream(FileInputStream(oldArsc), BUFFER_SIZE).use { input ->
            BufferedOutputStream(FileOutputStream(newArsc, false), BUFFER_SIZE).use { output ->
                ARSCDecoder(input, null, false).CloneArsc(output, packageName, true)
            }
        }
        if (!oldArsc.delete()) {
            throw IOException("Failed to replace resources.arsc: ${oldArsc.path}")
        }
        if (!newArsc.renameTo(oldArsc)) {
            copyFile(newArsc, oldArsc)
            if (!newArsc.delete()) {
                throw IOException("Failed to delete temporary resources.arsc: ${newArsc.path}")
            }
        }
    }

    private fun repackageAndSign(buildDir: File, outputApk: File, projectConfig: RemoteProjectConfig) {
        val unsignedApk = File(workspace.root, "${outputApk.name}.unsigned.apk")
        if (unsignedApk.exists()) {
            unsignedApk.delete()
        }
        if (outputApk.exists()) {
            outputApk.delete()
        }
        progress(ApkBuildProgress(ApkBuildProgress.STEP_SIGN, "Creating unsigned APK", unsignedApk.path))
        packageUnsignedApk(buildDir, unsignedApk)
        progress(ApkBuildProgress(ApkBuildProgress.STEP_SIGN, "Unsigned APK created", unsignedApk.path))
        progress(ApkBuildProgress(ApkBuildProgress.STEP_SIGN, "Processing", "Re-signing APK"))
        signApk(unsignedApk, outputApk, projectConfig)
        progress(ApkBuildProgress(ApkBuildProgress.STEP_SIGN, "Sign completed", outputApk.path))
        unsignedApk.delete()
    }

    private fun packageUnsignedApk(buildDir: File, unsignedApk: File) {
        RemoteUnsignedApkWriter.write(buildDir, unsignedApk) { ensureActive() }
    }

    private fun signApk(unsignedApk: File, outputApk: File, projectConfig: RemoteProjectConfig) {
        progress(ApkBuildProgress(ApkBuildProgress.STEP_SIGN, "Preparing keystore", null))
        val signing = resolveSigningConfig()
        progress(ApkBuildProgress(ApkBuildProgress.STEP_SIGN, "Using keystore", signing.keyStoreFile.path))
        val signer = ApkSigner(unsignedApk, outputApk).apply {
            useDefaultSignatureVersion = false
            v1SigningEnabled = "V1" in projectConfig.signatureScheme
            v2SigningEnabled = "V2" in projectConfig.signatureScheme
            v3SigningEnabled = "V3" in projectConfig.signatureScheme
            v4SigningEnabled = "V4" in projectConfig.signatureScheme
        }
        if (!signer.signRelease(signing.keyStoreFile, signing.password, signing.alias, signing.aliasPassword)) {
            throw IOException("Failed to sign remote APK with scheme: ${projectConfig.signatureScheme}")
        }
    }

    private fun resolveSigningConfig(): SigningConfig {
        val customKeyStore = workspace.keyStoreFile
        if (customKeyStore != null) {
            return SigningConfig(
                keyStoreFile = customKeyStore,
                password = request.keyStorePassword ?: throw IOException("Remote build keystore password is missing."),
                alias = request.keyAlias ?: throw IOException("Remote build keystore alias is missing."),
                aliasPassword = request.keyAliasPassword ?: request.keyStorePassword
                ?: throw IOException("Remote build key alias password is missing."),
            )
        }
        val defaultKeyStore = File(workspace.root, "default_key_store.bks")
        appContext.assets.open(DEFAULT_KEY_STORE_ASSET).use { input ->
            FileOutputStream(defaultKeyStore, false).use { output ->
                input.copyTo(output, BUFFER_SIZE)
                output.flush()
            }
        }
        return SigningConfig(
            keyStoreFile = defaultKeyStore,
            password = DEFAULT_KEY_STORE_PASSWORD,
            alias = DEFAULT_KEY_ALIAS,
            aliasPassword = DEFAULT_KEY_ALIAS_PASSWORD,
        )
    }

    private fun ensureActive() {
        if (cancelSignal.get()) {
            throw CancellationException("Remote APK build session was cancelled.")
        }
        if (Thread.currentThread().isInterrupted) {
            throw CancellationException("Remote APK build thread was interrupted.")
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun md5(value: String): String {
        val digest = MessageDigest.getInstance("MD5")
        digest.update(value.toByteArray())
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun sanitizeOutputFileName(value: String?): String {
        val candidate = value?.replace('\\', '/')?.substringAfterLast('/')?.trim().orEmpty()
        val safeName = candidate.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: DEFAULT_OUTPUT_APK
        return if (safeName.endsWith(".apk", ignoreCase = true)) safeName else "$safeName.apk"
    }

    private fun generateBuildId(buildNumber: Long, buildTime: Long): String {
        val crc32 = CRC32()
        crc32.update("$buildNumber$buildTime".toByteArray(Charsets.UTF_8))
        return "%08X-$buildNumber".format(crc32.value)
    }

    private data class RemoteProjectConfig(
        val json: JSONObject,
        val name: String,
        val packageName: String,
        val versionName: String,
        val versionCode: Int,
        val mainScript: String,
        val abis: List<String>?,
        val libs: List<String>,
        val permissions: List<String>?,
        val signatureScheme: String,
        val splashVisible: Boolean,
    )

    private data class FeatureSelection(
        val json: JSONObject,
        val enabled: List<String>,
        val hidBleTransport: Boolean,
    )

    private data class SigningConfig(
        val keyStoreFile: File,
        val password: String,
        val alias: String,
        val aliasPassword: String,
    )

    companion object {
        private const val BUFFER_SIZE = 256 * 1024
        private const val TEMPLATE_APK_ASSET = ApkBuilderTemplateAssets.TEMPLATE_APK_ASSET
        private const val DEFAULT_KEY_STORE_ASSET = ApkBuilderTemplateAssets.DEFAULT_KEY_STORE_ASSET
        private const val CONFIG_FILE_NAME = "project.json"
        private const val DEFAULT_MAIN_SCRIPT = "main.js"
        private const val DEFAULT_OUTPUT_APK = "remote-build.apk"
        private const val DEFAULT_SIGNATURE_SCHEME = "V1 + V2"
        private const val DEFAULT_KEY_STORE_PASSWORD = "AutoJs6"
        private const val DEFAULT_KEY_ALIAS = "AutoJs6"
        private const val DEFAULT_KEY_ALIAS_PASSWORD = "AutoJs6"
        private const val ICON_RES_DIR = "mipmap"
        private const val ICON_NAME = "ic_launcher"
        private const val TAG = "RemoteApkBuilder"

        private const val KEY_NAME = "name"
        private const val KEY_PACKAGE_NAME = "packageName"
        private const val KEY_VERSION_NAME = "versionName"
        private const val KEY_VERSION_CODE = "versionCode"
        private const val KEY_MAIN = "main"
        private const val KEY_ABIS = "abis"
        private const val KEY_LIBS = "libs"
        private const val KEY_PERMISSIONS = "permissions"
        private const val KEY_SIGNATURE_SCHEME = "signatureScheme"
        private const val KEY_LAUNCH_CONFIG = "launchConfig"
        private const val KEY_SPLASH_VISIBLE = "splashVisible"
        private const val KEY_FEATURES = "features"
        private const val KEY_ANTIFINGERPRINT = "antifingerprint"
        private const val KEY_OBFUSCATED_TEMPLATE = "obfuscatedTemplate"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_TRANSPORTS = "transports"
        private const val KEY_BUILD = "build"
        private const val KEY_BUILD_ID = "id"
        private const val KEY_BUILD_NUMBER = "number"
        private const val KEY_BUILD_TIME = "time"
        private const val LIB_EMBEDDED_NODE_JS = "Embedded Node.js"

        private val PACKAGE_NAME_PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        private val DEFAULT_NATIVE_LIBRARIES = listOf(
            "libjackpal-androidterm5.so",
            "libjackpal-termexec2.so",
        )
        private val BUILTIN_NATIVE_LIBRARIES_BY_LABEL = mapOf(
            "OpenCV" to listOf(
                "libc++_shared.so",
                "libopencv_java4.so",
            ),
            "Image Quantization" to listOf(
                "libpngquant_bridge.so",
            ),
        )
    }
}
