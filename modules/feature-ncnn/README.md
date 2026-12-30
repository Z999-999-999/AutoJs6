# feature-ncnn — shared NCNN runtime

Shared NCNN inference runtime for the optional feature packs (YOLO, OCR).
It is packaged into the single APK only when a feature that needs it is
selected at development/packaging time; scripts always see the same API
surface and get a clear `FEATURE_NOT_INCLUDED` / "NCNN native library
unavailable" error instead of a missing-symbol crash.

- ABI: all four the app splits ship (`arm64-v8a`, `armeabi-v7a`, `x86`,
  `x86_64`), so OCR/YOLO work in every split and the universal APK.
- Kotlin API: `org.autojs.feature.ncnn.NcnnRuntime`
  (`load(param, bin, options)` / `forward(...)` / `release()` /
  `lastError()`), implemented by `NativeNcnnRuntime` over JNI.
- Native bridge: `src/main/cpp/ncnn_jni.cpp` → `libautojs_ncnn.so`.
- Tensor layout: planar CHW `FloatArray`; shapes reported as `(w, h, c)`
  mirroring `ncnn::Mat`. Input/output blob names default to `in0`/`out0`
  (typical pnnx export) and can be overridden per call.

## NCNN is not vendored in this repository

No NCNN headers or binaries are committed to git. They are supplied at
build time from the official NCNN Android release, so the version, source
and checksum stay auditable and the repository stays small.

### Pinned version

| Item | Value |
| --- | --- |
| Source | https://github.com/Tencent/ncnn/releases |
| Package | `ncnn-20261020-android-vulkan.zip` |
| Version | `20261020` (latest stable release as of 2026-12-20; built with android-ndk-r30, includes arm64-v8a/armeabi-v7a/x86/x86_64/riscv64) |
| SHA256 of zip | `6e0c5f9b397faf32b923de2ef6210af9bf375851869dceff06a8005331981086` (recorded 2026-12-20 at first download; upstream does not publish one — see `NCNN.lock`) |
| License | BSD-3-Clause (keep the upstream `LICENSE.txt` with the unpacked release) |

Use the **android-vulkan** package (not `android-shared`): it contains the
static library plus Vulkan support, so CPU and Vulkan backends both work
from one artifact. Prefer the newest stable release unless a model export
requires a specific version; record the choice in the table above in the
same commit that first builds against it.

### Build-time setup (补齐步骤)

Normally nothing to do: `build.gradle.kts` auto-fetches the pinned zip
into `<gradle user home>/autojs-ncnn/20261020/` the first time the native
build runs, verifies the SHA256 above, and unpacks the four shipped-ABI subtrees.
Disable with `-Pautojs.ncnn.fetch=false` (offline/stub builds), or fetch
manually with `scripts/fetch-ncnn.sh` (same pin, same checksum).

Manual setup:

1. Download `ncnn-<VERSION>-android-vulkan.zip` from the official release
   page above. Do not use third-party mirrors.
2. Verify the checksum before unpacking, and record it in the table above:

   ```sh
   sha256sum ncnn-<VERSION>-android-vulkan.zip
   # compare against the value published / recorded for the pinned version
   ```

3. Unpack it **outside** the repository (or into a git-ignored directory).
   Expected layout, either form works:

   ```text
   ncnn-<VERSION>-android-vulkan/        # release root
     arm64-v8a/
       include/ncnn/net.h
       lib/libncnn.a
       lib/cmake/ncnn/ncnnConfig.cmake
   ```

   Pointing `NCNN_ROOT` at the `arm64-v8a/` directory directly also works.

4. Tell the build where it is (any one of):

   ```sh
   # per-invocation
   ./gradlew :app:assembleRelease \
       -Pautojs.ncnn.root=/path/to/ncnn-<VERSION>-android-vulkan \
       -Pautojs.ncnn.required=true

   # or persistently in ~/.gradle/gradle.properties
   #   autojs.ncnn.root=/path/to/ncnn-<VERSION>-android-vulkan
   # or via environment
   export NCNN_ROOT=/path/to/ncnn-<VERSION>-android-vulkan
   ```

5. Make sure `settings.gradle.kts` includes the module (add
   `"feature-ncnn"` to the `modules` list next to `feature-yolo`), and that
   the app/packaging feature selection only depends on `:modules:feature-ncnn`
   (transitively via `feature-yolo` / OCR) when YOLO or OCR is selected, so
   unselected features do not add the `.so` to the APK.

### Stub builds and `autojs.ncnn.required`

If no NCNN root is found, CMake still builds `libautojs_ncnn.so` as a
**stub**: all JNI entry points exist, but `load()`/`forward()` fail with
"NCNN not linked in this build". This keeps builds without YOLO/OCR
selected (and CI without the NCNN download) working, and the Kotlin layer
turns every failure into `false`/`null` + `lastError()` — never an
`UnsatisfiedLinkError` reaching scripts.

Release packaging with YOLO or OCR selected **must** pass
`-Pautojs.ncnn.required=true` so a missing NCNN download fails the build
instead of silently shipping the stub.

CMake resolution order (`src/main/cpp/CMakeLists.txt`):

1. `find_package(ncnn)` under `NCNN_ROOT` (preferred; the official CMake
   package resolves glslang/SPIRV/Vulkan/OpenMP transitive deps).
2. Manual fallback: `include/ncnn/net.h` + `lib/libncnn.a` under
   `NCNN_ROOT` or `NCNN_ROOT/<abi>`, linking the system Vulkan loader.
   A Vulkan static build also needs its glslang/SPIRV companions, which
   the fallback does not resolve — prefer option 1.

## Runtime notes

- Backend: `CPU` / `VULKAN` / `AUTO` (Vulkan when a GPU device exists,
  else CPU). Explicit `VULKAN` without a GPU fails the load with a clear
  error instead of silently falling back.
- CPU binding `ALL` / `BIG` / `LITTLE` maps to NCNN powersave modes
  0 / 2 / 1. NCNN applies this process-wide; the most recently loaded
  model wins. Verify on a real big.LITTLE device during bring-up.
- FP16 storage defaults on, FP16 arithmetic defaults off (NCNN defaults).
  Model weights themselves are user-supplied (e.g. YOLOv8s
  `model.ncnn.param` + `model.ncnn.bin`); their precision is whatever the
  export produced.
- Model files are read from script-supplied paths; this module requests
  no Android permissions.
- One runtime instance serves one inference at a time (calls are
  serialized). Create one instance per model (YOLO and OCR each own one).

## Still to verify on a real device

- Vulkan/model behaviour below; the pinned NCNN linking via
  `find_package(ncnn)` for `arm64-v8a` is exercised by Android CI
  (auto-fetch) once this wiring lands.
- Blob names (`in0`/`out0`) and output shape of the actual YOLOv8s export.
- Vulkan path on target GPUs; CPU binding effect; thread-count sweet spot.
- 16 KB page-size alignment of the final `.so` in the packaged APK.
