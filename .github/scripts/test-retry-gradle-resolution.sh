#!/usr/bin/env bash
set -euo pipefail

tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
export ATTEMPTS="$tmp/attempts"
export PATH="$tmp:$PATH"
printf '#!/usr/bin/env bash\n[[ "$1" == 60 ]]\n' > "$tmp/sleep"
chmod +x "$tmp/sleep"
cat > "$tmp/build" <<'EOF'
echo "$*" >> "$ATTEMPTS"
if [[ $(wc -l < "$ATTEMPTS") -gt 1 ]]; then
  exit "$SECOND_STATUS"
fi
printf '%s\n' "$MESSAGE"
exit "$FIRST_STATUS"
EOF

check() {
  export MESSAGE="$1" FIRST_STATUS="$2" SECOND_STATUS="$3"
  : > "$ATTEMPTS"
  local result=0
  bash .github/scripts/retry-gradle-resolution.sh bash "$tmp/build" :app:lintRelease \
    > "$tmp/log" || result=$?
  [[ $result == "$4" && $(wc -l < "$ATTEMPTS") == "$5" ]]
  [[ $(tail -n1 "$ATTEMPTS") == ":app:lintRelease${6:-}" ]]
  grep -Fq -- "$MESSAGE" "$tmp/log"
}

version=$(sed -nE 's/^kotlin = "([^"]+)"[[:space:]]*$/\1/p' gradle/libs.versions.toml)
[[ -n "$version" ]]
plugin="Plugin [id: 'org.jetbrains.kotlin.plugin.parcelize', version: '$version', artifact: 'org.jetbrains.kotlin:kotlin-gradle-plugin:$version'] was not found in any of the following sources:
- Plugin Repositories (could not resolve plugin artifact 'org.jetbrains.kotlin:kotlin-gradle-plugin:$version')"
limited="* What went wrong:
> Could not resolve all files for configuration ':app:debugUnitTestCompileClasspath'.
   > Could not resolve org.json:json:20240303.
         > Could not resolve org.json:json:20240303.
               > Could not GET 'https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.pom'. Received status code 429 from server: Too Many Requests"
check "BUILD SUCCESSFUL" 0 1 0 1
check "$limited" 1 0 0 2
grep -Fq 'Maven Central' "$tmp/log"
check "Could not GET 'https://example.invalid/pom'. Received status code 429 from server" 1 0 1 1
check "$limited" 1 17 17 2
check "$plugin" 1 0 0 2 ' --refresh-dependencies'
check "${plugin//$version/0.0.0}" 1 0 1 1
check "$plugin" 124 0 124 1
check "e: unresolved reference" 1 0 1 1
check "> Task :app:testDebugUnitTest FAILED
$limited" 1 0 1 1
check "Execution failed for task ':app:lintRelease'.
> Lint found errors in the project. Build failed." 1 0 1 1
check "java.lang.AssertionError: expected 1 but was 0" 1 0 1 1
echo "Gradle retry tests passed."
