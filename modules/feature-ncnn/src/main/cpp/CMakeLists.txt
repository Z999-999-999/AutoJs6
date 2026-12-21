# libautojs_ncnn.so -- JNI bridge between org.autojs.feature.ncnn and NCNN.
#
# NCNN itself is NOT vendored in this repository (no binaries in git). It is
# supplied at build time from an official NCNN Android release; see
# ../../README.md for download / checksum / layout instructions.
#
# Inputs (passed from build.gradle.kts, or set manually):
#   NCNN_ROOT             Path to the unpacked NCNN Android release, either
#                         the release root (containing <abi>/include and
#                         <abi>/lib) or a single-ABI install prefix
#                         (containing include/ and lib/). May also come
#                         from the NCNN_ROOT environment variable.
#   AUTOJS_NCNN_REQUIRED  ON  -> fail configuration when NCNN is missing.
#                         OFF -> build a stub .so that reports
#                                "NCNN not linked in this build" at runtime
#                                (default; release packaging with YOLO/OCR
#                                selected must use ON).
#   AUTOJS_NCNN_VULKAN    Only affects the manual-link fallback below:
#                         link the system Vulkan loader. The preferred
#                         find_package(ncnn) path resolves this itself.
#
# Expected NCNN provenance (README.md has the full table):
#   Source : https://github.com/Tencent/ncnn/releases
#   Package: ncnn-20261020-android-vulkan.zip   (arm64-v8a, static lib)
#   SHA256 : 6e0c5f9b397faf32b923de2ef6210af9bf375851869dceff06a8005331981086
#            (recorded 2026-12-20 at first download; upstream publishes none)

cmake_minimum_required(VERSION 3.18.1)
project(autojs_ncnn LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

option(AUTOJS_NCNN_REQUIRED "Fail the build when NCNN is not found" OFF)
option(AUTOJS_NCNN_VULKAN "Link Vulkan loader in manual-link fallback" ON)

set(NCNN_ROOT "" CACHE PATH "Path to unpacked NCNN Android release")
if(NOT NCNN_ROOT AND DEFINED ENV{NCNN_ROOT})
    set(NCNN_ROOT "$ENV{NCNN_ROOT}")
endif()

add_library(autojs_ncnn SHARED
    ncnn_jni.cpp
)

target_compile_options(autojs_ncnn PRIVATE
    -O2
    -fvisibility=hidden
    -Wall
    -Wextra
)

target_link_libraries(autojs_ncnn PRIVATE
    log
)

if(ANDROID)
    # 16 KB page-size alignment for newer arm64 devices. If the project's
    # native-alignment tooling already injects this, the duplicate flag is
    # harmless.
    target_link_options(autojs_ncnn PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
endif()

# ---------------------------------------------------------------------------
# Locate NCNN
# ---------------------------------------------------------------------------
set(AUTOJS_HAS_NCNN OFF)

if(NCNN_ROOT)
    # Preferred: the official release ships a CMake package
    # (<prefix>/lib/cmake/ncnn/ncnnConfig.cmake) exporting the `ncnn`
    # target with all transitive dependencies (glslang, SPIRV, Vulkan,
    # OpenMP, ...). NO_DEFAULT_PATH keeps a host-installed NCNN from being
    # picked up by accident.
    find_package(ncnn QUIET
        PATHS
            "${NCNN_ROOT}"
            "${NCNN_ROOT}/${ANDROID_ABI}"
        NO_DEFAULT_PATH
    )

    if(TARGET ncnn)
        # Guard against the wrong package (cpu-only / shared / other
        # version) being pointed at by NCNN_ROOT: the pinned release is
        # 20261020 android-vulkan (see ../../NCNN.lock). The official
        # ncnnConfig.cmake sets NCNN_VERSION / NCNN_VULKAN.
        if(NOT NCNN_VERSION STREQUAL "20261020")
            message(FATAL_ERROR
                "NCNN version '${NCNN_VERSION}' != pinned 20261020; "
                "use ncnn-20261020-android-vulkan (scripts/fetch-ncnn.sh)")
        endif()
        if(NOT NCNN_VULKAN)
            message(FATAL_ERROR
                "NCNN package at '${NCNN_ROOT}' is not Vulkan-enabled; "
                "use the android-vulkan zip, not a cpu-only/shared one")
        endif()
        set(AUTOJS_HAS_NCNN ON)
        target_link_libraries(autojs_ncnn PRIVATE ncnn)
        message(STATUS "autojs_ncnn: linking NCNN via find_package from ${NCNN_ROOT}")
    else()
        # Fallback: manual include/lib layout. Note that a Vulkan-enabled
        # static libncnn.a also needs its glslang/SPIRV companions, which
        # this fallback does not resolve -- prefer the CMake package above.
        find_path(NCNN_INCLUDE_DIR
            NAMES ncnn/net.h
            PATHS
                "${NCNN_ROOT}/include"
                "${NCNN_ROOT}/${ANDROID_ABI}/include"
            NO_DEFAULT_PATH
        )
        find_library(NCNN_LIBRARY
            NAMES ncnn
            PATHS
                "${NCNN_ROOT}/lib"
                "${NCNN_ROOT}/${ANDROID_ABI}/lib"
            NO_DEFAULT_PATH
        )
        if(NCNN_INCLUDE_DIR AND NCNN_LIBRARY)
            set(AUTOJS_HAS_NCNN ON)
            target_include_directories(autojs_ncnn PRIVATE "${NCNN_INCLUDE_DIR}")
            target_link_libraries(autojs_ncnn PRIVATE "${NCNN_LIBRARY}" dl)
            if(AUTOJS_NCNN_VULKAN)
                target_link_libraries(autojs_ncnn PRIVATE vulkan)
            endif()
            message(STATUS "autojs_ncnn: linking NCNN manually: ${NCNN_LIBRARY}")
        endif()
    endif()
endif()

if(AUTOJS_HAS_NCNN)
    target_compile_definitions(autojs_ncnn PRIVATE AUTOJS_HAS_NCNN=1)
else()
    target_compile_definitions(autojs_ncnn PRIVATE AUTOJS_HAS_NCNN=0)
    if(AUTOJS_NCNN_REQUIRED)
        message(FATAL_ERROR
            "NCNN not found (NCNN_ROOT='${NCNN_ROOT}'). "
            "Download the official NCNN Android release and pass "
            "-Pautojs.ncnn.root=/path/to/ncnn-<version>-android-vulkan. "
            "See modules/feature-ncnn/README.md.")
    else()
        message(WARNING
            "NCNN not found (NCNN_ROOT='${NCNN_ROOT}'): building stub "
            "libautojs_ncnn.so. YOLO/OCR inference will report "
            "'NCNN not linked in this build' at runtime. "
            "See modules/feature-ncnn/README.md.")
    endif()
endif()
