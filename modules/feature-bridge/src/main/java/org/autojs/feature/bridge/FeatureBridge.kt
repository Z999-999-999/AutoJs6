package org.autojs.feature.bridge

import org.autojs.feature.api.Feature
import org.autojs.feature.api.FeatureNotIncludedException
import org.autojs.feature.api.FeatureRegistry

/**
 * Script-global bridge for the selectable feature packs:
 *
 *   ocr        -> [OcrBridge]       (ocr.newOcr())
 *   yolov8Api  -> [YoloBridge]      (yolov8Api.newYolov8())
 *   hidEvent   -> [HidBridge]       (unified HID, transport in config)
 *   bleEvent   -> [BleBridge]       (BLE alias over the same HID slot)
 *   features   -> [FeaturesBridge]  (features.isAvailable("hid"))
 *   ime        -> [ImeBridge]       (built-in dual-mode IME, always packaged)
 *
 * Packaging rule (the reason this module only depends on feature-api):
 * the bridge is always packaged so the globals always exist, while
 * feature-ocr / feature-yolo / feature-hid are only packaged when the
 * user ticks them. Implementations therefore arrive through provider
 * interfaces injected by the app layer, which is also where the
 * feature-selection build variant decides what to register:
 *
 *   FeatureRegistry.register(Feature.HID)          // only when ticked
 *   FeatureBridge.install(registrar, FeatureBridgeConfig(
 *       hidTransportFactory = if (hidTicked) AppHidTransportFactory else null,
 *       ...
 *   ))
 *
 * Calling a feature that was not ticked throws
 * [FeatureNotIncludedException] (FEATURE_NOT_INCLUDED). A feature that
 * was registered but has no provider is a build wiring bug and throws
 * FEATURE_PROVIDER_MISSING instead of pretending to work.
 *
 * Engine decoupling: this file knows nothing about Rhino. The app layer
 * supplies a [ScriptGlobalRegistrar] (define the object on the script
 * global scope) and converts script values (JS object/array) to
 * Map/List/Number/String before calling in; every bridge method only
 * accepts those plain types. See docs/ocr-yolo-hid/HID-ANDROID-BRIDGE.md
 * for the exact upstream registration points.
 */

/** Defines one script global, e.g. `global.defineProperty(name, value, ...)`. */
fun interface ScriptGlobalRegistrar {
    fun define(name: String, value: Any)
}

/** Creates OCR instances; implemented in the app layer over feature-ocr. */
fun interface OcrProvider {
    /** Returns the script-facing OCR instance (initOcr/ocrImage/releaseAll/...). */
    fun newOcr(): Any
}

/** Creates YOLO instances; implemented in the app layer over feature-yolo. */
fun interface YoloProvider {
    /** Returns the script-facing YOLO instance (initYoloModel/detectBitmap/...). */
    fun newYolov8(): Any
}

/** One multiTouch point as parsed from the script config. */
data class HidTouchPointInput(
    val action: Int, // 0 down, 1 up, 2 move
    val x: Int,
    val y: Int,
    val pointer: Int, // from 1
    val delayMs: Long,
)

/** Display geometry for HID auto-calibration; width/height are REAL size. */
data class HidScreenInfo(
    val width: Int = 0,
    val height: Int = 0,
    val densityDpi: Int = 0,
    val statusBarHeight: Int = 0,
    val navigationBarHeight: Int = 0,
    val rotation: Int = 0,
)

/** Parsed hidEvent.init({...}) config handed to the transport factory. */
data class HidInitConfig(
    val transport: String, // "ble" | "usb" | "network"
    val deviceName: String = "",
    val centerUrl: String = "",
    val token: String = "",
    val timeoutMs: Long = 15_000,
    val autoReconnect: Boolean = true,
    val screenWidth: Int = 0,
    val screenHeight: Int = 0,
    val orientation: Int = 0,
    /** Auto-calibration geometry filled by the app layer, not the script. */
    val densityDpi: Int = 0,
    val statusBarHeight: Int = 0,
    val navigationBarHeight: Int = 0,
    val rotation: Int = 0,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
    val deviceId: String = "",
    val hardwareId: String = "",
)

/**
 * The HID operations the bridge needs. feature-hid's HidTransport has the
 * same shape; the app layer adapts it (a few lines) so this module does
 * not depend on feature-hid. If HidTransport/HidConfig/HidTouchPoint are
 * later moved into feature-api, this interface can be deleted and the
 * bridge can use them directly.
 */
interface HidTransportHandle {
    val isConnected: Boolean
    /** Transport-internal reconnect in progress; slot must be kept. */
    val isReconnecting: Boolean get() = false
    val lastError: String?
    fun connect(config: HidInitConfig): Boolean
    fun close(): Boolean
    fun setOffset(offsetX: Int, offsetY: Int): Boolean = false
    fun clickPoint(x: Int, y: Int): Boolean
    fun doubleClickPoint(x: Int, y: Int): Boolean
    fun press(x: Int, y: Int, delayMs: Long): Boolean
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean
    fun multiTouch(points: List<HidTouchPointInput>, timeoutMs: Long): Boolean
    fun touchDown(x: Int, y: Int): Boolean
    fun touchMove(x: Int, y: Int): Boolean
    fun touchUp(x: Int, y: Int): Boolean
    fun home(): Boolean
    fun back(): Boolean
    fun recents(): Boolean
    fun openNotification(): Boolean
    fun keyPress(modifier: String, keyCode: Int): Boolean
    fun keyPressChar(modifier: String, char: String): Boolean
    fun stopAll(): Boolean
}

