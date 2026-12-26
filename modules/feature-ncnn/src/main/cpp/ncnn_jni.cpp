// JNI bridge between org.autojs.feature.ncnn.NcnnNative (Kotlin) and NCNN.
//
// Contract with the Kotlin side (NcnnRuntime.kt):
//   - Tensor data is planar CHW float32; shapes are reported as (w, h, c),
//     mirroring ncnn::Mat dimensions. A 2-D output reports c == 1.
//   - Backend ordinals:   0 = CPU, 1 = Vulkan, 2 = Auto.
//   - CpuBinding ordinals: 0 = ALL, 1 = BIG, 2 = LITTLE.
//   - nativeLoad returns 0 on success and a negative code on failure;
//     nativeLastError(handle) always explains the most recent failure.
//   - One handle serves one inference at a time. The Kotlin layer
//     serializes calls; the mutex here is a second line of defence, and it
//     also keeps nativeForward + nativeLastOutputShape consistent.
//
// When AUTOJS_HAS_NCNN is 0 (no NCNN supplied at build time, see
// CMakeLists.txt and ../README.md) this file still builds: every entry
// point exists, but load/forward fail with kErrNcnnNotLinked so the app
// degrades gracefully instead of crashing with UnsatisfiedLinkError.

#include <jni.h>
#include <android/log.h>

#include <chrono>
#include <cstring>
#include <memory>
#include <mutex>
#include <new>
#include <string>

#if AUTOJS_HAS_NCNN
#include <ncnn/platform.h>  // NCNN_VULKAN, NCNN_VERSION_STRING
#include <ncnn/cpu.h>       // ncnn::set_cpu_powersave
#include <ncnn/mat.h>       // ncnn::Mat
#include <ncnn/net.h>       // ncnn::Net, ncnn::Extractor, ncnn::Option
#include <ncnn/allocator.h>  // ncnn::PoolAllocator
#if NCNN_VULKAN
#include <ncnn/gpu.h>       // ncnn::get_gpu_count
#endif
#endif  // AUTOJS_HAS_NCNN

#define LOG_TAG "AutoJsNcnn"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// nativeLoad / internal result codes. Only 0 vs non-0 crosses into Kotlin
// logic; the codes exist for log readability.
constexpr jint kOk = 0;
constexpr jint kErrInvalidArgument = -1;
[[maybe_unused]] constexpr jint kErrNotLoaded = -2;
constexpr jint kErrLoadParam = -3;
constexpr jint kErrLoadModel = -4;
constexpr jint kErrVulkanUnavailable = -5;
[[maybe_unused]] constexpr jint kErrForward = -6;
constexpr jint kErrNcnnNotLinked = -100;

// Must match NcnnBackend / CpuBinding ordinals in NcnnRuntime.kt.
enum Backend : jint {
    kBackendCpu = 0,
    kBackendVulkan = 1,
    kBackendAuto = 2,
};
enum CpuBinding : jint {
    kCpuAll = 0,
    kCpuBig = 1,
    kCpuLittle = 2,
};

struct NcnnContext {
    std::mutex mutex;
    std::string last_error;
    bool loaded = false;
    int num_threads = 4;
    // Shape of the most recent successful forward output.
    int out_w = 0;
    int out_h = 0;
    int out_c = 0;
#if AUTOJS_HAS_NCNN
    // Pool allocators reused across forwards: intermediate blobs and
    // workspace come from the pool instead of malloc/free per layer
    // per frame. Declared BEFORE the Net so member destruction runs
    // Net first, pools last: Net teardown touches the allocator
    // pointers in its Option, and destroying a PoolAllocator first
    // aborts on its destroyed mutex (seen on Honor, 2026-12-27).
    ncnn::PoolAllocator blob_pool;
    ncnn::PoolAllocator workspace_pool;
    ncnn::Net net;
#endif
};

NcnnContext* FromHandle(jlong handle) {
    return reinterpret_cast<NcnnContext*>(handle);
}

// Serializes load/destroy across contexts: ncnn::set_cpu_powersave and
// Vulkan device creation are process-global and documented as not
// thread-safe. The Kotlin layer already routes every native call
// through one owner thread (NcnnNativeExecutor); this is the second
// line of defence for direct JNI misuse.
std::mutex& GlobalLoadMutex() {
    static std::mutex mutex;
    return mutex;
}

[[maybe_unused]] long long ElapsedMs(std::chrono::steady_clock::time_point start) {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
               std::chrono::steady_clock::now() - start)
        .count();
}

