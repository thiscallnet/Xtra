#!/usr/bin/env bash
# Run from the repository root to keep the filenames in existing cache keys.
set -euo pipefail
ABI="${1:?missing ABI}"
profile="${2:?missing profile}"
profile_file="geckoview/mozconfigs/${ABI}-${profile}.mozconfig"
test -f "$profile_file"
recipe_files=(
  geckoview/SOURCE_LOCK.json
  geckoview/COMPILE_RECIPE_VERSION
  geckoview/RUST_TOOLCHAIN_VERSION
  geckoview/mozconfigs/common.mozconfig
  "$profile_file"
  geckoview/patches/0001-disable-android-hls.patch
)
if [[ "$profile" == twitch-auth-radical-r1 ]]; then
  recipe_files+=(
    geckoview/mozconfigs/twitch-auth-radical-r1.mozconfig
    geckoview/patches/0002-exclude-webrtc-dependent-android-test.patch
    geckoview/patches/0003-twitch-auth-lite-build-cuts.patch
  )
fi
if [[ "$profile" == nowebrtc || "$profile" == nowebspeech || "$profile" == minimal ]]; then
  recipe_files+=(geckoview/patches/0002-exclude-webrtc-dependent-android-test.patch)
fi
if [[ "$ABI" == x86 ]]; then
  recipe_files+=(
    geckoview/scripts/build-aar.sh
    geckoview/scripts/toolchain-cache.sh
    geckoview/scripts/verify-x86-config.py
  )
fi
source_identity="$(python3 -c 'import json; l=json.load(open("geckoview/SOURCE_LOCK.json")); print(l["sourceGitRevision"]); print(l["archiveSha256"]); print(open("geckoview/SOURCE_REVISION").read().strip())')"
source_key="$(printf '%s\n' "$source_identity" | sha256sum | awk '{print $1}')"
recipe_key="$(sha256sum "${recipe_files[@]}" | sha256sum | awk '{print $1}')"
{
  echo "source_key=$source_key"
  echo "recipe_key=$recipe_key"
  echo "built_key=gecko-built-${source_key}-${ABI}-${profile}-${recipe_key}-${CACHE_SCHEMA}"
  echo "toolchain_key=gecko-toolchains-${source_key}-${RUNNER_OS}-${RUNNER_ARCH}-rust-${GECKO_RUST_VERSION}-${TOOLCHAIN_CACHE_SCHEMA}"
  echo "source_cache_key=gecko-source-${source_key}-${CACHE_SCHEMA}"
}
