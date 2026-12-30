package org.autojs.feature.ncnn

import java.io.Closeable
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Shared NCNN inference runtime for the optional feature packs (YOLO, OCR).
 *
 * The runtime is packaged into the single APK only when a feature that needs
 * it is selected. When the native library is absent (feature not packaged,
 * non-arm64 device, or a stub build without NCNN linked), every call fails
 * gracefully: [load] returns false and [lastError] explains why. Callers
 * must never see an [UnsatisfiedLinkError] from this API.
 *
 * Tensor layout convention used across the whole bridge:
 *  - [FloatArray] data is planar CHW: channel planes back to back, each
 *    plane row-major (height rows of width floats). This matches the memory
 *    layout of an ncnn::Mat(width, height, channels).
 *  - [NcnnTensor.shape] is `intArrayOf(width, height, channels)`, mirroring
 *    ncnn::Mat's (w, h, c) dimensions. A 2-D output reports channels == 1.
 */

/** Compute backend selection. Ordinals are part of the JNI contract. */
enum class NcnnBackend {
    /** CPU only (script `useVulkan = 0`). */
    CPU,

    /** Vulkan GPU compute; loading fails if no GPU device is available. */
    VULKAN,

    /** Vulkan when a GPU device is present, otherwise CPU. */
    AUTO,
}

/** CPU core binding. Ordinals are part of the JNI contract. */
enum class CpuBinding {
    /** All cores (script `bindCpu = "ALL"`). */
    ALL,

    /** Big cores only (script `bindCpu = "BIG"`). */
    BIG,

    /** Little cores only (script `bindCpu = "LITTLE"`). */
    LITTLE,
}

/**
 * Runtime options applied when a model is loaded.
 *
 * @param numThreads inference thread count, 1..16.
 * @param backend CPU / Vulkan / Auto selection.
 * @param cpuBinding core binding; note NCNN applies this process-wide.
 * @param useFp16Storage store weights/activations in FP16 where supported.
 * @param useFp16Arithmetic compute in FP16 where supported (faster on some
 *   devices, slightly less accurate; off by default, matching NCNN).
 */
data class NcnnOptions(
    val numThreads: Int = 4,
    val backend: NcnnBackend = NcnnBackend.AUTO,
    val cpuBinding: CpuBinding = CpuBinding.ALL,
    val useFp16Storage: Boolean = true,
    val useFp16Arithmetic: Boolean = false,
)

/** One inference output tensor. See the layout convention above. */
class NcnnTensor(
    val data: FloatArray,
    val shape: IntArray,
) {
    val width: Int get() = shape.getOrElse(0) { 0 }
    val height: Int get() = shape.getOrElse(1) { 0 }
    val channels: Int get() = shape.getOrElse(2) { 1 }

    override fun equals(other: Any?): Boolean =
        other is NcnnTensor &&
            data.contentEquals(other.data) &&
            shape.contentEquals(other.shape)

    override fun hashCode(): Int =
        31 * data.contentHashCode() + shape.contentHashCode()

    override fun toString(): String =
        "NcnnTensor(shape=${shape.contentToString()}, size=${data.size})"
}

/**
 * A loaded NCNN model. Implementations are not required to be thread-safe
 * for concurrent [forward] calls; [NativeNcnnRuntime] serializes them.
 */
interface NcnnRuntime : Closeable {
    /** True after a successful [load] and before [release]. */
    val isLoaded: Boolean

    /**
     * Loads an NCNN model from a `.param` text file and a `.bin` weights
     * file (e.g. `/sdcard/model.ncnn.param` + `/sdcard/model.ncnn.bin`).
     * Loading again replaces the previously loaded model.
     *
     * @return true on success; false with [lastError] set on failure.
     */
    fun load(paramPath: String, binPath: String, options: NcnnOptions = NcnnOptions()): Boolean

    /**
     * Runs one forward pass.
     *
     * @param input planar CHW floats, size == width * height * channels,
     *   already normalized by the caller (e.g. RGB / 255 for YOLO).
     * @param inputName input blob name from the `.param` file (`in0` for
     *   typical pnnx YOLO exports).
     * @param outputName output blob name from the `.param` file (`out0` for
     *   typical pnnx YOLO exports).
     * @return the output tensor, or null with [lastError] set on failure.
     */
    fun forward(
        input: FloatArray,
        width: Int,
        height: Int,
        channels: Int,
        inputName: String = "in0",
        outputName: String = "out0",
    ): NcnnTensor?

    /** Releases the native model. Safe to call repeatedly. */
    fun release()

    /** Human-readable description of the most recent failure, or "". */
    fun lastError(): String

    override fun close() = release()
}