std::string JStringToStd(JNIEnv* env, jstring value) {
    if (value == nullptr) {
        return std::string();
    }
    // Modified UTF-8 from GetStringUTFChars matches Android filesystem
    // paths for the ASCII paths scripts use (e.g. /sdcard/model.ncnn.bin).
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        return std::string();
    }
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

jstring StdToJString(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}

#if !AUTOJS_HAS_NCNN
// Stub-only: keep this string out of a real NCNN link so artifact checks
// (strings / size) can tell a stub .so from a linked one unambiguously.
const char* kNotLinkedMessage =
    "NCNN not linked in this build: rebuild with "
    "-Pautojs.ncnn.root=/path/to/ncnn-<version>-android-vulkan "
    "(see modules/feature-ncnn/README.md)";
#endif

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_org_autojs_feature_ncnn_NcnnNative_nativeCreate(JNIEnv* /*env*/,
                                                     jclass /*clazz*/) {
    auto* ctx = new (std::nothrow) NcnnContext();
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT jint JNICALL
Java_org_autojs_feature_ncnn_NcnnNative_nativeLoad(
    JNIEnv* env, jclass /*clazz*/, jlong handle, jstring param_path,
    jstring bin_path, jint num_threads, jint backend, jint cpu_binding,
    jboolean use_fp16_storage, jboolean use_fp16_arithmetic) {
    NcnnContext* ctx = FromHandle(handle);
    if (ctx == nullptr) {
        return kErrInvalidArgument;
    }
    // Lock order is always global -> context (nativeDestroy matches).
    std::lock_guard<std::mutex> global_lock(GlobalLoadMutex());
    std::lock_guard<std::mutex> lock(ctx->mutex);
    [[maybe_unused]] const auto load_start = std::chrono::steady_clock::now();
    ctx->loaded = false;
    ctx->out_w = ctx->out_h = ctx->out_c = 0;

    const std::string param = JStringToStd(env, param_path);
    const std::string bin = JStringToStd(env, bin_path);
    if (param.empty() || bin.empty()) {
        ctx->last_error = "NCNN param/bin path must not be empty";
        return kErrInvalidArgument;
    }
    if (num_threads < 1 || num_threads > 16) {
        ctx->last_error = "numThreads must be in 1..16";
        return kErrInvalidArgument;
    }
    ctx->num_threads = num_threads;

#if !AUTOJS_HAS_NCNN
    (void)backend;
    (void)cpu_binding;
    (void)use_fp16_storage;
    (void)use_fp16_arithmetic;
    ctx->last_error = kNotLinkedMessage;
    LOGE("nativeLoad: %s", ctx->last_error.c_str());
    return kErrNcnnNotLinked;
#else
    // CPU core binding. ncnn::set_cpu_powersave modes: 0 = all cores,
    // 1 = little cores only, 2 = big cores only. This is process-wide in
    // NCNN, so the most recently loaded model wins; verify the mapping on
    // a real big.LITTLE device during bring-up.
    int powersave = 0;
    if (cpu_binding == kCpuLittle) {
        powersave = 1;
    } else if (cpu_binding == kCpuBig) {
        powersave = 2;
    }
    // Switching powersave re-pins threads and is documented as
    // expensive and not thread-safe (ncnn/cpu.h). The common ALL
    // binding is already the process default, so only touch affinity
    // when the requested mode actually differs; re-applying it on
    // every load (the old behaviour) churned affinity on each script
    // run for no benefit.
    if (ncnn::get_cpu_powersave() != powersave) {
        // bindCpu is process-global in NCNN, not per-model: changing it
        // here also rebinds any OCR/YOLO model loaded earlier, and the
        // most recently loaded model wins. Warn instead of silently
        // pretending each model keeps its own binding.
        LOGW("nativeLoad: bindCpu is process-global in NCNN "
             "(set_cpu_powersave %d -> %d); last loaded model wins "
             "for OCR and YOLO alike",
             ncnn::get_cpu_powersave(), powersave);
        ncnn::set_cpu_powersave(powersave);
    }

    // Backend selection: Vulkan only when explicitly requested or in Auto
    // mode with a usable GPU. Explicit Vulkan without a GPU is an error so
    // scripts do not silently fall back to slow CPU inference.
    bool want_vulkan = false;
    if (backend == kBackendVulkan || backend == kBackendAuto) {
#if NCNN_VULKAN
        if (ncnn::get_gpu_count() > 0) {
            want_vulkan = true;
        } else if (backend == kBackendVulkan) {
            ctx->last_error =
                "Vulkan requested but no GPU device is available";
            return kErrVulkanUnavailable;
        }
#else
        if (backend == kBackendVulkan) {
            ctx->last_error =
                "Vulkan requested but this NCNN build has no Vulkan support";
            return kErrVulkanUnavailable;
        }
#endif
    }

    ctx->net.clear();
    ctx->blob_pool.clear();
    ctx->workspace_pool.clear();
    ncnn::Option& opt = ctx->net.opt;
    opt.blob_allocator = &ctx->blob_pool;
    opt.workspace_allocator = &ctx->workspace_pool;
    // Light mode frees intermediate blobs as soon as they are consumed
    // instead of keeping every layer output alive until extract().
    opt.lightmode = true;
    opt.num_threads = num_threads;
    opt.use_fp16_packed = use_fp16_storage == JNI_TRUE;
    opt.use_fp16_storage = use_fp16_storage == JNI_TRUE;
    opt.use_fp16_arithmetic = use_fp16_arithmetic == JNI_TRUE;
#if NCNN_VULKAN
    opt.use_vulkan_compute = want_vulkan;
    if (want_vulkan) {
        ctx->net.set_vulkan_device(0);
    }
#endif

    // Stage logs: if a load ever hangs again on a real device, logcat
    // shows exactly which stage (param parse vs model weight load /
    // fp16 conversion) it stopped in, instead of a silent spin.
    LOGI("nativeLoad: load_param %s (threads=%d, bind=%d, vulkan=%d, "
         "fp16_storage=%d, fp16_arithmetic=%d, lightmode=1, pool=1)",
         param.c_str(), num_threads, cpu_binding, want_vulkan ? 1 : 0,
         use_fp16_storage == JNI_TRUE ? 1 : 0,
         use_fp16_arithmetic == JNI_TRUE ? 1 : 0);
    if (ctx->net.load_param(param.c_str()) != 0) {
        ctx->last_error = "Failed to load NCNN param file: " + param;
        ctx->net.clear();
        LOGE("nativeLoad: %s", ctx->last_error.c_str());
        return kErrLoadParam;
    }
    LOGI("nativeLoad: load_model %s (+%lldms)", bin.c_str(),
         ElapsedMs(load_start));
    if (ctx->net.load_model(bin.c_str()) != 0) {
        ctx->last_error = "Failed to load NCNN bin file: " + bin;
        ctx->net.clear();
        LOGE("nativeLoad: %s", ctx->last_error.c_str());
        return kErrLoadModel;
    }

    ctx->loaded = true;
    ctx->last_error.clear();
    LOGI("nativeLoad: loaded %s (threads=%d, vulkan=%d, +%lldms)",
         param.c_str(), num_threads, want_vulkan ? 1 : 0,
         ElapsedMs(load_start));
    return kOk;
#endif  // AUTOJS_HAS_NCNN
}

JNIEXPORT jfloatArray JNICALL
Java_org_autojs_feature_ncnn_NcnnNative_nativeForward(
    JNIEnv* env, jclass /*clazz*/, jlong handle, jfloatArray input,
    jint width, jint height, jint channels, jstring input_name,
    jstring output_name) {
    NcnnContext* ctx = FromHandle(handle);
    if (ctx == nullptr || input == nullptr) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);

    if (!ctx->loaded) {
        ctx->last_error = "NCNN model is not loaded; call load() first";
        return nullptr;
    }
    if (width <= 0 || height <= 0 || channels <= 0) {
        ctx->last_error = "Invalid input shape";
        return nullptr;
    }
    const jsize expected = static_cast<jsize>(width) * height * channels;
    if (env->GetArrayLength(input) != expected) {
        ctx->last_error = "Input array size does not match width*height*channels";
        return nullptr;
    }
    const std::string in_name = JStringToStd(env, input_name);
    const std::string out_name = JStringToStd(env, output_name);
    if (in_name.empty() || out_name.empty()) {
        ctx->last_error = "Input/output blob names must not be empty";
        return nullptr;
    }

#if !AUTOJS_HAS_NCNN
    // Unreachable in practice (load never succeeds in a stub build), kept
    // so the stub is self-consistent.
    ctx->last_error = kNotLinkedMessage;
    return nullptr;
#else
    // Planar CHW input -> ncnn::Mat(w, h, c). Channel planes in a Mat are
    // cstep floats apart, which may include alignment padding.
    ncnn::Mat in(width, height, channels);
    if (in.empty()) {
        ctx->last_error = "Failed to allocate NCNN input tensor";
        return nullptr;
    }
    jfloat* input_data = env->GetFloatArrayElements(input, nullptr);
    if (input_data == nullptr) {
        ctx->last_error = "Failed to access input array";
        return nullptr;
    }
    const size_t plane = static_cast<size_t>(width) * height;
    for (int c = 0; c < channels; ++c) {
        float* dst = static_cast<float*>(in.data) + c * in.cstep;
        std::memcpy(dst, input_data + c * plane, plane * sizeof(float));
    }
    env->ReleaseFloatArrayElements(input, input_data, JNI_ABORT);

    // NCNN 20261020 Extractor has no set_num_threads(); the thread count
    // comes from net.opt.num_threads, set in nativeLoad.
    ncnn::Extractor extractor = ctx->net.create_extractor();
    if (extractor.input(in_name.c_str(), in) != 0) {
        ctx->last_error = "NCNN input blob not found: " + in_name +
                          " (check the .param file)";
        return nullptr;
    }
    ncnn::Mat out;
    if (extractor.extract(out_name.c_str(), out) != 0 || out.empty()) {
        ctx->last_error = "NCNN output blob not found or empty: " + out_name +
                          " (check the .param file)";
        return nullptr;
    }

    ctx->out_w = out.w;
    ctx->out_h = out.h;
    ctx->out_c = out.c;

    const size_t out_plane = static_cast<size_t>(out.w) * out.h;
    const jsize out_size = static_cast<jsize>(out_plane * out.c);
    jfloatArray result = env->NewFloatArray(out_size);
    if (result == nullptr) {
        ctx->last_error = "Failed to allocate output array";
        return nullptr;
    }
    for (int c = 0; c < out.c; ++c) {
        const float* src = static_cast<const float*>(out.data) + c * out.cstep;
        env->SetFloatArrayRegion(result, static_cast<jsize>(c * out_plane),
                                 static_cast<jsize>(out_plane), src);
    }
    ctx->last_error.clear();
    return result;
#endif  // AUTOJS_HAS_NCNN
}

