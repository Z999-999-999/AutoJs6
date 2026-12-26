package org.autojs.feature.bridge

import java.util.concurrent.ConcurrentHashMap
import org.autojs.feature.api.Feature
import org.autojs.feature.api.FeatureNotIncludedException
import org.autojs.feature.api.FeatureRegistry

/**
 * Script-global bridge for the selectable feature packs:
 *
 *   ocr        -> [OcrBridge]       (ocr.newOcr())
 *   yolov8Api  -> [YoloBridge]      (yolov8Api.newYolov8())
 *   hidEvent   -> [HidBridge]       (unified HID, transport in config)
 *   bleEvent   -> [BleBridge]       (BLE alias over the ble HID session)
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

    /** Bridge objects for one script runtime; HID sessions themselves are process-wide (see HidBridge). */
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

/** One independent HID session per transport (usb / network / ble). */
internal class ChannelSession(val transport: String) {
    @Volatile var handle: HidTransportHandle? = null
    /** "app" when connected from the settings page, "script" otherwise. */
    @Volatile var owner: String? = null
    @Volatile var peer: String = ""
    @Volatile var connecting: Boolean = false
    @Volatile var lastInitConfig: HidInitConfig? = null
    @Volatile var connectedAtMs: Long = 0
    @Volatile var lastDisconnectAtMs: Long = 0
    @Volatile var lastDisconnectReason: String? = null
    @Volatile var error: String? = null
}

/**
 * `hidEvent` global: one independent session per transport
 * (usb / network / ble), so e.g. the USB APP channel and a WS
 * (network) session coexist and neither blocks the other. Only a
 * connect on the SAME transport can conflict with / replace the
 * existing session on that transport.
 *
 * Plain action methods (clickPoint/swipe/...) act on the active
 * transport: the last successfully initialized channel. Closing (or
 * losing) the active channel falls back to another connected channel
 * when one exists. Channel-specific entry points never fall through
 * to a different channel: `*ByUsb` always targets usb, [BleBridge]
 * always targets ble, and close(transport) / isConnected(transport)
 * address exactly one channel. close() closes the active channel only.
 *
 * All action methods return boolean; query [getErrorMsg] on failure.
 * Only [init] throws FEATURE_NOT_INCLUDED (unticked build); actions
 * before a successful init return false with HID_NOT_CONNECTED.
 */
class HidBridge(private val config: FeatureBridgeConfig) {

    /**
     * Sessions are process-wide, not per-script: connecting from the
     * in-app HID settings page and `hidEvent.init()` in a script share
     * the per-transport sessions, so isConnected/status agree
     * everywhere. A session entry is retained after close/failure as a
     * placeholder (handle == null) so per-channel status keeps the
     * last peer / disconnect time / error for the settings page.
     */
    companion object SharedSession {
        internal val sessions = ConcurrentHashMap<String, ChannelSession>()
        /** Last successfully initialized transport; plain actions go here. */
        @Volatile var activeTransport: String? = null
        @Volatile var bridgeError: String? = null
        @Volatile var centerUrl: String = ""
        @Volatile var pendingOffsetX: Int = 0
        @Volatile var pendingOffsetY: Int = 0
        /**
         * Single-flight connect lock. The settings page, the
         * accessory-attached auto-connect and the watchdog reconnect
         * can all fire at once; concurrent USB connects race
         * openAccessory (only one fd can open, the rest fail with
         * "could not open /dev/usb_accessory") and leave the UI
         * stuck on 连接中. Serialize every connect attempt (and
         * close, so it cannot race a same-channel replacement).
         * Status reads do not take this lock.
         */
        val connectLock = Any()
    }

    private val canonicalTransports = listOf("ble", "usb", "network")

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

    private fun normalizeTransport(transport: String): String = transport.trim().lowercase()

    private fun sessionFor(transport: String): ChannelSession? =
        SharedSession.sessions[normalizeTransport(transport)]

    private fun getOrCreateSession(transport: String): ChannelSession =
        SharedSession.sessions.getOrPut(transport) { ChannelSession(transport) }

