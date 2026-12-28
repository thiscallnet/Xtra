// Resolve plugins together to keep the verified classpath shared across modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.parcelize) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.navigation.safeargs) apply false
    alias(libs.plugins.apollo) apply false
    id("com.google.android.gms.oss-licenses-plugin") apply false
}

// Top-level build file where you can add configuration options common to all sub-projects/modules.
tasks.register("clean", Delete::class) {
    delete(rootProject.layout.buildDirectory)
}

tasks.register("devBuild") {
    group = "build"
    description = "Build the debug APK for local development."
    dependsOn(":app:assembleDebug")
}