/** Creates a transport for "ble" / "usb" / "network"; null result = unsupported here. */
fun interface HidTransportFactory {
    fun create(transport: String): HidTransportHandle?
}

/**
 * Built-in dual-mode IME operations; implemented in the app layer over
 * feature-ime's ImeController. The IME is always packaged (not a ticked
 * feature), so a provider is expected in every build.
 */
interface ImeProvider {
    fun setScriptMode(enabled: Boolean): Boolean
    fun isScriptMode(): Boolean
    fun isDefaultIme(): Boolean
    fun inputText(text: String): Boolean
    fun pressEnter(): Boolean
    fun pressDelete(): Boolean
    fun pressKey(keyCode: Int): Boolean
    fun clearText(): Boolean
    fun getErrorMsg(): String?
}

/**
 * The live cloud task behind the `cloud` script global, supplied by
 * the app layer (feature-cloud's CloudTaskContext adapted in
 * CloudAppWiring). Null outside a cloud task: the global then behaves
 * as a placeholder whose calls fail with a readable CLOUD_NOT_IN_TASK
 * error instead of a missing-symbol crash (same pattern as unticked
 * features). Serial task execution means at most one handle is live.
 */
interface CloudTaskHandle {
    val taskId: String
    /** Task display name (task.assign.name); empty when unknown. */
    val taskName: String get() = ""
    val deviceId: String
    /** Task params as a JSON-shaped map (cloud.params). */
    val params: Map<String, Any?>
    fun reportProgress(progress: Double, message: String?)
    fun heartbeat()
    fun log(text: String)
    fun isCancelled(): Boolean
}

class FeatureBridgeConfig(
    val ocrProvider: OcrProvider? = null,
    val imeProvider: ImeProvider? = null,
    val yoloProvider: YoloProvider? = null,
    val hidTransportFactory: HidTransportFactory? = null,
    /**
     * HID transports packaged in this build ("ble" / "usb" / "network"),
     * from the same selection that trimmed the manifest permissions
     * (BuildConfig.FEATURE_HID_TRANSPORTS in the app layer). init() with
     * an unpackaged transport fails with HID_TRANSPORT_NOT_INCLUDED
     * instead of a misleading unknown-transport error. Defaults to all
     * three for hosts that do not trim.
     */
    val hidTransports: Set<String> = setOf("ble", "usb", "network"),
    /** Current screen size for the HID hello; app layer reads the display. */
    val screenSizeProvider: (() -> Pair<Int, Int>)? = null,
    /**
     * Full display geometry (REAL size incl. bars, density, insets,
     * rotation) for host auto-calibration. Preferred over
     * [screenSizeProvider]: usable-area sizes make HID taps overshoot.
     */
    val screenInfoProvider: (() -> HidScreenInfo?)? = null,
    /**
     * Upstream AutoJs6 already has a global `ocr` module. Keep this true
     * only if the fork replaces/merges that module; otherwise install the
     * OCR bridge under [ocrGlobalName] or not at all and add newOcr() to
     * the existing ocr module instead. Same caution does not apply to
     * yolov8Api / hidEvent / bleEvent / features (no upstream globals).
     */
    val installOcrGlobal: Boolean = true,
    val ocrGlobalName: String = "ocr",
    /**
     * Live cloud task for the `cloud` global, or null when this
     * runtime is not executing a cloud task (local/manual scripts,
     * unticked builds). Queried per call, not captured at install
     * time, so one runtime never sees a stale task.
     */
    val cloudTaskProvider: (() -> CloudTaskHandle?)? = null,
)

object FeatureBridge {

    /** Bridge objects for one script runtime; keep one per runtime so HID state is per-script. */
    class Globals(config: FeatureBridgeConfig) {
        val ocr = OcrBridge(config)
        val yolov8Api = YoloBridge(config)
        val hidEvent = HidBridge(config)
        val bleEvent = BleBridge(hidEvent)
        val features = FeaturesBridge(config)
        val ime = ImeBridge(config)
        val cloud = CloudBridge(config)

        /**
         * Script-stop cleanup: never leave a touch/key held on the host,
         * and restore the IME to normal mode if this script switched it
         * to script mode (so the keyboard is never left suppressed).
         */
        fun onScriptStop() {
            hidEvent.releaseForScriptStop()
            ime.releaseForScriptStop()
        }
    }

    /**
     * Defines all globals on the script scope and returns the [Globals]
     * so the runtime can call [Globals.onScriptStop] on exit.
     */
    fun install(registrar: ScriptGlobalRegistrar, config: FeatureBridgeConfig): Globals {
        val globals = Globals(config)
        if (config.installOcrGlobal) registrar.define(config.ocrGlobalName, globals.ocr)
        registrar.define("yolov8Api", globals.yolov8Api)
        registrar.define("hidEvent", globals.hidEvent)
        registrar.define("bleEvent", globals.bleEvent)
        registrar.define("features", globals.features)
        registrar.define("ime", globals.ime)
        registrar.define("cloud", globals.cloud)
        return globals
    }
}

private fun requireProvider(feature: Feature, provider: Any?) {
    FeatureRegistry.require(feature) // throws FEATURE_NOT_INCLUDED when unticked
    check(provider != null) {
        "FEATURE_PROVIDER_MISSING: ${feature.displayName} is registered as included " +
            "but no provider was wired in FeatureBridgeConfig"
    }
}