    /**
     * Dead-session cleanup for ONE channel: a dropped transport that
     * is not reconnecting internally is detached (and closed, so it
     * cannot resurrect as a second session) and its disconnect is
     * recorded. Other channels are untouched. Returns true only when
     * this channel is connected; reconnecting/connecting channels keep
     * their slot and return false.
     */
    private fun pruneDead(session: ChannelSession): Boolean {
        val handle = session.handle ?: return false
        if (handle.isConnected) return true
        // Transport dropped but is reconnecting internally: keep the
        // slot. Clearing it here (the watchdog polls this every 2s)
        // orphaned the transport, which then reconnected alongside
        // the watchdog's replacement and the two same-deviceId
        // sessions kicked each other in a loop.
        if (session.connecting || handle.isReconnecting) return false
        if (session.connectedAtMs > 0) {
            session.lastDisconnectAtMs = System.currentTimeMillis()
            session.lastDisconnectReason = handle.lastError
                ?: when (session.transport) {
                    "usb" -> "HID_USB_DISCONNECTED: USB 通道断开（线材/配件）"
                    "network" -> "HID_WS_DISCONNECTED: WS 连接断开"
                    "ble" -> "HID_BLE_DISCONNECTED: 蓝牙断开"
                    else -> "HID_DISCONNECTED"
                }
            session.connectedAtMs = 0
        }
        session.error = handle.lastError ?: session.lastDisconnectReason
        runCatching { handle.close() }
        session.handle = null
        session.owner = null
        if (SharedSession.activeTransport == session.transport) {
            fallbackActive(excluding = session.transport)
        }
        return false
    }

    private fun pruneAllDead() {
        SharedSession.sessions.values.forEach { pruneDead(it) }
    }

    /** Point active at the most recently connected other channel, or null. */
    private fun fallbackActive(excluding: String? = null) {
        SharedSession.activeTransport = SharedSession.sessions.values
            .filter { it.transport != excluding && it.handle?.isConnected == true }
            .maxWithOrNull(
                compareBy<ChannelSession>(
                    { it.connectedAtMs },
                    { when (it.transport) { "usb" -> 2; "network" -> 1; else -> 0 } },
                ),
            )?.transport
    }

    /**
     * The active session, repairing activeTransport when it points at
     * a closed/dead channel by falling back to another connected
     * channel. A reconnecting/connecting active channel is kept (its
     * slot must survive), even if another channel is connected.
     */
    private fun resolveActiveSession(): ChannelSession? {
        val active = SharedSession.activeTransport
        if (active == null) {
            fallbackActive()
        } else {
            val session = SharedSession.sessions[active]
            val handle = session?.handle
            when {
                session == null -> fallbackActive()
                handle == null -> if (!session.connecting) fallbackActive(excluding = active)
                handle.isConnected || handle.isReconnecting || session.connecting -> Unit
                else -> pruneDead(session) // dead: records disconnect + fallback
            }
        }
        return SharedSession.activeTransport?.let { SharedSession.sessions[it] }
    }

    private fun channelStatus(transport: String): Map<String, Any?> {
        val session = SharedSession.sessions[transport]
        val handle = session?.handle
        return linkedMapOf(
            "transport" to transport,
            "connected" to (handle?.isConnected == true),
            "connecting" to (session?.connecting == true),
            "reconnecting" to (handle?.isReconnecting == true),
            "peer" to (session?.peer ?: ""),
            "connectedAtMs" to (session?.connectedAtMs ?: 0L),
            "lastDisconnectAtMs" to (session?.lastDisconnectAtMs ?: 0L),
            "lastDisconnectReason" to session?.lastDisconnectReason,
            "error" to (handle?.lastError ?: session?.error),
            "owner" to session?.owner,
            "active" to (SharedSession.activeTransport == transport),
        )
    }

    /** Per-transport status for every channel (ble/usb/network), always all three. */
    fun channels(): Map<String, Map<String, Any?>> {
        pruneAllDead()
        resolveActiveSession()
        return canonicalTransports.associateWith { channelStatus(it) }
    }

    /** Status of exactly one channel; unknown transports report disconnected + error. */
    fun statusFor(transport: String): Map<String, Any?> {
        val name = normalizeTransport(transport)
        if (name !in canonicalTransports) {
            return linkedMapOf(
                "transport" to name,
                "connected" to false,
                "connecting" to false,
                "reconnecting" to false,
                "peer" to "",
                "connectedAtMs" to 0L,
                "lastDisconnectAtMs" to 0L,
                "lastDisconnectReason" to null,
                "error" to "HID_INVALID_TRANSPORT: unknown transport \"$transport\", use ble|usb|network",
                "owner" to null,
                "active" to false,
            )
        }
        sessionFor(name)?.let { pruneDead(it) }
        resolveActiveSession()
        return channelStatus(name)
    }

