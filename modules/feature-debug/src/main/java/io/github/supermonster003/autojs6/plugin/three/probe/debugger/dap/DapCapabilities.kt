package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.BrokerInfo
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract

/**
 * What this build of the plugin maps: DAP requests it handles and optional features (contract `FEATURE_*`) it turns
 * into DAP behavior. A request or capability is offered only when the plugin maps it and the host broker announces the
 * broker methods and features it needs (roadmap P3.2: capabilities trimmed by the broker).
 * zh-CN: 本插件构建能映射的内容: 它处理的 DAP 请求, 以及它能转成 DAP 行为的可选特性 (契约 `FEATURE_*`). 只有插件能映射, 且宿主代理声明了
 * 所需的代理方法与特性时, 才提供对应的请求或能力 (路线图 P3.2: 按宿主代理声明的能力裁剪).
 */
internal data class AdapterSupport(val requests: Set<String>, val features: Set<String>) {

    /**
     * True when [command] is mapped here, the broker serves every method it needs and both sides have every feature
     * it needs (data breakpoints: roadmap P10.2d).
     * zh-CN: [command] 在此有映射, 代理提供它需要的全部方法, 且双方都具备它需要的全部特性时为 true (数据断点: 路线图 P10.2d).
     */
    fun serves(command: String, broker: BrokerInfo): Boolean =
        command in requests &&
            DapCommands.requiredMethods(command).all(broker::supports) &&
            DapCommands.requiredFeatures(command).all { hasFeature(it, broker) }

    fun hasFeature(feature: String, broker: BrokerInfo): Boolean = feature in features && broker.hasFeature(feature)

    companion object {

        /**
         * Roadmap P3.2: the transport and `initialize` only.
         * zh-CN: 路线图 P3.2: 只有传输与 `initialize`.
         */
        val TRANSPORT_ONLY = AdapterSupport(setOf(DapCommands.INITIALIZE, DapCommands.DISCONNECT), emptySet())

        /**
         * Roadmap P3.3: the Rhino requests of D10. `loadedSources` is P3.4; child sessions P3.8; Node.js P3.7.
         * zh-CN: 路线图 P3.3: D10 列出的 Rhino 请求. `loadedSources` 属于 P3.4; 子会话属于 P3.8; Node.js 属于 P3.7.
         */
        val REQUEST_MAPPING = AdapterSupport(
            setOf(
                DapCommands.INITIALIZE, DapCommands.DISCONNECT, DapCommands.LAUNCH, DapCommands.ATTACH,
                DapCommands.CONFIGURATION_DONE, DapCommands.SET_BREAKPOINTS, DapCommands.SET_EXCEPTION_BREAKPOINTS,
                DapCommands.BREAKPOINT_LOCATIONS, DapCommands.THREADS, DapCommands.STACK_TRACE, DapCommands.SCOPES,
                DapCommands.VARIABLES, DapCommands.EVALUATE, DapCommands.SET_VARIABLE, DapCommands.COMPLETIONS,
                DapCommands.CONTINUE, DapCommands.NEXT, DapCommands.STEP_IN, DapCommands.STEP_OUT, DapCommands.PAUSE,
                DapCommands.EXCEPTION_INFO, DapCommands.RESTART, DapCommands.TERMINATE, DapCommands.SOURCE,
            ),
            setOf(
                DebugAdapterContract.FEATURE_CONDITIONAL_BREAKPOINTS,
                DebugAdapterContract.FEATURE_HIT_CONDITIONAL_BREAKPOINTS,
                DebugAdapterContract.FEATURE_LOG_POINTS,
                DebugAdapterContract.FEATURE_BREAKPOINT_LOCATIONS,
                DebugAdapterContract.FEATURE_EXCEPTION_INFO,
                DebugAdapterContract.FEATURE_SET_VARIABLE,
                DebugAdapterContract.FEATURE_COMPLETIONS,
                DebugAdapterContract.FEATURE_JUST_MY_CODE,
                DebugAdapterContract.FEATURE_UI_THREAD_PAUSE,
            ),
        )

        /**
         * Roadmap P3.4: adds `loadedSources` with `loadedSource` events, and TypeScript sources whose positions the host
         * maps (the plugin maps their paths like any other source).
         * zh-CN: 路线图 P3.4: 增加 `loadedSources` 与 `loadedSource` 事件, 以及由宿主换算位置的 TypeScript 源 (插件像其他源一样换算其路径).
         */
        val SOURCE_MAPPING = AdapterSupport(
            REQUEST_MAPPING.requests + DapCommands.LOADED_SOURCES,
            REQUEST_MAPPING.features + DebugAdapterContract.FEATURE_LOADED_SOURCES + DebugAdapterContract.FEATURE_TYPESCRIPT_SOURCE_MAPS,
        )

        /**
         * Roadmap P3.7: launch with engine `node`, debugged by a CDP front end through the Node.js Inspector relay.
         * zh-CN: 路线图 P3.7: 以 `node` 引擎启动, 由 CDP 前端经 Node.js Inspector 中继调试.
         */
        val NODE_RELAY = AdapterSupport(
            SOURCE_MAPPING.requests,
            SOURCE_MAPPING.features + DebugAdapterContract.FEATURE_NODE_LAUNCH,
        )

        /**
         * Roadmap P3.8: child scripts in sessions of their own (`startDebugging`); joining the parent needs no feature.
         * zh-CN: 路线图 P3.8: 子脚本使用独立会话 (`startDebugging`); 并入父会话不需要特性.
         */
        val CHILD_SESSIONS = AdapterSupport(
            NODE_RELAY.requests,
            NODE_RELAY.features + DebugAdapterContract.FEATURE_CHILD_SESSIONS,
        )

        /**
         * Batch 6 contract additions: full source names (Q104 B) and Rhino children of a Node.js launch (Q99 B).
         * zh-CN: 批次 6 的契约增补: 完整源名 (Q104 B) 与 Node.js 启动的 Rhino 子脚本 (Q99 B).
         */
        val CONTRACT_ADDITIONS = AdapterSupport(
            CHILD_SESSIONS.requests,
            CHILD_SESSIONS.features + DebugAdapterContract.FEATURE_SOURCE_NAMES + DebugAdapterContract.FEATURE_NODE_CHILD_TARGETS,
        )

        /**
         * Roadmap P10.2d (Q34 A, plugin 1.1.0): data breakpoints (`dataBreakpointInfo`, `setDataBreakpoints`), offered
         * only when the host announces feature `data_breakpoints`.
         * zh-CN: 路线图 P10.2d (Q34 A, 插件 1.1.0): 数据断点 (`dataBreakpointInfo`, `setDataBreakpoints`), 只在宿主声明特性
         * `data_breakpoints` 时提供.
         */
        val DATA_BREAKPOINTS = AdapterSupport(
            CONTRACT_ADDITIONS.requests + DapCommands.DATA_BREAKPOINT_INFO + DapCommands.SET_DATA_BREAKPOINTS,
            CONTRACT_ADDITIONS.features + DebugAdapterContract.FEATURE_DATA_BREAKPOINTS,
        )

        /**
         * What the current build maps.
         * zh-CN: 当前构建能映射的内容.
         */
        val CURRENT = DATA_BREAKPOINTS

    }

}

