#!/usr/bin/env bash
set -euo pipefail

aar="${1:?universal R1 AAR required}"
apks=app/build/outputs/apk/release
apksigner="$(find "$ANDROID_HOME/build-tools" -type f -name apksigner | sort -V | tail -n1)"
python3 .github/scripts/compress-release-apks.py "$apksigner" "$(dirname "$apksigner")/zipalign" "$apks"/*.apk
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
  apk="$apks/app-$abi-release.apk"
  for entry in "lib/$abi/libxul.so" assets/omni.ja; do
    expected="$(unzip -p "$aar" "${entry/#lib\//jni/}" | sha256sum)"
    actual="$(unzip -p "$apk" "$entry" | sha256sum)"
    [[ "$expected" == "$actual" ]] || { echo "$apk differs from candidate: $entry" >&2; exit 1; }
  done
  stat -c '%n %s bytes' "$apk" >> "$GITHUB_STEP_SUMMARY"
done