    /**
     * Aggregate status for the in-app settings page, backward
     * compatible with the single-slot shape: "connected" is true when
     * ANY channel is connected, "transport"/"owner"/"peer"/
     * "connectedAtMs" describe the active channel, and the new
     * "channels" map + "connectedTransports" list carry the
     * per-channel state for independent channel buttons.
     */
    fun status(): Map<String, Any?> {
        pruneAllDead()
        val active = resolveActiveSession()
        val connectedTransports = canonicalTransports.filter {
            SharedSession.sessions[it]?.handle?.isConnected == true
        }
        val lastDisconnect = SharedSession.sessions.values
            .filter { it.lastDisconnectAtMs > 0 }
            .maxByOrNull { it.lastDisconnectAtMs }
        return linkedMapOf(
            "connected" to connectedTransports.isNotEmpty(),
            "connecting" to SharedSession.sessions.values.any { it.connecting },
            "reconnecting" to SharedSession.sessions.values.any { it.handle?.isReconnecting == true },
            "transport" to SharedSession.activeTransport,
            "activeTransport" to SharedSession.activeTransport,
            "activeConnected" to (active?.handle?.isConnected == true),
            "owner" to active?.owner,
            "peer" to (active?.peer ?: ""),
            "connectedAtMs" to (active?.connectedAtMs ?: 0L),
            "lastDisconnectAtMs" to (active?.takeIf { it.lastDisconnectAtMs > 0 }?.lastDisconnectAtMs
                ?: lastDisconnect?.lastDisconnectAtMs ?: 0L),
            "lastDisconnectReason" to (active?.takeIf { it.lastDisconnectAtMs > 0 }?.lastDisconnectReason
                ?: lastDisconnect?.lastDisconnectReason),
            "error" to getErrorMsg(),
            "connectedTransports" to connectedTransports,
            "channels" to canonicalTransports.associateWith { channelStatus(it) },
        )
    }

    /** Connect from the in-app settings page (owner="app"). */
    fun connectFromApp(configMap: Map<String, Any?>): Boolean {
        requireProvider(Feature.HID, config.hidTransportFactory)
        // Settings page is an explicit user choice: switching the
        // endpoint of THIS transport replaces that channel's session
        // instead of being refused (or silently ignored) because the
        // accessory auto-connect grabbed it first. Other channels
        // (e.g. a live WS session while USB is reconfigured) are
        // left untouched.
        return connectWith(parseInitConfig(configMap), replaceExisting = true, owner = "app")
    }

    fun init(configMap: Map<String, Any?>): Boolean {
        requireProvider(Feature.HID, config.hidTransportFactory)
        return connectWith(parseInitConfig(configMap), owner = "script")
    }

    /** Script init claims active; app/auto-connect must not steal a live script channel. */
    private fun claimActive(transport: String, owner: String?) {
        val active = SharedSession.activeTransport
        if (owner == "app" && active != null && active != transport &&
            SharedSession.sessions[active]?.handle?.isConnected == true
        ) return
        SharedSession.activeTransport = transport
    }

    private fun applyOwner(session: ChannelSession, owner: String?) {
        when (owner) {
            // The settings page claims the channel even when it was
            // already connected with the same endpoint.
            "app" -> session.owner = "app"
            // A script init on an app-owned channel must not steal
            // ownership (the session survives script stop).
            null -> Unit
            else -> if (session.owner == null) session.owner = owner
        }
    }

    internal fun connectWith(
        parsed: HidInitConfig,
        replaceExisting: Boolean = false,
        owner: String? = null,
    ): Boolean = synchronized(SharedSession.connectLock) {
        connectWithLocked(parsed, replaceExisting, owner)
    }

