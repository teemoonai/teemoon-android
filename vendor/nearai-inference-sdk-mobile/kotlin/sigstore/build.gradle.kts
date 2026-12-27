// Sigstore bundles, verified offline: a module of its own that knows nothing of the SDK (README.md here; the maintainer's
// call, 2026-12-24). The SDK depends on it, and its AAR carries it, so an app that has the SDK can use it as it is.
plugins {
    kotlin("jvm")
}

group = "ai.teemoon.sigstore"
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

kotlin {
    explicitApi()
    // The public API is written to api/ and compared in CI: ./gradlew :sigstore:checkKotlinAbi; after an intended change, :sigstore:updateKotlinAbi.
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// The maintainers' own tests, where their folder is.
sourceSets.test { kotlin.srcDir(rootDir.parentFile.resolve("workbench/kotlin/sigstore")) }

tasks.test {
    useJUnitPlatform()
    // The bundles and the shared cases are the repository's; moved out of it, the module takes the four folders along (README.md).
    val fixtures = rootDir.parentFile
    systemProperty("fixtures.root", fixtures.absolutePath)
    for (path in listOf("verifier-fixtures/derived/provenance", "verifier-fixtures/sigstore-root-signing", "verifier-fixtures/derived/sigstore", "verifier-fixtures/derived/sigstore-timestamps", "verifier-fixtures/derived/sigstore-updates", "test-fixtures/provenance", "verifier-fixtures/high-level/cases", "swift/Packages/SigstoreBundleVerification/Fixtures/signers", "swift/Packages/SigstoreBundleVerification/Fixtures/platform-crypto")) {
        inputs.dir(fixtures.resolve(path))
    }
    inputs.file("README.md")
    System.getenv("CROSS_CHECK_HIGH_LEVEL_OUT")?.let { environment("CROSS_CHECK_HIGH_LEVEL_OUT", it) }
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// For workbench/tools/tuf-conformance/run.sh, which runs a client of the test sources in a process of its own.
val testClasspath = sourceSets.test.get().runtimeClasspath
tasks.register("printTestClasspath") {
    dependsOn("testClasses", "classes")
    doLast { println(testClasspath.asPath) }
}
