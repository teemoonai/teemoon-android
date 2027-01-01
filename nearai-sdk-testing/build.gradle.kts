// The shared SDK's test support (vendor/nearai-inference-sdk-mobile/kotlin/testing): FixtureTransport, FixedClock, the transport
// conformance checks and their local TLS server. On test classpaths only, never in the app.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

val sdk = rootProject.file("vendor/nearai-inference-sdk-mobile")

dependencies {
    api(project(":nearai-sdk"))
    testImplementation(kotlin("test"))
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

kotlin {
    compilerOptions { optIn.add("ai.near.inference.SdkClockApi") }
    sourceSets.named("main") { kotlin.srcDir(sdk.resolve("kotlin/testing/src/main/kotlin")) }
    sourceSets.named("test") { kotlin.srcDir(sdk.resolve("kotlin/testing/src/test/kotlin")) }
}

tasks.test { useJUnitPlatform() }
// Vendored sources, compiled as they are: the SDK's own build (Kotlin 2.5) holds them to its rules, and this build's compiler warns about
// other things.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach { compilerOptions { allWarningsAsErrors.set(false) } }
