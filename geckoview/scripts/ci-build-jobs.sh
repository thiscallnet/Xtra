#!/usr/bin/env bash
set -euo pipefail

# ThinLTO can peak well above the steady-state compiler footprint. Keep
# the one-worker fallback on smaller runners, even when swap is available.
cores="${1:-$(nproc)}"
memory_kib="${2:-$(awk '/^MemTotal:/ {print $2}' /proc/meminfo)}"
jobs=1
if (( cores >= 2 && memory_kib >= 14 * 1024 * 1024 )); then
  jobs=2
fi
echo "GECKO_BUILD_JOBS=$jobs"