JNIEXPORT jintArray JNICALL
Java_org_autojs_feature_ncnn_NcnnNative_nativeLastOutputShape(
    JNIEnv* env, jclass /*clazz*/, jlong handle) {
    NcnnContext* ctx = FromHandle(handle);
    if (ctx == nullptr) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    if (ctx->out_w <= 0 || ctx->out_h <= 0 || ctx->out_c <= 0) {
        return nullptr;
    }
    jintArray shape = env->NewIntArray(3);
    if (shape == nullptr) {
        return nullptr;
    }
    const jint values[3] = {ctx->out_w, ctx->out_h, ctx->out_c};
    env->SetIntArrayRegion(shape, 0, 3, values);
    return shape;
}

JNIEXPORT jstring JNICALL
Java_org_autojs_feature_ncnn_NcnnNative_nativeLastError(JNIEnv* env,
                                                        jclass /*clazz*/,
                                                        jlong handle) {
    NcnnContext* ctx = FromHandle(handle);
    if (ctx == nullptr) {
        return StdToJString(env, "Invalid NCNN native handle");
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    return StdToJString(env, ctx->last_error);
}

JNIEXPORT void JNICALL
Java_org_autojs_feature_ncnn_NcnnNative_nativeDestroy(JNIEnv* /*env*/,
                                                      jclass /*clazz*/,
                                                      jlong handle) {
    NcnnContext* ctx = FromHandle(handle);
    if (ctx == nullptr) {
        return;
    }
    // The Kotlin layer guarantees no concurrent calls during destroy
    // (synchronized release on the native owner thread); deleting the
    // context also destroys the Net and frees model weights / Vulkan
    // pipelines. Take the global load mutex so a destroy can never
    // race another context's load-side global state changes.
    std::lock_guard<std::mutex> global_lock(GlobalLoadMutex());
    LOGI("nativeDestroy: destroying context");
#if AUTOJS_HAS_NCNN
    // Explicit teardown order: Net (weights/pipelines, allocator
    // users) first, then the pools they allocated from.
    ctx->net.clear();
    ctx->blob_pool.clear();
    ctx->workspace_pool.clear();
#endif
    delete ctx;
    LOGI("nativeDestroy: done");
}

JNIEXPORT jboolean JNICALL
Java_org_autojs_feature_ncnn_NcnnNative_nativeIsVulkanAvailable(
    JNIEnv* /*env*/, jclass /*clazz*/) {
#if AUTOJS_HAS_NCNN && NCNN_VULKAN
    return ncnn::get_gpu_count() > 0 ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jstring JNICALL
Java_org_autojs_feature_ncnn_NcnnNative_nativeVersion(JNIEnv* env,
                                                      jclass /*clazz*/) {
#if AUTOJS_HAS_NCNN
#ifdef NCNN_VERSION_STRING
    return StdToJString(env, NCNN_VERSION_STRING);
#else
    return StdToJString(env, "ncnn (version macro unavailable)");
#endif
#else
    return StdToJString(env, "stub (NCNN not linked in this build)");
#endif
}

}  // extern "C"
