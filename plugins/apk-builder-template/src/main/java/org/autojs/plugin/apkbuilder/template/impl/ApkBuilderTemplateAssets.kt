package org.autojs.plugin.apkbuilder.template.impl

/**
 * Asset layout of the inrt Runtime Kit and the template package name, shared
 * by the standalone APK Builder plugin and by the host app, which compiles
 * the builder implementation in-process and embeds the same Runtime Kit
 * under assets/runtime-kit/ (docs/ocr-yolo-hid/PACKAGING.md section 8).
 * Kept free of the plugin's R / BuildConfig so the host flavor can compile
 * this file as-is.
 *
 * zh-CN: inrt Runtime Kit 的 assets 布局与模板包名, 由独立 APK Builder
 * 插件与宿主应用共用; 宿主把 builder 实现同进程编译进来, 并把同一份
 * Runtime Kit 内置到 assets/runtime-kit/ 下. 本文件不引用插件的
 * R / BuildConfig, 宿主风味可原样编译.
 */
object ApkBuilderTemplateAssets {

    const val TEMPLATE_PACKAGE_NAME = "org.autojs.autojs6.inrt"
    const val RUNTIME_KIT_JSON_ASSET = "runtime-kit/runtime-kit.json"
    const val TEMPLATE_APK_ASSET = "runtime-kit/template.apk"

    /**
     * R8-obfuscated twin of [TEMPLATE_APK_ASSET] (antifingerprint switch,
     * docs/ocr-yolo-hid/PACKAGING-ANTIFINGERPRINT-DESIGN.md). Present in
     * the universal Runtime Kit only; a kit without it must fail the
     * build when the switch is on, never silently use the plain template.
     */
    const val TEMPLATE_OBFUSCATED_APK_ASSET = "runtime-kit/template-obfuscated.apk"
    const val DEFAULT_KEY_STORE_ASSET = "runtime-kit/default_key_store.bks"
    const val TEMPLATE_SHA256_ASSET = "runtime-kit/template.apk.sha256"
}