/**
 * JNI bridge to `libautojs_ncnn.so` (see `src/main/cpp/ncnn_jni.cpp`).
 *
 * Method names and enum ordinals are a hard contract with the C++ side;
 * consumer-rules.pro keeps this class unobfuscated.
 */
internal object NcnnNative {
    /** Set when the .so could not be loaded; null when it loaded fine. */
    val loadError: String?

    init {
        loadError = try {
            System.loadLibrary("autojs_ncnn")
            null
        } catch (e: LinkageError) {
            "NCNN native library unavailable: ${e.message}"
        } catch (e: SecurityException) {
            "NCNN native library unavailable: ${e.message}"
        }
    }

    val isAvailable: Boolean get() = loadError == null

    @JvmStatic external fun nativeCreate(): Long

    @JvmStatic external fun nativeLoad(
        handle: Long,
        paramPath: String,
        binPath: String,
        numThreads: Int,
        backendOrdinal: Int,
        cpuBindingOrdinal: Int,
        useFp16Storage: Boolean,
        useFp16Arithmetic: Boolean,
    ): Int

    @JvmStatic external fun nativeForward(
        handle: Long,
        input: FloatArray,
        width: Int,
        height: Int,
        channels: Int,
        inputName: String,
        outputName: String,
    ): FloatArray?

    /** Shape of the most recent [nativeForward] output: [w, h, c]. */
    @JvmStatic external fun nativeLastOutputShape(handle: Long): IntArray?

    @JvmStatic external fun nativeLastError(handle: Long): String

    @JvmStatic external fun nativeDestroy(handle: Long)

    @JvmStatic external fun nativeIsVulkanAvailable(): Boolean

    /** NCNN version string, or a stub marker when NCNN is not linked. */
    @JvmStatic external fun nativeVersion(): String
}


/** Thrown when a native NCNN call timed out earlier and the native thread
 * may still be stuck inside NCNN/OpenMP; see [NcnnNativeExecutor]. */
internal class NcnnNativeStuckException(message: String) : Exception(message)

/**
 * Process-wide owner thread for every native NCNN call.
 *
 * Why this exists (real-device failure, HONOR RMO-AN00, 2026-12-21):
 * the first script run loaded a YOLO model and inferred fine
 * (init 274 ms, ~2.4 s/frame), but a second script run in the same
 * process spun at ~100% CPU inside `initYoloModel` and never returned.
 * Script runs execute on short-lived threads that die when the script
 * ends, while NCNN's statically linked OpenMP runtime keeps a worker
 * pool tied to the thread that first entered a parallel region
 * (weight conversion in load_model, inference kernels). Re-entering
 * that pool from a fresh script thread after the original master
 * thread exited can spin in the OpenMP barrier. The same hazard
 * applies to NCNN process-global state that is documented as not
 * thread-safe (ncnn::set_cpu_powersave, Vulkan device init).
 *
 * So: all native create/load/forward/destroy calls run on ONE
 * long-lived daemon thread that never dies between script runs, which
 * also serializes native calls across every engine instance (YOLO +
 * OCR det/rec + concurrent scripts). Inference was already serialized
 * per instance; cross-instance serialization is the price for a safe
 * global state story, and matches the single-model-at-a-time script
 * usage this runtime targets.
 *
 * Timeout / anti-reentry guard: a native call cannot be interrupted
 * safely. If one exceeds its timeout the executor is "poisoned":
 * the stuck call keeps its thread (cancel(false), never interrupt
 * native code) and every later native call fails fast with
 * [NcnnNativeStuckException] instead of queueing behind a spinning
 * thread and burning more CPU. Recovery is an app restart, which the
 * error message says explicitly.
 */
