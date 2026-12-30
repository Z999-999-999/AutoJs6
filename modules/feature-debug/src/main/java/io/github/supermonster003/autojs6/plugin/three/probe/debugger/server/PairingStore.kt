package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * A computer the user allowed to connect from the LAN and asked the phone to remember (roadmap P3.5, D12). Since Q122 B
 * (decision T144) it is recognized by its pairing key: the phone handed the key to the client once and keeps only
 * [keyDigest], the SHA-256 of the key, so the record matches from any address. [address] is where it connected from
 * last, [clientId] / [clientName] what its `initialize` said (both for the management screen); revoking the record makes
 * that client ask again.
 * zh-CN: 用户允许从局域网连接并让手机记住的电脑 (路线图 P3.5, D12). 自 Q122 B (决策 T144) 起按配对密钥识别: 手机把密钥交给客户端一次,
 * 自己只保留 [keyDigest] (密钥的 SHA-256), 所以记录在任何地址都能匹配. [address] 是最近一次连接的地址, [clientId] / [clientName] 是其
 * `initialize` 给出的内容 (都供管理界面显示); 撤销记录后该客户端需要重新确认.
 */
@Serializable
internal data class PairedClient(
    val id: String,
    val keyDigest: String = "",
    val address: String,
    val clientId: String,
    val clientName: String? = null,
    val firstPairedAt: Long = 0L,
    val lastSeenAt: Long = 0L,
) {

    /** What the phone shows for the record. zh-CN: 手机上显示的记录名称. */
    val displayName: String get() = clientName?.takeIf { it.isNotBlank() } ?: clientId

}

/**
 * A pairing made by "allow and remember": the stored [record] and the [key] that goes to the client once and is kept
 * nowhere on the phone.
 * zh-CN: "允许并记住" 产生的配对: 已保存的 [record], 以及只交给客户端一次, 手机上不保存的 [key].
 */
internal class NewPairing(val record: PairedClient, val key: String) {

    /** Leaves out the key. zh-CN: 不含密钥. */
    override fun toString(): String = "NewPairing(record=${record.id})"

}

/**
 * The paired computers and the pairing token of roadmap P3.5, in two small JSON files written through [AtomicFile] (the
 * `:debug_adapter` process uses them, the management screen of roadmap P4.2 will write them from the default process, so
 * every read goes to the file). The token, the pairing keys and their digests never reach a log, a status or an event.
 * zh-CN: 路线图 P3.5 的已配对电脑与配对令牌, 存在两个经 [AtomicFile] 写入的小 JSON 文件里 (`:debug_adapter` 进程使用, 路线图 P4.2 的
 * 管理界面将在默认进程写入, 所以每次都读文件). 令牌, 配对密钥及其摘要从不进入日志, 状态与事件.
 */
internal class PairingStore(private val directory: File) {

    constructor(context: Context) : this(context.applicationContext.filesDir)

    private val clientsFile = AtomicFile(File(directory, CLIENTS_FILE))

    private val tokenFile = AtomicFile(File(directory, TOKEN_FILE))

    private val lock = Any()

    fun clients(): List<PairedClient> = synchronized(lock) { readClients() }

    /**
     * The record whose key is [key] (decision T144), or null for a missing, malformed or unknown key. Every record is
     * compared with [MessageDigest.isEqual], so the time does not depend on which record matches.
     * zh-CN: 密钥为 [key] 的记录 (决策 T144); 密钥缺失, 格式不对或未知时为 null. 每条记录都用 [MessageDigest.isEqual] 比较, 耗时与匹配
     * 到哪一条无关.
     */
    fun findByKey(key: String?): PairedClient? = synchronized(lock) {
        if (key == null || !PairingTokens.isWellFormed(key)) return@synchronized null
        val digest = PairingTokens.digest(key).toByteArray(Charsets.US_ASCII)
        var found: PairedClient? = null
        for (record in readClients()) {
            if (MessageDigest.isEqual(digest, record.keyDigest.toByteArray(Charsets.US_ASCII)) && found == null) found = record
        }
        found
    }