/**
 * DAP command names and the broker methods each one needs (debug adapter protocol v1, "Broker Methods").
 * zh-CN: DAP 命令名与各命令所需的代理方法 (调试适配器协议 v1, "Broker Methods").
 */
internal object DapCommands {

    const val INITIALIZE = "initialize"
    const val DISCONNECT = "disconnect"
    const val LAUNCH = "launch"
    const val ATTACH = "attach"
    const val CONFIGURATION_DONE = "configurationDone"
    const val SET_BREAKPOINTS = "setBreakpoints"
    const val SET_EXCEPTION_BREAKPOINTS = "setExceptionBreakpoints"
    const val BREAKPOINT_LOCATIONS = "breakpointLocations"
    const val THREADS = "threads"
    const val STACK_TRACE = "stackTrace"
    const val SCOPES = "scopes"
    const val VARIABLES = "variables"
    const val EVALUATE = "evaluate"
    const val SET_VARIABLE = "setVariable"
    const val COMPLETIONS = "completions"
    const val CONTINUE = "continue"
    const val NEXT = "next"
    const val STEP_IN = "stepIn"
    const val STEP_OUT = "stepOut"
    const val PAUSE = "pause"
    const val EXCEPTION_INFO = "exceptionInfo"
    const val RESTART = "restart"
    const val TERMINATE = "terminate"
    const val SOURCE = "source"
    const val LOADED_SOURCES = "loadedSources"
    const val DATA_BREAKPOINT_INFO = "dataBreakpointInfo"
    const val SET_DATA_BREAKPOINTS = "setDataBreakpoints"

