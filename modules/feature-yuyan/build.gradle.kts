import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

plugins {
    id("org.autojs.build.versions")
    id("org.autojs.build.jvm-convention")
    id("com.android.library")
    id("com.google.devtools.ksp")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.parcelize")
}

// Vendored Yuyan IME (语燕输入法) replacing the former Trime module.
// Source: Z999-999-999/YuyanIme-android, branch feat/slim-apk,
// commit e9fcd580f141c38a4c13a915a6e8b3c803739471 (imesdk), with the
// host-integration transforms documented in README.md. Package names stay
// com.yuyan.*; the host applicationId is untouched.
//
// Binaries cannot travel through this repo's text-only push path, so the
// three binary artifacts live in payload/ as base64 text parts and are
// decoded + SHA256-verified at build time into generated dirs:
//   pinyin.table.bin.xz  pruned dictionary (20,556,660 bytes unpacked),
//                        regenerated with native/tools/prune_pinyin_dict.cc
//   rime-assets.zip      remaining rime assets (final .xz/yaml form)
//                        + res/raw keypress sounds
//   libyuyanime-<abi>.so.gz  self-built librime JNI for every ABI the app
//                        splits ship (arm64-v8a, armeabi-v7a, x86, x86_64;
//                        the upstream prebuilt .so has a package-name check
//                        and cannot run under the host applicationId)
// Regeneration steps and hashes: payload/README.md.
val payloadDir = layout.projectDirectory.dir("payload")
val generatedAssets = layout.buildDirectory.dir("generated/yuyanAssets")
val generatedRes = layout.buildDirectory.dir("generated/yuyanRes")
val generatedJniLibs = layout.buildDirectory.dir("generated/yuyanJniLibs")

// SHA256 of the decoded payload artifacts (see payload/README.md).
val pinyinTableXzSha256 = "d8131b3b30c21d60d7eabd084f5eee156db4e4fda29a893d28ef4f8938548fc1"
val rimeAssetsZipSha256 = "13f7f2636d704e751537ea4249fce68474f25bf865422162558e8742b4e6f29e"
val yuyanSoSha256 = mapOf(
    "arm64-v8a" to "b3dde3de1fc07d3afee032854dc67cfe00630bdc93171c217b8ebf20bd8190f1",
    "armeabi-v7a" to "5c1a869f284e556f7b05541247cf53ec7a4e14d15777ae49823ee723d7be9b0e",
    "x86" to "4a2ae4dc5548881d1b16eb822da4ce2fe3878e7b7fc4a822f129ee83664113df",
    "x86_64" to "9c2063d5766b1a9518e41247ff449d74b64d0729b3a0fd1e654e1b6d47606e3e",
)

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

fun decodePayloadParts(prefix: String): ByteArray {
    val parts = payloadDir.asFile.listFiles { f -> f.name.startsWith("$prefix.b64.part") }
        ?.sortedBy { it.name }
        .orEmpty()
    check(parts.isNotEmpty()) { "Missing payload parts for $prefix in $payloadDir" }
    val text = buildString { parts.forEach { append(it.readText()) } }
        .replace(Regex("\\s"), "")
    return Base64.getDecoder().decode(text)
}

val prepareYuyanPayload by tasks.registering {
    group = "build"
    description = "Decode base64 Yuyan payload (dictionary, rime assets, .so) with SHA256 verification"
    inputs.dir(payloadDir)
    outputs.dirs(generatedAssets, generatedRes, generatedJniLibs)
    doLast {
        val assetsDir = generatedAssets.get().asFile
        val resDir = generatedRes.get().asFile
        val jniDir = generatedJniLibs.get().asFile
        listOf(assetsDir, resDir, jniDir).forEach { it.deleteRecursively(); it.mkdirs() }

        // Pruned pinyin dictionary, already XZ-compressed for packaging;
        // RimeDataInstaller decompresses on first install.
        val pinyinXz = decodePayloadParts("pinyin.table.bin.xz")
        check(sha256Hex(pinyinXz) == pinyinTableXzSha256) {
            "pinyin.table.bin.xz SHA256 mismatch (payload corrupted or stale)"
        }
        val pinyinDest = File(assetsDir, "rime/build/pinyin.table.bin.xz")
        pinyinDest.parentFile.mkdirs()
        pinyinDest.writeBytes(pinyinXz)

        // Remaining rime assets in final form + keypress sounds.
        val zipBytes = decodePayloadParts("rime-assets.zip")
        check(sha256Hex(zipBytes) == rimeAssetsZipSha256) {
            "rime-assets.zip SHA256 mismatch (payload corrupted or stale)"
        }
        ZipInputStream(zipBytes.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val target = when {
                        entry.name.startsWith("rime/") -> File(assetsDir, entry.name)
                        entry.name.startsWith("raw/") -> File(resDir, entry.name)
                        else -> throw GradleException("Unexpected rime-assets entry: ${entry.name}")
                    }
                    check(target.canonicalPath.startsWith(assetsDir.canonicalPath) ||
                        target.canonicalPath.startsWith(resDir.canonicalPath)) {
                        "Zip entry escapes output dir: ${entry.name}"
                    }
                    target.parentFile.mkdirs()
                    target.outputStream().use { zip.copyTo(it) }
                }
                entry = zip.nextEntry
            }
        }

        // Self-built librime JNI for every shipped ABI, so the keyboard
        // works in the armeabi-v7a/x86/x86_64 splits and universal too.
        val soSizes = yuyanSoSha256.map { (abi, expectedSha256) ->
            val soGz = decodePayloadParts("libyuyanime-$abi.so.gz")
            val soBytes = GZIPInputStream(soGz.inputStream()).use { it.readBytes() }
            check(sha256Hex(soBytes) == expectedSha256) {
                "libyuyanime.so ($abi) SHA256 mismatch (payload corrupted or stale)"
            }
            val soDest = File(jniDir, "$abi/libyuyanime.so")
            soDest.parentFile.mkdirs()
            soDest.writeBytes(soBytes)
            "$abi=${soBytes.size} B"
        }
        logger.lifecycle(
            "Yuyan payload ready: pinyin.table.bin.xz ${pinyinXz.size} B, " +
                "libyuyanime.so ${soSizes.joinToString()}"
        )
    }
}

