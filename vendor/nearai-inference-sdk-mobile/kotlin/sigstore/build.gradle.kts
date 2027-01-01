// Sigstore bundles, verified offline: a module of its own that knows nothing of the SDK (README.md here). The SDK depends on it, and its AAR carries it, so an app that has the SDK can use it as it is.
plugins {
    kotlin("jvm")
}

group = "ai.near"
version = "0.0.0"
base { archivesName.set("sigstore-bundle-verification") }

dependencies {
    // ECDSA over P-256 and P-384: every field, point and signature operation. Exact version, the SDK's; bump only through
    // review. Not re-exported: no Bouncy Castle type is in the public API.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    // The updater's turns and time limits. Exact version, the SDK's. No type of it is in the public API.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// The JSON reader and the hex and hash helpers are the SDK's files, compiled here a second time under a package of this module: Kotlin's
// `internal` ends at a module, and a module for them would be public API and one more thing to publish.
val shared = tasks.register<Copy>("sharedSources") {
    from(rootDir.resolve("sdk/src/main/kotlin/ai/near/inference")) { include("json/GoJson.kt", "json/RawJson.kt", "crypto/Bytes.kt") }
    into(layout.buildDirectory.dir("generated/shared"))
    filter { line -> if (line.startsWith("package ")) "package ai.near.sigstore.shared" else line }
}
sourceSets.main { kotlin.srcDir(shared) }

kotlin {
    explicitApi()
    // The public API is written to api/ and compared in CI: ./gradlew :sigstore:checkKotlinAbi; after an intended change, :sigstore:updateKotlinAbi.
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}


tasks.test {
    useJUnitPlatform()
    // The bundles and the shared cases are the repository's; moved out of it, the module takes the folders along (README.md).
    val fixtures = rootDir.parentFile
    systemProperty("fixtures.root", fixtures.absolutePath)
    for (path in listOf("test-fixtures/mobile/derived/provenance", "test-fixtures/mobile/sigstore-root-signing", "test-fixtures/mobile/derived/sigstore", "test-fixtures/mobile/derived/sigstore-timestamps", "test-fixtures/mobile/derived/sigstore-updates", "test-fixtures/provenance", "test-fixtures/mobile/cases", "test-fixtures/mobile/signers", "test-fixtures/mobile/platform-crypto")) {
        inputs.dir(fixtures.resolve(path))
    }
    inputs.file("README.md")
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