    private fun connectWithLocked(
        parsed: HidInitConfig,
        replaceExisting: Boolean,
        owner: String?,
    ): Boolean {
        if (config.hidTransportFactory == null) {
            bridgeError = "FEATURE_PROVIDER_MISSING: HID is registered as included " +
                "but no transport factory was wired in FeatureBridgeConfig"
            return false
        }
        if (parsed.transport in canonicalTransports &&
            parsed.transport !in config.hidTransports
        ) {
            val msg = "HID_TRANSPORT_NOT_INCLUDED: transport \"${parsed.transport}\" is not " +
                "packaged in this build (packaged: " +
                "${config.hidTransports.sorted().joinToString(",").ifEmpty { "none" }}); " +
                "tick it in the packaging feature selection (hid.transports) and rebuild"
            getOrCreateSession(parsed.transport).error = msg
            bridgeError = msg
            return false
        }
        if (parsed.transport !in canonicalTransports) {
            bridgeError = "HID_INVALID_TRANSPORT: unknown transport \"${parsed.transport}\", use ble|usb|network"
            return false
        }
        // Only this transport's slot can conflict; other channels
        // (USB APP channel vs WS vs BLE) coexist independently.
        val session = getOrCreateSession(parsed.transport)
        val current = session.handle
        if (current != null && (current.isConnected || current.isReconnecting || session.connecting)) {
            val last = session.lastInitConfig
            val sameEndpoint = last == null ||
                (parsed.centerUrl.isBlank() || parsed.centerUrl == last.centerUrl) &&
                (parsed.token.isBlank() || parsed.token == last.token) &&
                (parsed.deviceName.isBlank() || parsed.deviceName == last.deviceName)
            if (sameEndpoint) {
                if (current.isConnected) {
                    applyOwner(session, owner)
                    session.error = null
                    bridgeError = null
                    claimActive(parsed.transport, owner)
                    return true
                }
                // Same channel is already reconnecting internally.
                // Creating a second transport here orphans the first;
                // both reconnect with the same deviceId and kick each
                // other forever (UI stuck on 重连中). Other channels
                // remain connectable meanwhile.
                val msg = "HID_RECONNECTING: ${parsed.transport} session is reconnecting"
                session.error = msg
                bridgeError = msg
                return false
            }
            if (!replaceExisting) {
                val msg = "HID_ALREADY_CONNECTED: already connected via " +
                    "${parsed.transport} with a different endpoint/token/device; " +
                    "call hidEvent.close(\"${parsed.transport}\") before init with new config"
                session.error = msg
                bridgeError = msg
                return false
            }
            // Explicit switch from the settings page: close this
            // channel's old session (stops its internal reconnect
            // too) and fall through to create the requested one.
            // Other channels keep running.
            runCatching { current.stopAll() }
            runCatching { current.close() }
            session.handle = null
            session.connectedAtMs = 0
            session.owner = null
            session.lastInitConfig = null
        } else if (current != null) {
            // Dead slot on this channel (dropped, not reconnecting):
            // close it so a leaked socket/fd cannot resurrect as a
            // second session on this transport.
            runCatching { current.close() }
            session.handle = null
            session.connectedAtMs = 0
            session.owner = null
        }
        val created = config.hidTransportFactory!!.create(parsed.transport)
        if (created == null) {
            val msg = when (parsed.transport) {
                "usb" -> "HID_USB_NOT_IMPLEMENTED: no USB transport was wired " +
                    "in this build; use transport:\"network\" to reach the " +
                    "Ubuntu AOA HID host"
                "ble" -> "HID_BLE_NOT_IMPLEMENTED: no BLE transport was wired " +
                    "in this build; use transport:\"usb\" or \"network\""
                else -> "HID_INVALID_TRANSPORT: unknown transport \"${parsed.transport}\", use ble|usb|network"
            }
            session.error = msg
            bridgeError = msg
            if (SharedSession.activeTransport == parsed.transport) {
                fallbackActive(excluding = parsed.transport)
            }
            return false
        }
        // Publish the session before connect() so status() shows this
        // channel as connecting (with peer/owner) while it blocks.
        session.handle = created
        session.connecting = true
        session.error = null
        session.peer = when (parsed.transport) {
            "network" -> parsed.centerUrl
            "ble" -> parsed.deviceName
            else -> "USB 配件通道"
        }
        applyOwner(session, owner)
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
        val ok = try {
            created.connect(withScreen)
        } finally {
            session.connecting = false
        }
        if (ok) {
            session.lastInitConfig = parsed
            session.connectedAtMs = System.currentTimeMillis()
            session.error = null
            bridgeError = null
            claimActive(parsed.transport, owner)
        } else {
            // Keep the placeholder for per-channel error/peer status;
            // other channels and the active channel are untouched
            // unless the failed channel was the active one.
            session.handle = null
            session.connectedAtMs = 0
            session.owner = null
            session.lastInitConfig = null
            session.error = created.lastError
            bridgeError = created.lastError
            if (SharedSession.activeTransport == parsed.transport) {
                fallbackActive(excluding = parsed.transport)
            }
        }
        return ok
    }

