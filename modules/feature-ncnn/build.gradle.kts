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
// and its four shipped-ABI subtrees are unpacked; see
// modules/feature-ncnn/README.md and NCNN.lock.
//
// Pinned: ncnn-20261020-android-vulkan.zip (static, Vulkan; the zip also
// carries riscv64, which the app splits do not ship)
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
// linked in this build"). That stub is only for explicit offline builds:
// autojs.ncnn.required defaults to the fetch setting, so the default
// CI/release build fails instead of silently shipping the stub.
val ncnnVersion = "20261020"
val ncnnPackage = "ncnn-$ncnnVersion-android-vulkan"
val ncnnZipName = "$ncnnPackage.zip"
val ncnnUrl =
    "https://github.com/Tencent/ncnn/releases/download/$ncnnVersion/$ncnnZipName"
val ncnnSha256 =
    "6e0c5f9b397faf32b923de2ef6210af9bf375851869dceff06a8005331981086"
val ncnnCacheDir = File(gradle.gradleUserHomeDir, "autojs-ncnn/$ncnnVersion")
val ncnnFetchedRoot = File(ncnnCacheDir, ncnnPackage)

// ABIs the app splits ship (app/build.gradle.kts splits.abi); NCNN must
// cover all of them so OCR/YOLO work in every split, not only arm64.
val ncnnAbis = listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

fun ncnnRootHasLib(root: String?): Boolean =
    !root.isNullOrBlank() && (
        ncnnAbis.all { File(root, "$it/lib/libncnn.a").isFile } ||
            File(root, "lib/libncnn.a").isFile
        )

val ncnnExplicitRoot: String? = providers.gradleProperty("autojs.ncnn.root").orNull
    ?: System.getenv("NCNN_ROOT")
val ncnnFetchEnabled: Boolean = providers.gradleProperty("autojs.ncnn.fetch")
    .map { it.toBoolean() }
    .getOrElse(true)
// Required by default whenever auto-fetch is enabled (the CI / release
// path): if NCNN cannot be fetched or found, configuration fails instead
// of silently packaging the stub .so. Only an explicit offline stub build
// (-Pautojs.ncnn.fetch=false, without required=true) may ship the stub.
val ncnnRequired: Boolean = providers.gradleProperty("autojs.ncnn.required")
    .map { it.toBoolean() }
    .getOrElse(ncnnFetchEnabled)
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
    description = "Fetch pinned NCNN $ncnnVersion ($ncnnAbis) with SHA256 verification"
    onlyIf {
        ncnnFetchEnabled && ncnnExplicitRoot == null &&
            !ncnnRootHasLib(ncnnFetchedRoot.path)
    }
    // Declared so downstream native tasks (and the build cache) can see
    // the fetched tree as a real input; without this, a stub .so built
    // before NCNN existed was restored FROM-CACHE and never relinked.
    outputs.dir(ncnnFetchedRoot)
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
        // Unpack the shipped-ABI subtrees; guard against zip-slip.
        val prefixes = ncnnAbis.map { "$ncnnPackage/$it/" }
        ZipInputStream(zipFile.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (prefixes.any { entry.name.startsWith(it) } && !entry.isDirectory) {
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
        ncnnAbis.forEach { abi ->
            val platformH = File(ncnnFetchedRoot, "$abi/include/ncnn/platform.h")
            check(File(ncnnFetchedRoot, "$abi/include/ncnn/net.h").isFile) {
                "NCNN fetch incomplete: $abi net.h missing under $ncnnFetchedRoot"
            }
            check(File(ncnnFetchedRoot, "$abi/lib/libncnn.a").isFile) {
                "NCNN fetch incomplete: $abi libncnn.a missing under $ncnnFetchedRoot"
            }
            check(
                platformH.isFile &&
                    platformH.readText().contains("#define NCNN_VULKAN 1")
            ) { "Fetched NCNN is not Vulkan-enabled: $platformH" }
        }
        logger.lifecycle("NCNN $ncnnVersion ready at $ncnnFetchedRoot")
    }
}

