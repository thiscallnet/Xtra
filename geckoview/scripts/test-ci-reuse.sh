#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
[[ "$(bash ci-build-jobs.sh 4 16000000)" == GECKO_BUILD_JOBS=2 ]]
[[ "$(bash ci-build-jobs.sh 1 16000000)" == GECKO_BUILD_JOBS=1 ]]
[[ "$(bash ci-build-jobs.sh 4 8000000)" == GECKO_BUILD_JOBS=1 ]]

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
revision="$(sed -n '2p' ../SOURCE_REVISION)"
profile=twitch-auth-radical-r1
export RUNNER_OS=Linux RUNNER_ARCH=X64 CACHE_SCHEMA=v3 TOOLCHAIN_CACHE_SCHEMA="${TOOLCHAIN_CACHE_SCHEMA:-v5}"
export GECKO_RUST_VERSION="$(cat ../RUST_TOOLCHAIN_VERSION)"
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
  keys="$(cd ../.. && bash geckoview/scripts/ci-cache-keys.sh "$abi" "$profile")"
  grep -Eq "^built_key=gecko-built-[0-9a-f]{64}-$abi-$profile-[0-9a-f]{64}-$CACHE_SCHEMA$" <<< "$keys"
  [[ "$TOOLCHAIN_CACHE_SCHEMA" != v4 ]]
  grep -Eq "^toolchain_key=gecko-toolchains-.*-Linux-X64-rust-.*-$TOOLCHAIN_CACHE_SCHEMA$" <<< "$keys"
  digest="$(bash r1-config-digest.sh "$abi")"
  name="xtra-geckoview-$abi-$profile-${revision:0:12}-${digest:0:12}"
  python3 - "$tmp/$name.aar" "$abi" <<'PY'
import sys
import zipfile
with zipfile.ZipFile(sys.argv[1], "w") as archive:
    archive.write("/bin/true", f"jni/{sys.argv[2]}/libxul.so")
    archive.writestr("assets/omni.ja", "fixture")
PY
  maven="$tmp/$name.target.maven.zip"
  cp "$tmp/$name.aar" "$maven"
  bash verify-aar.sh "$tmp/$name.aar" "$abi" "$profile" "$revision" "$digest" "$maven"
  bash reuse-r1.sh "$abi" "$tmp" "$tmp/out"
  for suffix in aar json target.maven.zip; do
    cmp "$tmp/$name.$suffix" "$tmp/out/$name.$suffix"
  done
  sed -i 's/"configurationDigest": ".*"/"configurationDigest": "stale"/' "$tmp/$name.json"
  if bash reuse-r1.sh "$abi" "$tmp" "$tmp/invalid"; then
    echo "Accepted stale $abi configuration" >&2
    exit 1
  fi
  cp "$tmp/out/$name.json" "$tmp/$name.json"
  echo changed >> "$maven"
  if bash reuse-r1.sh "$abi" "$tmp" "$tmp/invalid"; then
    echo "Accepted modified $abi Maven archive" >&2
    exit 1
  fi
  [[ ! -e "$tmp/invalid/$name.aar" ]]
done