    /**
     * Fixed pixel offset micro-adjustment (AScript set_offset style).
     * Applies immediately to EVERY connected channel, otherwise
     * carried in the next hello. Persistence is the app layer's job
     * (see HidEventModule).
     */
    fun setOffset(offsetX: Int, offsetY: Int): Boolean {
        pendingOffsetX = offsetX
        pendingOffsetY = offsetY
        pruneAllDead()
        val connected = SharedSession.sessions.values.filter { it.handle?.isConnected == true }
        if (connected.isEmpty()) return true
        var allOk = true
        var firstError: String? = null
        for (session in connected) {
            val handle = session.handle ?: continue
            val ok = handle.setOffset(offsetX, offsetY)
            session.error = if (ok) null else handle.lastError
            if (!ok) {
                allOk = false
                if (firstError == null) firstError = handle.lastError
            }
        }
        bridgeError = if (allOk) null else firstError
        return allOk
    }

    /** True when ANY channel (usb/network/ble) is connected. */
    fun isConnected(): Boolean = isAnyConnected()

    /** True when ANY channel (usb/network/ble) is connected. */
    fun isAnyConnected(): Boolean {
        pruneAllDead()
        resolveActiveSession()
        return SharedSession.sessions.values.any { it.handle?.isConnected == true }
    }

    /** True only when exactly this channel is connected. */
    fun isConnected(transport: String): Boolean {
        val session = sessionFor(transport) ?: return false
        return pruneDead(session)
    }

    /** Error of the active channel (or the last bridge-level error). */
    fun getErrorMsg(): String? {
        val active = resolveActiveSession()
        return active?.handle?.lastError ?: active?.error ?: bridgeError
    }

    /** Error of exactly one channel, for BleBridge / channel buttons. */
    internal fun getErrorMsgFor(transport: String): String? {
        val session = sessionFor(transport) ?: return bridgeError
        return session.handle?.lastError ?: session.error
    }

    /** Close the active channel only; other channels keep running. */
    fun close(): Boolean {
        val active = resolveActiveSession() ?: run {
            bridgeError = "HID_NOT_CONNECTED: close() with no active connection"
            return false
        }
        return closeTransport(active.transport)
    }

    /** Close exactly one channel ("usb" / "network" / "ble"). */
    fun close(transport: String): Boolean = closeTransport(transport)

    internal fun closeTransport(transport: String): Boolean {
        val name = normalizeTransport(transport)
        if (name !in canonicalTransports) {
            bridgeError = "HID_INVALID_TRANSPORT: unknown transport \"$transport\", use ble|usb|network"
            return false
        }
        synchronized(SharedSession.connectLock) {
            val session = SharedSession.sessions[name]
            val current = session?.handle
            if (session == null || current == null) {
                bridgeError = "HID_NOT_CONNECTED: close(\"$name\") with no active $name connection"
                return false
            }
            val stopped = runCatching { current.stopAll() }.getOrDefault(false)
            val closed = runCatching { current.close() }.getOrDefault(false)
            session.handle = null
            session.connecting = false
            session.owner = null
            if (session.connectedAtMs > 0) {
                session.lastDisconnectAtMs = System.currentTimeMillis()
                session.lastDisconnectReason = "HID_CLOSED: $name 通道已主动断开"
            }
            session.connectedAtMs = 0
            session.lastInitConfig = null
            session.error = if (stopped && closed) {
                null
            } else {
                current.lastError ?: "HID_CLOSE_FAILED: stopAll=$stopped close=$closed"
            }
            bridgeError = session.error
            if (SharedSession.activeTransport == name) {
                fallbackActive(excluding = name)
            }
            return stopped && closed
        }
    }

