import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipInputStream

plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
}

// NCNN headers / static library are NOT vendored in this repository (no
// binaries in git). The pinned official release below is fetched at build
// time into the Gradle user home (never into the repo), SHA256-verified,
// and only its arm64-v8a subtree is unpacked; see
// modules/feature-ncnn/README.md and NCNN.lock.
//
// Pinned: ncnn-20261020-android-vulkan.zip (arm64-v8a, static, Vulkan)
// URL: https://github.com/Tencent/ncnn/releases/download/20261020/ncnn-20261020-android-vulkan.zip
// SHA256 (recorded 2026-12-20 at first download; upstream publishes none):
//   6e0c5f9b397faf32b923de2ef6210af9bf375851869dceff06a8005331981086
//
// Resolution order for the NCNN root:
//   1. -Pautojs.ncnn.root=/path/to/ncnn-20261020-android-vulkan
//      (or autojs.ncnn.root in ~/.gradle/gradle.properties)
//   2. NCNN_ROOT environment variable
//   3. vendor-ncnn/ or third_party/ncnn/ in the repo root (manual fetch
//      via scripts/fetch-ncnn.sh; keep those directories out of git)
//   4. auto-fetch into <gradle user home>/autojs-ncnn/20261020/
//      (default; disable with -Pautojs.ncnn.fetch=false for offline /
//      stub builds)
//
// With fetch disabled and no NCNN root found, CMake builds a stub
// libautojs_ncnn.so whose calls fail gracefully at runtime ("NCNN not
// linked in this build"). Release packaging with YOLO or OCR selected
// MUST pass -Pautojs.ncnn.required=true so a missing NCNN fails the
// build instead of silently shipping the stub.
val ncnnVersion = "20261020"
val ncnnPackage = "ncnn-$ncnnVersion-android-vulkan"
val ncnnZipName = "$ncnnPackage.zip"
val ncnnUrl =
    "https://github.com/Tencent/ncnn/releases/download/$ncnnVersion/$ncnnZipName"
val ncnnSha256 =
    "6e0c5f9b397faf32b923de2ef6210af9bf375851869dceff06a8005331981086"
val ncnnCacheDir = File(gradle.gradleUserHomeDir, "autojs-ncnn/$ncnnVersion")
val ncnnFetchedRoot = File(ncnnCacheDir, ncnnPackage)

fun ncnnRootHasLib(root: String?): Boolean =
    !root.isNullOrBlank() && (
        File(root, "arm64-v8a/lib/libncnn.a").isFile ||
            File(root, "lib/libncnn.a").isFile
        )

val ncnnExplicitRoot: String? = providers.gradleProperty("autojs.ncnn.root").orNull
    ?: System.getenv("NCNN_ROOT")
val ncnnFetchEnabled: Boolean = providers.gradleProperty("autojs.ncnn.fetch")
    .map { it.toBoolean() }
    .getOrElse(true)
val ncnnRequired: Boolean = providers.gradleProperty("autojs.ncnn.required")
    .map { it.toBoolean() }
    .getOrElse(false)
val ncnnExistingRoot: String? = listOf(
    ncnnFetchedRoot.path,
    rootProject.file("vendor-ncnn/$ncnnPackage").path,
    rootProject.file("third_party/ncnn/$ncnnPackage").path,
).firstOrNull { ncnnRootHasLib(it) }
val ncnnRoot: String? = ncnnExplicitRoot
    ?: ncnnExistingRoot
    ?: if (ncnnFetchEnabled) ncnnFetchedRoot.path else null

// Fail at configuration time, not after a stub .so is packaged.
if (ncnnRequired && ncnnRoot == null) {
    throw GradleException(
        "autojs.ncnn.required=true but NCNN $ncnnVersion was not found and " +
            "auto-fetch is disabled. Run scripts/fetch-ncnn.sh, drop " +
            "-Pautojs.ncnn.fetch=false, or pass " +
            "-Pautojs.ncnn.root=/path/to/$ncnnPackage"
    )
}
if (ncnnRequired && ncnnExplicitRoot != null && !ncnnRootHasLib(ncnnExplicitRoot)) {
    throw GradleException(
        "autojs.ncnn.required=true but no arm64-v8a libncnn.a under " +
            "NCNN root '$ncnnExplicitRoot' (expected " +
            "<root>/arm64-v8a/lib/libncnn.a or <root>/lib/libncnn.a)"
    )
}

