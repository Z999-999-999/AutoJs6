plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
}

android {
    namespace = "org.autojs.feature.ime"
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
    // Normal-mode keyboard is the vendored Yuyan IME (modules/feature-yuyan);
    // this module is only the script bridge (ImeController) + service shell.
    implementation(project(":modules:feature-yuyan"))
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    testImplementation(libs.junit)
}
