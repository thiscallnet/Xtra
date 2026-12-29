plugins {
    id("com.android.library")
    alias(libs.plugins.ksp)
}

kotlin {
    jvmToolchain(21)
}

// Glide indexes classes in Gradle's dependency cache. KSP cannot make those
// paths relative to this module across Windows drives. Apply the override
// after KSP registers its variant tasks and sets their incremental defaults.
if (projectDir.toPath().root != gradle.gradleUserHomeDir.toPath().root) {
    afterEvaluate {
        tasks.withType<com.google.devtools.ksp.gradle.KspAATask>().configureEach {
            kspConfig.incremental.set(false)
        }
    }
}

android {
    namespace = "com.github.andreyasadchy.xtra.glide"
    compileSdk = 37
    defaultConfig {
        minSdk = 26
    }
}

dependencies {
    // The app supplies Glide at runtime. Keep both integration modules visible
    // to KSP so the generated registry includes the OkHttp and WebP loaders.
    compileOnly(libs.glide) { isTransitive = false }
    compileOnly(libs.glide.okhttp) { isTransitive = false }
    compileOnly(libs.glide.webpdecoder) { isTransitive = false }
    compileOnly(libs.glide.annotations)
    implementation(libs.okhttp)
    ksp(libs.glide.ksp)
    constraints {
        // Preserve the verified processor versions previously selected alongside Room.
        add("ksp", "org.jetbrains.kotlin:kotlin-stdlib-jdk8:1.8.0")
        add("ksp", "org.jetbrains.kotlin:kotlin-stdlib:2.2.0")
        add("ksp", "com.squareup:kotlinpoet:2.0.0")
        add("ksp", "com.google.devtools.ksp:symbol-processing-api:2.0.10-1.0.24")
    }
}
