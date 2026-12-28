plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.apollo)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    api(libs.apollo.api)
}

apollo {
    @Suppress("ApolloEndpointNotConfigured")
    service("service") {
        packageName.set("com.github.andreyasadchy.xtra.graphql")
        mapScalarToKotlinString("Cursor")
    }
}