/** `ocr` global: multi-instance, see SCRIPT-API-SPEC section 2. */
class OcrBridge(private val config: FeatureBridgeConfig) {
    fun newOcr(): Any {
        requireProvider(Feature.OCR, config.ocrProvider)
        return config.ocrProvider!!.newOcr()
    }
}

/** `yolov8Api` global: multi-instance, see SCRIPT-API-SPEC section 3. */
class YoloBridge(private val config: FeatureBridgeConfig) {
    fun newYolov8(): Any {
        requireProvider(Feature.YOLO, config.yoloProvider)
        return config.yoloProvider!!.newYolov8()
    }

    /**
     * Pure config-map builder, available even before init so scripts can
     * tweak fields (e.g. num_thread). Still requires the YOLO feature:
     * an unticked build must fail at the first yolov8Api call, not later.
     */
    fun getDefaultConfig(
        modelName: String,
        inputSize: Int,
        confThreshold: Double,
        iouThreshold: Double,
        bindCpu: String,
        useVulkan: Any?,
        labels: List<String>,
    ): Map<String, Any?> {
        FeatureRegistry.require(Feature.YOLO)
        // Same shape as the instance getDefaultConfig (YoloScriptConfig.defaultMap).
        return linkedMapOf(
            "modelName" to modelName,
            "inputSize" to inputSize,
            "confThreshold" to confThreshold,
            "iouThreshold" to iouThreshold,
            "bindCpu" to bindCpu.uppercase(),
            "useVulkan" to when {
                useVulkan is String && useVulkan.trim().equals("auto", true) -> "auto"
                useVulkan is String && useVulkan.trim().lowercase() in setOf("1", "true", "on", "vulkan") -> 1
                useVulkan is Boolean && useVulkan -> 1
                useVulkan is Number && useVulkan.toInt() == 1 -> 1
                else -> 0
            },
            "labels" to labels,
            "num_thread" to 4,
            "preprocess" to "letterbox",
            "channelOrder" to "rgb",
        )
    }
}

/** `features` global: pre-check before calling an optional feature. */
class FeaturesBridge(private val config: FeatureBridgeConfig = FeatureBridgeConfig()) {
    fun isAvailable(feature: String): Boolean = FeatureRegistry.isAvailable(feature)

    /**
     * HID transports packaged in this build, canonical ble/usb/network
     * order; empty when HID is not packaged at all. Scripts can check
     * this before hidEvent.init() instead of parsing getErrorMsg().
     */
    fun hidTransports(): List<String> =
        if (config.hidTransportFactory == null) {
            emptyList()
        } else {
            listOf("ble", "usb", "network").filter { it in config.hidTransports }
        }
}

/**
 * `ime` global: built-in dual-mode input method.
 *
 * Normal mode is a simple pinyin keyboard for everyday typing; script
 * mode shows no keyboard at all when an input field is tapped, and the
 * script injects text directly:
 *
 *   ime.setScriptMode(true);
 *   // tap the input field via HID / accessibility
 *   ime.inputText("哈哈哈");
 *   ime.pressEnter(); // editor action （发送） first, ENTER key fallback
 *
 * Script stop/exception restores normal mode automatically when this
 * script enabled script mode. Requires the AutoJs6 IME enabled and set
 * as default once in system settings; otherwise calls return false and
 * [getErrorMsg] explains (IME_NOT_DEFAULT / IME_NO_INPUT_FOCUS).
 */
class ImeBridge(private val config: FeatureBridgeConfig) {

    /** True when THIS script switched script mode on (restore on stop). */
    @Volatile
    private var scriptModeSetByScript = false

    @Volatile
    private var bridgeError: String? = null

    private fun provider(): ImeProvider? {
        val provider = config.imeProvider
        if (provider == null) {
            bridgeError = "IME_PROVIDER_MISSING: ime provider was not wired in this build"
        }
        return provider
    }

    fun setScriptMode(enabled: Boolean): Boolean {
        val provider = provider() ?: return false
        val ok = provider.setScriptMode(enabled)
        if (ok) {
            scriptModeSetByScript = enabled
            bridgeError = null
        }
        return ok
    }

    fun isScriptMode(): Boolean = provider()?.isScriptMode() ?: false

    /** True when the AutoJs6 IME is the system default input method. */
    fun isDefaultIme(): Boolean = provider()?.isDefaultIme() ?: false

    /** Commit text directly into the focused input field (no keyboard). */
    fun inputText(text: String): Boolean = provider()?.inputText(text) ?: false

    /** Editor action （发送/搜索/完成） first, ENTER key event fallback. */
    fun pressEnter(): Boolean = provider()?.pressEnter() ?: false

    fun pressDelete(): Boolean = provider()?.pressDelete() ?: false

    /** Alias of [pressDelete]. */
    fun pressBackspace(): Boolean = pressDelete()

    /** Send a raw Android key code (android.view.KeyEvent.KEYCODE_*). */
    fun pressKey(keyCode: Int): Boolean = provider()?.pressKey(keyCode) ?: false

    /** Clear all text in the focused input field. */
    fun clearText(): Boolean = provider()?.clearText() ?: false

    fun getErrorMsg(): String? = config.imeProvider?.getErrorMsg() ?: bridgeError

    internal fun releaseForScriptStop() {
        if (scriptModeSetByScript) {
            scriptModeSetByScript = false
            runCatching { config.imeProvider?.setScriptMode(false) }
        }
    }
}

/**
 * `hidEvent` global: single connection slot shared with `bleEvent`.
 * All action methods return boolean; query [getErrorMsg] on failure.
 * Only [init] throws FEATURE_NOT_INCLUDED (unticked build); actions
 * before a successful init return false with HID_NOT_CONNECTED.
 */
