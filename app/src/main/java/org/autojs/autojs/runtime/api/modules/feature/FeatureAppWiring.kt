package org.autojs.autojs.runtime.api.modules.feature

import org.autojs.autojs.runtime.ScriptRuntime
import org.autojs.autojs6.BuildConfig
import org.autojs.feature.api.Feature
import org.autojs.feature.api.FeatureGate
import org.autojs.feature.api.FeatureRegistry
import org.autojs.feature.api.ProjectFeatures
import org.autojs.feature.bridge.FeatureBridge
import org.autojs.feature.bridge.FeatureBridgeConfig
import org.autojs.feature.bridge.HidInitConfig
import org.autojs.feature.bridge.HidTouchPointInput
import org.autojs.feature.bridge.HidTransportFactory
import org.autojs.feature.bridge.HidTransportHandle
import org.autojs.feature.bridge.ImeProvider
import org.autojs.feature.bridge.OcrProvider
import org.autojs.feature.bridge.YoloProvider
import org.autojs.feature.hid.AndroidBleGattChannelOpener
import org.autojs.feature.hid.BleHidOptions
import org.autojs.feature.hid.BleHidTransport
import org.autojs.feature.hid.HidConfig
import org.autojs.feature.hid.HidScreenInfo as HidTransportScreenInfo
import org.autojs.feature.hid.HidTouchPoint
import org.autojs.feature.hid.HidTransport
import org.autojs.feature.hid.HidTransportType
import org.autojs.feature.hid.NetworkHidOptions
import org.autojs.feature.hid.NetworkHidTransport
import org.autojs.feature.hid.UsbAccessoryChannelOpener
import org.autojs.feature.hid.UsbHidOptions
import org.autojs.feature.hid.UsbHidTransport
import org.autojs.feature.ocr.OcrEngine
import org.autojs.feature.yolo.YoloEngine

/**
 * App-layer wiring of the selectable feature packs into one script runtime.
 *
 * The build selection comes from BuildConfig.FEATURE_OCR/YOLO/HID/CLOUD,
 * generated from the same source that switches the Gradle
 * dependencies: the host app flavor packages all three (本体开发全开),
 * an inrt template built for one tick combination packages only the
 * ticked ones (-Pfeature.* at template build time, default none) and
 * compiles against the rest.
 *
 * A packaged app built from a superset template (the built-in
 * ocr-yolo-hid template pruned at packaging time, PACKAGING.md
 * section 9) has every BuildConfig flag on but the unticked native
 * libraries / model assets / permissions removed, so availability is
 * additionally gated on the selection recorded in the packaged
 * assets/project/project.json: effective = BuildConfig ∩ ticked
 * ([FeatureGate]). The host app records no selection and is
 * unaffected. Registry, providers and dependencies therefore always
 * agree, and `features.isAvailable(...)` tells the truth in every
 * build: an unticked or unpackaged feature has no provider wired and
 * the bridge throws FEATURE_NOT_INCLUDED on first use.
 *
 * installOcrGlobal = false: upstream already owns the `ocr` global;
 * `ocr.newOcr()` is added to the upstream OcrModule and forwards to
 * `runtime.featureGlobals.ocr` (see PLAN.md, ocr naming conflict).
 */
object FeatureAppWiring {

    /**
     * Bridge for the in-app HID settings page. Shares the process-wide
     * session slot with script hidEvent (see HidBridge.SharedSession),
     * so app-side and script-side status always agree.
     */
    fun createHidBridge(): org.autojs.feature.bridge.HidBridge {
        val selection = packagedSelection()
        val effective = effectiveFeatures(selection)
        if (Feature.HID in effective) FeatureRegistry.register(Feature.HID)
        return org.autojs.feature.bridge.HidBridge(
            FeatureBridgeConfig(
                hidTransportFactory = if (BuildConfig.FEATURE_HID && Feature.HID in effective) {
                    AppHidTransportFactory
                } else {
                    null
                },
                hidTransports = effectiveHidTransports(selection, Feature.HID in effective),
                screenInfoProvider = { readDisplayGeometry() },
                installOcrGlobal = false,
            ),
        )
    }

