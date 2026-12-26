plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
    id("com.google.devtools.ksp")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.parcelize")
}

android {
    namespace = "com.osfans.trime"
    compileSdk = versions.sdkVersionCompile
    defaultConfig {
        minSdk = versions.sdkVersionMin
        buildConfigField("String", "APPLICATION_ID", "\"com.osfans.trime\"")
        buildConfigField("int", "VERSION_CODE", "20261101")
        buildConfigField("String", "BUILDER", "\"AutoJs6\"")
        buildConfigField("long", "BUILD_TIMESTAMP", "0L")
        buildConfigField("String", "BUILD_COMMIT_HASH", "\"vendored\"")
        buildConfigField("String", "BUILD_GIT_REPO", "\"https://github.com/osfans/trime\"")
        buildConfigField("String", "BUILD_VERSION_NAME", "\"3.3.13\"")
        buildConfigField("String", "LIBRIME_VERSION", "\"vendored\"")
        buildConfigField("String", "OPENCC_VERSION", "\"vendored\"")
        consumerProguardFiles("consumer-rules.pro")
    }
    buildFeatures {
        buildConfig = true
        viewBinding = true
        resValues = true
    }
    defaultConfig {
        resValue("string", "trime_app_name", "AutoJs6 输入法")
    }
    lint { abortOnError = false }
    packaging {
        resources { excludes += setOf("/META-INF/*.version", "/META-INF/androidx/**") }
    }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    ksp(project(":modules:feature-trime-codegen"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.autofill:autofill:1.3.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.navigation:navigation-fragment-ktx:2.9.8")
    implementation("androidx.navigation:navigation-ui-ktx:2.9.8")
    implementation("androidx.paging:paging-runtime-ktx:3.3.6")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    implementation("androidx.room:room-paging:2.7.2")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.google.android.flexbox:flexbox:3.0.0")
    implementation("io.github.cymchad:BaseRecyclerViewAdapterHelper4:4.4.1")
    implementation("com.jakewharton.timber:timber:5.0.1")
    implementation("com.github.getActivity:XXPermissions:18.5")
    implementation("org.kodein.di:kodein-di:7.33.0")
    implementation("com.charleskorn.kaml:kaml:0.104.0")
    implementation("com.github.WhiredPlanck:StorageAccess:2.0.0")
    implementation("com.louiscad.splitties:splitties-bitflags:3.0.0")
    implementation("com.louiscad.splitties:splitties-systemservices:3.0.0")
    implementation("com.louiscad.splitties:splitties-views-dsl:3.0.0")
    implementation("com.louiscad.splitties:splitties-views-dsl-constraintlayout:3.0.0")
    implementation("com.louiscad.splitties:splitties-views-dsl-coordinatorlayout:3.0.0")
    implementation("com.louiscad.splitties:splitties-views-dsl-recyclerview:3.0.0")
    implementation("com.louiscad.splitties:splitties-views-recyclerview:3.0.0")
    implementation("com.mikepenz:aboutlibraries-core:14.0.1")
    implementation("com.mikepenz:iconics-core:5.4.0")
    implementation("com.mikepenz:community-material-typeface:7.0.96.1-kotlin") {
        artifact { type = "aar" }
    }
}

configurations.all {
    resolutionStrategy {
        force("androidx.annotation:annotation:1.9.1")
        force("androidx.annotation:annotation-jvm:1.9.1")
    }
}

configurations.all {
    exclude(group = "androidx.compose.ui")
    exclude(group = "androidx.compose.foundation")
    exclude(group = "androidx.compose.runtime")
    exclude(group = "androidx.compose.material3")
    exclude(group = "androidx.compose.animation")
}
