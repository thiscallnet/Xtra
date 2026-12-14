#!/usr/bin/env bash
# Match build-aar.sh's ordered R1 inputs without starting a native build.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
abi="${1:?missing ABI}"
case "$abi" in
  arm64-v8a|armeabi-v7a|x86|x86_64) ;;
  *) exit 2 ;;
esac
files=(
  SOURCE_REVISION SOURCE_LOCK.json COMPILE_RECIPE_VERSION
  mozconfigs/common.mozconfig mozconfigs/twitch-auth-radical-r1.mozconfig
  "mozconfigs/$abi-twitch-auth-radical-r1.mozconfig"
  patches/0001-disable-android-hls.patch
  patches/0002-exclude-webrtc-dependent-android-test.patch
  patches/0003-twitch-auth-lite-build-cuts.patch
)
if [[ "$abi" == x86 ]]; then
  files+=(scripts/build-aar.sh scripts/toolchain-cache.sh scripts/verify-x86-config.py)
fi
sha256sum "${files[@]}" | awk '{print $1}' | sha256sum | awk '{print $1}'