    /** Features this build was compiled with (template / host selection). */
    private fun buildIncludedFeatures(): Set<Feature> = buildSet {
        if (BuildConfig.FEATURE_OCR) add(Feature.OCR)
        if (BuildConfig.FEATURE_YOLO) add(Feature.YOLO)
        if (BuildConfig.FEATURE_HID) add(Feature.HID)
        if (BuildConfig.FEATURE_CLOUD) add(Feature.CLOUD)
    }

    /**
     * True when [feature] survives the packaged-app gate
     * (BuildConfig ∩ ticked selection). Used by drawer / inrt
     * settings entries to hide themselves in unticked packages.
     */
    fun isFeatureEffective(feature: Feature): Boolean =
        feature in effectiveFeatures(packagedSelection())

    /**
     * Effective feature ids in templateId order, reported as cloud
     * registration capabilities and used for requires prechecks.
     */
    fun effectiveFeatureIds(): List<String> {
        val effective = effectiveFeatures(packagedSelection())
        effective.forEach { FeatureRegistry.register(it) }
        return Feature.entries.filter { it in effective }.map { it.id }
    }

    /**
     * Selection recorded in the packaged project.json, or null in the
     * host app / legacy packaged apps (no gate). Never throws: without
     * an application context yet there is nothing to gate on.
     */
    private fun packagedSelection(): ProjectFeatures? = runCatching {
        PackagedFeatureSelection.load(ScriptRuntime.applicationContext)
    }.getOrNull()

    private fun effectiveFeatures(selection: ProjectFeatures?): Set<Feature> =
        FeatureGate.effectiveFeatures(buildIncludedFeatures(), selection)

    private fun effectiveHidTransports(
        selection: ProjectFeatures?,
        hidEffective: Boolean,
    ): Set<String> = FeatureGate.effectiveHidTransports(
        buildTransports = BuildConfig.FEATURE_HID_TRANSPORTS
            .split(",").filter { it.isNotEmpty() }.toSet(),
        packagedSelection = selection,
        hidEffective = hidEffective,
    )

    /** One Globals per ScriptRuntime; HID state is therefore per-script. */
    fun createGlobals(runtime: ScriptRuntime): FeatureBridge.Globals {
        val selection = packagedSelection()
        val effective = effectiveFeatures(selection)
        effective.forEach { FeatureRegistry.register(it) }
        // Script-facing instance wrappers (Rhino reflection cannot drive
        // the raw engines: NativeObject config, images-result Bitmap,
        // config map vs YoloConfig, List<result> shape, missing instance
        // getDefaultConfig). Tracked so script stop releases instances
        // the script forgot (ScriptRuntime exit steps).
        val instances = FeatureScriptInstances.registryFor(runtime)
        return FeatureBridge.Globals(
            FeatureBridgeConfig(
                // Unpackaged or unticked (pruned superset template):
                // provider stays null. The BuildConfig constant stays
                // the first operand: unpackaged means the engine class
                // is compileOnly in this flavor, i.e. absent from the
                // APK, and the constant guard keeps that branch (and
                // its class references) from ever being taken.
                ocrProvider = if (BuildConfig.FEATURE_OCR && Feature.OCR in effective) {
                    OcrProvider {
                        instances.track(OcrScriptInstance(OcrEngine(ScriptRuntime.applicationContext)))
                    }
                } else {
                    null
                },
                yoloProvider = if (BuildConfig.FEATURE_YOLO && Feature.YOLO in effective) {
                    YoloProvider {
                        instances.track(
                            YoloScriptInstance(YoloEngine()) { runtime.files.path(it) },
                        )
                    }
                } else {
                    null
                },
                hidTransportFactory = if (BuildConfig.FEATURE_HID && Feature.HID in effective) {
                    AppHidTransportFactory
                } else {
                    null
                },
                // Same -Pfeature.hid.transports selection that trimmed
                // the manifest permissions, intersected with the ticked
                // transports of a pruned superset template; empty when
                // HID is unpackaged or unticked.
                hidTransports = effectiveHidTransports(selection, Feature.HID in effective),
                screenInfoProvider = { readDisplayGeometry() },
                imeProvider = AppImeProvider,
                installOcrGlobal = false,
                // Live cloud task for the `cloud` global; null outside
                // cloud tasks (placeholder behavior in CloudBridge).
                // Guarded so unticked templates never resolve
                // feature-cloud classes through CloudAppWiring.
                cloudTaskProvider = if (BuildConfig.FEATURE_CLOUD) {
                    { CloudAppWiring.currentTaskHandle() }
                } else {
                    null
                },
            ),
        )
    }
}

