#!/usr/bin/env bash
set -euo pipefail

abi="${1:?missing ABI}"
cache="${2:?missing compiled cache directory}"
out="${3:?missing output directory}"
scripts="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
profile=twitch-auth-radical-r1
revision="$(sed -n '2p' "$scripts/../SOURCE_REVISION")"
digest="$(bash "$scripts/r1-config-digest.sh" "$abi")"
name="xtra-geckoview-$abi-$profile-${revision:0:12}-${digest:0:12}"
mkdir -p "$out"
# Verify the original manifest before writing a fresh one. A cache hit
# must never relabel another configuration or a changed Maven archive.
bash "$scripts/verify-aar.sh" "$cache/$name.aar" "$abi" "$profile" \
  "$revision" "$digest" "$cache/$name.target.maven.zip" \
  "$cache/$name.json" "$out/$name.json"
cp "$cache/$name.aar" "$cache/$name.target.maven.zip" "$out/"