// Downloads + verifies + unpacks the pinned NCNN release. Runs only when
// the native build actually runs (wired below), only when no explicit or
// already-fetched root exists, and is a no-op once libncnn.a is in place.
val fetchNcnn by tasks.registering {
    group = "build"
    description = "Fetch pinned NCNN $ncnnVersion (arm64-v8a) with SHA256 verification"
    onlyIf {
        ncnnFetchEnabled && ncnnExplicitRoot == null &&
            !ncnnRootHasLib(ncnnFetchedRoot.path)
    }
    doLast {
        ncnnCacheDir.mkdirs()
        val zipFile = File(ncnnCacheDir, ncnnZipName)
        if (!zipFile.isFile) {
            val partFile = File(ncnnCacheDir, "$ncnnZipName.part")
            logger.lifecycle("Downloading NCNN $ncnnVersion from $ncnnUrl")
            URI(ncnnUrl).toURL().openStream().use { input ->
                partFile.outputStream().use { output -> input.copyTo(output) }
            }
            check(partFile.renameTo(zipFile)) {
                "Could not move downloaded NCNN zip into place: $zipFile"
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        zipFile.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
        check(actualSha256 == ncnnSha256) {
            "NCNN zip SHA256 mismatch: expected $ncnnSha256, got " +
                "$actualSha256 for $zipFile (delete it and rebuild to retry)"
        }
        // Unpack only the arm64-v8a subtree; guard against zip-slip.
        val prefix = "$ncnnPackage/arm64-v8a/"
        ZipInputStream(zipFile.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name.startsWith(prefix) && !entry.isDirectory) {
                    val target = File(ncnnCacheDir, entry.name)
                    check(
                        target.canonicalPath.startsWith(
                            ncnnCacheDir.canonicalPath + File.separator
                        )
                    ) { "Refusing zip entry outside cache dir: ${entry.name}" }
                    target.parentFile.mkdirs()
                    target.outputStream().use { output -> zip.copyTo(output) }
                }
                entry = zip.nextEntry
            }
        }
        val platformH = File(ncnnFetchedRoot, "arm64-v8a/include/ncnn/platform.h")
        check(File(ncnnFetchedRoot, "arm64-v8a/include/ncnn/net.h").isFile) {
            "NCNN fetch incomplete: net.h missing under $ncnnFetchedRoot"
        }
        check(ncnnRootHasLib(ncnnFetchedRoot.path)) {
            "NCNN fetch incomplete: libncnn.a missing under $ncnnFetchedRoot"
        }
        check(
            platformH.isFile &&
                platformH.readText().contains("#define NCNN_VULKAN 1")
        ) { "Fetched NCNN is not Vulkan-enabled: $platformH" }
        logger.lifecycle("NCNN $ncnnVersion ready at $ncnnFetchedRoot")
    }
}

// The CMake configure/build tasks must see the fetched tree, so they
// depend on the fetch; unit-test-only invocations never download.
tasks.matching {
    it.name.startsWith("externalNativeBuild") ||
        it.name.startsWith("configureCMake") ||
        it.name.startsWith("buildCMake")
}.configureEach { dependsOn(fetchNcnn) }

android {
    namespace = "org.autojs.feature.ncnn"
    compileSdk = versions.sdkVersionCompile
    // Pin the same NDK as :app (app/build.gradle.kts). Without this the
    // library falls back to AGP's default NDK version, which the CI runner
    // may not have installed; AGP then tries to download it (license /
    // network) and the first build that pulls feature-ncnn into the app
    // graph fails in externalNativeBuild. Same for the CMake version
    // below: :app pins 3.22.1, an unpinned library picks the newest CMake
    // in the SDK, which AGP may not support.
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = versions.sdkVersionMin

        // NCNN is only shipped for arm64-v8a: it keeps the single-APK size
        // down and matches the Auto CPU/Vulkan performance target. Devices
        // without arm64 get the graceful "native library unavailable" error
        // from NcnnRuntime instead of a crash.
        ndk {
            abiFilters += "arm64-v8a"
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                arguments += "-DAUTOJS_NCNN_REQUIRED=${if (ncnnRequired) "ON" else "OFF"}"
                if (!ncnnRoot.isNullOrBlank()) {
                    arguments += "-DNCNN_ROOT=$ncnnRoot"
                }
            }
        }

        consumerProguardFiles("consumer-rules.pro")
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            // Same CMake as :app; do not float to the newest SDK CMake.
            version = "3.22.1"
        }
    }

    lint {
        targetSdk = versions.sdkVersionTarget
        abortOnError = false
    }
}

dependencies {
    testImplementation(libs.junit)
}