/** Built-in dual-mode IME (feature-ime), always packaged. */
private object AppImeProvider : ImeProvider {
    private val context get() = ScriptRuntime.applicationContext
    override fun setScriptMode(enabled: Boolean): Boolean =
        org.autojs.feature.ime.ImeController.setScriptMode(context, enabled)
    override fun isScriptMode(): Boolean =
        org.autojs.feature.ime.ImeController.isScriptMode(context)
    // Script-facing: true when ANY AutoJs IME is default, because
    // ime.inputText bridges across packages in that case.
    override fun isDefaultIme(): Boolean =
        org.autojs.feature.ime.ImeController.isAnyAutoJsDefaultIme(context)
    override fun inputText(text: String): Boolean =
        org.autojs.feature.ime.ImeController.inputText(context, text)
    override fun pressEnter(): Boolean =
        org.autojs.feature.ime.ImeController.pressEnter(context)
    override fun pressDelete(): Boolean =
        org.autojs.feature.ime.ImeController.pressDelete(context)
    override fun pressKey(keyCode: Int): Boolean =
        org.autojs.feature.ime.ImeController.pressKey(context, keyCode)
    override fun clearText(): Boolean =
        org.autojs.feature.ime.ImeController.clearText(context)
    override fun getErrorMsg(): String? =
        org.autojs.feature.ime.ImeController.getErrorMsg()
}

/**
 * "network" -> NetworkHidTransport (WS to the Ubuntu host),
 * "usb" -> UsbHidTransport (NDJSON on the AOA accessory stream, same
 * protocol; only opens the stream, never switches accessory mode),
 * "ble" -> BleHidTransport (GATT client to a BLE HID box / hid-host
 * serve-ble, same NDJSON protocol chunked to the MTU), else -> null.
 */
