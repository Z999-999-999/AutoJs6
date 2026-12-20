plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
}

android {
    namespace = "org.autojs.feature.ocr"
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
    // FeatureRegistry / FeatureNotIncludedException; always packaged.
    api(project(":modules:feature-api"))
    // Shared NCNN runtime (CPU + Vulkan), also used by feature-yolo.
    // Only selected into the APK when OCR and/or YOLO is checked, so the
    // native runtime is never duplicated. Implementation (not api): no
    // NCNN type appears in this module's public API surface.
    implementation(project(":modules:feature-ncnn"))

    testImplementation(libs.junit)
}
