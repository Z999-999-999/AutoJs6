plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
}

android {
    namespace = "org.autojs.feature.cloud"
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
    // CloudConnectionSettings / ProjectFeatures preset parsing.
    api(project(":modules:feature-api"))

    // No third-party dependencies on purpose: the WebSocket client is a
    // minimal RFC 6455 implementation on java.net.Socket / SSLSocket
    // (CloudClient, same approach as feature-hid's NetworkHidTransport),
    // JSON is hand-rolled (CloudJson), and the settings page is a plain
    // Activity with programmatic views. Ticking cloud adds no library
    // size (design budget < 0.5 MiB, pure Kotlin).
    // The script engine is NOT a dependency: the app layer registers a
    // CloudScriptExecutor into CloudRuntime (CloudAppWiring).

    testImplementation(libs.junit)
}
