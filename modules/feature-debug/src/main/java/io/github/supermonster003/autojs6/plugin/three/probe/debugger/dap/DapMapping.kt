package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import io.github.supermonster003.autojs6.plugin.three.probe.debugger.server.BrokerInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract as C
import org.autojs.plugin.debug.adapter.api.DebugAdapterFields as F

/**
 * Line and column bases of the client (`initialize`: `linesStartAt1`, `columnsStartAt1`); the broker counts both from 1.
 * zh-CN: 客户端的行列起点 (`initialize` 的 `linesStartAt1`, `columnsStartAt1`); 代理的行列都从 1 开始.
 */
internal data class DapPositions(val linesStartAt1: Boolean = true, val columnsStartAt1: Boolean = true) {

    fun lineToHost(line: Int): Int = if (linesStartAt1) line else line + 1

    fun lineToClient(line: Int): Int = if (linesStartAt1) line else line - 1

    fun columnToHost(column: Int): Int = if (columnsStartAt1) column else column + 1

    fun columnToClient(column: Int): Int = if (columnsStartAt1) column else column - 1

    companion object {
        fun of(client: DapClientInfo?) = DapPositions(client?.linesStartAt1 ?: true, client?.columnsStartAt1 ?: true)
    }

}

/**
 * Whether child scripts can get DAP sessions of their own (roadmap P3.8): the client must answer `startDebugging`
 * (`supportsStartDebuggingRequest`) and the broker must hold children for them (feature `child_sessions`); otherwise
 * the children join the parent session as threads.
 * zh-CN: 子脚本能否拥有独立的 DAP 会话 (路线图 P3.8): 客户端要能处理 `startDebugging` (`supportsStartDebuggingRequest`), 代理要能为其持有
 * 子脚本 (特性 `child_sessions`); 否则子脚本以线程并入父会话.
 */
internal enum class ChildSessionSupport { AVAILABLE, CLIENT_LACKS_START_DEBUGGING, HOST_LACKS_CHILD_SESSIONS }

/**
 * A `launch` or `attach` read from its DAP arguments (appendix D of the roadmap): the broker call to make, or the
 * refusal to answer.
 * zh-CN: 从 DAP 参数读出的 `launch` 或 `attach` (路线图附录 D): 要发出的代理调用, 或要回复的拒绝.
 */
internal sealed interface DebugStart {

    /**
     * [paths] maps source paths for the session (roadmap P3.4). Roadmap P3.8: [childSessions] when the broker holds
     * children for sessions of their own, which start from [childConfiguration]; [childFallback] says why a requested
     * `childSessions` falls back to joining.
     * zh-CN: [paths] 是本会话的源路径映射 (路线图 P3.4). 路线图 P3.8: 代理为独立会话持有子脚本时 [childSessions] 为 true, 子会话从
     * [childConfiguration] 启动; 请求了 `childSessions` 却回落为并入时, [childFallback] 说明原因.
     */
    data class Plan(
        val method: String,
        val arguments: JsonObject,
        val terminateOnDisconnect: Boolean,
        val paths: DapSourcePaths = DapSourcePaths.NONE,
        val childSessions: Boolean = false,
        val childFallback: ChildSessionSupport? = null,
        val childConfiguration: JsonObject = JsonObject(emptyMap()),
    ) : DebugStart {

        /** Leaves out [childConfiguration], which may hold the token or a pairing key. zh-CN: 不含 [childConfiguration], 其中可能有令牌或配对密钥. */
        override fun toString(): String = "Plan(method=$method, terminateOnDisconnect=$terminateOnDisconnect, childSessions=$childSessions)"

    }

    data class Refused(val error: DapError) : DebugStart

}

/**
 * Pure translations between DAP 1.71 and the broker methods and events of contract version 1 (roadmap P3.3). Nothing
 * here touches Android, so the JVM tests cover it; `docs/dev/dap-server.md` describes the rules.
 * zh-CN: DAP 1.71 与契约版本 1 的代理方法和事件之间的纯转换 (路线图 P3.3). 这里不涉及 Android, 由 JVM 测试覆盖; 规则见 `docs/dev/dap-server.md`.
 */
internal object DapMapping {

    /** DAP `CompletionItemType` values; other broker types are dropped. zh-CN: DAP `CompletionItemType` 的取值; 代理给出的其他类型丢弃. */
    val COMPLETION_TYPES = setOf(
        "method", "function", "constructor", "field", "variable", "class", "interface", "module", "property", "unit",
        "value", "enum", "keyword", "snippet", "text", "color", "file", "reference", "customcolor",
    )

    /** Upper bound of a `variables` request without `count` (several broker pages). zh-CN: 不带 `count` 的 `variables` 请求的上限 (多个代理分页). */
    const val MAX_ALL_VARIABLES = 1000

    // Launch and attach (appendix D). zh-CN: 启动与附加 (附录 D).

    fun launch(
        arguments: JsonObject,
        broker: BrokerInfo,
        primaryStorage: String = DapSourcePaths.DEFAULT_PRIMARY_STORAGE,
        children: ChildSessionSupport = ChildSessionSupport.CLIENT_LACKS_START_DEBUGGING,
    ): DebugStart {
        val reader = Reader(arguments)
        var child: ChildSessionSupport? = null
        val program = reader.string("program")
        val content = reader.string("content")
        val project = reader.string("project")
        val engine = reader.string("engine")
        // A text launch names its source after `program`, which maps back to the client's file (decision T114).
        // zh-CN: 文本启动以 `program` 的文件名命名其源, 该源换回客户端的文件 (决策 T114).
        val textName = baseName(program) ?: DEFAULT_SCRIPT_NAME
        val textEntry = if (content != null && program != null && DapSourcePaths.isAbsoluteLocal(program)) DapSourcePaths.Entry(program, textName) else null
        val paths = sourcePaths(reader, primaryStorage, textEntry, broker)
        val brokerArguments = buildJsonObject {
            when {
                content != null -> {
                    put(F.CONTENT, content)
                    put(F.NAME, textName)
                }
                !project.isNullOrEmpty() -> put(F.PROJECT, devicePath(project, paths))
                !program.isNullOrEmpty() -> put(F.PROGRAM, devicePath(program, paths))
                else -> reader.fail("launch needs program, content or project")
            }
            when (engine) {
                null -> Unit
                // Roadmap P3.7: a broker without `node_launch` would refuse it anyway; the plugin says why.
                // zh-CN: 路线图 P3.7: 没有 `node_launch` 的代理反正会拒绝; 由插件说明原因.
                C.ENGINE_NODE -> if (broker.hasFeature(C.FEATURE_NODE_LAUNCH)) put(F.ENGINE, engine) else return DebugStart.Refused(DapTexts.NODE_LAUNCH_UNAVAILABLE)
                C.ENGINE_RHINO, C.LAUNCH_ENGINE_AUTO -> put(F.ENGINE, engine)
                else -> reader.fail("engine must be auto, rhino or node")
            }
            reader.boolean("stopOnEntry")?.let { put(F.STOP_ON_ENTRY, it) }
            // Roadmap Q99 B: Rhino children of a Node.js script join this session like other children. AutoJs6 applies
            // it only when the launch runs with Node.js. zh-CN: 路线图 Q99 B: Node.js 脚本的 Rhino 子脚本像其他子脚本一样并入本会话.
            // 只有以 Node.js 运行的启动才会被 AutoJs6 应用.
            if (engine != C.ENGINE_RHINO && broker.hasFeature(C.FEATURE_NODE_CHILD_TARGETS)) put(F.NODE_CHILD_TARGETS, true)
            // Roadmap Q235 / Q236: how long a Node.js script waits for a CDP debugger. AutoJs6 applies it only when the
            // launch runs with Node.js and caps it; one from before Q236 ignores it and answers with its own wait.
            // zh-CN: 路线图 Q235 / Q236: Node.js 脚本等待 CDP 调试器的时长. 只有以 Node.js 运行的启动才会被 AutoJs6 应用, 并由它截到上限;
            // Q236 之前的宿主忽略它, 以自己的时长应答.
            reader.long("waitForFrontendTimeoutMs")?.let { timeout ->
                when {
                    timeout < 0 -> reader.fail("waitForFrontendTimeoutMs must not be negative")
                    timeout > 0 && engine != C.ENGINE_RHINO -> put(F.INSPECTOR_WAIT_FOR_FRONTEND_TIMEOUT_MS, timeout)
                }
            }
            child = options(reader, broker, this, children)
        }
        val terminateOnDisconnect = reader.boolean("terminateOnDisconnect") ?: true
        reader.error?.let { return DebugStart.Refused(DapTexts.invalidRequest(it)) }
        return plan(C.METHOD_TARGET_LAUNCH, arguments, brokerArguments, terminateOnDisconnect, paths, child)
    }