    private val REQUIRED_METHODS: Map<String, List<String>> = mapOf(
        LAUNCH to listOf(DebugAdapterContract.METHOD_TARGET_LAUNCH),
        ATTACH to listOf(DebugAdapterContract.METHOD_TARGET_ATTACH),
        SET_BREAKPOINTS to listOf(DebugAdapterContract.METHOD_BREAKPOINTS_SET),
        SET_EXCEPTION_BREAKPOINTS to listOf(DebugAdapterContract.METHOD_EXCEPTIONS_SET_FILTERS),
        BREAKPOINT_LOCATIONS to listOf(DebugAdapterContract.METHOD_BREAKPOINTS_LOCATIONS),
        THREADS to listOf(DebugAdapterContract.METHOD_THREADS_LIST),
        STACK_TRACE to listOf(DebugAdapterContract.METHOD_STACK_FRAMES),
        SCOPES to listOf(DebugAdapterContract.METHOD_STACK_SCOPES),
        VARIABLES to listOf(DebugAdapterContract.METHOD_VARIABLES_LIST),
        EVALUATE to listOf(DebugAdapterContract.METHOD_EVALUATE),
        SET_VARIABLE to listOf(DebugAdapterContract.METHOD_VARIABLES_SET),
        COMPLETIONS to listOf(DebugAdapterContract.METHOD_COMPLETIONS),
        CONTINUE to listOf(DebugAdapterContract.METHOD_THREAD_CONTINUE),
        NEXT to listOf(DebugAdapterContract.METHOD_THREAD_NEXT),
        STEP_IN to listOf(DebugAdapterContract.METHOD_THREAD_STEP_IN),
        STEP_OUT to listOf(DebugAdapterContract.METHOD_THREAD_STEP_OUT),
        PAUSE to listOf(DebugAdapterContract.METHOD_THREAD_PAUSE),
        EXCEPTION_INFO to listOf(DebugAdapterContract.METHOD_EXCEPTION_INFO),
        RESTART to listOf(DebugAdapterContract.METHOD_TARGET_TERMINATE, DebugAdapterContract.METHOD_TARGET_LAUNCH),
        TERMINATE to listOf(DebugAdapterContract.METHOD_TARGET_TERMINATE),
        SOURCE to listOf(DebugAdapterContract.METHOD_SOURCES_CONTENT),
        LOADED_SOURCES to listOf(DebugAdapterContract.METHOD_SOURCES_LIST),
        DATA_BREAKPOINT_INFO to listOf(DebugAdapterContract.METHOD_BREAKPOINTS_DATA_INFO),
        SET_DATA_BREAKPOINTS to listOf(DebugAdapterContract.METHOD_BREAKPOINTS_SET_DATA),
    )

    /**
     * Features a command needs besides its methods: the data breakpoint methods exist in every version 1 host, but only a
     * host that announces `data_breakpoints` serves them (roadmap P10.2c / P10.2d).
     * zh-CN: 命令在方法之外还需要的特性: 数据断点的方法在所有版本 1 的宿主中都存在, 但只有声明了 `data_breakpoints` 的宿主才提供它们
     * (路线图 P10.2c / P10.2d).
     */
    private val REQUIRED_FEATURES: Map<String, List<String>> = mapOf(
        DATA_BREAKPOINT_INFO to listOf(DebugAdapterContract.FEATURE_DATA_BREAKPOINTS),
        SET_DATA_BREAKPOINTS to listOf(DebugAdapterContract.FEATURE_DATA_BREAKPOINTS),
    )

    /**
     * Every command the plugin maps in some roadmap stage; other DAP requests are unsupported for good.
     * zh-CN: 插件在某个路线图阶段会映射的全部命令; 其他 DAP 请求一律不支持.
     */
    val ALL: Set<String> = setOf(
        INITIALIZE, DISCONNECT, LAUNCH, ATTACH, CONFIGURATION_DONE, SET_BREAKPOINTS, SET_EXCEPTION_BREAKPOINTS,
        BREAKPOINT_LOCATIONS, THREADS, STACK_TRACE, SCOPES, VARIABLES, EVALUATE, SET_VARIABLE, COMPLETIONS, CONTINUE,
        NEXT, STEP_IN, STEP_OUT, PAUSE, EXCEPTION_INFO, RESTART, TERMINATE, SOURCE, LOADED_SOURCES, DATA_BREAKPOINT_INFO,
        SET_DATA_BREAKPOINTS,
    )

    fun requiredMethods(command: String): List<String> = REQUIRED_METHODS[command].orEmpty()

    fun requiredFeatures(command: String): List<String> = REQUIRED_FEATURES[command].orEmpty()

}

/**
 * The `initialize` answer (DAP `Capabilities`): only capabilities that are true are written; `exceptionBreakpointFilters`
 * is always present.
 * zh-CN: `initialize` 的应答 (DAP `Capabilities`): 只写出为 true 的能力; `exceptionBreakpointFilters` 总是存在.
 */
internal object DapCapabilities {

    const val FILTER_LABEL_ALL = "All Exceptions"

    const val FILTER_LABEL_UNCAUGHT = "Uncaught Exceptions"

