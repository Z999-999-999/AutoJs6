package org.autojs.feature.ncnn

import java.io.Closeable
import java.io.File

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

    override val isLoaded: Boolean
        @Synchronized get() = loaded

    /** True when libautojs_ncnn.so loaded (it may still be a stub build). */
    val isNativeAvailable: Boolean get() = NcnnNative.isAvailable

    /** NCNN version, or an explanation when the native library is absent. */
    fun nativeVersion(): String =
        if (NcnnNative.isAvailable) {
            runCatching { NcnnNative.nativeVersion() }
                .getOrElse { "unknown (${it.message})" }
        } else {
            NcnnNative.loadError ?: "NCNN native library unavailable"
        }

    /** True when a Vulkan GPU device is usable by NCNN. */
    fun isVulkanAvailable(): Boolean =
        NcnnNative.isAvailable &&
            runCatching { NcnnNative.nativeIsVulkanAvailable() }.getOrDefault(false)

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
            val newHandle = NcnnNative.nativeCreate()
            if (newHandle == 0L) {
                error = "Failed to allocate NCNN native context"
                return false
            }
            handle = newHandle
            val code = NcnnNative.nativeLoad(
                handle,
                paramPath,
                binPath,
                options.numThreads,
                options.backend.ordinal,
                options.cpuBinding.ordinal,
                options.useFp16Storage,
                options.useFp16Arithmetic,
            )
            if (code != 0) {
                error = NcnnNative.nativeLastError(handle)
                    .ifBlank { "NCNN load failed with code $code" }
                releaseLocked()
                false
            } else {
                loaded = true
                error = ""
                true
            }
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

        return try {
            val data = NcnnNative.nativeForward(
                handle, input, width, height, channels, inputName, outputName,
            )
            if (data == null) {
                error = NcnnNative.nativeLastError(handle)
                    .ifBlank { "NCNN forward failed" }
                null
            } else {
                // Read under the same lock as nativeForward so the shape
                // always belongs to this output.
                val shape = NcnnNative.nativeLastOutputShape(handle)
                if (shape == null || shape.size < 3) {
                    error = "NCNN forward returned data without a shape"
                    null
                } else {
                    error = ""
                    NcnnTensor(data, shape)
                }
            }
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
            if (NcnnNative.isAvailable) {
                runCatching { NcnnNative.nativeDestroy(handle) }
            }
            handle = 0L
        }
        loaded = false
    }
}
