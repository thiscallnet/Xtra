plugins {
    id("com.android.library")
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.parcelize)
}

kotlin {
    jvmToolchain(21)
}

android {
    namespace = "com.github.andreyasadchy.xtra.database"
    compileSdk = 37
    defaultConfig {
        minSdk = 26
    }
}

ksp {
    arg("room.schemaLocation", "$rootDir/app/schemas")
    arg("room.generateKotlin", "true")
    arg("room.incremental", "true")
}

dependencies {
    implementation(libs.room.runtime)
    implementation(libs.room.paging)
    implementation(libs.paging.common)
    implementation(libs.coroutines)
    ksp(libs.room.compiler)
}