class HidBridge(private val config: FeatureBridgeConfig) {

    /**
     * The connection slot is process-wide, not per-script: connecting
     * from the in-app HID settings page and `hidEvent.init()` in a
     * script share one session, so isConnected/status agree everywhere
     * and a second connect cannot open a conflicting channel.
     */
    companion object SharedSession {
        @Volatile var transport: HidTransportHandle? = null
        @Volatile var transportName: String? = null
        @Volatile var bridgeError: String? = null
        @Volatile var centerUrl: String = ""
        @Volatile var pendingOffsetX: Int = 0
        @Volatile var pendingOffsetY: Int = 0
        /** "app" when connected from the settings page, "script" otherwise. */
        @Volatile var owner: String? = null
        @Volatile var connecting: Boolean = false
        @Volatile var peer: String = ""
        @Volatile var lastInitConfig: HidInitConfig? = null
        @Volatile var connectedAtMs: Long = 0
        @Volatile var lastDisconnectAtMs: Long = 0
        @Volatile var lastDisconnectReason: String? = null
        /**
         * Single-flight connect lock. The settings page, the
         * accessory-attached auto-connect and the watchdog reconnect
         * can all fire at once; concurrent USB connects race
         * openAccessory (only one fd can open, the rest fail with
         * "could not open /dev/usb_accessory") and leave the UI
         * stuck on 连接中. Serialize every connect attempt.
         */
        val connectLock = Any()
    }

    private var transport: HidTransportHandle?
        get() = SharedSession.transport
        set(value) { SharedSession.transport = value }
    private var transportName: String?
        get() = SharedSession.transportName
        set(value) { SharedSession.transportName = value }
    private var bridgeError: String?
        get() = SharedSession.bridgeError
        set(value) { SharedSession.bridgeError = value }
    private var centerUrl: String
        get() = SharedSession.centerUrl
        set(value) { SharedSession.centerUrl = value }
    private var pendingOffsetX: Int
        get() = SharedSession.pendingOffsetX
        set(value) { SharedSession.pendingOffsetX = value }
    private var pendingOffsetY: Int
        get() = SharedSession.pendingOffsetY
        set(value) { SharedSession.pendingOffsetY = value }

    /** Current shared-session status for the in-app settings page. */
    fun status(): Map<String, Any?> = linkedMapOf(
        "connected" to isConnected(),
        "connecting" to SharedSession.connecting,
        "reconnecting" to (transport?.isReconnecting == true),
        "transport" to transportName,
        "owner" to SharedSession.owner,
        "peer" to SharedSession.peer,
        "connectedAtMs" to SharedSession.connectedAtMs,
        "lastDisconnectAtMs" to SharedSession.lastDisconnectAtMs,
        "lastDisconnectReason" to SharedSession.lastDisconnectReason,
        "error" to getErrorMsg(),
    )

    /** Connect from the in-app settings page (owner="app"). */
    fun connectFromApp(configMap: Map<String, Any?>): Boolean {
        requireProvider(Feature.HID, config.hidTransportFactory)
        synchronized(SharedSession.connectLock) {
            SharedSession.connecting = true
            try {
                // Settings page is an explicit user choice: switching
                // transport/endpoint replaces the live session instead
                // of being refused (or silently ignored) because the
                // accessory auto-connect grabbed USB first.
                val ok = connectWith(parseInitConfig(configMap), replaceExisting = true)
                if (ok) SharedSession.owner = "app"
                return ok
            } finally {
                SharedSession.connecting = false
            }
        }
    }

    fun init(configMap: Map<String, Any?>): Boolean {
        requireProvider(Feature.HID, config.hidTransportFactory)
        val parsed = parseInitConfig(configMap)
        synchronized(SharedSession.connectLock) {
            val ok = connectWith(parsed)
            if (ok && SharedSession.owner == null) SharedSession.owner = "script"
            return ok
        }
    }

