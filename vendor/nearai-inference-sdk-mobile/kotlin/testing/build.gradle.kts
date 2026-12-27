// Test support for the SDK and for apps' own tests: FixtureTransport, BlockingTransport,
// FixedClock, and TransportConformance with a local TLS server. Never a dependency of the SDK.
plugins {
    kotlin("jvm")
}

group = "ai.teemoon.nearai"
version = "0.0.0"
base { archivesName.set("inference-sdk-testing") }

dependencies {
    api(project(":sdk"))
    testImplementation(kotlin("test"))
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    // Every public declaration says so, and its type (the maintainer's call, 2026-12-22).
    explicitApi()
    // The public API is written to api/ and compared in CI: ./gradlew checkKotlinAbi; after an intended change, updateKotlinAbi.
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // The SDK's clock is opt-in for apps (SdkClockApi); this module is why it is visible at all: it supplies FixedClock.
        optIn.add("ai.teemoon.nearai.SdkClockApi")
    }
}

// The maintainers' own tests, where their folder is.
sourceSets.test { kotlin.srcDir(rootDir.parentFile.resolve("workbench/kotlin/testing")) }

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// The conformance server once more on a JVM whose loopback address is `::1`, as Android's is: the
// server must still listen on the 127.0.0.1 its URLs name (LocalTestServerTest).
val testPreferringIpv6 by tasks.registering(Test::class) {
    description = "LocalTestServerTest with java.net.preferIPv6Addresses=true"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform()
    systemProperty("java.net.preferIPv6Addresses", "true")
    filter { includeTestsMatching("*LocalTestServerTest") }
    testLogging { events("passed", "failed", "skipped") }
}
tasks.test { dependsOn(testPreferringIpv6) }
