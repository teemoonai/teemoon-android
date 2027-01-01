// The high-level layer: errors, environment, transports, caches, retry.
// Package ai.near.inference. It re-exports the verifier core (`api`), and reaches it only through its public API.
plugins {
    kotlin("jvm")
}

group = "ai.near"
version = "0.0.0"
base { archivesName.set("inference-sdk") }

dependencies {
    // The verifier core, re-exported: an app that adds the SDK gets the loaders too.
    api(project(":verifier"))
    // Suspend APIs. The verifier core stays blocking and dependency-free.
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    // Image provenance. Not re-exported: no type of it is in the SDK's API.
    implementation(project(":sigstore"))
    // Curve25519, secp256k1, ChaCha20-Poly1305 and Keccak-256 for receipts, E2EE and OHTTP. The JCA has
    // no secp256k1 (removed in JDK 16) or Keccak anywhere, and no Ed25519, X25519 or ChaCha20-Poly1305
    // on Android below API 33/28; Bouncy Castle's lightweight API is the maintained library that covers
    // all of them on every supported platform. Not re-exported: no Bouncy Castle type is in the SDK's API.
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    // The events of a Compose file whose images are checked: read by a library, as the other SDKs read it. Exact version:
    // the refusals in front of it (ComposeYaml) were tried against it. Bump only with a new trial.
    implementation("org.snakeyaml:snakeyaml-engine:3.2")
    // NVIDIA's token: its form, the ES384 signature and the times, as the other SDKs give it to a JWT library. Exact version; the rules in front of it
    // were tried against this one, so bump only with the trial. It needs no other library: what its POM names is optional.
    implementation("com.nimbusds:nimbus-jose-jwt:10.11.1")
    testImplementation(project(":testing"))
    // A real engine for the JVM tests: the core's engine over node (TestEngines). Test fixtures are never published.
    testImplementation(testFixtures(project(":verifier")))
    testImplementation(kotlin("test"))
    // JavaSurfaceTest reads Kotlin visibility, which the JVM does not have.
    testImplementation(kotlin("reflect"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    // Every public declaration says so, and its type.
    explicitApi()
    // The public API is written to api/ and compared in CI: ./gradlew checkKotlinAbi; after an intended change, updateKotlinAbi.
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // The SDK's clock is opt-in for apps (SdkClockApi); the SDK itself and its tests use it throughout.
        optIn.add("ai.near.inference.SdkClockApi")
    }
}

// The live tests, each off without its environment variable.
sourceSets.test { kotlin.srcDir(rootDir.resolve("e2e")) }
// CryptoTest reads its vectors as a resource, because it also runs on a device.
sourceSets.test { resources.srcDir(rootDir.parentFile.resolve("test-fixtures/mobile/vectors")) }

tasks.test {
    useJUnitPlatform()
    // A live run always asks the service again.
    outputs.upToDateWhen { System.getenv("NEARAI_LIVE").isNullOrEmpty() }
    systemProperty("repo.root", rootDir.parentFile.absolutePath)
    // node 22 or newer runs the pinned modules (TestEngines); without it the tests fail with its message, never skip
    // ReadmeTestNamesTest, ReadmeExamplesTest and SdkEnvironmentTest read these, so a change to any runs the tests again
    for (path in listOf("kotlin/README.md", "kotlin/docs/verification-guide.md", "kotlin/docs/api-reference.md", "examples/example-kotlin/src/test/kotlin/ReadmeExamples.kt")) {
        inputs.file(rootDir.parentFile.resolve(path))
    }
    inputs.dir(rootDir.parentFile.resolve("test-fixtures/mobile/cases"))
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
