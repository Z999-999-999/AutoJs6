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
    // No third-party dependencies: the keyboard is programmatic views and
    // the pinyin dictionary is a generated asset (see PinyinEngine).
    implementation(project(":modules:feature-trime"))
    testImplementation(libs.junit)
}
