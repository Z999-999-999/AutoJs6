import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipInputStream

plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
}

// Built-in Offline Documentation: the static HTML content of the official
// AutoJs6-Plugin-Offline-Docs plugin (MPL-2.0, see LICENSE and README.md in
// this module), packaged into the host instead of a separate plugin APK.
// The external plugin cannot serve a re-signed host: its service requires
// the signature-level org.autojs.permission.PLUGIN and the host only trusts
// a same-signer content provider, so the official APK never loads in this
// fork. Only the app flavor packages this module (appImplementation);
// packaged inrt apps carry no documentation, as before. The host prefers
// an eligible external plugin when one is installed and falls back to this
// built-in content (OfflineDocsPluginHost.loadBuiltIn).
//
// The documentation content itself is NOT vendored in this repository
// (no bulk HTML in git). The pinned plugin release below is fetched at
// build time into the Gradle user home (never into the repo),
// SHA256-verified, and only its assets/docs + assets/licenses/docs
// subtrees are unpacked, merged with this fork's own OCR/YOLO/HID/IME
// pages from src/main/assets-src/ocr-yolo-hid (generated from
// docs/ocr-yolo-hid/*.md by tools/docs/generate_builtin_docs.py), and
// re-inventoried in the plugin contract format
// (offline-docs-inventory-v1.txt: path \t size \t sha256, sorted).
//
// Pinned: autojs6-plugin-offline-docs-v6.8.42-universal-d33b84f4.apk
// URL: https://github.com/Z999-999-999/AutoJs6-Plugin-Offline-Docs/releases/download/v6.8.42/autojs6-plugin-offline-docs-v6.8.42-universal-d33b84f4.apk
// SHA256 (recorded 2026-12-23 at first download):
//   fd202f22d13f75429cb64dfdc0b3570334060078f4259ba73df41ec2ec1acafb
//
// zh-CN: 内置离线文档: 官方 Offline Documentation 插件的静态 HTML 内容
// (MPL-2.0) 打进本体而非独立插件 APK; 外置插件因签名级权限与同签名
// 信任检查永远绑不上重签名的本 fork. 只有 app 风味打包本模块,
// 打包的 inrt 应用不带文档. 文档内容不入仓, 构建时拉取钉住的插件
// Release 并校验 SHA256, 只解 assets/docs 与 licenses, 合并本 fork 的
// OCR/YOLO/HID/IME 页面后按插件契约格式重生成 inventory.
val docsVersion = "v6.8.42"
val docsApkName = "autojs6-plugin-offline-docs-v6.8.42-universal-d33b84f4.apk"
val docsUrl =
    "https://github.com/Z999-999-999/AutoJs6-Plugin-Offline-Docs/releases/download/$docsVersion/$docsApkName"
val docsSha256 =
    "fd202f22d13f75429cb64dfdc0b3570334060078f4259ba73df41ec2ec1acafb"
val docsCacheDir = File(gradle.gradleUserHomeDir, "autojs-offline-docs/$docsVersion")
val docsCachedApk = File(docsCacheDir, docsApkName)
val docsGeneratedAssets = layout.buildDirectory.dir("generated/offlineDocsAssets").get().asFile
val docsOwnPages = layout.projectDirectory.dir("src/main/assets-src/ocr-yolo-hid").asFile

val docsFetchEnabled: Boolean = providers.gradleProperty("autojs.docs.fetch")
    .map { it.toBoolean() }
    .getOrElse(true)
// Required by default whenever auto-fetch is enabled (the CI / release
// path): if the content cannot be fetched, configuration fails instead of
// silently shipping a host without offline documentation. Only an
// explicit offline stub build (-Pautojs.docs.fetch=false) may skip it,
// producing a minimal placeholder page.
val docsRequired: Boolean = providers.gradleProperty("autojs.docs.required")
    .map { it.toBoolean() }
    .getOrElse(docsFetchEnabled)

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { byte -> "%02x".format(byte) }

