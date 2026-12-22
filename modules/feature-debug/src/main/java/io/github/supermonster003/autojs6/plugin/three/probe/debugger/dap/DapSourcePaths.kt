package io.github.supermonster003.autojs6.plugin.three.probe.debugger.dap

import android.annotation.SuppressLint
import java.util.Locale
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract as C

/**
 * Source path mapping between a DAP client and the host broker (roadmap P3.4, decisions T12 and T114), from the
 * `localRoot` / `remoteRoot` pair and the `pathMappings` table of `launch` or `attach` (appendix D). A `content` launch
 * with an absolute `program` adds the entry `program` <-> the name it gives the text source; a file launch sends its
 * `program` or `project` through the client-to-host direction when that gives a device path.
 *
 * - Client to host: an exact entry, else a path below `localRoot` becomes the same relative path below `remoteRoot`,
 *   else the path goes unchanged (the host takes device paths as they are).
 * - Host to client: a source with a path (a device file) maps back through an exact entry, else through
 *   `remoteRoot` -> `localRoot`. A pathless source of origin `remote` maps through the entry whose remote name is its
 *   full `sourceName` (Q104 B: hosts with feature `source_names`, which also make [sourceNames] true, so such names go
 *   to the host as `sourceName`); with an older host, which gives only the display name and a `sourceReference`, it
 *   maps through the one entry whose remote name has that display name, and a display name that entries with
 *   different local paths share stays unmapped (Q59, Q104 A); an unmapped source is read through `source`.
 *
 * Local paths compare with `/` and `\` alike, and Windows drive paths ignore case. Device paths compare after the
 * host's aliases (`/sdcard`, `/mnt/sdcard` and `/storage/self/primary` stand for the primary storage, `/data/user/0`
 * for `/data/data`), so `remoteRoot` may use any of them.
 *
 * zh-CN: DAP 客户端与宿主代理之间的源路径映射 (路线图 P3.4, 决策 T12 与 T114), 来自 `launch` 或 `attach` 的 `localRoot` / `remoteRoot` 与
 * `pathMappings` 路径表 (附录 D). `program` 为绝对路径的 `content` 启动会自动加入一条 `program` <-> 文本源名称 的条目; 文件启动的 `program`
 * 或 `project` 按客户端到宿主的方向换算, 结果是设备路径时按结果发送.
 *
 * - 客户端到宿主: 先找精确条目, 再把 `localRoot` 下的路径换成 `remoteRoot` 下相同的相对路径, 否则原样发送 (宿主按原样接受设备路径).
 * - 宿主到客户端: 有路径的源 (设备文件) 先找精确条目, 再按 `remoteRoot` -> `localRoot` 换回. 来处为 `remote` 的无路径源按远端名等于其完整
 *   `sourceName` 的条目换回 (Q104 B: 宿主有特性 `source_names` 时, 此时 [sourceNames] 也为 true, 这类名字以 `sourceName` 发给宿主); 较旧的
 *   宿主只给显示名与 `sourceReference`, 这时按显示名相同的那一条条目换回, 多个本地路径不同的条目共用同一显示名时不换 (Q59, Q104 A);
 *   没有换回的源经 `source` 读取文本.
 *
 * 本地路径比较时 `/` 与 `\` 等同, Windows 盘符路径不区分大小写. 设备路径按宿主的别名比较 (`/sdcard`, `/mnt/sdcard` 与 `/storage/self/primary`
 * 指主存储, `/data/user/0` 指 `/data/data`), 所以 `remoteRoot` 用哪一种写法都可以.
 */
