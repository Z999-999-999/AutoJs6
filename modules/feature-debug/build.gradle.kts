plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Built-in 3-Probe Debugger (debug service): the DAP listener core of the
// official AutoJs6-Plugin-Three-Probe-Debugger (MPL-2.0, see LICENSE and
// README.md in this module), extracted as an in-process library instead of a
// separate plugin APK. The external plugin cannot serve a re-signed host:
// its service requires the signature-level org.autojs.permission.PLUGIN and
// it only accepts a same-signer host, so the official APK never binds to
// this fork. Only the app flavor packages this module (appImplementation);
// packaged inrt apps carry no debug adapter, as before.
// zh-CN: 内置 3-Probe Debugger (调试服务): 官方插件
// AutoJs6-Plugin-Three-Probe-Debugger (MPL-2.0, 见本模块 LICENSE 与
// README.md) 的 DAP 监听核心, 抽取为同进程库而非独立插件 APK. 外置插件
// 无法服务重签名的本体: 其服务要求签名级权限
// org.autojs.permission.PLUGIN 且只接受同签名宿主, 官方 APK 永远绑不上
// 本 fork. 只有 app 风味打包本模块 (appImplementation); 打包的 inrt
// 应用与此前一样不带调试适配器.

android {
    namespace = "io.github.supermonster003.autojs6.plugin.three.probe.debugger"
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
    api(project(":plugin-api:common-plugin-api"))
    api(project(":plugin-api:debug-adapter-api"))

    implementation(libs.core.ktx)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // The DAP codec and listener settings, as in the plugin build.
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    testImplementation(libs.junit)
}
