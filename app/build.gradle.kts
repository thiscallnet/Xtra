import groovy.json.JsonOutput
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.navigation.safeargs)
    alias(libs.plugins.apollo)
    id("com.google.android.gms.oss-licenses-plugin")
}

// Shared by mutually data-compatible GitHub releases. Raise this for incompatible
// database/settings changes; never derive it from the Actions run number.
val defaultVersionCode = 10000
val applicationVersionName = "2.58.6"
val applicationBuildNumber = providers.gradleProperty("ciBuildNumber").orNull?.toInt() ?: 0
val applicationVersionCode = providers.gradleProperty("ciVersionCode")
    .orNull
    ?.toInt()
    ?: defaultVersionCode
/**
 * This is Xtra's public Helix client ID, also used by the app's API defaults.
 * Keep it in sync with the Twitch web client identity used by C. Debug builds use it automatically;
 * release builds must provide their own value.
 */
val localDevelopmentTwitchPublicClientId = "ilfexgv3nnljz3isbm257gzwrzr7bi"
val configuredTwitchPublicClientId = providers.gradleProperty("twitchPublicClientId")
    .orNull
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
val releaseTaskRequested = gradle.startParameter.taskNames.any { taskName ->
    val requestedTask = taskName.substringAfterLast(':')
    requestedTask.equals("release", ignoreCase = true) ||
        requestedTask.equals("assembleRelease", ignoreCase = true) ||
        requestedTask.equals("bundleRelease", ignoreCase = true) ||
        requestedTask.equals("publishRelease", ignoreCase = true) ||
        requestedTask.equals("perf", ignoreCase = true) ||
        requestedTask.equals("assemblePerf", ignoreCase = true) ||
        requestedTask.equals("bundlePerf", ignoreCase = true) ||
        requestedTask in setOf("assemble", "build", "bundle")
}
val releaseAbiSplitsRequested = providers.gradleProperty("xtraReleaseAbiSplits")
    .map(String::toBoolean)
    .orElse(
        gradle.startParameter.taskNames.any { taskName ->
            taskName.substringAfterLast(':').equals("assembleRelease", ignoreCase = true)
        },
    )
    .get()

if (releaseTaskRequested) {
    require(configuredTwitchPublicClientId != null) {
        "twitchPublicClientId is required for release builds"
    }
}

val twitchPublicClientId = configuredTwitchPublicClientId ?: localDevelopmentTwitchPublicClientId
val customGeckoViewAar = providers.gradleProperty("xtraGeckoViewAar")
    .orNull
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?.let { rootProject.file(it).absoluteFile }

if (customGeckoViewAar != null) {
    require(customGeckoViewAar.isFile) {
        "xtraGeckoViewAar must point to an existing AAR: $customGeckoViewAar"
    }
}

require(applicationVersionCode in 1..2_100_000_000) {
    "versionCode must be between 1 and 2,100,000,000"
}
require(applicationVersionName.matches(Regex("[0-9]+(\\.[0-9]+)*"))) {
    "versionName must be numeric dot-separated segments"
}
require(applicationBuildNumber >= 0) { "ciBuildNumber must be non-negative" }

kotlin {
    jvmToolchain(21)
}

