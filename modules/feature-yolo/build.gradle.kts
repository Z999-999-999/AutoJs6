plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
}

android {
    namespace = "org.autojs.feature.yolo"
    compileSdk = versions.sdkVersionCompile

    defaultConfig {
        minSdk = versions.sdkVersionMin
    }

    lint {
        targetSdk = versions.sdkVersionTarget
        abortOnError = false
    }
}

dependencies {
    api(project(":modules:feature-api"))
    // Shared NCNN runtime (arm64-v8a, CPU/Vulkan Auto). Pulling it in here
    // means selecting the YOLO feature for the host app or a packaged
    // single APK automatically includes libautojs_ncnn.so; when YOLO (and
    // OCR) are not selected, neither module is packaged.
    api(project(":modules:feature-ncnn"))

    testImplementation(libs.junit)
}
