// The shared SDK's OkHttp transport (vendor/nearai-inference-sdk-mobile/kotlin/okhttp), compiled here as it is against this app's
// OkHttp (5.5.0; the SDK's own build has 4.12.0), with the SDK's own transport suite run on it. docs/SDK_ADOPTION.md section 9.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

val sdk = rootProject.file("vendor/nearai-inference-sdk-mobile")

dependencies {
    api(project(":nearai-sdk"))
    api(libs.okhttp)
    testImplementation(project(":nearai-sdk-testing"))
    testImplementation(kotlin("test"))
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

kotlin {
    sourceSets.named("main") { kotlin.srcDir(sdk.resolve("kotlin/okhttp/src/main/kotlin")) }
    sourceSets.named("test") { kotlin.srcDir(sdk.resolve("kotlin/okhttp/src/test/kotlin")) }
}

tasks.test { useJUnitPlatform() }
// Vendored sources, compiled as they are: the SDK's own build (Kotlin 2.5) holds them to its rules, and this build's compiler warns about
// other things.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach { compilerOptions { allWarningsAsErrors.set(false) } }
