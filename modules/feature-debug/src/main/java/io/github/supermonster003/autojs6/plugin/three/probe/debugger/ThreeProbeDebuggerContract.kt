package io.github.supermonster003.autojs6.plugin.three.probe.debugger

import org.autojs.plugin.debug.adapter.api.DebugAdapterActions
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract
import org.autojs.plugin.debug.adapter.api.DebugAdapterIds

/**
 * Identity and contract constants of the plugin (roadmap section 4, D1). JVM tests keep them equal to the build
 * resources, the Manifest and the README sources.
 * zh-CN: 插件的身份与契约常量 (路线图第 4 节, D1). JVM 测试保证其与构建资源, Manifest 及 README 源一致.
 *
 * The identity and service literals come from the host contract module `plugin-api/debug-adapter-api`
 * (`libs/debug-adapter-api.aar`, roadmap P2.1, decision T40); the status and error vocabulary is used straight from
 * `DebugAdapterContract`.
 * zh-CN: 身份与服务字面量来自宿主契约模块 `plugin-api/debug-adapter-api` (`libs/debug-adapter-api.aar`, 路线图 P2.1, 决策 T40);
 * 状态与错误词表直接使用 `DebugAdapterContract`.
 */
object ThreeProbeDebuggerContract {

    const val PLUGIN_ID = DebugAdapterIds.PLUGIN_ID
    const val ENGINE = DebugAdapterIds.ENGINE
    const val VARIANT = DebugAdapterIds.VARIANT_DEFAULT

    const val INFO_ACTION = DebugAdapterActions.INFO
    const val INFO_CATEGORY = PLUGIN_ID

    const val SERVICE_ACTION = DebugAdapterActions.SERVICE_ACTION
    const val SERVICE_CATEGORY = DebugAdapterActions.SERVICE_CATEGORY
    const val PLUGIN_PERMISSION = DebugAdapterActions.PLUGIN_PERMISSION

    /** Process of the debug adapter service (roadmap T15). zh-CN: 调试适配器服务所在进程 (路线图 T15). */
    const val SERVICE_PROCESS_SUFFIX = ":debug_adapter"

    /**
     * The host build the plugin requires (roadmap T28): 6641, the first host build that carries the debug adapter
     * contract. It may rise above `DebugAdapterIds.REQUIRED_HOST_VERSION_CODE` but never fall below it.
     * zh-CN: 插件要求的宿主构建号 (路线图 T28): 6641, 即首个带调试适配器契约的宿主构建. 可以高于
     * `DebugAdapterIds.REQUIRED_HOST_VERSION_CODE`, 但不能低于它.
     */
    const val REQUIRED_HOST_VERSION = 6641L

    /** Default ports of the DAP listener and the Inspector relay (roadmap D1). zh-CN: DAP 监听与 Inspector 中继的默认端口 (路线图 D1). */
    const val DEFAULT_DAP_PORT = DebugAdapterContract.DEFAULT_DAP_PORT
    const val DEFAULT_RELAY_PORT = DebugAdapterContract.DEFAULT_RELAY_PORT

    /** The plugin instruction resource of the Plugin Center. zh-CN: 插件中心使用的插件说明资源. */
    const val INSTRUCTION_REFERENCE = "@raw/plugin_instruction"

    /**
     * The only package the debug adapter service accepts as its caller (roadmap T24): the AutoJs6 host, checked with its
     * UID, version and signers.
     * zh-CN: 调试适配器服务唯一接受的调用方包名 (路线图 T24): AutoJs6 宿主, 同时校验其 UID, 版本与签名.
     */
    const val HOST_PACKAGE_NAME = "org.autojs.autojs6"

    /**
     * The DAP specification version the plugin follows (roadmap T14, `debugAdapterDapSpecVersion`).
     * zh-CN: 插件遵循的 DAP 规范版本 (路线图 T14, `debugAdapterDapSpecVersion`).
     */
    const val DAP_SPEC_VERSION = "1.71"

    /**
     * `debugAdapterSettingsVersion`: 1 since roadmap P4.2 ships the `OPEN_SETTINGS` activity and the saved settings
     * (decisions T98, T150).
     * zh-CN: `debugAdapterSettingsVersion`: 路线图 P4.2 提供 `OPEN_SETTINGS` 活动与已保存的设置后为 1 (决策 T98, T150).
     */
    const val SETTINGS_VERSION = 1

    /**
     * `debugAdapterEngines`: engines this build can debug. Empty while the listener only listened (P3.1); roadmap P3.3
     * adds `rhino`, P3.7 adds `node` (decision T98).
     * zh-CN: `debugAdapterEngines`: 本构建能调试的引擎. 监听只是监听时 (P3.1) 为空; 路线图 P3.3 加入 `rhino`, P3.7 加入 `node` (决策 T98).
     */
    val ENGINES: List<String> = listOf(DebugAdapterContract.ENGINE_RHINO, DebugAdapterContract.ENGINE_NODE)

    /**
     * `debugAdapterFeatures`: optional features this build implements (decision T98), the features of
     * [io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap.AdapterSupport.CURRENT] in contract order.
     * zh-CN: `debugAdapterFeatures`: 本构建实现的可选特性 (决策 T98), 即 `AdapterSupport.CURRENT` 的特性, 按契约顺序排列.
     */
    val FEATURES: List<String> = listOf(
        DebugAdapterContract.FEATURE_CONDITIONAL_BREAKPOINTS,
        DebugAdapterContract.FEATURE_HIT_CONDITIONAL_BREAKPOINTS,
        DebugAdapterContract.FEATURE_LOG_POINTS,
        DebugAdapterContract.FEATURE_BREAKPOINT_LOCATIONS,
        DebugAdapterContract.FEATURE_EXCEPTION_INFO,
        DebugAdapterContract.FEATURE_SET_VARIABLE,
        DebugAdapterContract.FEATURE_COMPLETIONS,
        DebugAdapterContract.FEATURE_LOADED_SOURCES,
        DebugAdapterContract.FEATURE_JUST_MY_CODE,
        DebugAdapterContract.FEATURE_CHILD_SESSIONS,
        DebugAdapterContract.FEATURE_UI_THREAD_PAUSE,
        DebugAdapterContract.FEATURE_TYPESCRIPT_SOURCE_MAPS,
        DebugAdapterContract.FEATURE_NODE_LAUNCH,
        DebugAdapterContract.FEATURE_SOURCE_NAMES,
        DebugAdapterContract.FEATURE_NODE_CHILD_TARGETS,
        DebugAdapterContract.FEATURE_DATA_BREAKPOINTS,
    )

}
