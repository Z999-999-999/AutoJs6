package io.github.supermonster003.autojs6.plugin.three.probe.debugger.server

import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import org.autojs.plugin.debug.adapter.api.DebugAdapterContract
import java.io.Closeable
import java.io.IOException
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

/**
 * Takes over each accepted connection; it must return quickly and own the socket from then on.
 * zh-CN: 接管每个已接受的连接; 必须很快返回, 此后由它负责该套接字.
 */
internal fun interface ConnectionHandler {
    fun handle(socket: Socket)
}

/**
 * A TCP listener bound to 127.0.0.1 only (roadmap T24, P3.5 security floor), with one accept thread that hands every
 * connection to [handler]. Opening throws the bind failure; [close] stops accepting and frees the port.
 * zh-CN: 只绑定 127.0.0.1 的 TCP 监听 (路线图 T24, P3.5 之前的安全底线), 一个接受线程把每个连接交给 [handler]. 打开时抛出绑定失败;
 * [close] 停止接受并释放端口.
 */
internal class LoopbackListener private constructor(
    private val serverSocket: ServerSocket,
    private val handler: ConnectionHandler,
    threadName: String,
) : Closeable {

    @Volatile
    private var closed = false

    private val acceptThread = Thread({ acceptLoop() }, threadName).apply { isDaemon = true }

    val port: Int get() = serverSocket.localPort

    private fun acceptLoop() {
        while (!closed) {
            val socket = try {
                serverSocket.accept()
            } catch (error: SocketException) {
                if (closed || serverSocket.isClosed) return
                Log.w(TAG, "accept failed on port $port (${error.javaClass.simpleName}); retrying")
                pause()
                continue
            } catch (error: IOException) {
                if (closed) return
                Log.w(TAG, "accept failed on port $port (${error.javaClass.simpleName}); retrying")
                pause()
                continue
            }
            try {
                handler.handle(socket)
            } catch (error: RuntimeException) {
                Log.w(TAG, "connection handler failed (${error.javaClass.simpleName})")
                runCatching { socket.close() }
            }
        }
    }

    private fun pause() {
        try {
            Thread.sleep(ACCEPT_RETRY_DELAY_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { serverSocket.close() }
    }

    companion object {

        private const val TAG = "ProbeListener"

        private const val ACCEPT_RETRY_DELAY_MS = 200L

        private const val BACKLOG = 16

        /**
         * 127.0.0.1 itself: `InetAddress.getLoopbackAddress()` is `::1` on Android, which `adb forward` does not reach.
         * zh-CN: 就是 127.0.0.1: Android 上 `InetAddress.getLoopbackAddress()` 是 `::1`, `adb forward` 到不了.
         */
        val LOOPBACK_V4: InetAddress = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))

        /**
         * 0.0.0.0, the LAN scope of roadmap P3.5: every IPv4 interface, 127.0.0.1 included (so `adb forward` keeps working).
         * zh-CN: 0.0.0.0, 路线图 P3.5 的局域网范围: 所有 IPv4 接口, 包括 127.0.0.1 (`adb forward` 照常可用).
         */
        val ANY_V4: InetAddress = InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0))

        /** The address a bind scope listens on. zh-CN: 监听范围对应的绑定地址. */
        fun bindAddress(scope: String): InetAddress = if (scope == DebugAdapterContract.BIND_SCOPE_LAN) ANY_V4 else LOOPBACK_V4

        /**
         * Binds [port] on [address] (127.0.0.1 unless the LAN scope asks for 0.0.0.0) and starts accepting.
         * zh-CN: 在 [address] 上绑定 [port] (除非局域网范围要求 0.0.0.0, 否则为 127.0.0.1) 并开始接受连接.
         */
        @Throws(IOException::class)
        fun open(port: Int, handler: ConnectionHandler, threadName: String = "probe-accept-$port", address: InetAddress = LOOPBACK_V4): LoopbackListener {
            val socket = ServerSocket()
            try {
                // Lets a restart (config_changed) bind again while closed connections linger in TIME_WAIT; a port held
                // by another listener still fails with EADDRINUSE.
                // zh-CN: 让重启 (config_changed) 在已关闭连接仍处于 TIME_WAIT 时也能重新绑定; 被其他监听占用的端口仍以 EADDRINUSE 失败.
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(address, port), BACKLOG)
            } catch (error: IOException) {
                runCatching { socket.close() }
                throw error
            }
            return LoopbackListener(socket, handler, threadName).also { it.acceptThread.start() }
        }

        /**
         * The control-plane code of a bind failure: `port_in_use` for EADDRINUSE, `bind_failed` for anything else.
         * zh-CN: 绑定失败对应的控制面错误码: EADDRINUSE 为 `port_in_use`, 其余为 `bind_failed`.
         */
        fun failureCode(error: Throwable): String {
            val errno = generateSequence(error) { it.cause }.filterIsInstance<ErrnoException>().firstOrNull()?.errno
            if (errno == OsConstants.EADDRINUSE) return DebugAdapterContract.ERROR_PORT_IN_USE
            if (error is BindException && errno == null) {
                val message = error.message.orEmpty()
                if (message.contains("EADDRINUSE") || message.contains("in use", ignoreCase = true)) return DebugAdapterContract.ERROR_PORT_IN_USE
            }
            return DebugAdapterContract.ERROR_BIND_FAILED
        }

    }

}
