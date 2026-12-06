# Building locally

For the normal edit-and-run loop, build only the debug APK:

```shell
./gradlew devBuild
```

On Windows, use `.\gradlew.bat devBuild`. The APK is written to
`app/build/outputs/apk/debug/app-debug.apk`.

Gradle's task-output and configuration caches are enabled. Avoid `clean` between
ordinary edits so Gradle can reuse compiled outputs. CI runs the unit test, lint,
instrumentation, and release packaging jobs.
