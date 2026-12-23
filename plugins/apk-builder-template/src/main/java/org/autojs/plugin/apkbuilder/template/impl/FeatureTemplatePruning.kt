package org.autojs.plugin.apkbuilder.template.impl

/**
 * Pruning plan that turns a superset feature template (the built-in
 * ocr-yolo-hid template, or any external template containing more than
 * the project ticks) into the ticked selection at packaging time
 * (docs/ocr-yolo-hid/PACKAGING.md section 9).
 *
 * Pure logic over feature ids ("ocr" / "yolo" / "hid" / "cloud") so it can be
 * unit-tested without Android and shared by the template plugin and
 * the in-process built-in builder (same sources, copied into the host
 * app flavor). The dex code of an unticked feature stays in the
 * package (it is small and shared); what is removed is everything
 * bulky or permission-bearing, and the runtime gate
 * (packaged project.json `features` intersected with BuildConfig)
 * makes unticked calls fail with FEATURE_NOT_INCLUDED instead of
 * crashing on a missing native library or model.
 *
 * zh-CN: 把超集模板 (本体内置全功能模板, 或含多于勾选功能的外置模板)
 * 在打包时裁剪到勾选组合的纯逻辑计划 (PACKAGING.md 第 9 节). 未勾选
 * 功能的 dex 代码保留 (体积小且共用), 删的是大体积与带权限的部分;
 * 运行时门控 (打包 project.json 的 features 与 BuildConfig 取交集)
 * 保证未勾选调用抛 FEATURE_NOT_INCLUDED, 而不是因缺 so/模型崩溃.
 */
internal object FeatureTemplatePruning {

    const val OCR = "ocr"
    const val YOLO = "yolo"
    const val HID = "hid"
    const val CLOUD = "cloud"

    /** Fixed templateId order (ocr, yolo, hid, cloud), as in ProjectFeatures. */
    val FEATURE_IDS = listOf(OCR, YOLO, HID, CLOUD)

    /** NCNN runtime shared by OCR and YOLO, one per ABI directory. */
    const val NCNN_LIBRARY = "libautojs_ncnn.so"

    /** OCR model assets (det/rec/keys/model.json) inside the template. */
    const val OCR_MODEL_ASSETS_DIR = "assets/models/ocr"

    /**
     * Bluetooth permissions that only the HID ble transport needs.
     * Mirrors AndroidManifest-ble.xml / AndroidManifest-no-ble.xml and
     * ProjectFeatures.additionalPermissions().
     */
    val BLUETOOTH_PERMISSIONS = listOf(
        "android.permission.BLUETOOTH_SCAN",
        "android.permission.BLUETOOTH_CONNECT",
        "android.permission.BLUETOOTH_ADVERTISE",
        "android.permission.BLUETOOTH",
        "android.permission.BLUETOOTH_ADMIN",
    )

    val BLUETOOTH_USES_FEATURES = listOf("android.hardware.bluetooth_le")

    /** Manifest components that only exist for HID. */
    val HID_COMPONENTS = listOf(
        "org.autojs.autojs.runtime.api.modules.feature.HidConnectionActivity",
        "org.autojs.autojs.runtime.api.modules.feature.HidAccessoryReceiver",
    )

    /**
     * Manifest components that only exist for cloud control: the
     * foreground service, the boot receiver and the settings page.
     * Unticked cloud removes all three, so a pruned package can never
     * auto-connect or be remote-controlled. The cloud permissions
     * (FOREGROUND_SERVICE / RECEIVE_BOOT_COMPLETED / WAKE_LOCK /
     * INTERNET) are shared with base runtime features already in the
     * template manifest and are never pruned, same rule as INTERNET
     * for HID network.
     */
    val CLOUD_COMPONENTS = listOf(
        "org.autojs.feature.cloud.CloudService",
        "org.autojs.feature.cloud.CloudBootReceiver",
        "org.autojs.feature.cloud.CloudSettingsActivity",
    )

    data class Plan(
        /** Ticked feature ids, in templateId order. */
        val enabled: List<String>,
        /** Output template id of the pruned package ("none" when empty). */
        val templateId: String,
        /** Delete lib/<abi>/libautojs_ncnn.so for every ABI. */
        val removeNcnnLibrary: Boolean,
        /** Delete assets/models/ocr recursively. */
        val removeOcrModelAssets: Boolean,
        /** uses-permission names to drop from the output manifest. */
        val removePermissions: List<String>,
        /** uses-feature names to drop from the output manifest. */
        val removeUsesFeatures: List<String>,
        /** Component class names to drop from the output manifest. */
        val removeComponents: List<String>,
    ) {
        /** True when the plan removes anything at all. */
        val prunesAnything: Boolean
            get() = removeNcnnLibrary || removeOcrModelAssets ||
                removePermissions.isNotEmpty() || removeUsesFeatures.isNotEmpty() ||
                removeComponents.isNotEmpty()
    }

    /**
     * @param enabled ticked feature ids (unknown ids are ignored)
     * @param hidBleTransport whether the HID selection includes the ble
     *   transport; Bluetooth declarations are pruned when HID is unticked
     *   or ticked without ble, matching the 8-template matrix rule that a
     *   template without ble ships without any Bluetooth permission.
     * @param projectDeclaredPermissions permissions the project itself
     *   declares in project.json; those are never pruned (a script may
     *   use the upstream Bluetooth API without ticking HID), and generic
     *   permissions such as INTERNET are never in the removal list.
     */
    fun plan(
        enabled: Collection<String>,
        hidBleTransport: Boolean,
        projectDeclaredPermissions: Collection<String> = emptyList(),
    ): Plan {
        val ticked = FEATURE_IDS.filter { it in enabled }
        val ocr = OCR in ticked
        val yolo = YOLO in ticked
        val hid = HID in ticked
        val cloud = CLOUD in ticked
        val bluetoothNeeded = hid && hidBleTransport
        return Plan(
            enabled = ticked,
            templateId = ticked.joinToString("-").ifEmpty { "none" },
            // NCNN is shared: it goes only when neither consumer is ticked.
            removeNcnnLibrary = !ocr && !yolo,
            // OCR models go whenever OCR is unticked (YOLO-only included).
            // YOLO weights are not built into the template, so ticking
            // only OCR keeps ncnn + OCR models and stays close to the
            // full-template size.
            removeOcrModelAssets = !ocr,
            removePermissions = if (bluetoothNeeded) {
                emptyList()
            } else {
                BLUETOOTH_PERMISSIONS.filter { it !in projectDeclaredPermissions }
            },
            removeUsesFeatures = if (bluetoothNeeded) emptyList() else BLUETOOTH_USES_FEATURES,
            removeComponents = (if (hid) emptyList() else HID_COMPONENTS) +
                (if (cloud) emptyList() else CLOUD_COMPONENTS),
        )
    }
}
