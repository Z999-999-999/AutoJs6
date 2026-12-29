#!/usr/bin/env bash
# Fetch pinned NCNN into a git-ignored vendor dir. Usage: fetch-ncnn.sh [dest-dir]
set -euo pipefail
VERSION=20261020
PKG="ncnn-${VERSION}-android-vulkan.zip"
URL="https://github.com/Tencent/ncnn/releases/download/20261020/ncnn-20261020-android-vulkan.zip"
SHA256="6e0c5f9b397faf32b923de2ef6210af9bf375851869dceff06a8005331981086"
DEST="${1:-${GRADLE_USER_HOME:-$HOME/.gradle}/autojs-ncnn/${VERSION}}"
mkdir -p "$DEST"; cd "$DEST"
if [ ! -f "$PKG" ]; then curl -fL --retry 3 -o "$PKG.part" "$URL"; mv "$PKG.part" "$PKG"; fi
echo "$SHA256  $PKG" | sha256sum -c -
# The app splits ship four ABIs; keep zip for audit, unpack those four
# (the zip also carries riscv64, which is not shipped).
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
  unzip -q -o "$PKG" "ncnn-${VERSION}-android-vulkan/$abi/*"
  test -f "ncnn-${VERSION}-android-vulkan/$abi/include/ncnn/net.h"
  test -f "ncnn-${VERSION}-android-vulkan/$abi/lib/libncnn.a"
  test -f "ncnn-${VERSION}-android-vulkan/$abi/lib/cmake/ncnn/ncnnConfig.cmake"
  grep -q '#define NCNN_VULKAN 1' "ncnn-${VERSION}-android-vulkan/$abi/include/ncnn/platform.h"
done
echo "NCNN_ROOT=$DEST/ncnn-${VERSION}-android-vulkan"
echo "Build: ./gradlew :app:assembleRelease -Pautojs.ncnn.root=$DEST/ncnn-${VERSION}-android-vulkan -Pautojs.ncnn.required=true"
