plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
}

// Built-in MCP Server: the official AutoJs6-Plugin-MCP-Server v1.4.0
// (MPL-2.0, see LICENSE and README.md in this module) vendored as an
// in-process library instead of a separate plugin APK. The external plugin
// cannot serve a re-signed host: its service requires the signature-level
// org.autojs.permission.PLUGIN and it only accepts a same-signer host, so
// the official APK never binds to this fork. Only the app flavor packages
// this module (appImplementation); packaged inrt apps carry no MCP server.
// zh-CN: 内置 MCP Server: 官方插件 AutoJs6-Plugin-MCP-Server v1.4.0
// (MPL-2.0, 见本模块 LICENSE 与 README.md) 以同进程库形式 vendor, 而非
// 独立插件 APK. 外置插件无法服务重签名的本体: 其服务要求签名级权限
// org.autojs.permission.PLUGIN 且只接受同签名宿主, 官方 APK 永远绑不上
// 本 fork. 只有 app 风味打包本模块 (appImplementation); 打包的 inrt
// 应用不带 MCP 服务.

android {
    namespace = "io.github.supermonster003.autojs6.plugin.mcp.server"
    compileSdk = versions.sdkVersionCompile

    defaultConfig {
        minSdk = versions.sdkVersionMin
        consumerProguardFiles("consumer-rules.pro")
    }

    lint {
        targetSdk = versions.sdkVersionTarget
        abortOnError = false
    }
}

dependencies {
    // Host contracts, as projects instead of the plugin's locked AARs.
    api(project(":plugin-api:common-plugin-api"))
    api(project(":plugin-api:host-capability-api"))
    api(project(":plugin-api:mcp-server-api"))

    implementation(libs.core.ktx)
    // Ktor 3.5.1 is built against coroutines 1.11.0 and calls
    // BuildersKt.runBlockingK$default, which 1.9.0 does not have: with
    // 1.9.0 the listener dies at bind time with NoSuchMethodError
    // (真机 2026-12-26 实测). Ktor does not bring coroutines transitively
    // at that version, so it is pinned here explicitly.
    // zh-CN: Ktor 3.5.1 基于 coroutines 1.11.0 构建并调用
    // BuildersKt.runBlockingK$default, 1.9.0 没有该方法: 用 1.9.0 时
    // 监听在 bind 时 NoSuchMethodError 死亡 (真机 2026-12-26 实测).
    // Ktor 不会以该版本传递引入 coroutines, 故在此显式钉版.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // MCP endpoint: official Kotlin SDK server on the Ktor CIO engine, the
    // exact versions of the plugin v1.4.0 catalog (the SDK pins Ktor 3.5.1;
    // the BOM keeps the engine on the same line).
    implementation(platform("io.ktor:ktor-bom:3.5.1"))
    implementation("io.ktor:ktor-server-cio")
    implementation("io.ktor:ktor-server-sse")
    implementation("io.modelcontextprotocol:kotlin-sdk-server:0.15.0")
    // QR codes of the client configuration snippets; encoder only.
    implementation("com.google.zxing:core:3.5.4")

    testImplementation(libs.junit)
}
