# Building locally

For the normal edit-and-run loop, build only the debug APK:

```shell
./gradlew devBuild
```

On Windows, use `.\tools\build-debug.ps1` for an x86_64 emulator,
`.\tools\build-debug.ps1 -Abi arm64-v8a` for an ARM64 phone, or
`.\gradlew.bat devBuild` for the standard build. See the
[local debug options](docs/debug-iteration.md). The APK is written to
`app/build/outputs/apk/debug/app-debug.apk`.

Gradle's task-output and configuration caches are enabled. Avoid `clean` between
ordinary edits so Gradle can reuse compiled outputs. CI runs the unit test, lint,
instrumentation, and release packaging jobs.

## In-app release notes

GitHub generates the changelog from PR titles. Describe the effect on viewers
first. For a change with no effect on viewers, prefix the title with `internal:`
when the files alone don't make that clear. The app also recognizes `ci:`,
`build:`, `test:`, `docs:` and `tooling:`.

The publisher adds a hidden HTML comment after the PR link when all changed
paths are known internal files, such as workflows, tools, docs and tests.
GitHub still shows the full list. Use `feat:` for a feature delivered entirely
through packaging, such as a smaller bundled runtime. This skips the path check.
If GitHub can't supply a complete diff, the publisher leaves the entry unmarked.