android {
    namespace = "com.yuyan.imemodule"
    compileSdk = versions.sdkVersionCompile

    defaultConfig {
        minSdk = versions.sdkVersionMin
        // Used by UserDataBackupManager; fixed for reproducible builds.
        buildConfigField("String", "versionName", "\"20261229\"")
        // JNI class-name keeps must reach the host when it minifies.
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            resValue("string", "yuyan_app_name", "@string/ime_yuyan_name")
            resValue("drawable", "yuyan_app_icon", "@drawable/ic_sdk_launcher")
        }
        debug {
            resValue("string", "yuyan_app_name", "@string/ime_yuyan_name_debug")
            resValue("drawable", "yuyan_app_icon", "@drawable/ic_sdk_launcher_debug")
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
        resValues = true
    }

    androidResources {
        // Dictionary .xz assets are already strongly compressed.
        noCompress += "xz"
    }

    sourceSets {
        getByName("main") {
            // Plain Files, not Providers: AGP disallows Provider instances
            // in the SourceSet API. Task wiring is explicit below.
            assets.srcDirs(generatedAssets.get().asFile)
            res.srcDirs("src/main/res", generatedRes.get().asFile)
            jniLibs.srcDirs(generatedJniLibs.get().asFile)
        }
    }

    lint {
        targetSdk = versions.sdkVersionTarget
        abortOnError = false
    }

    packaging {
        resources { excludes += setOf("/META-INF/*.version", "/META-INF/androidx/**") }
    }
}

tasks.matching {
    it.name == "preBuild" ||
        (it.name.startsWith("merge") && it.name.endsWith("Assets")) ||
        (it.name.startsWith("merge") && it.name.endsWith("JniLibFolders")) ||
        (it.name.startsWith("merge") && it.name.endsWith("Resources")) ||
        (it.name.startsWith("package") && it.name.endsWith("Resources"))
}.configureEach { dependsOn(prepareYuyanPayload) }

dependencies {
    // Versions as pinned by Yuyan imesdk (feat/slim-apk); host-wide forced
    // versions (coroutines/serialization) already match these.
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.recyclerview:recyclerview:1.2.1")
    implementation("androidx.constraintlayout:constraintlayout:2.2.2")
    implementation("com.google.android.material:material:1.14.0")
    implementation("com.google.android.flexbox:flexbox:3.0.0")
    implementation("androidx.emoji2:emoji2:1.6.0")
    implementation("androidx.emoji2:emoji2-views:1.6.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.navigation:navigation-fragment-ktx:2.9.8")
    implementation("androidx.navigation:navigation-ui-ktx:2.9.8")
    implementation("com.louiscad.splitties:splitties-resources:3.0.0")
    implementation("com.louiscad.splitties:splitties-views-dsl-recyclerview:3.0.0")
    implementation("com.louiscad.splitties:splitties-views-dsl-constraintlayout:3.0.0")
    implementation("com.louiscad.splitties:splitties-views-dsl-appcompat:3.0.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("org.tukaani:xz:1.10")
    implementation("androidx.room:room-runtime:2.7.0")
    implementation("androidx.room:room-ktx:2.7.0")
    ksp("androidx.room:room-compiler:2.7.0")
}
