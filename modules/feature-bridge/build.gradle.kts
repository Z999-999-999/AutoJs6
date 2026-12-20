plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
}

android {
    namespace = "org.autojs.feature.bridge"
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
    // Always packaged (the script globals must always exist), so this
    // module must NOT depend on feature-ocr / feature-yolo / feature-hid:
    // implementations are injected by the app layer through the provider
    // interfaces in FeatureBridge.kt, only for ticked features.
    api(project(":modules:feature-api"))

    testImplementation(libs.junit)
}