    fun attach(
        arguments: JsonObject,
        broker: BrokerInfo,
        primaryStorage: String = DapSourcePaths.DEFAULT_PRIMARY_STORAGE,
        children: ChildSessionSupport = ChildSessionSupport.CLIENT_LACKS_START_DEBUGGING,
    ): DebugStart {
        val reader = Reader(arguments)
        var child: ChildSessionSupport? = null
        val brokerArguments = buildJsonObject {
            val targetId = reader.string("targetId")
            val targetName = reader.string("targetName")
            when {
                !targetId.isNullOrEmpty() -> {
                    if (targetId.startsWith("${C.ENGINE_NODE}:")) return DebugStart.Refused(DapTexts.NODE_NOT_ATTACHABLE)
                    put(F.TARGET_ID, targetId)
                }
                !targetName.isNullOrEmpty() -> put(F.TARGET_NAME, targetName)
            }
            if (reader.boolean("waitForTarget") == true) {
                put(F.WAIT_FOR_TARGET, true)
                reader.long("waitTimeoutMs")?.let { timeout ->
                    if (timeout <= 0) reader.fail("waitTimeoutMs must be positive") else put(F.WAIT_TIMEOUT_MS, minOf(timeout, C.MAX_TARGET_WAIT_MS))
                }
            }
            child = options(reader, broker, this, children)
        }
        val terminateOnDisconnect = reader.boolean("terminateOnDisconnect") ?: false
        val paths = sourcePaths(reader, primaryStorage, null, broker)
        reader.error?.let { return DebugStart.Refused(DapTexts.invalidRequest(it)) }
        return plan(C.METHOD_TARGET_ATTACH, arguments, brokerArguments, terminateOnDisconnect, paths, child)
    }

    private fun plan(
        method: String,
        arguments: JsonObject,
        brokerArguments: JsonObject,
        terminateOnDisconnect: Boolean,
        paths: DapSourcePaths,
        child: ChildSessionSupport?,
    ): DebugStart.Plan {
        val available = child == ChildSessionSupport.AVAILABLE
        return DebugStart.Plan(
            method, brokerArguments, terminateOnDisconnect, paths,
            childSessions = available,
            childFallback = child?.takeUnless { available },
            childConfiguration = if (available) JsonObject(arguments.filterKeys { it in CHILD_CONFIGURATION_KEYS }) else JsonObject(emptyMap()),
        )
    }

    /**
     * Options shared by launch and attach; `device`, `host`, `port`, `transport` and `token` belong to the front ends,
     * the source paths are [sourcePaths]. Roadmap P3.8: `childSessions: true` reaches the broker only when [children]
     * is available; the result is null when the client did not ask, else whether its request holds.
     * zh-CN: 启动与附加共用的选项; `device`, `host`, `port`, `transport` 与 `token` 归前端处理, 源路径见 [sourcePaths]. 路线图 P3.8:
     * 只有 [children] 可用时 `childSessions: true` 才发给代理; 客户端没有要求时返回 null, 否则返回其要求能否满足.
     */
    private fun options(reader: Reader, broker: BrokerInfo, out: JsonObjectBuilder, children: ChildSessionSupport): ChildSessionSupport? {
        reader.boolean("stopAllThreads")?.let { out.put(F.STOP_ALL_THREADS, it) }
        reader.boolean("debugChildScripts")?.let { out.put(F.DEBUG_CHILD_SCRIPTS, it) }
        reader.boolean("justMyCode")?.let { if (broker.hasFeature(C.FEATURE_JUST_MY_CODE)) out.put(F.JUST_MY_CODE, it) }
        reader.long("uiThreadPauseTimeoutMs")?.let { timeout ->
            when {
                timeout < 0 -> reader.fail("uiThreadPauseTimeoutMs must not be negative")
                broker.hasFeature(C.FEATURE_UI_THREAD_PAUSE) -> out.put(F.UI_THREAD_PAUSE_TIMEOUT_MS, timeout)
            }
        }
        if (reader.boolean("childSessions") != true) return null
        if (children == ChildSessionSupport.AVAILABLE) out.put(F.CHILD_SESSIONS, true)
        return children
    }

    /**
     * Keys of the parent's `launch` / `attach` that a child session's attach configuration repeats (roadmap P3.8): how
     * the front end reaches the device (with the token and the pairing key of decision T144), the source paths and the
     * debugging options.
     * zh-CN: 子会话的 attach 配置沿用父会话 `launch` / `attach` 的这些键 (路线图 P3.8): 前端如何连到设备 (含令牌与决策 T144 的配对密钥),
     * 源路径与调试选项.
     */
    val CHILD_CONFIGURATION_KEYS = setOf(
        "device", "host", "port", "transport", "token", "pairingKey", "savesPairingKey", "localRoot", "remoteRoot", "pathMappings",
        "stopAllThreads", "debugChildScripts", "childSessions", "justMyCode", "uiThreadPauseTimeoutMs",
    )

    /**
     * The `startDebugging` arguments for a held child (roadmap P3.8): an attach by `targetId`, named after the script,
     * with the parent's [configuration].
     * zh-CN: 为被持有的子脚本发出的 `startDebugging` 参数 (路线图 P3.8): 按 `targetId` 附加, 以脚本名命名, 沿用父会话的 [configuration].
     */
    fun startDebuggingArguments(configuration: JsonObject, targetId: String, name: String): JsonObject = buildJsonObject {
        put("request", "attach")
        putJsonObject("configuration") {
            for ((key, value) in configuration) put(key, value)
            put("name", name)
            put("targetId", targetId)
        }
    }

    /**
     * `localRoot` / `remoteRoot` (only together; one alone is ignored, as front ends may always fill one of them) and the
     * `pathMappings` table `[{localPath, remoteName}]` after [textEntry], the entry of a text launch (decision T114).
     * zh-CN: `localRoot` / `remoteRoot` (两者同时给出才生效; 只给一个时忽略, 因为前端可能总是填其中一个) 与 `pathMappings` 路径表
     * `[{localPath, remoteName}]`, 排在文本启动的条目 [textEntry] 之后 (决策 T114).
     */
    private fun sourcePaths(reader: Reader, primaryStorage: String, textEntry: DapSourcePaths.Entry?, broker: BrokerInfo): DapSourcePaths {
        val localRoot = reader.string("localRoot")?.takeIf { it.isNotEmpty() }
        val remoteRoot = reader.string("remoteRoot")?.takeIf { it.isNotEmpty() }
        val entries = mutableListOf<DapSourcePaths.Entry>()
        textEntry?.let(entries::add)
        reader.array("pathMappings")?.forEach { element ->
            val entry = element as? JsonObject
            val localPath = entry?.string("localPath")?.takeIf { it.isNotEmpty() }
            val remoteName = entry?.string("remoteName")?.takeIf { it.isNotEmpty() }
            if (localPath == null || remoteName == null) {
                reader.fail("each pathMappings entry needs a localPath and a remoteName")
            } else {
                entries += DapSourcePaths.Entry(localPath, remoteName)
            }
        }
        return DapSourcePaths.of(localRoot, remoteRoot, entries, primaryStorage, broker.hasFeature(C.FEATURE_SOURCE_NAMES))
    }

