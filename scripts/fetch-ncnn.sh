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
# Only arm64-v8a is shipped; keep zip for audit, unpack just that ABI.
unzip -q -o "$PKG" "ncnn-${VERSION}-android-vulkan/arm64-v8a/*"
test -f "ncnn-${VERSION}-android-vulkan/arm64-v8a/include/ncnn/net.h"
test -f "ncnn-${VERSION}-android-vulkan/arm64-v8a/lib/libncnn.a"
test -f "ncnn-${VERSION}-android-vulkan/arm64-v8a/lib/cmake/ncnn/ncnnConfig.cmake"
grep -q '#define NCNN_VULKAN 1' "ncnn-${VERSION}-android-vulkan/arm64-v8a/include/ncnn/platform.h"
echo "NCNN_ROOT=$DEST/ncnn-${VERSION}-android-vulkan"
echo "Build: ./gradlew :app:assembleRelease -Pautojs.ncnn.root=$DEST/ncnn-${VERSION}-android-vulkan -Pautojs.ncnn.required=true"