    internal fun connectWith(parsed: HidInitConfig, replaceExisting: Boolean = false): Boolean {
        if (config.hidTransportFactory == null) {
            bridgeError = "FEATURE_PROVIDER_MISSING: HID is registered as included " +
                "but no transport factory was wired in FeatureBridgeConfig"
            return false
        }
        if (parsed.transport in setOf("ble", "usb", "network") &&
            parsed.transport !in config.hidTransports
        ) {
            bridgeError = "HID_TRANSPORT_NOT_INCLUDED: transport \"${parsed.transport}\" is not " +
                "packaged in this build (packaged: " +
                "${config.hidTransports.sorted().joinToString(",").ifEmpty { "none" }}); " +
                "tick it in the packaging feature selection (hid.transports) and rebuild"
            return false
        }
        val current = transport
        if (current != null && (current.isConnected || current.isReconnecting)) {
            val last = SharedSession.lastInitConfig
            val sameEndpoint = transportName == parsed.transport && (last == null ||
                (parsed.centerUrl.isBlank() || parsed.centerUrl == last.centerUrl) &&
                (parsed.token.isBlank() || parsed.token == last.token) &&
                (parsed.deviceName.isBlank() || parsed.deviceName == last.deviceName))
            if (sameEndpoint) {
                if (current.isConnected) return true
                // Same session is already reconnecting internally.
                // Creating a second transport here orphans the first;
                // both reconnect with the same deviceId and kick each
                // other forever (UI stuck on 重连中).
                bridgeError = "HID_RECONNECTING: ${parsed.transport} session is reconnecting"
                return false
            }
            if (!replaceExisting) {
                bridgeError = if (transportName == parsed.transport) {
                    "HID_ALREADY_CONNECTED: already connected via " +
                        "${parsed.transport} with a different endpoint/token/device; " +
                        "call hidEvent.close() before init with new config"
                } else {
                    "HID_TRANSPORT_CONFLICT: already connected via $transportName; " +
                        "call hidEvent.close() before switching to ${parsed.transport}"
                }
                return false
            }
            // Explicit switch from the settings page: close the old
            // session (stops its internal reconnect too) and fall
            // through to create the requested one.
            runCatching { current.stopAll() }
            runCatching { current.close() }
            transport = null
            transportName = null
            SharedSession.connectedAtMs = 0
        } else if (current != null) {
            // Dead slot (dropped, not reconnecting): close it so a
            // leaked socket/fd cannot resurrect as a second session.
            runCatching { current.close() }
            transport = null
            transportName = null
        }
        val created = config.hidTransportFactory!!.create(parsed.transport)
        if (created == null) {
            bridgeError = when (parsed.transport) {
                "usb" -> "HID_USB_NOT_IMPLEMENTED: no USB transport was wired " +
                    "in this build; use transport:\"network\" to reach the " +
                    "Ubuntu AOA HID host"
                "ble" -> "HID_BLE_NOT_IMPLEMENTED: no BLE transport was wired " +
                    "in this build; use transport:\"usb\" or \"network\""
                else -> "HID_INVALID_TRANSPORT: unknown transport \"${parsed.transport}\", use ble|usb|network"
            }
            return false
        }
        transport = created
        transportName = parsed.transport
        val parsedWithOffset = if (parsed.offsetX != 0 || parsed.offsetY != 0) {
            pendingOffsetX = parsed.offsetX
            pendingOffsetY = parsed.offsetY
            parsed
        } else {
            parsed.copy(offsetX = pendingOffsetX, offsetY = pendingOffsetY)
        }
        val withScreen = run {
            val parsed = parsedWithOffset
            val info = runCatching { config.screenInfoProvider?.invoke() }.getOrNull()
            when {
                // Script explicitly set a size: keep it, still fill geometry.
                parsed.screenWidth > 0 && parsed.screenHeight > 0 ->
                    if (info != null) parsed.copy(
                        densityDpi = info.densityDpi,
                        statusBarHeight = info.statusBarHeight,
                        navigationBarHeight = info.navigationBarHeight,
                        rotation = info.rotation,
                        orientation = if (parsed.orientation != 0) parsed.orientation else info.rotation,
                    ) else parsed
                info != null && info.width > 1 && info.height > 1 -> parsed.copy(
                    screenWidth = info.width,
                    screenHeight = info.height,
                    densityDpi = info.densityDpi,
                    statusBarHeight = info.statusBarHeight,
                    navigationBarHeight = info.navigationBarHeight,
                    rotation = info.rotation,
                    orientation = info.rotation,
                )
                else -> {
                    val size = config.screenSizeProvider?.invoke()
                    if (size != null) parsed.copy(screenWidth = size.first, screenHeight = size.second) else parsed
                }
            }
        }
        val ok = created.connect(withScreen)
        if (ok) SharedSession.lastInitConfig = parsed
        bridgeError = if (ok) null else created.lastError
        if (ok) {
            SharedSession.peer = when (parsed.transport) {
                "network" -> parsed.centerUrl
                "ble" -> parsed.deviceName
                else -> "USB 配件通道"
            }
            SharedSession.connectedAtMs = System.currentTimeMillis()
        } else {
            transport = null
            transportName = null
        }
        return ok
    }

    /**
     * Fixed pixel offset micro-adjustment (AScript set_offset style).
     * Applies immediately when connected, otherwise carried in the next
     * hello. Persistence is the app layer's job (see HidEventModule).
     */
    fun setOffset(offsetX: Int, offsetY: Int): Boolean {
        pendingOffsetX = offsetX
        pendingOffsetY = offsetY
        val current = transport
        if (current == null || !current.isConnected) return true
        val ok = current.setOffset(offsetX, offsetY)
        bridgeError = if (ok) null else current.lastError
        return ok
    }

    fun isConnected(): Boolean {
        val current = transport ?: return false
        if (current.isConnected) return true
        // Transport dropped but is reconnecting internally: keep the
        // slot. Clearing it here (the watchdog polls this every 2s)
        // orphaned the transport, which then reconnected alongside
        // the watchdog's replacement and the two same-deviceId
        // sessions kicked each other in a loop.
        if (current.isReconnecting) return false
        // Transport dropped underneath us (cable pulled, WS timeout,
        // BLE disconnect): record when/why for the settings page and
        // clear the slot so reconnect can create a fresh transport.
        if (SharedSession.connectedAtMs > 0) {
            SharedSession.lastDisconnectAtMs = System.currentTimeMillis()
            SharedSession.lastDisconnectReason = current.lastError
                ?: when (transportName) {
                    "usb" -> "HID_USB_DISCONNECTED: USB 通道断开（线材/配件）"
                    "network" -> "HID_WS_DISCONNECTED: WS 连接断开"
                    "ble" -> "HID_BLE_DISCONNECTED: 蓝牙断开"
                    else -> "HID_DISCONNECTED"
                }
            SharedSession.connectedAtMs = 0
        }
        transport = null
        transportName = null
        return false
    }

    fun getErrorMsg(): String? = transport?.lastError ?: bridgeError

