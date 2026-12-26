#!/usr/bin/env bash
# Keep both attempts in the caller's log. Only the first needs classification.
set -euo pipefail

log=$(mktemp)
trap 'rm -f -- "$log"' EXIT
if "$@" 2>&1 | tee "$log"; then
  exit 0
else
  status=$?
fi

# Neither a failing test that prints a matching string nor a task timeout
# should cause another run. Gradle reports ordinary build failures as 1.
if (( status != 1 )) || grep -Eq '^> Task .* FAILED|^Execution failed for task ' "$log"; then
  exit "$status"
fi

version=$(sed -nE 's/^kotlin[[:space:]]*=[[:space:]]*"([0-9.]+)"[[:space:]]*$/\1/p' gradle/libs.versions.toml)
retry=()
if grep -Eq 'Could not resolve all (files|dependencies) for configuration ' "$log" &&
   grep -Eq "Could not (GET|HEAD) 'https://[^']+'[.] Received status code 429 from server" "$log"; then
  repository="other repository"
  if grep -Eq "Could not (GET|HEAD) 'https://repo[.]maven[.]apache[.]org/[^']+'[.] Received status code 429 from server" "$log"; then
    repository="Maven Central"
  fi
  reason="Dependency resolution rate limited ($repository)"
elif [[ -n "$version" ]] &&
     grep -Fq "Plugin [id: 'org.jetbrains.kotlin.plugin.parcelize', version: '$version', artifact: 'org.jetbrains.kotlin:kotlin-gradle-plugin:$version'] was not found in any of the following sources:" "$log" &&
     grep -Fq "could not resolve plugin artifact 'org.jetbrains.kotlin:kotlin-gradle-plugin:$version'" "$log"; then
  reason="Pinned Kotlin plugin resolution failed (plugin repositories)"
  retry+=(--refresh-dependencies)
else
  exit "$status"
fi

echo "::warning::$reason. Retrying once in 60 seconds."
sleep 60
"$@" "${retry[@]}"
