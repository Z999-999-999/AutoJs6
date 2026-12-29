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
#   Package: ncnn-20261020-android-vulkan.zip   (static lib, per-ABI subtrees)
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
    # Weak std::__ndk1::__hash_memory fallback: the pinned NCNN/glslang
    # prebuilt references it, NDK r28 libc++ no longer exports it.
    ndk_hash_memory_compat.cpp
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
    # NO_CMAKE_FIND_ROOT_PATH is essential on Android: the NDK toolchain
    # sets CMAKE_FIND_ROOT_PATH_MODE_PACKAGE/INCLUDE/LIBRARY to ONLY, so
    # without it these absolute PATHS are re-rooted under the sysroot and
    # the fetched NCNN tree is never found (a1525ac CI: configureCMake
    # failed with "NCNN not found" even though fetchNcnn had downloaded
    # and SHA-verified the pinned release).
    find_package(ncnn QUIET
        PATHS
            "${NCNN_ROOT}"
            "${NCNN_ROOT}/${ANDROID_ABI}"
        NO_DEFAULT_PATH
        NO_CMAKE_FIND_ROOT_PATH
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
        # The upstream ncnn target exports INTERFACE_INCLUDE_DIRECTORIES
        # as <prefix>/include/ncnn (its own examples include "net.h"),
        # but ncnn_jni.cpp includes <ncnn/net.h>, so the parent
        # <prefix>/include must also be on the search path. Without it
        # configure succeeds and buildCMake fails with
        # "fatal error: 'ncnn/platform.h' file not found" (76fc165 CI).
        foreach(_ncnn_include_parent
                "${NCNN_ROOT}/${ANDROID_ABI}/include"
                "${NCNN_ROOT}/include")
            if(EXISTS "${_ncnn_include_parent}/ncnn/net.h")
                target_include_directories(autojs_ncnn PRIVATE
                    "${_ncnn_include_parent}")
            endif()
        endforeach()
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
            NO_CMAKE_FIND_ROOT_PATH
        )
        find_library(NCNN_LIBRARY
            NAMES ncnn
            PATHS
                "${NCNN_ROOT}/lib"
                "${NCNN_ROOT}/${ANDROID_ABI}/lib"
            NO_DEFAULT_PATH
            NO_CMAKE_FIND_ROOT_PATH
        )
        if(NCNN_INCLUDE_DIR AND NCNN_LIBRARY)
            set(AUTOJS_HAS_NCNN ON)
            target_include_directories(autojs_ncnn PRIVATE "${NCNN_INCLUDE_DIR}")
            # A Vulkan-enabled static libncnn.a also needs its glslang /
            # SPIRV companion archives from the same lib directory; link
            # them all inside a group so archive order cannot strand
            # symbols. This keeps the fallback usable if the CMake
            # package config ever fails to load.
            get_filename_component(NCNN_LIB_DIR "${NCNN_LIBRARY}" DIRECTORY)
            file(GLOB NCNN_COMPANION_LIBS "${NCNN_LIB_DIR}/*.a")
            list(REMOVE_ITEM NCNN_COMPANION_LIBS "${NCNN_LIBRARY}")
            target_link_libraries(autojs_ncnn PRIVATE
                "-Wl,--start-group" "${NCNN_LIBRARY}" ${NCNN_COMPANION_LIBS}
                "-Wl,--end-group" dl)
            if(AUTOJS_NCNN_VULKAN)
                target_link_libraries(autojs_ncnn PRIVATE vulkan)
            endif()
            message(STATUS "autojs_ncnn: linking NCNN manually: ${NCNN_LIBRARY} companions=${NCNN_COMPANION_LIBS}")
        endif()
    endif()
endif()

if(AUTOJS_HAS_NCNN)
    target_compile_definitions(autojs_ncnn PRIVATE AUTOJS_HAS_NCNN=1)
else()
    target_compile_definitions(autojs_ncnn PRIVATE AUTOJS_HAS_NCNN=0)
    if(AUTOJS_NCNN_REQUIRED)
        # Keep this on ONE line: CI annotations surface only the first
        # line of a CMake error, and the NCNN_ROOT value plus which
        # expected paths exist is what distinguishes "fetch did not run"
        # from "find_* could not see the fetched tree".
        set(_ncnn_lib_exists OFF)
        set(_ncnn_hdr_exists OFF)
        if(EXISTS "${NCNN_ROOT}/${ANDROID_ABI}/lib/libncnn.a")
            set(_ncnn_lib_exists ON)
        endif()
        if(EXISTS "${NCNN_ROOT}/${ANDROID_ABI}/include/ncnn/net.h")
            set(_ncnn_hdr_exists ON)
        endif()
        message(FATAL_ERROR "NCNN not found: NCNN_ROOT='${NCNN_ROOT}' ANDROID_ABI='${ANDROID_ABI}' lib_exists=${_ncnn_lib_exists} header_exists=${_ncnn_hdr_exists} ncnn_DIR='${ncnn_DIR}' NCNN_INCLUDE_DIR='${NCNN_INCLUDE_DIR}' NCNN_LIBRARY='${NCNN_LIBRARY}'; see modules/feature-ncnn/README.md")
    else()
        message(WARNING
            "NCNN not found (NCNN_ROOT='${NCNN_ROOT}'): building stub "
            "libautojs_ncnn.so. YOLO/OCR inference will report "
            "'NCNN not linked in this build' at runtime. "
            "See modules/feature-ncnn/README.md.")
    endif()
endif()
