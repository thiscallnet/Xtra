// Top-level build file where you can add configuration options common to all sub-projects/modules.
tasks.register("clean", Delete::class) {
    delete(rootProject.layout.buildDirectory)
}

tasks.register("devBuild") {
    group = "build"
    description = "Build the debug APK for local development."
    dependsOn(":app:assembleDebug")
}