private object AppHidTransportFactory : HidTransportFactory {
    override fun create(transport: String): HidTransportHandle? = when (transport) {
        "network" -> HidTransportHandleAdapter { config ->
            NetworkHidTransport(
                NetworkHidOptions(
                    token = config.token,
                    screenWidth = config.screenWidth,
                    screenHeight = config.screenHeight,
                    orientation = config.orientation,
                    screenInfo = HidTransportScreenInfo(
                        width = config.screenWidth,
                        height = config.screenHeight,
                        densityDpi = config.densityDpi,
                        statusBarHeight = config.statusBarHeight,
                        navigationBarHeight = config.navigationBarHeight,
                        rotation = config.rotation,
                    ),
                    offsetX = config.offsetX,
                    offsetY = config.offsetY,
                    deviceId = config.deviceId,
                    hardwareId = config.hardwareId,
                    autoReconnect = config.autoReconnect,
                ),
            )
        }
        "usb" -> HidTransportHandleAdapter { config ->
            UsbHidTransport(
                opener = UsbAccessoryChannelOpener(ScriptRuntime.applicationContext),
                options = UsbHidOptions(
                    screenWidth = config.screenWidth,
                    screenHeight = config.screenHeight,
                    orientation = config.orientation,
                    screenInfo = HidTransportScreenInfo(
                        width = config.screenWidth,
                        height = config.screenHeight,
                        densityDpi = config.densityDpi,
                        statusBarHeight = config.statusBarHeight,
                        navigationBarHeight = config.navigationBarHeight,
                        rotation = config.rotation,
                    ),
                    offsetX = config.offsetX,
                    offsetY = config.offsetY,
                    deviceId = config.deviceId,
                    hardwareId = config.hardwareId,
                ),
            )
        }
        "ble" -> HidTransportHandleAdapter { config ->
            BleHidTransport(
                opener = AndroidBleGattChannelOpener(
                    ScriptRuntime.applicationContext,
                    autoReconnect = config.autoReconnect,
                ),
                options = BleHidOptions(
                    screenWidth = config.screenWidth,
                    screenHeight = config.screenHeight,
                    orientation = config.orientation,
                    screenInfo = HidTransportScreenInfo(
                        width = config.screenWidth,
                        height = config.screenHeight,
                        densityDpi = config.densityDpi,
                        statusBarHeight = config.statusBarHeight,
                        navigationBarHeight = config.navigationBarHeight,
                        rotation = config.rotation,
                    ),
                    offsetX = config.offsetX,
                    offsetY = config.offsetY,
                    deviceId = config.deviceId,
                    hardwareId = config.hardwareId,
                    autoReconnect = config.autoReconnect,
                ),
            )
        }
        else -> null
    }
}

/**
 * Adapts feature-hid's HidTransport to the bridge's HidTransportHandle.
 * The transport is created inside connect() because NetworkHidOptions
 * (token / screen size / autoReconnect) only exist once the script's
 * init config is parsed.
 */