internal class NcnnNativeExecutor(
    private val threadName: String = "autojs-ncnn-native",
) {
    @Volatile
    private var nativeThread: Thread? = null

    @Volatile
    private var stuckReason: String? = null

    private val executor = Executors.newSingleThreadExecutor(ThreadFactory { runnable ->
        Thread(runnable, threadName).apply {
            isDaemon = true
            nativeThread = this
        }
    })

    /** Non-null once a native call has timed out; see class doc. */
    val stuck: String? get() = stuckReason

    /**
     * Runs [block] on the native owner thread and waits up to
     * [timeoutMs]. Re-entrant calls from the owner thread itself run
     * inline instead of deadlocking the single thread.
     *
     * @throws NcnnNativeStuckException if a previous call timed out,
     *   or this call exceeds [timeoutMs] (executor then stays poisoned).
     */
    fun <T> call(opName: String, timeoutMs: Long, block: () -> T): T {
        stuckReason?.let { throw NcnnNativeStuckException(it) }
        if (Thread.currentThread() === nativeThread) {
            return block()
        }
        // Timeout measures execution on the owner thread, not queue
        // wait behind another engine's legitimately long inference.
        val startedAtNanos = java.util.concurrent.atomic.AtomicLong(0L)
        val future: Future<T> = executor.submit(Callable {
            startedAtNanos.set(System.nanoTime())
            // Script threads may run at background priority while the
            // target app is foreground; the owner thread must not
            // inherit a lowered priority that starves OpenMP workers.
            // runCatching: android.os.Process is a stub in JVM tests.
            runCatching {
                android.os.Process.setThreadPriority(
                    android.os.Process.THREAD_PRIORITY_DEFAULT,
                )
            }
            block()
        })
        var interrupted = false
        try {
            while (true) {
                // Another call timed out while this one was still
                // queued: fail fast instead of waiting forever behind
                // the stuck native call.
                val stuck = stuckReason
                if (stuck != null && startedAtNanos.get() == 0L) {
                    future.cancel(false)
                    throw NcnnNativeStuckException(stuck)
                }
                val startedAt = startedAtNanos.get()
                if (startedAt != 0L &&
                    System.nanoTime() - startedAt >
                    TimeUnit.MILLISECONDS.toNanos(timeoutMs)
                ) {
                    // Never interrupt native code: it may hold
                    // NCNN/OpenMP locks and interrupting cannot unwind
                    // a JNI frame anyway.
                    future.cancel(false)
                    val reason = "NCNN native $opName timed out after " +
                        "${timeoutMs}ms and may still be running; " +
                        "refusing further NCNN calls in this process to " +
                        "avoid stacking spinning threads. " +
                        "Restart the app, then retry."
                    stuckReason = reason
                    throw NcnnNativeStuckException(reason)
                }
                try {
                    return future.get(250, TimeUnit.MILLISECONDS)
                } catch (e: TimeoutException) {
                    // Poll again: execution deadline / poison checks
                    // above decide when to give up.
                } catch (e: InterruptedException) {
                    // Script-stop interrupts the script thread; the
                    // native call still owns the model, so keep waiting
                    // for it and restore the interrupt flag afterwards.
                    interrupted = true
                }
            }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt()
            }
        }
    }
}

/** The one process-wide native owner; see [NcnnNativeExecutor]. */
internal val ncnnNativeExecutor = NcnnNativeExecutor()

/**
 * Default [NcnnRuntime] backed by the native NCNN library.
 *
 * All public methods are synchronized: one model instance serves one
 * inference at a time, which also keeps the forward + output-shape pair of
 * native calls atomic.
 */
class NativeNcnnRuntime : NcnnRuntime {

    private var handle: Long = 0L
    private var loaded: Boolean = false
    private var error: String = ""
    private var cachedVulkanAvailable: Boolean? = null

    override val isLoaded: Boolean
        @Synchronized get() = loaded

    /** True when libautojs_ncnn.so loaded (it may still be a stub build). */
    val isNativeAvailable: Boolean get() = NcnnNative.isAvailable

    /** NCNN version, or an explanation when the native library is absent. */
    fun nativeVersion(): String =
        if (NcnnNative.isAvailable) {
            runCatching {
                ncnnNativeExecutor.call("version probe", PROBE_TIMEOUT_MS) {
                    NcnnNative.nativeVersion()
                }
            }.getOrElse { "unknown (${it.message})" }
        } else {
            NcnnNative.loadError ?: "NCNN native library unavailable"
        }

    /** True when a Vulkan GPU device is usable by NCNN. */
    fun isVulkanAvailable(): Boolean {
        if (!NcnnNative.isAvailable) return false
        cachedVulkanAvailable?.let { return it }
        val available = runCatching {
            ncnnNativeExecutor.call("vulkan probe", PROBE_TIMEOUT_MS) {
                NcnnNative.nativeIsVulkanAvailable()
            }
        }.getOrDefault(false)
        cachedVulkanAvailable = available
        return available
    }

