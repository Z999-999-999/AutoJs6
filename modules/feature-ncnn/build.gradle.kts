plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
}

// NCNN headers / static library are NOT vendored in this repository (no
// binaries in git). They are supplied at build time from an official NCNN
// Android release; see modules/feature-ncnn/README.md for the download,
// checksum and layout instructions.
//
// Point the build at the unpacked release in one of these ways:
//   -Pautojs.ncnn.root=/path/to/ncnn-<version>-android-vulkan
//   autojs.ncnn.root=/path/to/...   (in ~/.gradle/gradle.properties)
//   NCNN_ROOT=/path/to/...          (environment variable)
//
// When no NCNN root is found, CMake builds a stub libautojs_ncnn.so whose
// calls fail gracefully at runtime ("NCNN not linked in this build"), so
// builds without the YOLO/OCR features selected still succeed. Release
// packaging with YOLO or OCR selected MUST pass
// -Pautojs.ncnn.required=true so a missing NCNN fails the build instead of
// silently shipping the stub.
val ncnnRoot: String? = providers.gradleProperty("autojs.ncnn.root").orNull
    ?: System.getenv("NCNN_ROOT")
val ncnnRequired: Boolean = providers.gradleProperty("autojs.ncnn.required")
    .map { it.toBoolean() }
    .getOrElse(false)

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