internal class DapSourcePaths private constructor(
    private val localRoot: String?,
    private val remoteRoot: String?,
    entries: List<Entry>,
    private val primaryStorage: String,
    /**
     * Roadmap Q104 B: the host names sources by their full `sourceName` (feature `source_names`).
     * zh-CN: 路线图 Q104 B: 宿主以完整的 `sourceName` 指代源 (特性 `source_names`).
     */
    val sourceNames: Boolean = false,
) {

    /** One `pathMappings` entry. zh-CN: 一条 `pathMappings` 条目. */
    data class Entry(val localPath: String, val remoteName: String)

    private val localRootKey = localRoot?.let(::normalizeLocal)

    private val remoteRootKey = remoteRoot?.let(::normalizeRemote)

    // `\` when `localRoot` uses it, so mapped paths look like the client's own. zh-CN: `localRoot` 用 `\` 时也用 `\`, 换回的路径与客户端的写法一致.
    private val separator = if (localRoot != null && '\\' in localRoot && '/' !in localRoot) '\\' else '/'

    private val remoteByLocal = HashMap<String, String>()

    private val localByRemotePath = HashMap<String, String>()

    // Null marks a display name that entries with different local paths share. zh-CN: 值为 null 表示多个本地路径不同的条目共用该显示名.
    private val localByDisplayName = HashMap<String, String?>()

    // Full names of pathless sources (Q104 B). zh-CN: 无路径源的完整源名 (Q104 B).
    private val localBySourceName = HashMap<String, String>()

    init {
        for (entry in entries) {
            remoteByLocal[foldLocal(normalizeLocal(entry.localPath))] = entry.remoteName
            if (entry.remoteName.startsWith('/')) {
                localByRemotePath[normalizeRemote(entry.remoteName)] = entry.localPath
            } else {
                localBySourceName[entry.remoteName] = entry.localPath
                val display = displayName(entry.remoteName)
                val known = localByDisplayName[display]
                localByDisplayName[display] = when {
                    display !in localByDisplayName -> entry.localPath
                    known != null && sameLocal(known, entry.localPath) -> known
                    else -> null
                }
            }
        }
    }

    /** True when nothing maps. zh-CN: 没有任何映射时为 true. */
    val isEmpty: Boolean = localRoot == null && remoteByLocal.isEmpty()

    /**
     * The host source name for the client path [localPath], or null to send it unchanged.
     * zh-CN: 客户端路径 [localPath] 对应的宿主源名, 返回 null 表示原样发送.
     */
    fun remoteOf(localPath: String): String? {
        if (isEmpty) return null
        val normalized = normalizeLocal(localPath)
        remoteByLocal[foldLocal(normalized)]?.let { return it }
        val root = localRootKey ?: return null
        val relative = localRelative(normalized, root) ?: return null
        val base = remoteRoot!!.trimEnd('/').ifEmpty { "/" }
        return when {
            relative.isEmpty() -> base
            base.endsWith('/') -> base + relative
            else -> "$base/$relative"
        }
    }

    /**
     * The client path of a broker source: [path] for a device file, else, for a pathless source of [origin] `remote`,
     * its full [sourceName] when the host gave one (Q104 B) or its display [name]; null when it stays as the host gave it.
     * zh-CN: 代理源对应的客户端路径: 设备文件按 [path]; 来处 [origin] 为 `remote` 的无路径源, 宿主给了完整的 [sourceName] 时按它 (Q104 B),
     * 否则按显示名 [name]; 返回 null 表示保持宿主给的样子.
     */
    fun localOf(path: String?, name: String?, origin: String?, sourceName: String? = null): String? {
        if (isEmpty) return null
        if (!path.isNullOrEmpty()) return localOfPath(path)
        if (origin != C.SOURCE_ORIGIN_REMOTE) return null
        if (!sourceName.isNullOrEmpty()) return localBySourceName[sourceName]
        if (name.isNullOrEmpty()) return null
        return localByDisplayName[name]
    }

    private fun localOfPath(path: String): String? {
        val normalized = normalizeRemote(path)
        localByRemotePath[normalized]?.let { return it }
        val root = remoteRootKey ?: return null
        val relative = remoteRelative(normalized, root) ?: return null
        val base = localRoot!!.trimEnd('/', '\\').ifEmpty { localRoot.take(1) }
        if (relative.isEmpty()) return base
        val tail = relative.replace('/', separator)
        return if (base.endsWith('/') || base.endsWith('\\')) base + tail else base + separator + tail
    }

    private fun normalizeRemote(raw: String): String {
        if (!raw.startsWith('/')) return raw
        val path = collapse(raw)
        for (alias in STORAGE_ALIASES) {
            if (path == alias) return primaryStorage
            if (path.startsWith("$alias/")) return primaryStorage + path.substring(alias.length)
        }
        if (path == USER_0_DATA) return APP_DATA
        if (path.startsWith("$USER_0_DATA/")) return APP_DATA + path.substring(USER_0_DATA.length)
        return path
    }

    companion object {

        /** The primary storage when the device does not tell. zh-CN: 设备未给出时使用的主存储路径. */
        const val DEFAULT_PRIMARY_STORAGE = "/storage/emulated/0"

        // Names compared with the paths AutoJs6 reports, never opened. zh-CN: 只用来与 AutoJs6 报告的路径比较, 从不打开.
        @SuppressLint("SdCardPath")
        private val STORAGE_ALIASES = listOf("/sdcard", "/mnt/sdcard", "/storage/self/primary")

        @SuppressLint("SdCardPath")
        private const val USER_0_DATA = "/data/user/0"

        private const val APP_DATA = "/data/data"

        private val DRIVE = Regex("^[A-Za-z]:(?:/|$)")

        /** No mapping: every path goes as it is. zh-CN: 不做映射: 所有路径原样传递. */
        val NONE = DapSourcePaths(null, null, emptyList(), DEFAULT_PRIMARY_STORAGE)

        /**
         * The mapping of [localRoot] / [remoteRoot] (both or neither) and [entries]; later entries win over earlier ones
         * with the same local path. [sourceNames]: the host announced `source_names` (Q104 B).
         * zh-CN: 由 [localRoot] / [remoteRoot] (同时给出或都不给) 与 [entries] 组成的映射; 本地路径相同的条目以后出现的为准. [sourceNames]:
         * 宿主声明了 `source_names` (Q104 B).
         */
        fun of(
            localRoot: String?,
            remoteRoot: String?,
            entries: List<Entry>,
            primaryStorage: String = DEFAULT_PRIMARY_STORAGE,
            sourceNames: Boolean = false,
        ): DapSourcePaths {
            val roots = !localRoot.isNullOrEmpty() && !remoteRoot.isNullOrEmpty()
            if (!roots && entries.isEmpty()) return NONE
            val storage = primaryStorage.trimEnd('/').takeIf { it.startsWith('/') && it.length > 1 } ?: DEFAULT_PRIMARY_STORAGE
            return DapSourcePaths(localRoot.takeIf { roots }, remoteRoot.takeIf { roots }, entries, storage, sourceNames)
        }

        /** The last segment of a source name, as the host shows it. zh-CN: 源名的最后一段, 与宿主的显示名相同. */
        fun displayName(name: String): String = name.trimEnd('/').substringAfterLast('/').ifEmpty { name }

        /**
         * True for an absolute client path (POSIX, UNC or a Windows drive path with either separator): only such a
         * `program` names a file the client can open.
         * zh-CN: 是否为客户端的绝对路径 (POSIX, UNC 或任一分隔符的 Windows 盘符路径): 只有这样的 `program` 指向客户端能打开的文件.
         */
        fun isAbsoluteLocal(path: String): Boolean {
            if (path.startsWith('/') || path.startsWith('\\')) return true
            return path.length >= 3 && (path[0] in 'A'..'Z' || path[0] in 'a'..'z') && path[1] == ':' && (path[2] == '/' || path[2] == '\\')
        }

        // `\` becomes `/`, repeated separators collapse (a leading `//` of a UNC path stays), a trailing one goes unless it
        // is the root. zh-CN: `\` 换成 `/`, 合并重复分隔符 (UNC 路径开头的 `//` 保留), 去掉末尾的分隔符 (根目录除外).
        private fun normalizeLocal(raw: String): String {
            val slashed = raw.replace('\\', '/')
            val unc = slashed.startsWith("//")
            var path = collapse(slashed)
            if (unc) path = "/$path"
            return path
        }

        private fun collapse(path: String): String {
            val out = StringBuilder(path.length)
            for (c in path) {
                if (c == '/' && out.endsWith('/')) continue
                out.append(c)
            }
            while (out.length > 1 && out.endsWith('/') && !(out.length == 3 && out[1] == ':')) out.setLength(out.length - 1)
            return out.toString()
        }

        private fun isDrivePath(path: String): Boolean = DRIVE.containsMatchIn(path)

        private fun foldLocal(normalized: String): String = if (isDrivePath(normalized)) normalized.lowercase(Locale.ROOT) else normalized

        private fun sameLocal(a: String, b: String): Boolean = foldLocal(normalizeLocal(a)) == foldLocal(normalizeLocal(b))

        private fun localRelative(path: String, root: String): String? {
            val ignoreCase = isDrivePath(root)
            if (path.length == root.length) return if (path.equals(root, ignoreCase)) "" else null
            val prefix = if (root.endsWith('/')) root.length else root.length + 1
            if (path.length < prefix || !path.regionMatches(0, root, 0, root.length, ignoreCase)) return null
            if (!root.endsWith('/') && path[root.length] != '/') return null
            return path.substring(prefix)
        }

        private fun remoteRelative(path: String, root: String): String? {
            if (path == root) return ""
            val prefix = if (root.endsWith('/')) root else "$root/"
            return if (path.startsWith(prefix)) path.substring(prefix.length) else null
        }

    }

}