    @Synchronized
    override fun load(paramPath: String, binPath: String, options: NcnnOptions): Boolean {
        releaseLocked()

        if (!NcnnNative.isAvailable) {
            error = NcnnNative.loadError ?: "NCNN native library unavailable"
            return false
        }
        if (options.numThreads !in 1..16) {
            error = "numThreads must be in 1..16, was ${options.numThreads}"
            return false
        }
        for ((label, path) in listOf("param" to paramPath, "bin" to binPath)) {
            val file = File(path)
            if (!file.isFile) {
                error = "NCNN $label file not found: $path"
                return false
            }
            if (file.length() <= 0L) {
                error = "NCNN $label file is empty: $path"
                return false
            }
        }

        return try {
            // Create + load + (on failure) error-fetch + destroy all run
            // as one task on the process-wide native owner thread; see
            // NcnnNativeExecutor for the second-init hang this fixes.
            val outcome = ncnnNativeExecutor.call("load", LOAD_TIMEOUT_MS) {
                val newHandle = NcnnNative.nativeCreate()
                if (newHandle == 0L) {
                    LoadOutcome(0L, "Failed to allocate NCNN native context")
                } else {
                    val code = NcnnNative.nativeLoad(
                        newHandle,
                        paramPath,
                        binPath,
                        options.numThreads,
                        options.backend.ordinal,
                        options.cpuBinding.ordinal,
                        options.useFp16Storage,
                        options.useFp16Arithmetic,
                    )
                    if (code != 0) {
                        val message = NcnnNative.nativeLastError(newHandle)
                            .ifBlank { "NCNN load failed with code $code" }
                        NcnnNative.nativeDestroy(newHandle)
                        LoadOutcome(0L, message)
                    } else {
                        LoadOutcome(newHandle, "")
                    }
                }
            }
            if (outcome.handle == 0L) {
                error = outcome.error
                false
            } else {
                handle = outcome.handle
                loaded = true
                error = ""
                true
            }
        } catch (e: NcnnNativeStuckException) {
            // The native load may still own a half-built context on the
            // stuck thread; do not touch any handle from here.
            handle = 0L
            loaded = false
            error = e.message ?: "NCNN native load timed out"
            false
        } catch (e: LinkageError) {
            error = "NCNN native library unavailable: ${e.message}"
            releaseLocked()
            false
        }
    }

    @Synchronized
    override fun forward(
        input: FloatArray,
        width: Int,
        height: Int,
        channels: Int,
        inputName: String,
        outputName: String,
    ): NcnnTensor? {
        if (!loaded || handle == 0L) {
            error = "NCNN model is not loaded; call load() first"
            return null
        }
        if (width <= 0 || height <= 0 || channels <= 0) {
            error = "Invalid input shape: ${width}x${height}x$channels"
            return null
        }
        val expected = width.toLong() * height * channels
        if (input.size.toLong() != expected) {
            error = "Input size ${input.size} does not match " +
                "${width}x${height}x$channels = $expected"
            return null
        }
        if (inputName.isBlank() || outputName.isBlank()) {
            error = "Input/output blob names must not be blank"
            return null
        }

        val currentHandle = handle
        return try {
            // Forward + output-shape + error-fetch are one task on the
            // native owner thread, so the shape always belongs to this
            // output and OpenMP is only ever entered from that thread.
            val outcome = ncnnNativeExecutor.call("forward", FORWARD_TIMEOUT_MS) {
                val data = NcnnNative.nativeForward(
                    currentHandle, input, width, height, channels,
                    inputName, outputName,
                )
                if (data == null) {
                    ForwardOutcome(
                        null,
                        NcnnNative.nativeLastError(currentHandle)
                            .ifBlank { "NCNN forward failed" },
                    )
                } else {
                    val shape = NcnnNative.nativeLastOutputShape(currentHandle)
                    if (shape == null || shape.size < 3) {
                        ForwardOutcome(
                            null,
                            "NCNN forward returned data without a shape",
                        )
                    } else {
                        ForwardOutcome(NcnnTensor(data, shape), "")
                    }
                }
            }
            error = outcome.error
            outcome.tensor
        } catch (e: NcnnNativeStuckException) {
            error = e.message ?: "NCNN native forward timed out"
            null
        } catch (e: LinkageError) {
            error = "NCNN native library unavailable: ${e.message}"
            null
        }
    }

    @Synchronized
    override fun release() {
        releaseLocked()
    }

    @Synchronized
    override fun lastError(): String = error

    private fun releaseLocked() {
        if (handle != 0L) {
            val currentHandle = handle
            handle = 0L
            if (NcnnNative.isAvailable && ncnnNativeExecutor.stuck == null) {
                // Destroy on the owner thread too: freeing the Net joins
                // the same OpenMP/Vulkan global state load created. When
                // the executor is poisoned the context is deliberately
                // leaked instead of queueing behind a stuck native call.
                runCatching {
                    ncnnNativeExecutor.call("destroy", DESTROY_TIMEOUT_MS) {
                        NcnnNative.nativeDestroy(currentHandle)
                    }
                }
            }
        }
        loaded = false
    }

    private class LoadOutcome(val handle: Long, val error: String)

    private class ForwardOutcome(val tensor: NcnnTensor?, val error: String)

    companion object {
        // Generous ceilings, not targets: a 42 MiB FP32 YOLOv8s bin
        // loaded in 274 ms on the bring-up device; these only trip on
        // a genuine native hang, after which the executor poisons
        // itself (see NcnnNativeExecutor).
        private const val LOAD_TIMEOUT_MS = 90_000L
        private const val FORWARD_TIMEOUT_MS = 120_000L
        private const val DESTROY_TIMEOUT_MS = 30_000L
        private const val PROBE_TIMEOUT_MS = 10_000L
    }
}