    fun close(): Boolean {
        val current = transport ?: run {
            bridgeError = "HID_NOT_CONNECTED: close() with no active connection"
            return false
        }
        val stopped = runCatching { current.stopAll() }.getOrDefault(false)
        val closed = runCatching { current.close() }.getOrDefault(false)
        transport = null
        transportName = null
        SharedSession.owner = null
        SharedSession.connectedAtMs = 0
        SharedSession.lastInitConfig = null
        bridgeError = if (stopped && closed) {
            null
        } else {
            current.lastError ?: "HID_CLOSE_FAILED: stopAll=$stopped close=$closed"
        }
        return stopped && closed
    }

    internal fun releaseForScriptStop() {
        val current = transport ?: return
        runCatching { current.stopAll() }
        // A connection opened from the in-app settings page survives
        // script stop; only script-owned sessions are closed here.
        if (SharedSession.owner == "app") return
        runCatching { current.close() }
        transport = null
        transportName = null
        SharedSession.owner = null
    }

    // ---- actions (delegate, or HID_NOT_CONNECTED) --------------------------

    private fun invalid(msg: String): Boolean {
        bridgeError = "HID_INVALID_ARGUMENT: $msg"
        return false
    }

    private fun validPoint(x: Int, y: Int): Boolean =
        if (x < 0 || y < 0) invalid("coordinates must be >= 0, was ($x, $y)") else true

