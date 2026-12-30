// Compatibility shim for a libc++ ABI symbol the pinned NCNN prebuilt
// still references.
//
// NCNN 20261020's glslang archives were built against an older NDK whose
// libc++ exported std::__ndk1::__hash_memory out of line. Since NDK r28
// (the version this module pins, matching :app) libc++ hides that
// function from the ABI, so libc++_static.a no longer provides the
// symbol and linking libautojs_ncnn.so fails with:
//
//   ld.lld: error: undefined symbol:
//   std::__ndk1::__hash_memory(void const*, unsigned long)
//
// even with -DANDROID_STL=c++_static (ad38790 CI: every other libc++
// symbol resolved, only this one remained).
//
// This weak fallback supplies the missing definition on r28+; on older
// NDKs the strong definition from libc++_static.a wins. The hash only
// has to be deterministic within this .so (glslang's unordered
// containers insert and look up through the same function), so FNV-1a
// is sufficient.

#if defined(__ANDROID__)

#include <cstddef>

namespace std {
inline namespace __ndk1 {

__attribute__((weak)) std::size_t __hash_memory(void const* p,
                                                 std::size_t n) noexcept {
    auto const* ptr = static_cast<unsigned char const*>(p);
#if defined(__LP64__)
    std::size_t hash = 14695981039346656037ULL;  // FNV-1a 64 offset basis
    for (std::size_t i = 0; i < n; ++i) {
        hash ^= static_cast<std::size_t>(ptr[i]);
        hash *= 1099511628211ULL;  // FNV-1a 64 prime
    }
#else
    std::size_t hash = 2166136261U;  // FNV-1a 32 offset basis
    for (std::size_t i = 0; i < n; ++i) {
        hash ^= static_cast<std::size_t>(ptr[i]);
        hash *= 16777619U;  // FNV-1a 32 prime
    }
#endif
    return hash;
}

}  // namespace __ndk1
}  // namespace std

#endif  // defined(__ANDROID__)