    internal fun releaseForScriptStop() {
        synchronized(SharedSession.connectLock) {
            var activeRemoved = false
            for (session in SharedSession.sessions.values.toList()) {
                val handle = session.handle ?: continue
                // Never leave a touch/key held on any channel.
                runCatching { handle.stopAll() }
                // A connection opened from the in-app settings page
                // survives script stop; only script-owned sessions
                // are closed here, per channel.
                if (session.owner == "app") continue
                runCatching { handle.close() }
                session.handle = null
                session.connecting = false
                session.owner = null
                session.connectedAtMs = 0
                session.lastInitConfig = null
                if (SharedSession.activeTransport == session.transport) activeRemoved = true
            }
            if (activeRemoved) fallbackActive()
        }
    }

    // ---- actions (delegate, or HID_NOT_CONNECTED) --------------------------

    private fun invalid(msg: String): Boolean {
        bridgeError = "HID_INVALID_ARGUMENT: $msg"
        return false
    }

    private fun validPoint(x: Int, y: Int): Boolean =
        if (x < 0 || y < 0) invalid("coordinates must be >= 0, was ($x, $y)") else true

    private fun notConnectedMsgFor(transport: String?): String = when (transport) {
        null -> "HID_NOT_CONNECTED: call hidEvent.init({...}) first"
        "ble" -> "HID_NOT_CONNECTED: bleEvent needs a BLE connection; " +
            "call bleEvent.startConnect(...) or hidEvent.init({transport:\"ble\"}) first"
        "usb" -> "HID_NOT_CONNECTED: needs a USB connection; " +
            "call hidEvent.initUsbDeviceByUsb() or hidEvent.init({transport:\"usb\"}) first"
        "network" -> "HID_NOT_CONNECTED: needs a network (WS) connection; " +
            "call hidEvent.init({transport:\"network\", centerUrl:...}) first"
        else -> "HID_NOT_CONNECTED: no $transport connection"
    }

    /**
     * Run [block] on exactly [transport]'s session, or on the active
     * session when [transport] is null. Never falls through to a
     * different channel when a specific transport was requested.
     */
    private fun actionOn(
        transport: String?,
        notConnectedMsg: String,
        block: (HidTransportHandle) -> Boolean,
    ): Boolean {
        val session = if (transport == null) {
            resolveActiveSession()
        } else {
            sessionFor(transport)?.also { pruneDead(it) }
        }
        val current = session?.handle
        if (session == null || current == null || !current.isConnected) {
            bridgeError = notConnectedMsg +
                ((current?.lastError ?: session?.error)?.let { " (last error: $it)" } ?: "")
            return false
        }
        val ok = block(current)
        session.error = if (ok) null else current.lastError
        bridgeError = session.error
        return ok
    }

    private fun action(block: (HidTransportHandle) -> Boolean): Boolean =
        actionOn(null, notConnectedMsgFor(null), block)

    private fun actionOnTransport(
        transport: String,
        block: (HidTransportHandle) -> Boolean,
    ): Boolean {
        val name = normalizeTransport(transport)
        return actionOn(name, notConnectedMsgFor(name), block)
    }