    fun build(broker: BrokerInfo, support: AdapterSupport): JsonObject = buildJsonObject {
        fun flag(name: String, value: Boolean) {
            if (value) put(name, true)
        }

        fun serves(command: String) = support.serves(command, broker)

        fun feature(name: String) = support.hasFeature(name, broker)

        val breakpoints = serves(DapCommands.SET_BREAKPOINTS)
        val evaluate = serves(DapCommands.EVALUATE)
        flag("supportsConfigurationDoneRequest", DapCommands.CONFIGURATION_DONE in support.requests)
        flag("supportsConditionalBreakpoints", breakpoints && feature(DebugAdapterContract.FEATURE_CONDITIONAL_BREAKPOINTS))
        flag("supportsHitConditionalBreakpoints", breakpoints && feature(DebugAdapterContract.FEATURE_HIT_CONDITIONAL_BREAKPOINTS))
        flag("supportsLogPoints", breakpoints && feature(DebugAdapterContract.FEATURE_LOG_POINTS))
        flag(
            "supportsEvaluateForHovers",
            evaluate && DebugAdapterContract.EVALUATE_CONTEXT_HOVER in broker.evaluateContexts,
        )
        flag(
            "supportsClipboardContext",
            evaluate && DebugAdapterContract.EVALUATE_CONTEXT_CLIPBOARD in broker.evaluateContexts,
        )
        flag("supportsSetVariable", serves(DapCommands.SET_VARIABLE) && feature(DebugAdapterContract.FEATURE_SET_VARIABLE))
        flag("supportsRestartRequest", serves(DapCommands.RESTART))
        flag("supportsTerminateRequest", serves(DapCommands.TERMINATE))
        // `disconnect` can only end a debuggee once launch or attach gives the session one.
        // zh-CN: 只有 launch 或 attach 让会话有了被调试目标, `disconnect` 才能结束它.
        flag(
            "supportTerminateDebuggee",
            DapCommands.DISCONNECT in support.requests &&
                (serves(DapCommands.LAUNCH) || serves(DapCommands.ATTACH)) &&
                broker.supports(DebugAdapterContract.METHOD_TARGET_DETACH),
        )
        flag("supportsDelayedStackTraceLoading", serves(DapCommands.STACK_TRACE))
        flag(
            "supportsLoadedSourcesRequest",
            serves(DapCommands.LOADED_SOURCES) && feature(DebugAdapterContract.FEATURE_LOADED_SOURCES),
        )
        flag(
            "supportsExceptionInfoRequest",
            serves(DapCommands.EXCEPTION_INFO) && feature(DebugAdapterContract.FEATURE_EXCEPTION_INFO),
        )
        val completions = serves(DapCommands.COMPLETIONS) && feature(DebugAdapterContract.FEATURE_COMPLETIONS)
        flag("supportsCompletionsRequest", completions)
        if (completions) put("completionTriggerCharacters", buildJsonArray { add(".") })
        flag(
            "supportsBreakpointLocationsRequest",
            serves(DapCommands.BREAKPOINT_LOCATIONS) && feature(DebugAdapterContract.FEATURE_BREAKPOINT_LOCATIONS),
        )
        // Roadmap P10.2d: write watches only (Q34 A), so no `supportsDataBreakpointBytes` and no `breakpointModes`.
        // zh-CN: 路线图 P10.2d: 只监视写入 (Q34 A), 所以不声明 `supportsDataBreakpointBytes` 与 `breakpointModes`.
        flag(
            "supportsDataBreakpoints",
            serves(DapCommands.DATA_BREAKPOINT_INFO) && serves(DapCommands.SET_DATA_BREAKPOINTS),
        )
        putJsonArray("exceptionBreakpointFilters") {
            if (serves(DapCommands.SET_EXCEPTION_BREAKPOINTS)) {
                for (filter in exceptionFilters(broker)) add(filterObject(filter))
            }
        }
    }

    /**
     * The broker's exception filters that version 1 knows, in the broker's order and without duplicates.
     * zh-CN: 代理声明的, 版本 1 认识的异常过滤器, 保持代理给出的顺序并去重.
     */
    fun exceptionFilters(broker: BrokerInfo): List<String> = broker.exceptionFilters.filter { it in KNOWN_FILTERS }.distinct()

    private fun filterObject(filter: String): JsonObject = buildJsonObject {
        put("filter", filter)
        when (filter) {
            DebugAdapterContract.EXCEPTION_FILTER_ALL -> {
                put("label", FILTER_LABEL_ALL)
                put("description", "Stop on every exception that script code throws, caught or not")
                put("default", false)
            }
            else -> {
                put("label", FILTER_LABEL_UNCAUGHT)
                put("description", "Stop where an exception is thrown when no script code will catch it")
                put("default", true)
            }
        }
    }

    private val KNOWN_FILTERS = setOf(DebugAdapterContract.EXCEPTION_FILTER_ALL, DebugAdapterContract.EXCEPTION_FILTER_UNCAUGHT)

}
