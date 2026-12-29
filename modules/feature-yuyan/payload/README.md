# Yuyan binary payload (base64 text parts)

This repo's push path is text-only, so the IME's binary artifacts
are stored as base64 parts (`<name>.b64.partNN`, concatenated in order,
whitespace ignored) and decoded + SHA256-verified by the
`prepareYuyanPayload` Gradle task into generated assets/res/jniLibs.

| Artifact | Decoded size | SHA256 (decoded) |
|---|---|---|
| `pinyin.table.bin.xz` | 6,904,132 | `d8131b3b30c21d60d7eabd084f5eee156db4e4fda29a893d28ef4f8938548fc1` |
| `rime-assets.zip` | 1,314,038 | `13f7f2636d704e751537ea4249fce68474f25bf865422162558e8742b4e6f29e` |
| `libyuyanime-arm64-v8a.so.gz` | 1,547,731 (`.so` 4,519,144) | `.so`: `b3dde3de1fc07d3afee032854dc67cfe00630bdc93171c217b8ebf20bd8190f1` |
| `libyuyanime-armeabi-v7a.so.gz` | 1,353,379 (`.so` 3,190,404) | `.so`: `5c1a869f284e556f7b05541247cf53ec7a4e14d15777ae49823ee723d7be9b0e` |
| `libyuyanime-x86.so.gz` | 1,659,792 (`.so` 4,473,384) | `.so`: `4a2ae4dc5548881d1b16eb822da4ce2fe3878e7b7fc4a822f129ee83664113df` |
| `libyuyanime-x86_64.so.gz` | 1,605,488 (`.so` 4,562,624) | `.so`: `9c2063d5766b1a9518e41247ff449d74b64d0729b3a0fd1e654e1b6d47606e3e` |

Unpacked `pinyin.table.bin`: 20,556,660 bytes, SHA256
`b47c0ab52a448aec910dddd144b01b3bbd0dfbfa30b05021579e635c5e56a5f7`
(frequency-pruned; `EXPECTED_LENGTHS` in `RimeDataInstaller` must match).

## Regeneration (source: YuyanIme-android `feat/slim-apk` @ `e9fcd58`)

1. Dictionary: build host librime 1.11.2 (one-field `table.h` patch,
   see `native/patches/`) + `native/tools/prune_pinyin_dict.cc`, run it
   on `imesdk/src/main/assets/rime/build/pinyin.table.bin`, verify the
   unpacked size/SHA above, then `xz -9`.
2. `rime-assets.zip` (stored, no compression): from
   `imesdk/src/main/assets/rime/`, every `build/*.bin` and
   `opencc/*.txt` XZ-compressed (`xz -9`, suffix `.xz`) **except**
   `build/pinyin.table.bin` (artifact 1) and `build/stroke.*` (removed
   feature); plus `build/*.yaml`, `opencc/*.json`, `installation.yaml`,
   `user.yaml` as-is under `rime/`; plus `imesdk/src/main/res/raw/*.wav`
   under `raw/`.
3. `.so` per ABI: `native/scripts/build-native.sh <abi>` with NDK r27d
   (host `opencc_dict` must be on `PATH` for the OpenCC cross-build),
   then `gzip -9`. ABIs shipped: arm64-v8a, armeabi-v7a, x86, x86_64
   (the script's ABI case needs armv7a-linux-androideabi23 / i686-linux-
   android23 triples and Boost address-model=32 for the 32-bit ABIs).
   Do **not** use the upstream prebuilt `imesdk/libs/<abi>/libyuyanime.so`
   — it has a package-name check and fails under the host applicationId.
4. Base64-encode each artifact, wrap at 76 columns, split into
   ~1.5 MB parts, update the SHA256 constants in `../build.gradle.kts`
   and this table.