    fun clickPoint(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else action { it.clickPoint(x, y) }
    internal fun clickPoint(transport: String, x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else actionOnTransport(transport) { it.clickPoint(x, y) }
    fun doubleClickPoint(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else action { it.doubleClickPoint(x, y) }
    internal fun doubleClickPoint(transport: String, x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else actionOnTransport(transport) { it.doubleClickPoint(x, y) }
    fun press(x: Int, y: Int, delayMs: Long): Boolean = when {
        !validPoint(x, y) -> false
        delayMs < 0 -> invalid("delayMs must be >= 0, was $delayMs")
        else -> action { it.press(x, y, delayMs) }
    }
    internal fun press(transport: String, x: Int, y: Int, delayMs: Long): Boolean = when {
        !validPoint(x, y) -> false
        delayMs < 0 -> invalid("delayMs must be >= 0, was $delayMs")
        else -> actionOnTransport(transport) { it.press(x, y, delayMs) }
    }
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean = when {
        !validPoint(x1, y1) || !validPoint(x2, y2) -> false
        durationMs < 0 -> invalid("durationMs must be >= 0, was $durationMs")
        else -> action { it.swipe(x1, y1, x2, y2, durationMs) }
    }
    internal fun swipe(transport: String, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean = when {
        !validPoint(x1, y1) || !validPoint(x2, y2) -> false
        durationMs < 0 -> invalid("durationMs must be >= 0, was $durationMs")
        else -> actionOnTransport(transport) { it.swipe(x1, y1, x2, y2, durationMs) }
    }

    private fun parseMultiTouch(
        points: List<Map<String, Any?>>,
        timeoutMs: Long,
    ): List<HidTouchPointInput>? {
        if (points.isEmpty()) {
            invalid("multiTouch points must not be empty")
            return null
        }
        if (timeoutMs < 0) {
            invalid("timeoutMs must be >= 0, was $timeoutMs")
            return null
        }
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
            invalid("multiTouch action must be 0|1|2, was ${it.action}")
            return null
        }
        parsed.firstOrNull { it.pointer !in 1..10 }?.let {
            invalid("multiTouch pointer must be in 1..10, was ${it.pointer}")
            return null
        }
        parsed.firstOrNull { it.x < 0 || it.y < 0 || it.delayMs < 0 }?.let {
            invalid("multiTouch x/y/delay must be >= 0")
            return null
        }
        return parsed
    }

    fun multiTouch(points: List<Map<String, Any?>>, timeoutMs: Long): Boolean {
        val parsed = parseMultiTouch(points, timeoutMs) ?: return false
        return action { it.multiTouch(parsed, timeoutMs) }
    }
    internal fun multiTouch(transport: String, points: List<Map<String, Any?>>, timeoutMs: Long): Boolean {
        val parsed = parseMultiTouch(points, timeoutMs) ?: return false
        return actionOnTransport(transport) { it.multiTouch(parsed, timeoutMs) }
    }

    fun touchDown(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else action { it.touchDown(x, y) }
    internal fun touchDown(transport: String, x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else actionOnTransport(transport) { it.touchDown(x, y) }
    fun touchMove(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else action { it.touchMove(x, y) }
    internal fun touchMove(transport: String, x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else actionOnTransport(transport) { it.touchMove(x, y) }
    fun touchUp(x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else action { it.touchUp(x, y) }
    internal fun touchUp(transport: String, x: Int, y: Int): Boolean =
        if (!validPoint(x, y)) false else actionOnTransport(transport) { it.touchUp(x, y) }
    fun home(): Boolean = action { it.home() }
    internal fun home(transport: String): Boolean = actionOnTransport(transport) { it.home() }
    fun back(): Boolean = action { it.back() }
    internal fun back(transport: String): Boolean = actionOnTransport(transport) { it.back() }
    fun recents(): Boolean = action { it.recents() }
    internal fun recents(transport: String): Boolean = actionOnTransport(transport) { it.recents() }
    fun openNotification(): Boolean = action { it.openNotification() }
    internal fun openNotification(transport: String): Boolean =
        actionOnTransport(transport) { it.openNotification() }
    fun keyPress(modifier: String, keyCode: Int): Boolean =
        if (keyCode <= 0) invalid("keyCode must be > 0, was $keyCode")
        else action { it.keyPress(modifier, keyCode) }
    internal fun keyPress(transport: String, modifier: String, keyCode: Int): Boolean =
        if (keyCode <= 0) invalid("keyCode must be > 0, was $keyCode")
        else actionOnTransport(transport) { it.keyPress(modifier, keyCode) }
    fun keyPressChar(modifier: String, char: String): Boolean =
        if (char.length != 1) invalid("keyPressChar expects exactly one character, was \"$char\"")
        else action { it.keyPressChar(modifier, char) }
    internal fun keyPressChar(transport: String, modifier: String, char: String): Boolean =
        if (char.length != 1) invalid("keyPressChar expects exactly one character, was \"$char\"")
        else actionOnTransport(transport) { it.keyPressChar(modifier, char) }
    /** Stop held touches/keys on the active channel only. */
    fun stopAll(): Boolean = action { it.stopAll() }
    internal fun stopAll(transport: String): Boolean = actionOnTransport(transport) { it.stopAll() }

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
        return connectWith(
            HidInitConfig(transport = "network", centerUrl = centerUrl),
            owner = "script",
        )
    }

    /**
     * Legacy pair of initUsbDevice() (network mode): closes the
     * active channel only. Use close("usb") to close the USB channel
     * explicitly regardless of which channel is active.
     */
    fun closeUsbDevice(): Boolean = close()

    /**
     * Direct-USB aliases: target the usb session specifically,
     * regardless of the active transport (NDJSON on the AOA accessory
     * stream to the Ubuntu host). The host must already have switched
     * the phone into accessory mode and be running `hid-host
     * serve-usb`; this never triggers the switch.
     */
    fun initUsbDeviceByUsb(): Boolean {
        requireProvider(Feature.HID, config.hidTransportFactory)
        return connectWith(HidInitConfig(transport = "usb"), owner = "script")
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
        val parsed = parseMultiTouch(points, timeoutMs) ?: return false
        return usbAction("multiTouchByUsb") { it.multiTouch(parsed, timeoutMs) }
    }

    fun homeByUsb(): Boolean = usbAction("homeByUsb") { it.home() }
    fun backByUsb(): Boolean = usbAction("backByUsb") { it.back() }
    fun recentAppsByUsb(): Boolean = usbAction("recentAppsByUsb") { it.recents() }
    fun openNotificationByUsb(): Boolean =
        usbAction("openNotificationByUsb") { it.openNotification() }

    private fun usbAction(
        method: String,
        block: (HidTransportHandle) -> Boolean,
    ): Boolean = actionOn(
        "usb",
        "HID_NOT_CONNECTED: hidEvent.$method needs a USB " +
            "connection; call hidEvent.initUsbDeviceByUsb() or " +
            "hidEvent.init({transport:\"usb\"}) first",
        block,
    )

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
 * `bleEvent` global: alias layer over the ble session of [HidBridge],
 * forcing transport=ble. Every bleEvent call targets the ble channel
 * specifically (isConnected/close/actions never fall through to a
 * live usb/network session, and closing ble leaves them running).
 * The app factory wires the real BLE transport (BleHidTransport, GATT
 * client); builds without a BLE transport report
 * HID_BLE_NOT_IMPLEMENTED instead.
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
            owner = "script",
        )
    }

    fun stopConnect(): Boolean = hid.close("ble")
    fun isConnected(): Boolean = hid.isConnected("ble")
    fun getErrorMsg(): String? = hid.getErrorMsgFor("ble")
    fun init(configMap: Map<String, Any?>): Boolean =
        hid.init(configMap + ("transport" to "ble"))

    fun close(): Boolean = hid.close("ble")
    fun clickPoint(x: Int, y: Int): Boolean = hid.clickPoint("ble", x, y)
    fun doubleClickPoint(x: Int, y: Int): Boolean = hid.doubleClickPoint("ble", x, y)

    /** Legacy bleEvent shape; interval is accepted and ignored for now. */
    fun doubleClick(x: Int, y: Int, @Suppress("UNUSED_PARAMETER") intervalMs: Long): Boolean =
        hid.doubleClickPoint("ble", x, y)

    fun press(x: Int, y: Int, delayMs: Long): Boolean = hid.press("ble", x, y, delayMs)
    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        hid.swipe("ble", x1, y1, x2, y2, durationMs)

    fun multiTouch(points: List<Map<String, Any?>>, timeoutMs: Long): Boolean =
        hid.multiTouch("ble", points, timeoutMs)

    fun touchDown(x: Int, y: Int): Boolean = hid.touchDown("ble", x, y)
    fun touchMove(x: Int, y: Int): Boolean = hid.touchMove("ble", x, y)
    fun touchUp(x: Int, y: Int): Boolean = hid.touchUp("ble", x, y)
    fun home(): Boolean = hid.home("ble")
    fun back(): Boolean = hid.back("ble")
    fun recents(): Boolean = hid.recents("ble")
    fun openNotification(): Boolean = hid.openNotification("ble")
    fun keyPress(modifier: String, keyCode: Int): Boolean = hid.keyPress("ble", modifier, keyCode)
    fun keyPressChar(modifier: String, char: String): Boolean = hid.keyPressChar("ble", modifier, char)
    fun stopAll(): Boolean = hid.stopAll("ble")
    /** Offset applies to every connected channel (see HidBridge.setOffset). */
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
