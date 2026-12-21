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
    // Permissions are NOT declared by this module: the app module injects
    // per-transport manifest fragments (app/src/featureTransports/) so a
    // usb/network-only template ships without Bluetooth permissions.

    testImplementation(libs.junit)
}