private class HidTransportHandleAdapter(
    private val createTransport: (HidInitConfig) -> HidTransport,
) : HidTransportHandle {

    @Volatile
    private var transport: HidTransport? = null

    override val isConnected: Boolean get() = transport?.isConnected == true

    override val isReconnecting: Boolean get() = transport?.isReconnecting == true

    override val lastError: String? get() = transport?.lastError

    override fun connect(config: HidInitConfig): Boolean {
        val created = createTransport(config)
        transport = created
        return created.connect(
            HidConfig(
                transport = when (config.transport) {
                    "ble" -> HidTransportType.BLE
                    "usb" -> HidTransportType.USB
                    else -> HidTransportType.NETWORK
                },
                deviceName = config.deviceName,
                centerUrl = config.centerUrl,
                timeoutMs = config.timeoutMs,
            ),
        )
    }

    override fun close(): Boolean = transport?.close() ?: true

    override fun setOffset(offsetX: Int, offsetY: Int): Boolean =
        transport?.setOffset(offsetX, offsetY) ?: false

    override fun clickPoint(x: Int, y: Int): Boolean = transport?.clickPoint(x, y) ?: false

    override fun doubleClickPoint(x: Int, y: Int): Boolean = transport?.doubleClickPoint(x, y) ?: false

    override fun press(x: Int, y: Int, delayMs: Long): Boolean = transport?.press(x, y, delayMs) ?: false

    override fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        transport?.swipe(x1, y1, x2, y2, durationMs) ?: false

    override fun multiTouch(points: List<HidTouchPointInput>, timeoutMs: Long): Boolean =
        transport?.multiTouch(
            points.map { HidTouchPoint(it.action, it.x, it.y, it.pointer, it.delayMs) },
            timeoutMs,
        ) ?: false

    override fun touchDown(x: Int, y: Int): Boolean = transport?.touchDown(x, y) ?: false

    override fun touchMove(x: Int, y: Int): Boolean = transport?.touchMove(x, y) ?: false

    override fun touchUp(x: Int, y: Int): Boolean = transport?.touchUp(x, y) ?: false

    // Key input reroutes to the ime channel: the HID keyboard
    // interface was removed host-side so the accessory never
    // enumerates as a hard keyboard (hard-keyboard state changes
    // trigger relaunchIME, which kills the default IME's whole
    // package).  hidEvent API is unchanged; only touch commands
    // still travel to the host.  Requires this app's IME as default,
    // same as ime.* (cross-package bridge included).
    override fun home(): Boolean =
        org.autojs.feature.ime.ImeController.pressKey(
            ScriptRuntime.applicationContext, android.view.KeyEvent.KEYCODE_HOME)

    override fun back(): Boolean =
        org.autojs.feature.ime.ImeController.pressKey(
            ScriptRuntime.applicationContext, android.view.KeyEvent.KEYCODE_BACK)

    override fun recents(): Boolean =
        org.autojs.feature.ime.ImeController.pressKey(
            ScriptRuntime.applicationContext, android.view.KeyEvent.KEYCODE_APP_SWITCH)

    override fun openNotification(): Boolean = transport?.openNotification() ?: false

    override fun keyPress(modifier: String, keyCode: Int): Boolean {
        val mods = modifier.lowercase().split("+").map { it.trim() }
            .filter { it.isNotEmpty() }
        // System-level combos (ctrl/alt/meta) have no ime equivalent;
        // dropped with the HID keyboard interface by design.
        if (mods.any { it in setOf("ctrl", "control", "alt", "meta", "win", "cmd", "lgui", "rgui", "lctrl", "rctrl", "lalt", "ralt") }) {
            return false
        }
        val ctx = ScriptRuntime.applicationContext
        if ("shift" in mods || "lshift" in mods || "rshift" in mods) {
            hidUsageToChar(keyCode)?.let { ch ->
                return org.autojs.feature.ime.ImeController.inputText(
                    ctx, ch.uppercase())
            }
        }
        val androidCode = hidUsageToAndroidKeyCode(keyCode) ?: return false
        return org.autojs.feature.ime.ImeController.pressKey(ctx, androidCode)
    }

    override fun keyPressChar(modifier: String, char: String): Boolean {
        if (char.length != 1) return false
        val mods = modifier.lowercase()
        if (listOf("ctrl", "alt", "meta", "win", "cmd").any { it in mods }) {
            return false
        }
        val text = if ("shift" in mods) char.uppercase() else char
        return org.autojs.feature.ime.ImeController.inputText(
            ScriptRuntime.applicationContext, text)
    }

    override fun stopAll(): Boolean = transport?.stopAll() ?: true
}

/**
 * Real display geometry for HID auto-calibration.
 *
 * Must NOT use DisplayMetrics.widthPixels/heightPixels: that is the
 * usable app area (navigation bar excluded), while screenshots and
 * HID touch coordinates cover the full real display. Reporting the
 * usable height made the host map Y over too small a denominator, so
 * taps landed progressively below the target towards the bottom edge.
 */
private fun readDisplayGeometry(): org.autojs.feature.bridge.HidScreenInfo? {
    val context = ScriptRuntime.applicationContext
    val wm = context.getSystemService(android.content.Context.WINDOW_SERVICE)
        as? android.view.WindowManager ?: return null
    val metrics = context.resources.displayMetrics
    // Rotation via DisplayManager: applicationContext is not a visual
    // context, so context.display throws UnsupportedOperationException
    // on API 30+, which the bridge swallowed and hello reported 0x0.
    val rotation = runCatching {
        val dm = context.getSystemService(android.content.Context.DISPLAY_SERVICE)
            as? android.hardware.display.DisplayManager
        dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation ?: 0
    }.getOrDefault(0)
    val (realW, realH) = if (android.os.Build.VERSION.SDK_INT >= 30) {
        val bounds = wm.maximumWindowMetrics.bounds
        bounds.width() to bounds.height()
    } else {
        @Suppress("DEPRECATION")
        val display = wm.defaultDisplay
        val size = android.graphics.Point()
        @Suppress("DEPRECATION")
        display.getRealSize(size)
        size.x to size.y
    }
    if (realW <= 1 || realH <= 1) return null
    fun dimen(name: String): Int {
        val id = context.resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else 0
    }
    return org.autojs.feature.bridge.HidScreenInfo(
        width = realW,
        height = realH,
        densityDpi = metrics.densityDpi,
        statusBarHeight = dimen("status_bar_height"),
        navigationBarHeight = dimen("navigation_bar_height"),
        rotation = rotation,
    )
}