    /**
     * "Allow and remember" (decision T144): creates a record with a new 256-bit key for the client that connected from
     * [address]; only the key's digest is stored, the key itself is returned once. At most [MAX_CLIENTS] records are
     * kept, the oldest goes first.
     * zh-CN: "允许并记住" (决策 T144): 为从 [address] 连接的客户端建一条带新 256 位密钥的记录; 只保存密钥的摘要, 密钥本身只返回这一次.
     * 最多保留 [MAX_CLIENTS] 条, 先去掉最早的.
     */
    fun pair(address: String, clientId: String, clientName: String?, now: Long = System.currentTimeMillis()): NewPairing = synchronized(lock) {
        val key = PairingTokens.generate()
        val record = PairedClient(PairingTokens.recordId(), PairingTokens.digest(key), address, clientId, clientName, now, now)
        writeClients((readClients() + record).takeLast(MAX_CLIENTS))
        NewPairing(record, key)
    }

    /**
     * Updates when and from where the record [id] connected last.
     * zh-CN: 更新记录 [id] 最近一次连接的时间与地址.
     */
    fun touch(id: String, address: String, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val clients = readClients()
        if (clients.none { it.id == id }) return@synchronized
        writeClients(clients.map { if (it.id == id) it.copy(lastSeenAt = now, address = address) else it })
    }

    /** Removes the record [id]; returns it, or null when there is none. zh-CN: 删除记录 [id]; 返回该记录, 没有时返回 null. */
    fun revoke(id: String): PairedClient? = synchronized(lock) {
        val clients = readClients()
        val record = clients.firstOrNull { it.id == id } ?: return@synchronized null
        writeClients(clients - record)
        record
    }

    /**
     * The pairing token, created on first use (256 random bits, roadmap T24).
     * zh-CN: 配对令牌, 首次使用时生成 (256 位随机数, 路线图 T24).
     */
    fun token(): String = synchronized(lock) {
        readToken() ?: PairingTokens.generate().also(::writeToken)
    }

    /**
     * Replaces the token; sessions already let in keep running, new connections need the new one.
     * zh-CN: 更换令牌; 已放行的会话照常运行, 新连接需要新令牌.
     */
    fun rotateToken(): String = synchronized(lock) {
        PairingTokens.generate().also(::writeToken)
    }

    /** True when [candidate] is the token (constant time, roadmap T24). zh-CN: [candidate] 是否为令牌 (常量时间比较, 路线图 T24). */
    fun matchesToken(candidate: String?): Boolean = PairingTokens.matches(token(), candidate)

    // Records written before decision T144 have no key digest and can no longer match; they are dropped on read and
    // gone with the next write. zh-CN: 决策 T144 之前写的记录没有密钥摘要, 已无法匹配; 读取时丢弃, 下次写入时消失.
    private fun readClients(): List<PairedClient> =
        (read(clientsFile) { JSON.decodeFromString(ListSerializer(PairedClient.serializer()), it) } ?: emptyList())
            .filter { PairingTokens.isWellFormed(it.keyDigest) }

    private fun writeClients(clients: List<PairedClient>) =
        write(clientsFile, JSON.encodeToString(ListSerializer(PairedClient.serializer()), clients))

    private fun readToken(): String? =
        read(tokenFile) { JSON.decodeFromString(StoredToken.serializer(), it).token }?.takeIf(PairingTokens::isWellFormed)

    private fun writeToken(token: String) = write(tokenFile, JSON.encodeToString(StoredToken.serializer(), StoredToken(token)))

    private fun <T> read(file: AtomicFile, decode: (String) -> T): T? {
        if (!file.baseFile.exists()) return null
        return try {
            decode(file.readFully().toString(Charsets.UTF_8))
        } catch (error: Exception) {
            // Never log the content. zh-CN: 不记录文件内容.
            Log.w(TAG, "Ignoring the unreadable ${file.baseFile.name} (${error.javaClass.simpleName})")
            null
        }
    }

    private fun write(file: AtomicFile, text: String) {
        val stream = try {
            file.startWrite()
        } catch (error: IOException) {
            Log.w(TAG, "Cannot write ${file.baseFile.name} (${error.javaClass.simpleName})")
            return
        }
        try {
            stream.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (error: IOException) {
            file.failWrite(stream)
            Log.w(TAG, "Cannot write ${file.baseFile.name} (${error.javaClass.simpleName})")
        }
    }

    @Serializable
    private class StoredToken(val token: String = "")

    internal companion object {

        const val CLIENTS_FILE = "paired-clients.json"

        const val TOKEN_FILE = "pairing-token.json"

        /** At most this many remembered computers; the oldest record goes first. zh-CN: 最多记住这么多台电脑; 先去掉最早的记录. */
        const val MAX_CLIENTS = 32

        private const val TAG = "ProbePairing"

        private val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    }

}

/**
 * Token helpers (roadmap T24): 256 random bits as 64 lowercase hex digits, compared in constant time.
 * zh-CN: 令牌工具 (路线图 T24): 256 位随机数写成 64 个小写十六进制数字, 常量时间比较.
 */
internal object PairingTokens {

