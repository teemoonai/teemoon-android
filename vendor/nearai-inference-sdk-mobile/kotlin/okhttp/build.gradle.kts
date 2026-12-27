// An optional transport on OkHttp, for apps that already ship it (the maintainer's call, 2026-12-22). The SDK's default stays
// UrlConnectionTransport, which needs no dependency; nothing in :sdk, :testing or the AAR depends on this module.
plugins {
    kotlin("jvm")
}

group = "ai.teemoon.nearai"
version = "0.0.0"
base { archivesName.set("inference-sdk-okhttp") }

// The artifact is built against OkHttp 4.12.0, the oldest line it supports. The one source also compiles and passes its tests
// against OkHttp 5, which apps are on: CI builds and tests this module a second time with -PokhttpVersion=5.5.0. Both versions
// are pinned by checksum (gradle/verification-metadata.xml), so any other value fails dependency verification.
val okhttpVersion = providers.gradleProperty("okhttpVersion").getOrElse("4.12.0")

dependencies {
    api(project(":sdk"))
    // Pinned by exact version: it carries every byte the SDK sends when an app chooses it. Bump only through review. `api`,
    // because the transport's constructor takes the app's OkHttpClient.
    api("com.squareup.okhttp3:okhttp:$okhttpVersion")
    testImplementation(project(":testing"))
    testImplementation(kotlin("test"))
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    // Every public declaration says so, and its type (the maintainer's call, 2026-12-22).
    explicitApi()
    // The public API is written to api/ and compared in CI: ./gradlew :okhttp:checkKotlinAbi; after an intended change, :okhttp:updateKotlinAbi.
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