val prepareOfflineDocsAssets by tasks.registering {
    group = "build"
    description = "Fetch pinned Offline Documentation $docsVersion, merge fork pages, write inventory"
    inputs.dir(docsOwnPages)
    outputs.dir(docsGeneratedAssets)

    doLast {
        docsGeneratedAssets.deleteRecursively()
        val docsRoot = File(docsGeneratedAssets, "docs")
        docsRoot.mkdirs()

        if (docsFetchEnabled || docsCachedApk.isFile) {
            if (!docsCachedApk.isFile || sha256Hex(docsCachedApk.readBytes()) != docsSha256) {
                docsCacheDir.mkdirs()
                val bytes = URI(docsUrl).toURL().openStream().use { it.readBytes() }
                val actual = sha256Hex(bytes)
                if (actual != docsSha256) {
                    throw GradleException(
                        "Offline Documentation $docsApkName SHA256 mismatch: " +
                            "expected $docsSha256, got $actual"
                    )
                }
                docsCachedApk.writeBytes(bytes)
            }
            ZipInputStream(docsCachedApk.inputStream().buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    val target = when {
                        name.startsWith("assets/docs/") && !entry.isDirectory ->
                            File(docsGeneratedAssets, name.removePrefix("assets/"))
                        name.startsWith("assets/licenses/docs/") && !entry.isDirectory ->
                            File(docsGeneratedAssets, name.removePrefix("assets/"))
                        else -> null
                    }
                    if (target != null) {
                        target.parentFile.mkdirs()
                        target.outputStream().use { zip.copyTo(it) }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } else if (docsRequired) {
            throw GradleException(
                "autojs.docs.required=true but Offline Documentation $docsVersion " +
                    "is not cached and auto-fetch is disabled. Drop " +
                    "-Pautojs.docs.fetch=false or pre-seed $docsCachedApk"
            )
        } else {
            // Explicit offline stub build: keep the entry point resolvable.
            File(docsRoot, "index.html").writeText(
                "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">" +
                    "<title>离线文档</title></head><body>" +
                    "<p>此构建未打包离线文档内容 (autojs.docs.fetch=false)。</p>" +
                    "</body></html>\n"
            )
        }

        // This fork's own OCR/YOLO/HID/IME pages.
        val ownTarget = File(docsRoot, "ocr-yolo-hid")
        ownTarget.mkdirs()
        docsOwnPages.listFiles { file -> file.isFile && file.extension == "html" }
            ?.forEach { page -> page.copyTo(File(ownTarget, page.name), overwrite = true) }

        // Link the fork pages from the sidebar of every official page.
        // The docs entry point is coverpage/overview, not index.html, so
        // patching only the index left the fork pages unreachable in the UI.
        // The sidebar (#column2) is display:none at phone widths, so also
        // inject into the visible content TOC (index.html 目录) after the
        // Overview entry; otherwise the link is invisible on the device.
        val navLink = "<li><a class=\"nav-ocrYoloHid\" href=\"ocr-yolo-hid/index.html\">" +
            "OCR / YOLO / HID / IME - 新增功能</a></li>\n"
        val tocLink = "<li><a href=\"ocr-yolo-hid/index.html\">" +
            "OCR / YOLO / HID / IME - 新增功能</a></li>\n"
        docsRoot.listFiles { file -> file.isFile && file.extension == "html" }
            ?.forEach { page ->
                var html = page.readText(Charsets.UTF_8)
                if (!html.contains("nav-ocrYoloHid") &&
                    html.contains("<li><a class=\"nav-overview")
                ) {
                    html = html.replaceFirst(
                        Regex("<li><a class=\"nav-overview[^\"]*\"[^<]*</a></li>\n"),
                        "$0$navLink",
                    )
                }
                val tocOverview =
                    "<li><a href=\"overview.html\">Overview - 综述</a></li>\n"
                if (html.contains(tocOverview) && !html.contains(tocLink)) {
                    html = html.replaceFirst(tocOverview, tocOverview + tocLink)
                }
                if (html != page.readText(Charsets.UTF_8)) {
                    page.writeText(html, Charsets.UTF_8)
                }
            }

        // Make the fork pages searchable: append entries to the offline
        // search index ([url, title, heading, text] tuples).
        val searchIndex = File(docsRoot, "assets/offline-search-index.js")
        if (searchIndex.isFile) {
            val indexJs = searchIndex.readText(Charsets.UTF_8)
            if (!indexJs.contains("ocr-yolo-hid/")) {
                fun jsonString(value: String): String = buildString {
                    append('"')
                    value.forEach { ch ->
                        when (ch) {
                            '"' -> append("\\\"")
                            '\\' -> append("\\\\")
                            '\n' -> append("\\n")
                            '\r' -> append("\\r")
                            '\t' -> append("\\t")
                            else -> if (ch < ' ') {
                                append("\\u%04x".format(ch.code))
                            } else {
                                append(ch)
                            }
                        }
                    }
                    append('"')
                }
                val entries = ownTarget.listFiles { file ->
                    file.isFile && file.extension == "html"
                }?.sortedBy { it.name }?.joinToString(",") { page ->
                    val html = page.readText(Charsets.UTF_8)
                    val title = Regex("<title>([^<]*)</title>")
                        .find(html)?.groupValues?.get(1)?.trim()
                        ?: page.nameWithoutExtension
                    val text = html
                        .replace(Regex("(?s)<style.*?</style>"), " ")
                        .replace(Regex("(?s)<script.*?</script>"), " ")
                        .replace(Regex("<[^>]+>"), " ")
                        .replace("&amp;", "&").replace("&lt;", "<")
                        .replace("&gt;", ">").replace("&quot;", "\"")
                        .replace(Regex("\\s+"), " ").trim()
                        .take(4000)
                    "[" + jsonString("ocr-yolo-hid/" + page.name) + "," +
                        jsonString(title) + "," + jsonString(title) + "," +
                        jsonString(text) + "]"
                }.orEmpty()
                val marker = "]}"
                val trimmed = indexJs.trimEnd().removeSuffix(";")
                if (entries.isNotEmpty() && trimmed.endsWith(marker)) {
                    searchIndex.writeText(
                        trimmed.removeSuffix(marker) + "," + entries + marker + ";\n",
                        Charsets.UTF_8,
                    )
                }
            }
        }

        // Contract inventory: every docs/ file, sorted, path \t size \t sha256.
        val inventory = StringBuilder()
        docsRoot.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(docsRoot).invariantSeparatorsPath to it }
            .sortedBy { it.first }
            .forEach { (path, file) ->
                val bytes = file.readBytes()
                inventory.append(path).append('\t')
                    .append(bytes.size).append('\t')
                    .append(sha256Hex(bytes)).append('\n')
            }
        File(docsGeneratedAssets, "offline-docs-inventory-v1.txt")
            .writeText(inventory.toString(), Charsets.UTF_8)
    }
}

android {
    namespace = "org.autojs.feature.docs"
    compileSdk = versions.sdkVersionCompile

    defaultConfig {
        minSdk = versions.sdkVersionMin
    }

    lint {
        targetSdk = versions.sdkVersionTarget
        abortOnError = false
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(docsGeneratedAssets)
        }
    }
}

tasks.configureEach {
    // Every consumer of the generated assets directory (asset merging, lint
    // model generation) must declare the dependency explicitly.
    if ((name.startsWith("merge") && name.endsWith("Assets")) ||
        name.contains("lint", ignoreCase = true)
    ) {
        dependsOn(prepareOfflineDocsAssets)
    }
}