    const val TOKEN_BYTES = 32

    private val random = SecureRandom()

    fun generate(): String = hex(ByteArray(TOKEN_BYTES).also(random::nextBytes))

    /** A short random id for a paired record (not a secret). zh-CN: 配对记录的短随机 id (不是秘密). */
    fun recordId(): String = hex(ByteArray(8).also(random::nextBytes))

    fun isWellFormed(token: String): Boolean = token.length == TOKEN_BYTES * 2 && token.all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * The SHA-256 of [key] as 64 lowercase hex digits: what the phone keeps of a pairing key (decision T144). The key is
     * 256 random bits, so a plain hash cannot be reversed by guessing.
     * zh-CN: [key] 的 SHA-256, 写成 64 个小写十六进制数字: 手机为配对密钥保留的内容 (决策 T144). 密钥是 256 位随机数, 无法靠猜测由哈希反推.
     */
    fun digest(key: String): String = hex(MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8)))

    /**
     * True when [candidate] equals [expected]: [MessageDigest.isEqual] takes the same time for every candidate of the
     * token's (public) length.
     * zh-CN: [candidate] 是否等于 [expected]: 对于令牌 (公开的) 长度的候选值, [MessageDigest.isEqual] 耗时相同.
     */
    fun matches(expected: String, candidate: String?): Boolean =
        candidate != null && MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), candidate.toByteArray(Charsets.UTF_8))

    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        bytes.forEach { append(HEX[(it.toInt() shr 4) and 0xF]).append(HEX[it.toInt() and 0xF]) }
    }

    private const val HEX = "0123456789abcdef"

}

/**
 * Failure rate limiting by address (roadmap T24): [threshold] failures in a row block the address for [firstBlockMs];
 * every failure after a block blocks it again for twice as long, up to [maxBlockMs]; a success clears it.
 * zh-CN: 按地址的失败限速 (路线图 T24): 连续 [threshold] 次失败后封锁该地址 [firstBlockMs]; 封锁之后每次失败再封锁两倍时长, 上限
 * [maxBlockMs]; 成功一次即清零.
 */
internal class FailureLimiter(
    private val clock: () -> Long,
    private val threshold: Int = 3,
    private val firstBlockMs: Long = 30_000L,
    private val maxBlockMs: Long = 15 * 60_000L,
) {

    private class Entry(var failures: Int = 0, var blockedUntil: Long = 0L, var nextBlockMs: Long = 0L, var lastAt: Long = 0L)

    private val lock = Any()

    private val entries = LinkedHashMap<String, Entry>()

    /** Milliseconds [address] stays blocked, 0 when it is not. zh-CN: [address] 还要被封锁的毫秒数, 未封锁时为 0. */
    fun blockedForMs(address: String): Long = synchronized(lock) {
        val entry = entries[address] ?: return@synchronized 0L
        (entry.blockedUntil - clock()).coerceAtLeast(0L)
    }

    /**
     * Records a failure of [address]; returns the length of the block it starts, or 0.
     * zh-CN: 记录 [address] 的一次失败; 返回因此开始的封锁时长, 没有封锁时为 0.
     */
    fun failure(address: String): Long = synchronized(lock) {
        val now = clock()
        prune(now)
        val entry = entries.getOrPut(address, ::Entry)
        entry.lastAt = now
        entry.failures += 1
        if (entry.nextBlockMs == 0L && entry.failures < threshold) return@synchronized 0L
        val block = if (entry.nextBlockMs == 0L) firstBlockMs else entry.nextBlockMs
        entry.blockedUntil = now + block
        entry.nextBlockMs = minOf(block * 2, maxBlockMs)
        entry.failures = 0
        block
    }

    fun success(address: String) {
        synchronized(lock) { entries.remove(address) }
    }

    // Forgets addresses idle for longer than the longest block and keeps the table small.
    // zh-CN: 忘掉空闲时间超过最长封锁时长的地址, 并让表保持较小.
    private fun prune(now: Long) {
        entries.entries.removeAll { now - it.value.lastAt > maxBlockMs * 2 && it.value.blockedUntil <= now }
        while (entries.size >= MAX_ADDRESSES) entries.remove(entries.keys.first())
    }

    private companion object {
        const val MAX_ADDRESSES = 256
    }

}
