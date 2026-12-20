plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
}

android {
    namespace = "org.autojs.feature.hid"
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

    // No third-party dependencies on purpose: the WebSocket client is a
    // minimal RFC 6455 implementation on java.net.Socket / SSLSocket
    // (NetworkHidTransport), so ticking HID adds no library size.
    // INTERNET permission comes from this module's AndroidManifest.xml
    // and is only merged when feature-hid is packaged.

    testImplementation(libs.junit)
}