android {
    signingConfigs {
        getByName("debug") {
            keyAlias = "debug"
            keyPassword = "123456"
            storeFile = file("debug-keystore.jks")
            storePassword = "123456"
        }
    }
    namespace = "com.github.andreyasadchy.xtra"
    compileSdk = 37
    ndkVersion = "27.1.12297006"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    defaultConfig {
        applicationId = "com.github.andreyasadchy.xtra"
        // GeckoView 150's AAR manifest requires API 26.
        minSdk = 26
        externalNativeBuild.cmake.arguments += "-DANDROID_STL=c++_static"
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = applicationVersionCode
        versionName = applicationVersionName
        manifestPlaceholders["xtraBuildNumber"] = applicationBuildNumber
        buildConfigField("boolean", "PERF_DIAGNOSTICS", "false")
        manifestPlaceholders["profileableByShell"] = "false"
        buildConfigField(
            "String",
            "TWITCH_PUBLIC_CLIENT_ID",
            "\"${twitchPublicClientId.replace("\\", "\\\\").replace("\"", "\\\"")}\"",
        )
    }

    buildTypes {
        debug {
            // An explicit universal build overrides a developer's inherited ABI preference.
            providers.gradleProperty("xtraDebugAbi").orNull
                ?.takeUnless { it == "universal" }
                ?.let { ndk.abiFilters.add(it) }
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-DEBUG"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "PERF_DIAGNOSTICS", "true")
        }
        release {
            isShrinkResources = true
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
        create("perf") {
            initWith(getByName("release"))
            applicationIdSuffix = ".perf"
            versionNameSuffix = "-PERF"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "PERF_DIAGNOSTICS", "true")
            manifestPlaceholders["profileableByShell"] = "true"
        }
    }
    buildFeatures {
        buildConfig = true
        viewBinding = true
    }
    androidResources {
        generateLocaleConfig = true
    }
    bundle {
        language {
            enableSplit = false
        }
    }
    splits {
        abi {
            // Release distribution uses standalone ABI APKs; keep debug/perf APKs universal.
            isEnable = releaseAbiSplitsRequested
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = !releaseAbiSplitsRequested
        }
    }
    lint {
        // Existing findings are recorded in lint-baseline.xml; only new issues fail the build.
        baseline = file("lint-baseline.xml")
        abortOnError = true
        // CI gates on errors. Keep the full warning reports for local lint runs.
        if (providers.gradleProperty("xtraLintErrorsOnly").orNull == "true") {
            ignoreWarnings = true
            htmlReport = false
            xmlReport = false
            textReport = true
        }
        // Stylistic, dependency-freshness and translation-coverage checks are tracked elsewhere
        // (check-resources.py, Dependabot) and would only add noise here.
        disable += setOf(
            "MissingTranslation", "UnusedResources", "Untranslatable", "UseKtx", "TypographyEllipsis",
            "PluralsCandidate", "ObsoleteSdkInt", "NewerVersionAvailable", "GradleDependency",
            "UseTomlInstead", "AndroidGradlePluginVersion", "UseCompatTextViewDrawableXml", "UseAppTint",
            "Overdraw", "UnusedAttribute",
        )
    }
    testOptions {
        // LiveCaptionManager's worker tests exercise framework calls that are no-ops on the JVM.
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        // Commons Compress brings phonetic spelling dictionaries. We only read tar/bzip2 models.
        resources.excludes += "org/apache/commons/codec/language/**"
        // Store aligned DEX so ART can map code directly from the APK on cold launch.
        dex.useLegacyPackaging = false
        jniLibs {
            useLegacyPackaging = true
            excludes.addAll(listOf(
                // Captions use Sherpa's JNI binding, which links directly to libonnxruntime.
                "lib/*/libsherpa-onnx-c-api.so",
                "lib/*/libsherpa-onnx-cxx-api.so",
                "lib/x86/libtranslate_jni.so",
                "lib/x86/liblanguage_id_l2c_jni.so",
                "lib/x86_64/libtranslate_jni.so",
                "lib/x86_64/liblanguage_id_l2c_jni.so",
                "lib/armeabi-v7a/libtranslate_jni.so",
                "lib/armeabi-v7a/liblanguage_id_l2c_jni.so",
            ))
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
    arg("room.incremental", "true")
}

val printVersionName = applicationVersionName
val printVersionCode = defaultVersionCode
abstract class PrintVersionInfoTask : DefaultTask() {
    @get:Input
    abstract val versionName: Property<String>

    @get:Input
    abstract val versionCode: Property<Int>

    @TaskAction
    fun printVersionInfo() {
        println("${versionName.get()} ${versionCode.get()}")
    }
}

@CacheableTask
abstract class WriteReleaseMetadataTask : DefaultTask() {
    @get:Input
    abstract val versionName: Property<String>

    @get:Input
    abstract val versionCode: Property<Int>

    @get:Input
    abstract val buildNumber: Property<Int>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun writeMetadata() {
        val metadata = mapOf(
            "versionName" to versionName.get(),
            "versionCode" to versionCode.get(),
            "buildNumber" to buildNumber.get(),
        )
        val file = outputFile.get().asFile
        file.parentFile.mkdirs()
        file.writeText(JsonOutput.toJson(metadata) + "\n")
    }
}

tasks.register<PrintVersionInfoTask>("printVersionInfo") {
    versionName.set(printVersionName)
    versionCode.set(printVersionCode)
}

tasks.register<WriteReleaseMetadataTask>("writeReleaseMetadata") {
    versionName.set(applicationVersionName)
    versionCode.set(applicationVersionCode)
    buildNumber.set(applicationBuildNumber)
    outputFile.set(layout.buildDirectory.file("outputs/xtra-release-metadata.json"))
}

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    testLogging {
        events("failed", "skipped")
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation(libs.coroutines.test)
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")

    compileOnly("com.google.j2objc:j2objc-annotations:3.0.0") // OkHttpDataSource SettableFuture
    implementation("com.google.mlkit:language-id:17.0.6")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:genai-speech-recognition:1.0.0-alpha1")

    implementation(libs.material)
    implementation(libs.markwon.core)
    implementation(libs.markwon.linkify)

    implementation(libs.activity)
    implementation(libs.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.coordinatorlayout)
    implementation(libs.core)
    implementation(libs.fragment.ktx)
    if (customGeckoViewAar != null) {
        implementation(files(customGeckoViewAar))
        // A local AAR has no Maven metadata, so declare GeckoView's runtime
        // dependencies explicitly. The stock Maven dependency supplies these
        // transitively when no custom AAR is selected.
        implementation("androidx.collection:collection:1.6.0")
        implementation("androidx.lifecycle:lifecycle-process:2.11.0")
        implementation("com.google.android.gms:play-services-fido:21.2.0")
        implementation("org.yaml:snakeyaml:2.2")
    } else {
        implementation(libs.geckoview)
    }
    implementation(libs.lifecycle.service)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.navigation.fragment)
    implementation(libs.navigation.ui)
    implementation(libs.paging.runtime)
    implementation(libs.preference.ktx)
    implementation(libs.recyclerview)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.room.paging)
    implementation(libs.slidingpanelayout)
    implementation(libs.swiperefreshlayout)
    implementation(libs.viewpager2)
    implementation(libs.work.runtime)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.conscrypt)
    implementation(libs.serialization.json)
    implementation(libs.apollo.api)
    implementation("org.apache.commons:commons-compress:1.27.1")

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.cast)
    implementation(libs.media3.transformer)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    // The JitPack root module also pulls in the JVM API and desktop native libraries.
    val captionAar = providers.gradleProperty("xtraSherpaAar").orNull
    if (captionAar == null) {
        implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v1.13.6")
    } else {
        require(file(captionAar).isFile) { "Missing candidate Sherpa AAR" }
        implementation(files(captionAar))
    }

    implementation(libs.coil)
    implementation(libs.coil.gif)
    implementation(libs.coil.okhttp)

    implementation(libs.glide)
    ksp(libs.glide.ksp)
    implementation(libs.glide.okhttp)
    implementation(libs.glide.webpdecoder)

    implementation(libs.coroutines)
    implementation("com.google.android.gms:play-services-oss-licenses:17.3.0")
}

apollo {
    @Suppress("ApolloEndpointNotConfigured")
    service("service") {
        packageName.set("com.github.andreyasadchy.xtra.graphql")
        mapScalarToKotlinString("Cursor")
    }
}