/** HID usage id (page 0x07) -> Android KeyEvent keycode, for the
 *  hidEvent keyPress reroute onto ime.pressKey. */
private fun hidUsageToAndroidKeyCode(usage: Int): Int? = when (usage) {
    in 4..29 -> android.view.KeyEvent.KEYCODE_A + (usage - 4)
    in 30..38 -> android.view.KeyEvent.KEYCODE_1 + (usage - 30)
    39 -> android.view.KeyEvent.KEYCODE_0
    40 -> android.view.KeyEvent.KEYCODE_ENTER
    41 -> android.view.KeyEvent.KEYCODE_ESCAPE
    42 -> android.view.KeyEvent.KEYCODE_DEL
    43 -> android.view.KeyEvent.KEYCODE_TAB
    44 -> android.view.KeyEvent.KEYCODE_SPACE
    45 -> android.view.KeyEvent.KEYCODE_MINUS
    46 -> android.view.KeyEvent.KEYCODE_EQUALS
    47 -> android.view.KeyEvent.KEYCODE_LEFT_BRACKET
    48 -> android.view.KeyEvent.KEYCODE_RIGHT_BRACKET
    49 -> android.view.KeyEvent.KEYCODE_BACKSLASH
    51 -> android.view.KeyEvent.KEYCODE_SEMICOLON
    52 -> android.view.KeyEvent.KEYCODE_APOSTROPHE
    53 -> android.view.KeyEvent.KEYCODE_GRAVE
    54 -> android.view.KeyEvent.KEYCODE_COMMA
    55 -> android.view.KeyEvent.KEYCODE_PERIOD
    56 -> android.view.KeyEvent.KEYCODE_SLASH
    57 -> android.view.KeyEvent.KEYCODE_CAPS_LOCK
    in 58..69 -> android.view.KeyEvent.KEYCODE_F1 + (usage - 58)
    70 -> android.view.KeyEvent.KEYCODE_SYSRQ
    71 -> android.view.KeyEvent.KEYCODE_SCROLL_LOCK
    72 -> android.view.KeyEvent.KEYCODE_BREAK
    73 -> android.view.KeyEvent.KEYCODE_INSERT
    74 -> android.view.KeyEvent.KEYCODE_MOVE_HOME
    75 -> android.view.KeyEvent.KEYCODE_PAGE_UP
    76 -> android.view.KeyEvent.KEYCODE_FORWARD_DEL
    77 -> android.view.KeyEvent.KEYCODE_MOVE_END
    78 -> android.view.KeyEvent.KEYCODE_PAGE_DOWN
    79 -> android.view.KeyEvent.KEYCODE_DPAD_RIGHT
    80 -> android.view.KeyEvent.KEYCODE_DPAD_LEFT
    81 -> android.view.KeyEvent.KEYCODE_DPAD_DOWN
    82 -> android.view.KeyEvent.KEYCODE_DPAD_UP
    101 -> android.view.KeyEvent.KEYCODE_MENU
    102 -> android.view.KeyEvent.KEYCODE_SEARCH
    else -> null
}

private fun hidUsageToChar(usage: Int): String? = when (usage) {
    in 4..29 -> ('a' + (usage - 4)).toString()
    in 30..38 -> ('1' + (usage - 30)).toString()
    39 -> "0"
    44 -> " "
    else -> null
}