    fun clickPoint(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else action { it.clickPoint(x, y) }
    fun doubleClickPoint(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else action { it.doubleClickPoint(x, y) }
    fun press(x: Int, y: Int, delayMs: Long): Boolean = when {
        !validPoint(x, y) -> false
        delayMs < 0 -> invalid("delayMs must be >= 0, was $delayMs")
        else -> action { it.press(x, y, delayMs) }
    }
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean = when {
        !validPoint(x1, y1) || !validPoint(x2, y2) -> false
        durationMs < 0 -> invalid("durationMs must be >= 0, was $durationMs")
        else -> action { it.swipe(x1, y1, x2, y2, durationMs) }
    }

    fun multiTouch(points: List<Map<String, Any?>>, timeoutMs: Long): Boolean {
        if (points.isEmpty()) return invalid("multiTouch points must not be empty")
        if (timeoutMs < 0) return invalid("timeoutMs must be >= 0, was $timeoutMs")
        val parsed = points.map { point ->
            HidTouchPointInput(
                action = point.int("action", 0),
                x = point.int("x", 0),
                y = point.int("y", 0),
                pointer = point.int("pointer", 1),
                delayMs = point.long("delay", 0),
            )
        }
        parsed.firstOrNull { it.action !in 0..2 }?.let {
            return invalid("multiTouch action must be 0|1|2, was ${it.action}")
        }
        parsed.firstOrNull { it.pointer !in 1..10 }?.let {
            return invalid("multiTouch pointer must be in 1..10, was ${it.pointer}")
        }
        parsed.firstOrNull { it.x < 0 || it.y < 0 || it.delayMs < 0 }?.let {
            return invalid("multiTouch x/y/delay must be >= 0")
        }
        return action { it.multiTouch(parsed, timeoutMs) }
    }

    fun touchDown(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else action { it.touchDown(x, y) }
    fun touchMove(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else action { it.touchMove(x, y) }
    fun touchUp(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else action { it.touchUp(x, y) }
    fun home(): Boolean = action { it.home() }
    fun back(): Boolean = action { it.back() }
    fun recents(): Boolean = action { it.recents() }
    fun openNotification(): Boolean = action { it.openNotification() }
    fun keyPress(modifier: String, keyCode: Int): Boolean =
        if (keyCode <= 0) invalid("keyCode must be > 0, was $keyCode")
        else action { it.keyPress(modifier, keyCode) }
    fun keyPressChar(modifier: String, char: String): Boolean =
        if (char.length != 1) invalid("keyPressChar expects exactly one character, was \"$char\"")
        else action { it.keyPressChar(modifier, char) }
    fun stopAll(): Boolean = action { it.stopAll() }

    private inline fun action(block: (HidTransportHandle) -> Boolean): Boolean {
        val current = transport
        if (current == null || !current.isConnected) {
            bridgeError = "HID_NOT_CONNECTED: call hidEvent.init({...}) first" +
                (current?.lastError?.let { " (last error: $it)" } ?: "")
            return false
        }
        val ok = block(current)
        bridgeError = if (ok) null else current.lastError
        return ok
    }

    // ---- compatibility aliases (SCRIPT-API-SPEC section 4) -----------------

    /** URL remembered by setHidCenter(), or "" when unset. */
    fun hidCenterUrl(): String = centerUrl

    /** Remember the network host URL; used by the next initUsbDevice(). */
    fun setHidCenter(url: String): Boolean {
        centerUrl = url
        return true
    }

    /** Legacy network-mode init: connect to the URL from setHidCenter(). */
    fun initUsbDevice(): Boolean {
        requireProvider(Feature.HID, config.hidTransportFactory)
        if (centerUrl.isBlank()) {
            bridgeError = "HID_INVALID_URL: call hidEvent.setHidCenter(url) before initUsbDevice()"
            return false
        }
        return connectWith(HidInitConfig(transport = "network", centerUrl = centerUrl))
    }

    fun closeUsbDevice(): Boolean = close()

    /**
     * Direct-USB aliases: same connection slot, transport forced to "usb"
     * (NDJSON on the AOA accessory stream to the Ubuntu host). The host
     * must already have switched the phone into accessory mode and be
     * running `hid-host serve-usb`; this never triggers the switch.
     */
    fun initUsbDeviceByUsb(): Boolean {
        requireProvider(Feature.HID, config.hidTransportFactory)
        return connectWith(HidInitConfig(transport = "usb"))
    }

    fun clickPointByUsb(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else usbAction("clickPointByUsb") { it.clickPoint(x, y) }
    fun doubleClickPointByUsb(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false
        else usbAction("doubleClickPointByUsb") { it.doubleClickPoint(x, y) }
    fun pressByUsb(x: Int, y: Int, delayMs: Long): Boolean = when {
        !validPoint(x, y) -> false
        delayMs < 0 -> invalid("delayMs must be >= 0, was $delayMs")
        else -> usbAction("pressByUsb") { it.press(x, y, delayMs) }
    }
    fun swipeByUsb(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean = when {
        !validPoint(x1, y1) || !validPoint(x2, y2) -> false
        durationMs < 0 -> invalid("durationMs must be >= 0, was $durationMs")
        else -> usbAction("swipeByUsb") { it.swipe(x1, y1, x2, y2, durationMs) }
    }

    fun multiTouchByUsb(points: List<Map<String, Any?>>, timeoutMs: Long): Boolean {
        val parsed = points.map { point ->
            HidTouchPointInput(
                action = point.int("action", 0),
                x = point.int("x", 0),
                y = point.int("y", 0),
                pointer = point.int("pointer", 1),
                delayMs = point.long("delay", 0),
            )
        }
        if (parsed.isEmpty() || timeoutMs < 0 ||
            parsed.any { it.action !in 0..2 || it.pointer !in 1..10 || it.x < 0 || it.y < 0 || it.delayMs < 0 }
        ) {
            return invalid("multiTouchByUsb points/timeout invalid (action 0|1|2, pointer 1..10, x/y/delay/timeout >= 0)")
        }
        return usbAction("multiTouchByUsb") { it.multiTouch(parsed, timeoutMs) }
    }

    fun homeByUsb(): Boolean = usbAction("homeByUsb") { it.home() }
    fun backByUsb(): Boolean = usbAction("backByUsb") { it.back() }
    fun recentAppsByUsb(): Boolean = usbAction("recentAppsByUsb") { it.recents() }
    fun openNotificationByUsb(): Boolean =
        usbAction("openNotificationByUsb") { it.openNotification() }

    private inline fun usbAction(
        method: String,
        block: (HidTransportHandle) -> Boolean,
    ): Boolean {
        val current = transport
        if (current == null || !current.isConnected || transportName != "usb") {
            bridgeError = "HID_NOT_CONNECTED: hidEvent.$method needs a USB " +
                "connection; call hidEvent.initUsbDeviceByUsb() or " +
                "hidEvent.init({transport:\"usb\"}) first"
            return false
        }
        val ok = block(current)
        bridgeError = if (ok) null else current.lastError
        return ok
    }

    private fun parseInitConfig(map: Map<String, Any?>): HidInitConfig = HidInitConfig(
        transport = map.string("transport", "ble").lowercase(),
        deviceName = map.string("deviceName", ""),
        centerUrl = map.string("centerUrl", centerUrl),
        token = map.string("token", ""),
        timeoutMs = map.long("timeout", 15_000),
        autoReconnect = map.boolean("autoReconnect", true),
        screenWidth = map.int("screenWidth", 0),
        screenHeight = map.int("screenHeight", 0),
        orientation = map.int("orientation", 0),
        offsetX = map.int("offsetX", 0),
        offsetY = map.int("offsetY", 0),
        deviceId = map.string("deviceId", ""),
        hardwareId = map.string("hardwareId", ""),
    )
}

/**
 * `bleEvent` global: alias layer over the shared [HidBridge] slot,
 * forcing transport=ble. The app factory wires the real BLE transport
 * (BleHidTransport, GATT client); builds without a BLE transport
 * report HID_BLE_NOT_IMPLEMENTED instead.
 */
class BleBridge(private val hid: HidBridge) {

    fun startConnect(deviceName: String, autoReconnect: Boolean, timeoutMs: Long): Boolean {
        FeatureRegistry.require(Feature.HID)
        return hid.connectWith(
            HidInitConfig(
                transport = "ble",
                deviceName = deviceName,
                timeoutMs = timeoutMs,
                autoReconnect = autoReconnect,
            ),
        )
    }

    fun stopConnect(): Boolean = hid.close()
    fun isConnected(): Boolean = hid.isConnected()
    fun getErrorMsg(): String? = hid.getErrorMsg()
    fun init(configMap: Map<String, Any?>): Boolean =
        hid.init(configMap + ("transport" to "ble"))

    fun close(): Boolean = hid.close()
    fun clickPoint(x: Int, y: Int): Boolean = hid.clickPoint(x, y)
    fun doubleClickPoint(x: Int, y: Int): Boolean = hid.doubleClickPoint(x, y)

    /** Legacy bleEvent shape; interval is accepted and ignored for now. */
    fun doubleClick(x: Int, y: Int, @Suppress("UNUSED_PARAMETER") intervalMs: Long): Boolean =
        hid.doubleClickPoint(x, y)

    fun press(x: Int, y: Int, delayMs: Long): Boolean = hid.press(x, y, delayMs)
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        hid.swipe(x1, y1, x2, y2, durationMs)

    fun multiTouch(points: List<Map<String, Any?>>, timeoutMs: Long): Boolean =
        hid.multiTouch(points, timeoutMs)

    fun touchDown(x: Int, y: Int): Boolean = hid.touchDown(x, y)
    fun touchMove(x: Int, y: Int): Boolean = hid.touchMove(x, y)
    fun touchUp(x: Int, y: Int): Boolean = hid.touchUp(x, y)
    fun home(): Boolean = hid.home()
    fun back(): Boolean = hid.back()
    fun recents(): Boolean = hid.recents()
    fun openNotification(): Boolean = hid.openNotification()
    fun keyPress(modifier: String, keyCode: Int): Boolean = hid.keyPress(modifier, keyCode)
    fun keyPressChar(modifier: String, char: String): Boolean = hid.keyPressChar(modifier, char)
    fun stopAll(): Boolean = hid.stopAll()
    fun setOffset(offsetX: Int, offsetY: Int): Boolean = hid.setOffset(offsetX, offsetY)
    fun setHidCenter(url: String): Boolean = hid.setHidCenter(url)
    fun initUsbDevice(): Boolean = hid.initUsbDevice()
    fun closeUsbDevice(): Boolean = hid.closeUsbDevice()
    fun initUsbDeviceByUsb(): Boolean = hid.initUsbDeviceByUsb()
    fun clickPointByUsb(x: Int, y: Int): Boolean = hid.clickPointByUsb(x, y)
    fun doubleClickPointByUsb(x: Int, y: Int): Boolean = hid.doubleClickPointByUsb(x, y)
    fun pressByUsb(x: Int, y: Int, delayMs: Long): Boolean = hid.pressByUsb(x, y, delayMs)
    fun swipeByUsb(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        hid.swipeByUsb(x1, y1, x2, y2, durationMs)
    fun multiTouchByUsb(points: List<Map<String, Any?>>, timeoutMs: Long): Boolean =
        hid.multiTouchByUsb(points, timeoutMs)
    fun homeByUsb(): Boolean = hid.homeByUsb()
    fun backByUsb(): Boolean = hid.backByUsb()
    fun recentAppsByUsb(): Boolean = hid.recentAppsByUsb()
    fun openNotificationByUsb(): Boolean = hid.openNotificationByUsb()
}

// ---- plain-value config parsing (JS numbers arrive as Double) -------------

private fun Map<String, Any?>.string(key: String, default: String): String =
    (this[key] as? String) ?: this[key]?.toString() ?: default

private fun Map<String, Any?>.int(key: String, default: Int): Int = when (val v = this[key]) {
    is Number -> v.toInt()
    is String -> v.toIntOrNull() ?: default
    else -> default
}

private fun Map<String, Any?>.long(key: String, default: Long): Long = when (val v = this[key]) {
    is Number -> v.toLong()
    is String -> v.toLongOrNull() ?: default
    else -> default
}

private fun Map<String, Any?>.boolean(key: String, default: Boolean): Boolean = when (val v = this[key]) {
    is Boolean -> v
    is Number -> v.toInt() != 0
    is String -> v.equals("true", ignoreCase = true) || v == "1"
    else -> default
}

/**
 * `cloud` global: only meaningful inside a task assigned by the
 * control center. Outside a cloud task (local/manual run, or a build
 * without the cloud feature ticked) every call fails with a readable
 * CLOUD_NOT_IN_TASK / FEATURE_NOT_INCLUDED error; the property
 * snapshots (params/taskId/deviceId) read as empty, so defensive
 * scripts can check `cloud.taskId` before reporting.
 */
class CloudBridge(private val config: FeatureBridgeConfig = FeatureBridgeConfig()) {

    private fun handle(): CloudTaskHandle =
        config.cloudTaskProvider?.invoke()
            ?: throw IllegalStateException(
                "CLOUD_NOT_IN_TASK: cloud.* is only available inside a task " +
                    "assigned by the control center (云控任务内可用，本地运行无此上下文)",
            )

    /** True when this script is running as a cloud task. Never throws. */
    fun isInTask(): Boolean = config.cloudTaskProvider?.invoke() != null

    fun taskId(): String = config.cloudTaskProvider?.invoke()?.taskId ?: ""

    fun deviceId(): String = config.cloudTaskProvider?.invoke()?.deviceId ?: ""

    fun params(): Map<String, Any?> =
        config.cloudTaskProvider?.invoke()?.params ?: emptyMap()

    /**
     * EC-style task info snapshot (cf. ecloud.getTaskInfo()): one call
     * returns taskId/name/deviceId/params. Outside a cloud task every
     * field reads empty, same placeholder pattern as the properties.
     */
    fun getTaskInfo(): Map<String, Any?> {
        val handle = config.cloudTaskProvider?.invoke()
        return linkedMapOf(
            "taskId" to (handle?.taskId ?: ""),
            "name" to (handle?.taskName ?: ""),
            "deviceId" to (handle?.deviceId ?: ""),
            "params" to (handle?.params ?: emptyMap<String, Any?>()),
        )
    }

    /** Progress 0.0..1.0 + optional message, reported to the center panel. */
    fun reportProgress(progress: Double, message: String?) {
        handle().reportProgress(progress.coerceIn(0.0, 1.0), message)
    }

    /** Long-wait keepalive for the task stall watchdog. */
    fun heartbeat() = handle().heartbeat()

    /** Log line collected into this task's log.batch stream. */
    fun log(text: String) = handle().log(text)

    /** Cooperative stop check: true after control.stopTask / timeout grace. */
    fun isCancelled(): Boolean = handle().isCancelled()
}