    /**
     * The `program` or `project` of a file launch: a client path that [paths] maps to a device path goes as that path,
     * anything else unchanged (decision T114).
     * zh-CN: 文件启动的 `program` 或 `project`: [paths] 能换成设备路径的客户端路径按换算结果发送, 其他原样发送 (决策 T114).
     */
    private fun devicePath(path: String, paths: DapSourcePaths): String = paths.remoteOf(path)?.takeIf { it.startsWith('/') } ?: path

    /**
     * The last path segment of [path] (both separators), or null.
     * zh-CN: [path] 的最后一段 (两种分隔符都认), 没有时为 null.
     */
    fun baseName(path: String?): String? = path?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotEmpty() }

    // Sources (Q59). zh-CN: 源 (Q59).

    /**
     * A broker source as a DAP `Source`: a source that [paths] maps gets the client path and no `sourceReference` (the
     * client opens its own file); other pathless sources carry their `sourceReference`; `origin` explains where the text
     * comes from; internal (built-in) sources are de-emphasized.
     * zh-CN: 把代理的源转成 DAP `Source`: [paths] 能换回的源给客户端路径且不带 `sourceReference` (客户端打开自己的文件); 其他没有路径的源带
     * `sourceReference`; `origin` 说明文本来处; 内部 (内置) 源置灰.
     */
    fun clientSource(source: JsonObject, paths: DapSourcePaths = DapSourcePaths.NONE): JsonObject = buildJsonObject {
        val name = source.string(F.NAME)
        val path = source.string(F.PATH)
        val origin = source.string(F.ORIGIN)
        name?.let { put("name", it) }
        val local = paths.localOf(path, name, origin, source.string(F.SOURCE_NAME))
        if (local != null) {
            put("path", local)
        } else {
            path?.let { put("path", it) }
            source.int(F.SOURCE_REFERENCE)?.takeIf { it > 0 }?.let { put("sourceReference", it) }
        }
        originText(origin)?.let { put("origin", it) }
        if (source.boolean(F.INTERNAL) == true) put("presentationHint", "deemphasize")
    }

    fun originText(origin: String?): String? = when (origin) {
        C.SOURCE_ORIGIN_REMOTE -> "AutoJs6 text source"
        C.SOURCE_ORIGIN_CACHE -> "cached module loaded from a URL"
        C.SOURCE_ORIGIN_EVAL -> "eval code"
        C.SOURCE_ORIGIN_BUILTIN -> "AutoJs6 built-in module"
        else -> null
    }

    /**
     * A DAP `Source` as the broker's source argument: `sourceReference` first, then `path` (mapped by [paths]), then
     * `name`. A path that maps to a pathless source name (a text source) goes as that `sourceName` when the host
     * announced `source_names` (Q104 B), else as that `name`.
     * zh-CN: 把 DAP `Source` 转成代理的源参数: 先用 `sourceReference`, 再用 `path` (经 [paths] 换算), 最后 `name`. 换算结果是无路径的源名 (文本源)
     * 时, 宿主声明了 `source_names` 就作为 `sourceName` 发送 (Q104 B), 否则作为 `name` 发送.
     */
    fun hostSource(source: JsonObject?, paths: DapSourcePaths = DapSourcePaths.NONE): JsonObject? {
        if (source == null) return null
        val reference = source.int("sourceReference")?.takeIf { it > 0 }
        val clientPath = source.string("path")?.takeIf { it.isNotEmpty() }
        val mapped = clientPath?.let(paths::remoteOf)
        val textName = mapped?.takeUnless { it.startsWith('/') }
        val path = if (textName != null) null else mapped ?: clientPath
        val name = textName ?: source.string("name")?.takeIf { it.isNotEmpty() }
        if (reference == null && path == null && name == null) return null
        return buildJsonObject {
            reference?.let { put(F.SOURCE_REFERENCE, it) }
            path?.let { put(F.PATH, it) }
            if (textName != null && paths.sourceNames) put(F.SOURCE_NAME, textName) else name?.let { put(F.NAME, it) }
        }
    }

    // Breakpoints. zh-CN: 断点.

    fun setBreakpointsArguments(arguments: JsonObject, positions: DapPositions, paths: DapSourcePaths = DapSourcePaths.NONE): Result<JsonObject> {
        val source = hostSource(arguments.obj("source"), paths) ?: return refusal("setBreakpoints needs a source")
        val breakpoints = arguments.array("breakpoints") ?: legacyLines(arguments) ?: JsonArray(emptyList())
        return Result.success(
            buildJsonObject {
                put(F.SOURCE, source)
                putJsonArray(F.BREAKPOINTS) {
                    for (element in breakpoints) {
                        val breakpoint = element as? JsonObject ?: continue
                        val line = breakpoint.int("line") ?: continue
                        addJsonObject {
                            put(F.LINE, positions.lineToHost(line))
                            breakpoint.int("column")?.let { put(F.COLUMN, positions.columnToHost(it)) }
                            breakpoint.string("condition")?.takeIf { it.isNotBlank() }?.let { put(F.CONDITION, it) }
                            breakpoint.string("hitCondition")?.takeIf { it.isNotBlank() }?.let { put(F.HIT_CONDITION, it) }
                            breakpoint.string("logMessage")?.takeIf { it.isNotEmpty() }?.let { put(F.LOG_MESSAGE, it) }
                        }
                    }
                }
            },
        )
    }

    /** DAP's deprecated `lines` array. zh-CN: DAP 已弃用的 `lines` 数组. */
    private fun legacyLines(arguments: JsonObject): JsonArray? {
        val lines = arguments.array("lines") ?: return null
        return buildJsonArray {
            for (line in lines) {
                val value = (line as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toIntOrNull() ?: continue
                addJsonObject { put("line", value) }
            }
        }
    }

    /**
     * A broker breakpoint as a DAP `Breakpoint`. A data breakpoint (roadmap P10.2d) has neither `line` nor `source`; its
     * failure codes become readable messages (T253).
     * zh-CN: 把代理的断点转成 DAP `Breakpoint`. 数据断点 (路线图 P10.2d) 既没有 `line` 也没有 `source`; 其失败代码转成可读的说明 (T253).
     */
    fun breakpoint(host: JsonObject, positions: DapPositions, paths: DapSourcePaths = DapSourcePaths.NONE): JsonObject = buildJsonObject {
        host[F.ID]?.let { id -> if (id is JsonPrimitive && !id.isString) put("id", id) }
        put("verified", host.boolean(F.VERIFIED) ?: false)
        host.int(F.LINE)?.let { put("line", positions.lineToClient(it)) }
        host.int(F.COLUMN)?.let { put("column", positions.columnToClient(it)) }
        host.int(F.END_LINE)?.let { put("endLine", positions.lineToClient(it)) }
        host.int(F.END_COLUMN)?.let { put("endColumn", positions.columnToClient(it)) }
        host.obj(F.SOURCE)?.let { put("source", clientSource(it, paths)) }
        val data = host[F.LINE] == null && host[F.SOURCE] == null
        host.string(F.MESSAGE)?.let { put("message", if (data) DapTexts.dataBreakpointMessage(it) else it) }
        host.string(F.REASON)?.takeIf { it == C.BREAKPOINT_REASON_PENDING || it == C.BREAKPOINT_REASON_FAILED }?.let { put("reason", it) }
    }

    fun breakpointsBody(result: JsonObject, positions: DapPositions, paths: DapSourcePaths = DapSourcePaths.NONE): JsonObject = buildJsonObject {
        putJsonArray("breakpoints") {
            for (element in result.array(F.BREAKPOINTS).orEmpty()) (element as? JsonObject)?.let { add(breakpoint(it, positions, paths)) }
        }
    }

    // Data breakpoints (roadmap P10.2d, Q34 A: writes only). zh-CN: 数据断点 (路线图 P10.2d, Q34 A: 只监视写入).

    /**
     * The answer to `dataBreakpointInfo` that needs no broker call: the expression form (`name` without a container,
     * with or without `frameId`) and addresses (`asAddress`) cannot be watched (T253); null when the request names a
     * container (`variablesReference` > 0) or has no name, so that [dataBreakpointInfoArguments] decides.
     * zh-CN: 不需要调用代理的 `dataBreakpointInfo` 应答: 表达式形式 (没有容器的 `name`, 带不带 `frameId` 都一样) 与地址 (`asAddress`) 不能
     * 监视 (T253); 请求指明了容器 (`variablesReference` > 0) 或没有名字时为 null, 交给 [dataBreakpointInfoArguments] 处理.
     */
    fun dataBreakpointInfoLocal(arguments: JsonObject): JsonObject? {
        val name = arguments.string("name") ?: return null
        val reference = arguments.int("variablesReference")
        if (reference != null && reference > 0 && arguments.boolean("asAddress") != true) return null
        return buildJsonObject {
            put("dataId", JsonNull)
            put("description", DapTexts.dataBreakpointExpression(name))
            putJsonArray("accessTypes") {}
            put("canPersist", false)
        }
    }

    /**
     * `breakpoints.dataInfo` arguments: the DAP container reference is the broker's, as in `variables` (the plugin
     * passes references through), and `name` is the entry of that container.
     * zh-CN: `breakpoints.dataInfo` 的参数: DAP 的容器引用就是代理的引用, 与 `variables` 相同 (插件原样传递引用), `name` 是该容器中的一项.
     */
    fun dataBreakpointInfoArguments(arguments: JsonObject): Result<JsonObject> {
        val name = arguments.string("name") ?: return refusal("dataBreakpointInfo needs a name")
        val reference = arguments.int("variablesReference") ?: return refusal("dataBreakpointInfo needs a variablesReference")
        return Result.success(
            buildJsonObject {
                put(F.VARIABLES_REFERENCE, reference)
                put(F.NAME, name)
            },
        )
    }

    /**
     * The DAP `dataBreakpointInfo` body: the opaque `dataId` (null when the place cannot be watched), the host's
     * `description` as it is, the known access types of a watchable place, `canPersist` always false (the host forgets
     * data breakpoints when the session ends).
     * zh-CN: DAP `dataBreakpointInfo` 的应答体: 不透明的 `dataId` (不能监视时为 null), 原样转发宿主的 `description`, 可监视位置的已知访问类型,
     * `canPersist` 总是 false (会话结束时宿主即丢弃数据断点).
     */
    fun dataBreakpointInfoBody(result: JsonObject): JsonObject = buildJsonObject {
        val dataId = (result[F.DATA_ID] as? JsonPrimitive)?.takeIf { it.isString }?.content
        put("dataId", dataId?.let { JsonPrimitive(it) } ?: JsonNull)
        put("description", result.string(F.DESCRIPTION) ?: "")
        putJsonArray("accessTypes") {
            if (dataId != null) {
                for (element in result.array(F.ACCESS_TYPES).orEmpty()) {
                    val type = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                    if (type in DATA_ACCESS_TYPES) add(type)
                }
            }
        }
        put("canPersist", false)
    }

    /**
     * `breakpoints.setData` arguments: the whole list replaces the session's data breakpoints (an empty or missing list
     * removes them); `accessType` passes as it is (the host refuses unknown ones), blank conditions are dropped.
     * zh-CN: `breakpoints.setData` 的参数: 整个列表替换本会话的数据断点 (空列表或缺少列表即全部删除); `accessType` 原样传递 (不认识的由宿主拒绝),
     * 空白条件不传.
     */
    fun setDataBreakpointsArguments(arguments: JsonObject): Result<JsonObject> {
        val requested = arguments.array("breakpoints") ?: JsonArray(emptyList())
        val entries = ArrayList<JsonObject>(requested.size)
        for (element in requested) {
            val breakpoint = element as? JsonObject ?: return refusal("setDataBreakpoints needs breakpoint objects")
            val dataId = breakpoint.string("dataId") ?: return refusal("every data breakpoint needs a dataId")
            entries += buildJsonObject {
                put(F.DATA_ID, dataId)
                breakpoint.string("accessType")?.let { put(F.ACCESS_TYPE, it) }
                breakpoint.string("condition")?.takeIf { it.isNotBlank() }?.let { put(F.CONDITION, it) }
                breakpoint.string("hitCondition")?.takeIf { it.isNotBlank() }?.let { put(F.HIT_CONDITION, it) }
            }
        }
        return Result.success(buildJsonObject { put(F.BREAKPOINTS, JsonArray(entries)) })
    }

    /**
     * The DAP `setDataBreakpoints` body: the broker's breakpoints in request order; their ids share the numbering of
     * line breakpoints and appear in `hitBreakpointIds`.
     * zh-CN: DAP `setDataBreakpoints` 的应答体: 代理的断点, 与请求同序; 其 id 与行断点共用编号, 出现在 `hitBreakpointIds` 中.
     */
    fun dataBreakpointsBody(result: JsonObject): JsonObject = buildJsonObject {
        putJsonArray("breakpoints") {
            for (element in result.array(F.BREAKPOINTS).orEmpty()) (element as? JsonObject)?.let { add(breakpoint(it, DATA_POSITIONS)) }
        }
    }

    private val DATA_POSITIONS = DapPositions(linesStartAt1 = true, columnsStartAt1 = true)

    private val DATA_ACCESS_TYPES = setOf(C.DATA_ACCESS_TYPE_READ, C.DATA_ACCESS_TYPE_WRITE, C.DATA_ACCESS_TYPE_READ_WRITE)

    fun breakpointLocationsArguments(arguments: JsonObject, positions: DapPositions, paths: DapSourcePaths = DapSourcePaths.NONE): Result<JsonObject> {
        val source = hostSource(arguments.obj("source"), paths) ?: return refusal("breakpointLocations needs a source")
        val line = arguments.int("line") ?: return refusal("breakpointLocations needs a line")
        return Result.success(
            buildJsonObject {
                put(F.SOURCE, source)
                put(F.LINE, positions.lineToHost(line))
                arguments.int("endLine")?.let { put(F.END_LINE, positions.lineToHost(it)) }
            },
        )
    }

    fun breakpointLocationsBody(result: JsonObject, positions: DapPositions): JsonObject = buildJsonObject {
        putJsonArray("breakpoints") {
            for (element in result.array(F.BREAKPOINTS).orEmpty()) {
                val location = element as? JsonObject ?: continue
                val line = location.int(F.LINE) ?: continue
                addJsonObject {
                    put("line", positions.lineToClient(line))
                    location.int(F.COLUMN)?.let { put("column", positions.columnToClient(it)) }
                    location.int(F.END_LINE)?.let { put("endLine", positions.lineToClient(it)) }
                    location.int(F.END_COLUMN)?.let { put("endColumn", positions.columnToClient(it)) }
                }
            }
        }
    }

    /**
     * `setExceptionBreakpoints`: the filters that the broker announced, in request order without duplicates; option
     * filters (`filterOptions`) count as their filter id.
     * zh-CN: `setExceptionBreakpoints`: 只保留代理声明过的过滤器, 按请求顺序并去重; `filterOptions` 按其中的过滤器 id 计.
     */
    fun exceptionFiltersArguments(arguments: JsonObject, broker: BrokerInfo): JsonObject {
        val known = DapCapabilities.exceptionFilters(broker).toSet()
        val requested = ArrayList<String>()
        for (element in arguments.array("filters").orEmpty()) (element as? JsonPrimitive)?.takeIf { it.isString }?.let { requested += it.content }
        for (element in arguments.array("filterOptions").orEmpty()) (element as? JsonObject)?.string("filterId")?.let { requested += it }
        return buildJsonObject {
            putJsonArray(F.FILTERS) { for (filter in requested.filter { it in known }.distinct()) add(filter) }
        }
    }

    // Threads, stack, scopes, variables. zh-CN: 线程, 调用栈, 作用域, 变量.

    /**
     * `continue`, `next`, `stepIn`, `stepOut`, `pause` and `exceptionInfo`: the thread only (`singleThread` and
     * `granularity` are not part of contract version 1).
     * zh-CN: `continue`, `next`, `stepIn`, `stepOut`, `pause` 与 `exceptionInfo`: 只传线程 (`singleThread` 与 `granularity` 不在契约版本 1 中).
     */
    fun threadArguments(command: String, arguments: JsonObject): Result<JsonObject> {
        val threadId = arguments.int("threadId") ?: return refusal("$command needs a threadId")
        return Result.success(buildJsonObject { put(F.THREAD_ID, threadId) })
    }

    fun scopesArguments(arguments: JsonObject): Result<JsonObject> {
        val frameId = arguments.int("frameId") ?: return refusal("scopes needs a frameId")
        return Result.success(buildJsonObject { put(F.FRAME_ID, frameId) })
    }

    fun continueBody(result: JsonObject): JsonObject = buildJsonObject {
        put("allThreadsContinued", result.boolean(F.ALL_THREADS_CONTINUED) ?: true)
    }

    val NO_THREADS: JsonObject = buildJsonObject { putJsonArray("threads") {} }

    fun threadsBody(result: JsonObject): JsonObject = buildJsonObject {
        putJsonArray("threads") {
            for (element in result.array(F.THREADS).orEmpty()) {
                val thread = element as? JsonObject ?: continue
                val id = thread.int(F.THREAD_ID) ?: continue
                addJsonObject {
                    put("id", id)
                    put("name", thread.string(F.NAME) ?: thread.string(F.JAVA_NAME) ?: "thread $id")
                }
            }
        }
    }

    fun stackTraceArguments(arguments: JsonObject): Result<JsonObject> {
        val threadId = arguments.int("threadId") ?: return refusal("stackTrace needs a threadId")
        return Result.success(
            buildJsonObject {
                put(F.THREAD_ID, threadId)
                arguments.int("startFrame")?.takeIf { it > 0 }?.let { put(F.START_FRAME, it) }
                // DAP `levels` 0 means all; the broker pages at most MAX_STACK_FRAMES_PAGE frames.
                // zh-CN: DAP 的 `levels` 为 0 表示全部; 代理每页最多 MAX_STACK_FRAMES_PAGE 帧.
                arguments.int("levels")?.takeIf { it > 0 }?.let { put(F.LEVELS, minOf(it, C.MAX_STACK_FRAMES_PAGE)) }
            },
        )
    }

    fun stackTraceBody(result: JsonObject, positions: DapPositions, paths: DapSourcePaths = DapSourcePaths.NONE): JsonObject = buildJsonObject {
        putJsonArray("stackFrames") {
            for (element in result.array(F.STACK_FRAMES).orEmpty()) {
                val frame = element as? JsonObject ?: continue
                val id = frame.int(F.ID) ?: continue
                addJsonObject {
                    put("id", id)
                    put("name", frame.string(F.NAME)?.takeIf { it.isNotEmpty() } ?: ANONYMOUS_FRAME)
                    frame.obj(F.SOURCE)?.let { put("source", clientSource(it, paths)) }
                    put("line", positions.lineToClient(frame.int(F.LINE) ?: 1))
                    put("column", positions.columnToClient(frame.int(F.COLUMN) ?: 1))
                    frame.string(F.PRESENTATION_HINT)?.takeIf { it == "subtle" || it == "label" || it == "normal" }?.let { put("presentationHint", it) }
                }
            }
        }
        result.int(F.TOTAL_FRAMES)?.let { put("totalFrames", it) }
    }

    fun scopesBody(result: JsonObject): JsonObject = buildJsonObject {
        putJsonArray("scopes") {
            for (element in result.array(F.SCOPES).orEmpty()) {
                val scope = element as? JsonObject ?: continue
                addJsonObject {
                    put("name", scope.string(F.NAME) ?: scope.string(F.KIND) ?: "scope")
                    if (scope.string(F.KIND) == C.SCOPE_KIND_LOCALS) put("presentationHint", "locals")
                    put("variablesReference", scope.int(F.VARIABLES_REFERENCE) ?: 0)
                    scope.int(F.NAMED_VARIABLES)?.let { put("namedVariables", it) }
                    scope.int(F.INDEXED_VARIABLES)?.let { put("indexedVariables", it) }
                    put("expensive", scope.boolean(F.EXPENSIVE) ?: false)
                }
            }
        }
    }

    /**
     * One broker page of `variables`: [start] and [count] are already resolved (`count` at most MAX_VARIABLES_PAGE).
     * zh-CN: `variables` 的一个代理分页: [start] 与 [count] 已确定 (`count` 不超过 MAX_VARIABLES_PAGE).
     */
    fun variablesPage(reference: Int, filter: String?, start: Int, count: Int): JsonObject = buildJsonObject {
        put(F.VARIABLES_REFERENCE, reference)
        if (filter == "indexed" || filter == "named") put(F.FILTER, filter)
        if (start > 0) put(F.START, start)
        put(F.COUNT, count.coerceIn(1, C.MAX_VARIABLES_PAGE))
    }

    /**
     * A broker variable as a DAP `Variable`. Values of script getters arrive as `[Getter]` (Q56) and pass unchanged;
     * read-only entries are marked so editors refuse to edit them.
     * zh-CN: 把代理的变量转成 DAP `Variable`. 脚本 getter 的值以 `[Getter]` 形式到达 (Q56), 原样转发; 只读条目加上标记, 编辑器据此不允许修改.
     */
    fun variable(host: JsonObject, client: DapClientInfo?): JsonObject = buildJsonObject {
        put("name", host.string(F.NAME) ?: "")
        put("value", host.string(F.VALUE) ?: "")
        if (client?.supportsVariableType == true) host.string(F.TYPE)?.let { put("type", it) }
        put("variablesReference", host.int(F.VARIABLES_REFERENCE) ?: 0)
        host.int(F.NAMED_VARIABLES)?.let { put("namedVariables", it) }
        host.int(F.INDEXED_VARIABLES)?.let { put("indexedVariables", it) }
        host.string(F.EVALUATE_NAME)?.let { put("evaluateName", it) }
        if (host.boolean(F.READ_ONLY) == true) {
            putJsonObject("presentationHint") { putJsonArray("attributes") { add("readOnly") } }
        }
    }

    fun variables(result: JsonObject): List<JsonObject> = result.array(F.VARIABLES).orEmpty().mapNotNull { it as? JsonObject }

    /**
     * The last entry of a `variables` answer without `count` that stopped at [MAX_ALL_VARIABLES].
     * zh-CN: 不带 `count` 的 `variables` 应答在 [MAX_ALL_VARIABLES] 处截止时追加的最后一项.
     */
    fun cappedNotice(): JsonObject = buildJsonObject {
        put("name", "...")
        put("value", "${DapTexts.PREFIX} the list stops after $MAX_ALL_VARIABLES entries; use evaluate for the rest")
        put("variablesReference", 0)
        putJsonObject("presentationHint") {
            put("kind", "virtual")
            putJsonArray("attributes") { add("readOnly") }
        }
    }

    fun variablesBody(variables: List<JsonObject>): JsonObject = buildJsonObject {
        putJsonArray("variables") { for (variable in variables) add(variable) }
    }

    // Evaluate, setVariable, completions. zh-CN: 求值, 修改变量, 补全.

    /**
     * The broker context for a DAP `evaluate` context: `watch`, `hover`, `repl` and `clipboard` map to themselves when
     * the broker announces them (`clipboard` falls back to `repl`); `variables` and unknown contexts become `repl`.
     * Null means hover without broker support, which the session refuses instead of running code.
     * zh-CN: DAP `evaluate` 上下文对应的代理上下文: `watch`, `hover`, `repl`, `clipboard` 在代理声明时原样使用 (`clipboard` 回退到 `repl`);
     * `variables` 与未知上下文按 `repl`. 返回 null 表示代理不支持悬停, 会话应拒绝, 不运行代码.
     */
    fun evaluateContext(context: String?, broker: BrokerInfo): String? {
        val contexts = broker.evaluateContexts
        return when (context) {
            C.EVALUATE_CONTEXT_HOVER -> C.EVALUATE_CONTEXT_HOVER.takeIf { it in contexts }
            C.EVALUATE_CONTEXT_WATCH -> if (C.EVALUATE_CONTEXT_WATCH in contexts) C.EVALUATE_CONTEXT_WATCH else C.EVALUATE_CONTEXT_REPL
            C.EVALUATE_CONTEXT_CLIPBOARD -> if (C.EVALUATE_CONTEXT_CLIPBOARD in contexts) C.EVALUATE_CONTEXT_CLIPBOARD else C.EVALUATE_CONTEXT_REPL
            else -> C.EVALUATE_CONTEXT_REPL
        }
    }

    fun evaluateArguments(arguments: JsonObject, context: String): Result<JsonObject> {
        val expression = arguments.string("expression") ?: return refusal("evaluate needs an expression")
        return Result.success(
            buildJsonObject {
                put(F.EXPRESSION, expression)
                arguments.int("frameId")?.let { put(F.FRAME_ID, it) }
                put(F.CONTEXT, context)
            },
        )
    }

    fun evaluateBody(result: JsonObject, client: DapClientInfo?): JsonObject = buildJsonObject {
        put("result", result.string(F.RESULT) ?: "")
        if (client?.supportsVariableType == true) result.string(F.TYPE)?.let { put("type", it) }
        put("variablesReference", result.int(F.VARIABLES_REFERENCE) ?: 0)
        result.int(F.NAMED_VARIABLES)?.let { put("namedVariables", it) }
        result.int(F.INDEXED_VARIABLES)?.let { put("indexedVariables", it) }
    }

    fun setVariableArguments(arguments: JsonObject): Result<JsonObject> {
        val reference = arguments.int("variablesReference") ?: return refusal("setVariable needs a variablesReference")
        val name = arguments.string("name") ?: return refusal("setVariable needs a name")
        val value = arguments.string("value") ?: return refusal("setVariable needs a value")
        return Result.success(
            buildJsonObject {
                put(F.VARIABLES_REFERENCE, reference)
                put(F.NAME, name)
                put(F.VALUE, value)
            },
        )
    }

    fun setVariableBody(result: JsonObject, client: DapClientInfo?): JsonObject = buildJsonObject {
        put("value", result.string(F.VALUE) ?: "")
        if (client?.supportsVariableType == true) result.string(F.TYPE)?.let { put("type", it) }
        put("variablesReference", result.int(F.VARIABLES_REFERENCE) ?: 0)
        result.int(F.NAMED_VARIABLES)?.let { put("namedVariables", it) }
        result.int(F.INDEXED_VARIABLES)?.let { put("indexedVariables", it) }
    }

    fun completionsArguments(arguments: JsonObject, positions: DapPositions): Result<JsonObject> {
        val text = arguments.string("text") ?: return refusal("completions needs a text")
        val column = arguments.int("column") ?: return refusal("completions needs a column")
        return Result.success(
            buildJsonObject {
                put(F.TEXT, text)
                put(F.COLUMN, positions.columnToHost(column))
                arguments.int("line")?.let { put(F.LINE, positions.lineToHost(it)) }
                arguments.int("frameId")?.let { put(F.FRAME_ID, it) }
            },
        )
    }

    fun completionsBody(result: JsonObject, positions: DapPositions): JsonObject = buildJsonObject {
        putJsonArray("targets") {
            for (element in result.array(F.ITEMS).orEmpty().take(C.MAX_COMPLETION_ITEMS)) {
                val item = element as? JsonObject ?: continue
                val label = item.string(F.LABEL) ?: continue
                addJsonObject {
                    put("label", label)
                    item.string(F.TEXT)?.let { put("text", it) }
                    item.string(F.TYPE)?.takeIf { it in COMPLETION_TYPES }?.let { put("type", it) }
                    item.int(F.START)?.let { put("start", positions.columnToClient(it)) }
                    item.int(F.LENGTH)?.let { put("length", it) }
                }
            }
        }
    }

    // Exceptions and sources. zh-CN: 异常与源.

    fun exceptionInfoBody(result: JsonObject): JsonObject = buildJsonObject {
        put("exceptionId", result.string(F.EXCEPTION_ID) ?: "Error")
        result.string(F.DESCRIPTION)?.let { put("description", it) }
        put("breakMode", result.string(F.BREAK_MODE)?.takeIf { it == C.BREAK_MODE_ALWAYS || it == C.BREAK_MODE_UNHANDLED } ?: C.BREAK_MODE_ALWAYS)
        result.obj(F.DETAILS)?.let { put("details", exceptionDetails(it, 0)) }
    }

    private fun exceptionDetails(details: JsonObject, depth: Int): JsonObject = buildJsonObject {
        details.string(F.MESSAGE)?.let { put("message", it) }
        details.string(F.TYPE_NAME)?.let { put("typeName", it) }
        details.string(F.FULL_TYPE_NAME)?.let { put("fullTypeName", it) }
        details.string(F.STACK_TRACE)?.let { put("stackTrace", it) }
        // Not a DAP field; editors ignore it, scripts reading the raw protocol can use it.
        // zh-CN: 不是 DAP 字段; 编辑器会忽略, 读原始协议的脚本可以使用.
        details.string(F.JAVA_CLASS_NAME)?.let { put("javaClassName", it) }
        val inner = details.array(F.INNER_EXCEPTION).orEmpty().mapNotNull { it as? JsonObject }
        if (inner.isNotEmpty() && depth < MAX_INNER_EXCEPTION_DEPTH) {
            putJsonArray("innerException") { for (cause in inner) add(exceptionDetails(cause, depth + 1)) }
        }
    }

    /**
     * `source`: by `sourceReference` (Q59: pathless sources such as text launches, built-in modules and eval code), else
     * by the source's path (mapped by [paths]) or name.
     * zh-CN: `source`: 按 `sourceReference` (Q59: 文本启动, 内置模块, eval 代码等没有路径的源), 否则按源的路径 (经 [paths] 换算) 或名字.
     */
    fun sourceArguments(arguments: JsonObject, paths: DapSourcePaths = DapSourcePaths.NONE): Result<JsonObject> {
        val reference = arguments.int("sourceReference")?.takeIf { it > 0 }
            ?: arguments.obj("source")?.int("sourceReference")?.takeIf { it > 0 }
        if (reference != null) return Result.success(buildJsonObject { put(F.SOURCE_REFERENCE, reference) })
        val source = hostSource(arguments.obj("source"), paths) ?: return refusal("source needs a sourceReference or a source")
        return Result.success(buildJsonObject { put(F.SOURCE, source) })
    }

    fun sourceBody(result: JsonObject): JsonObject = buildJsonObject {
        put("content", result.string(F.CONTENT) ?: "")
        result.string(F.MIME_TYPE)?.let { put("mimeType", it) }
    }

    /**
     * `loadedSources`: every source of `sources.list`, mapped like the sources of frames.
     * zh-CN: `loadedSources`: `sources.list` 的全部源, 与调用栈帧里的源一样换算.
     */
    fun loadedSourcesBody(result: JsonObject, paths: DapSourcePaths = DapSourcePaths.NONE): JsonObject = buildJsonObject {
        putJsonArray("sources") {
            for (element in result.array(F.SOURCES).orEmpty()) (element as? JsonObject)?.let { add(clientSource(it, paths)) }
        }
    }

    /**
     * The DAP `loadedSource` body of a broker `sourceLoaded` event, or null when its reason or source is unusable.
     * zh-CN: 代理 `sourceLoaded` 事件对应的 DAP `loadedSource` 事件体; 原因或源不可用时为 null.
     */
    fun loadedSourceBody(body: JsonObject, paths: DapSourcePaths = DapSourcePaths.NONE): JsonObject? {
        val reason = body.string(F.REASON)?.takeIf { it in C.CHANGE_REASONS } ?: return null
        val source = body.obj(F.SOURCE) ?: return null
        return buildJsonObject {
            put("reason", reason)
            put("source", clientSource(source, paths))
        }
    }

    // Events. zh-CN: 事件.

    /**
     * The DAP `stopped` body of a broker `stopped` event.
     * zh-CN: 代理 `stopped` 事件对应的 DAP `stopped` 事件体.
     */
    fun stoppedBody(body: JsonObject): JsonObject = buildJsonObject {
        val reason = body.string(F.REASON)
        val text = body.string(F.TEXT)
        val description = body.string(F.DESCRIPTION)
        when (reason) {
            C.STOP_REASON_DEBUGGER_STATEMENT -> {
                put("reason", "pause")
                put("description", description ?: "Paused on debugger statement")
            }
            C.STOP_REASON_CONDITION_ERROR -> {
                put("reason", "breakpoint")
                put("description", description ?: "Paused on breakpoint: the condition failed")
            }
            C.STOP_REASON_DATA_BREAKPOINT -> {
                put("reason", "data breakpoint")
                description?.let { put("description", it) }
            }
            C.STOP_REASON_EXCEPTION -> {
                put("reason", "exception")
                put("description", description ?: "Paused on exception")
            }
            null -> put("reason", C.STOP_REASON_PAUSE)
            else -> {
                put("reason", reason)
                description?.let { put("description", it) }
            }
        }
        body.int(F.THREAD_ID)?.let { put("threadId", it) }
        text?.let { put("text", it) }
        if (body.boolean(F.ALL_THREADS_STOPPED) == true) put("allThreadsStopped", true)
        body.array(F.HIT_BREAKPOINT_IDS)?.let { ids ->
            val numbers = ids.filter { it is JsonPrimitive && !it.isString }
            if (numbers.isNotEmpty()) put("hitBreakpointIds", JsonArray(numbers))
        }
    }

    /**
     * The debug console line for the reason of a `continued` event: the UI thread let go after the time of D9
     * (`ui_thread_timeout`) or at once because it is kept running (`ui_thread_kept_running`, Q143 B, T178); null for a
     * continue the client asked for or a reason this build does not know.
     * zh-CN: `continued` 事件原因对应的调试控制台行: UI 线程在 D9 的时间到后被放行 (`ui_thread_timeout`), 或因保持运行而立即放行
     * (`ui_thread_kept_running`, Q143 B, T178); 客户端请求的继续或本构建不认识的原因为 null.
     */
    fun continueNotice(reason: String?): String? = when (reason) {
        C.CONTINUE_REASON_UI_THREAD_TIMEOUT -> DapTexts.UI_THREAD_RESUMED
        C.CONTINUE_REASON_UI_THREAD_KEPT_RUNNING -> DapTexts.UI_THREAD_KEPT_RUNNING
        else -> null
    }

    fun continuedBody(body: JsonObject): JsonObject = buildJsonObject {
        put("threadId", body.int(F.THREAD_ID) ?: 0)
        if (body.boolean(F.ALL_THREADS_CONTINUED) == true) put("allThreadsContinued", true)
    }

    fun threadBody(started: Boolean, body: JsonObject): JsonObject? {
        val id = (if (started) body.obj(F.THREAD)?.int(F.THREAD_ID) else body.int(F.THREAD_ID)) ?: return null
        return buildJsonObject {
            put("reason", if (started) "started" else "exited")
            put("threadId", id)
        }
    }

    /**
     * The DAP `output` body of a broker `output` event. `console` output of level warn or error goes to `stderr`. A line
     * break is added unless the text has one or is a part of a longer output the broker split.
     * zh-CN: 代理 `output` 事件对应的 DAP `output` 事件体. warn 或 error 级别的 `console` 输出归入 `stderr`. 文本末尾没有换行且不是代理拆分的长输出的
     * 一部分时补上换行.
     */
    fun outputBody(body: JsonObject, positions: DapPositions, paths: DapSourcePaths = DapSourcePaths.NONE): JsonObject? {
        val text = body.string(F.OUTPUT) ?: return null
        val level = body.string(F.LEVEL)
        val category = when (val category = body.string(F.CATEGORY)) {
            C.OUTPUT_CATEGORY_CONSOLE -> if (level == C.OUTPUT_LEVEL_ERROR || level == C.OUTPUT_LEVEL_WARN) C.OUTPUT_CATEGORY_STDERR else C.OUTPUT_CATEGORY_CONSOLE
            C.OUTPUT_CATEGORY_STDOUT, C.OUTPUT_CATEGORY_STDERR, C.OUTPUT_CATEGORY_IMPORTANT -> category
            else -> C.OUTPUT_CATEGORY_CONSOLE
        }
        val splitPart = text.encodeToByteArray().size >= C.MAX_OUTPUT_EVENT_BYTES - SPLIT_SLACK_BYTES
        return buildJsonObject {
            put("category", category)
            put("output", if (text.endsWith('\n') || splitPart) text else "$text\n")
            body.obj(F.SOURCE)?.let { put("source", clientSource(it, paths)) }
            body.int(F.LINE)?.let { put("line", positions.lineToClient(it)) }
            body.int(F.COLUMN)?.let { put("column", positions.columnToClient(it)) }
        }
    }

    fun breakpointEventBody(body: JsonObject, positions: DapPositions, paths: DapSourcePaths = DapSourcePaths.NONE): JsonObject? {
        val breakpoint = body.obj(F.BREAKPOINT) ?: return null
        return buildJsonObject {
            put("reason", "changed")
            put("breakpoint", breakpoint(breakpoint, positions, paths))
        }
    }

    /**
     * The exit code of a broker `targetExited` event: its `exitCode`, else 1 after an error and 0 otherwise.
     * zh-CN: 代理 `targetExited` 事件的退出码: 有 `exitCode` 时用它, 否则出错为 1, 正常为 0.
     */
    /**
     * The body of the custom event `autojs6.nodeInspector` (roadmap P3.7, decision T115): where a CDP debugger attaches
     * (the relay, on 127.0.0.1 of the device) and what the host reported about the Node.js execution; absent values are
     * left out. `docs/dev/dap-server.md` describes the fields.
     * zh-CN: 自定义事件 `autojs6.nodeInspector` 的正文 (路线图 P3.7, 决策 T115): CDP 调试器的附加地址 (中继, 位于设备的 127.0.0.1) 以及宿主
     * 报告的 Node.js 执行信息; 缺失的值不写. 字段见 `docs/dev/dap-server.md`.
     */
    fun nodeInspectorBody(inspector: NodeInspector, relayPort: Int): JsonObject = buildJsonObject {
        put("protocol", C.PROTOCOL_CDP)
        put("host", RELAY_HOST)
        put("port", relayPort)
        put("targetId", inspector.targetId)
        inspector.name?.let { put("name", it) }
        inspector.executionId?.let { put("executionId", it) }
        inspector.entryUrl?.let { put("entryUrl", it) }
        inspector.remoteRoot?.let { put("remoteRoot", it) }
        inspector.waitForFrontendTimeoutMs?.let { put("waitForFrontendTimeoutMs", it) }
        inspector.waitTimeoutAction?.let { put("waitTimeoutAction", it) }
    }

    /** The relay listens on the device's loopback address until roadmap P3.5. zh-CN: 直到路线图 P3.5, 中继都只监听设备的回环地址. */
    const val RELAY_HOST = "127.0.0.1"

    fun exitCode(body: JsonObject): Int = body.int(F.EXIT_CODE) ?: if (body.string(F.ERROR).isNullOrEmpty()) 0 else 1

    // Errors. zh-CN: 错误.

    /**
     * A failed broker call as a DAP error answer: `message` is the broker code, the text is the host's own text (Q84:
     * passed on as it is), except for a few codes the adapter explains itself. [showUser] follows the command.
     * zh-CN: 把失败的代理调用转成 DAP 错误应答: `message` 为代理错误码, 文字为宿主给出的原文 (Q84: 原样转发), 少数错误码由适配器自己说明.
     * [showUser] 由命令决定.
     */
    fun brokerError(command: String, failure: BrokerReply.Failed): DapError {
        val showUser = command in SHOWN_COMMANDS
        return when (failure.code) {
            BrokerChannel.LOCAL_HOST_UNAVAILABLE -> DapTexts.HOST_UNAVAILABLE.copy(showUser = showUser)
            BrokerChannel.LOCAL_SESSION_CLOSED -> DapTexts.SESSION_ENDING
            C.DEBUG_ERROR_NOT_STOPPED -> DapError(errorId(failure.code), failure.code, DapTexts.NOT_STOPPED, showUser)
            C.DEBUG_ERROR_DETACHED -> DapError(errorId(failure.code), failure.code, DapTexts.NO_TARGET, showUser)
            C.DEBUG_ERROR_EVALUATION_SIDE_EFFECT -> DapTexts.HOVER_REFUSED
            else -> DapError(errorId(failure.code), failure.code, hostText(failure), showUser)
        }
    }

    fun errorId(code: String): Int = BROKER_ERROR_IDS[code] ?: ID_BROKER_OTHER

    /**
     * The host's text without control characters other than line breaks and tabs; the code when the text is empty.
     * zh-CN: 去掉换行与制表符以外控制字符的宿主文字; 文字为空时使用错误码.
     */
    fun hostText(failure: BrokerReply.Failed): String {
        val clean = buildString {
            for (char in failure.message) if (char == '\n' || char == '\t' || !char.isISOControl()) append(char)
        }.trim()
        return clean.ifEmpty { "${DapTexts.PREFIX} AutoJs6 answered ${failure.code}" }
    }

    private val SHOWN_COMMANDS = setOf(
        DapCommands.LAUNCH, DapCommands.ATTACH, DapCommands.RESTART, DapCommands.TERMINATE, DapCommands.SET_VARIABLE,
    )

    const val ID_BROKER_OTHER = 2000

    /** DAP error ids of broker codes (2001 - 2022). zh-CN: 代理错误码对应的 DAP 错误编号 (2001 - 2022). */
    val BROKER_ERROR_IDS: Map<String, Int> = listOf(
        C.DEBUG_ERROR_ALREADY_CONTROLLED, C.DEBUG_ERROR_NO_SUCH_TARGET, C.DEBUG_ERROR_NO_SUCH_THREAD, C.DEBUG_ERROR_NOT_STOPPED,
        C.DEBUG_ERROR_DETACHED, C.DEBUG_ERROR_NO_SUCH_FRAME, C.DEBUG_ERROR_NO_SUCH_REFERENCE, C.DEBUG_ERROR_NO_SUCH_SOURCE,
        C.DEBUG_ERROR_UNSUPPORTED_METHOD, C.DEBUG_ERROR_INVALID_ARGUMENTS, C.DEBUG_ERROR_EVALUATION_FAILED,
        C.DEBUG_ERROR_EVALUATION_TIMEOUT, C.DEBUG_ERROR_EVALUATION_SIDE_EFFECT, C.DEBUG_ERROR_TOO_MANY_SESSIONS,
        C.DEBUG_ERROR_TOO_MANY_CALLS, C.DEBUG_ERROR_PAYLOAD_TOO_LARGE, C.DEBUG_ERROR_WAIT_TIMEOUT, C.DEBUG_ERROR_LAUNCH_FAILED,
        C.DEBUG_ERROR_ENGINE_UNAVAILABLE, C.DEBUG_ERROR_NOT_ATTACHABLE, C.DEBUG_ERROR_BROKER_DESTROYED, C.ERROR_INTERNAL,
    ).mapIndexed { index, code -> code to ID_BROKER_OTHER + 1 + index }.toMap()

    private const val DEFAULT_SCRIPT_NAME = "script.js"

    private const val ANONYMOUS_FRAME = "(anonymous)"

    private const val MAX_INNER_EXCEPTION_DEPTH = 8

    private const val SPLIT_SLACK_BYTES = 4

    private fun refusal(reason: String): Result<JsonObject> = Result.failure(InvalidArguments(reason))

    /**
     * A DAP request with unusable arguments; the session answers `invalid_request` with [message].
     * zh-CN: 参数不可用的 DAP 请求; 会话以 [message] 回复 `invalid_request`.
     */
    class InvalidArguments(message: String) : IllegalArgumentException(message)

    /**
     * Typed reads that remember the first type error.
     * zh-CN: 记住第一个类型错误的按类型读取.
     */
    private class Reader(private val arguments: JsonObject) {

        var error: String? = null
            private set

        fun fail(reason: String) {
            if (error == null) error = reason
        }

        fun string(key: String): String? = read(key, "a string") { (it as? JsonPrimitive)?.takeIf { primitive -> primitive.isString }?.content }

        fun boolean(key: String): Boolean? = read(key, "a boolean") { arguments.boolean(key) }

        fun long(key: String): Long? = read(key, "an integer") { arguments.long(key) }

        fun array(key: String): JsonArray? = read(key, "an array") { it as? JsonArray }

        private fun <T> read(key: String, kind: String, value: (JsonElement) -> T?): T? {
            val element = arguments[key] ?: return null
            if (element is JsonPrimitive && element.content == "null" && !element.isString) return null
            return value(element) ?: run {
                fail("$key must be $kind")
                null
            }
        }

    }

}