// The CMake configure/build tasks must see the fetched tree, so they
// depend on the fetch; unit-test-only invocations never download.
//
// The NCNN static library is also declared as an input and the build
// cache is disabled for these tasks: previously neither was true, so CI
// (--build-cache plus the setup-java Gradle cache) restored the stub
// libautojs_ncnn.so from a pre-NCNN build and the fetched library was
// never linked, even though fetchNcnn itself ran.
val ncnnLibCandidates: List<File> = listOfNotNull(
    ncnnRoot?.let { root -> ncnnAbis.map { File(root, "$it/lib/libncnn.a") } },
    ncnnRoot?.let { listOf(File(it, "lib/libncnn.a")) },
).flatten()
// externalNativeBuildClean* must be excluded everywhere below: AGP gives
// those tasks destroyables, and Gradle rejects a task that defines both
// inputs and destroyables ("has both inputs and destroyables defined"),
// which failed the 218a1b2 CI before any native build ran. Depending on
// the clean tasks from verifyNcnnLinked would also delete the .so.
tasks.matching {
    (it.name.startsWith("externalNativeBuild") &&
        !it.name.contains("Clean")) ||
        it.name.startsWith("configureCMake") ||
        it.name.startsWith("buildCMake")
}.configureEach {
    dependsOn(fetchNcnn)
    inputs.files(ncnnLibCandidates)
    inputs.property("autojs.ncnn.version", ncnnVersion)
    inputs.property("autojs.ncnn.required", ncnnRequired)
    inputs.property("autojs.ncnn.root", ncnnRoot ?: "")
    outputs.cacheIf("NCNN link result must reflect the fetched library") {
        false
    }
}

// Fail the build if a stub .so somehow reaches packaging while NCNN is
// required (e.g. a stale intermediate restored outside the build cache).
// The stub carries the "NCNN not linked in this build" string, which a
// real link does not contain (see ncnn_jni.cpp).
val verifyNcnnLinked by tasks.registering {
    group = "verification"
    description = "Fail if libautojs_ncnn.so is the stub while NCNN is required"
    onlyIf { ncnnRequired }
    // Hard dependency, not just ordering: the first version used
    // mustRunAfter(externalNativeBuild*), which is a no-op when the
    // native tasks are not otherwise in the graph (e.g. a unit-test
    // invocation that pulls in an assemble* task of this library), so
    // verification ran before any .so existed and failed the build.
    dependsOn(tasks.matching {
        it.name.startsWith("externalNativeBuild") &&
            !it.name.contains("Clean")
    })
    doLast {
        val allSos = layout.buildDirectory.asFile.get()
            .walkTopDown()
            .filter { it.isFile && it.name == "libautojs_ncnn.so" }
            .toList()
        // Prefer the CMake outputs of this run; other copies under the
        // build directory (merged/stripped jni libs) may be restored
        // from the build cache and lag the native build.
        val cxxSos = allSos.filter {
            it.path.replace('\\', '/').contains("/intermediates/cxx/")
        }
        val sos = cxxSos.ifEmpty { allSos }
        check(sos.isNotEmpty()) {
            "NCNN is required but no libautojs_ncnn.so was built " +
                "(searched ${layout.buildDirectory.asFile.get()})"
        }
        sos.forEach { so ->
            val bytes = so.readBytes()
            // The marker string is compiled only into the stub
            // (kNotLinkedMessage is #if !AUTOJS_HAS_NCNN), so its
            // presence is definitive; do not also guess from size,
            // a real link's size depends on GC/LTO and variant.
            val stubMarker = "NCNN not linked in this build".toByteArray()
            val isStub = bytes.size >= stubMarker.size &&
                (0..bytes.size - stubMarker.size).any { i ->
                    stubMarker.indices.all { j -> bytes[i + j] == stubMarker[j] }
                }
            check(!isStub) {
                "Stub libautojs_ncnn.so detected at $so (${bytes.size} bytes) " +
                    "while NCNN $ncnnVersion is required; refusing to package it"
            }
            logger.lifecycle(
                "Verified real NCNN link: $so (${bytes.size} bytes)"
            )
        }
    }
}
// Packaging entry points only: assemble*UnitTest / assemble*AndroidTest
// must not drag the native build (and the NCNN download) into unit-test
// invocations.
tasks.matching {
    (it.name.startsWith("assemble") &&
        !it.name.contains("UnitTest") &&
        !it.name.contains("AndroidTest")) ||
        it.name.startsWith("bundle")
}.configureEach { dependsOn(verifyNcnnLinked) }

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

        // NCNN ships for every ABI the app splits ship, so OCR/YOLO work
        // in the armeabi-v7a/x86/x86_64 splits and the universal APK too,
        // not only arm64-v8a (maintainer decision 2026-12-29).
        ndk {
            abiFilters += ncnnAbis
        }

        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
                // NCNN/glslang static archives are built against libc++
                // (std::__ndk1 symbols) and the ncnn CMake package does
                // not declare an STL dependency. Without this the module
                // links against the default system STL. c++_static keeps
                // the single-APK packaging free of an extra
                // libc++_shared.so. One symbol still does not resolve
                // that way: NDK r28 libc++ hides
                // std::__ndk1::__hash_memory from the ABI while the
                // prebuilt glslang references it (ad38790 CI), so
                // ndk_hash_memory_compat.cpp provides a weak fallback.
                arguments += "-DANDROID_STL=c++_static"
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
