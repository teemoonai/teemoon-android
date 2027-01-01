// The verifier core (ai.near:inference-sdk-verifier): the engine (JsSandboxEngine, over a sandbox seam), the verifiers, and the pinned glue (engine-glue/) and modules (go/internal/) as
// resources. `android/` packages the same jar as an Android library (AAR) with the seam over Jetpack JavaScriptEngine. The tests run
// here, the modules under `node` through the same engine (NodeEngine, src/testFixtures). No code is generated from the modules.
import java.security.MessageDigest

plugins {
    `java-test-fixtures`
    kotlin("jvm")
    kotlin("plugin.serialization")
}

group = "ai.near"
version = "0.0.0"
base { archivesName.set("inference-sdk-verifier") }

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    testFixturesImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    testFixturesImplementation(kotlin("test"))
    testImplementation(kotlin("test"))
    testImplementation(kotlin("reflect"))
}

// Build with JDK 17 or later; the classes target Java 17, which Android's D8 accepts.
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
    }
}

val repo = rootDir.parentFile
val shipped = layout.buildDirectory.dir("generated/modules")

// Copies the two verifier modules of the Go SDK, the engine's JavaScript and its self-test requests into the library's resources.
// Fails unless each file's SHA-256 is the one in engine-glue/SHA256SUMS. The engine checks the same pins again at run time, on the
// bytes it hands over.
val shipModules by tasks.registering {
    val pinFile = rootDir.resolve("engine-glue/SHA256SUMS")
    val selfTest = listOf("verify-turin-embedded.snp", "verify-turin-tampered.snp", "deploy-v2.snp", "deploy-v2-tampered.snp", "verify.dcap", "verify-tampered.dcap")
    val sources = mapOf(
        "snp-tdx-verifier.wasm" to repo.resolve("go/internal/snp_tdx_verifier/snp-tdx-verifier.wasm"),
        "dcap.wasm" to repo.resolve("go/internal/dcap/dcap.wasm"),
        "verifier-glue.js" to rootDir.resolve("engine-glue/verifier-glue.js"),
    ) + selfTest.associate { "self-test/$it.json" to repo.resolve("test-fixtures/mobile/self-test/$it.json") }
    inputs.files(sources.values + pinFile)
    outputs.dir(shipped)
    doLast {
        val out = shipped.get().asFile.resolve("ai/near/inference/verifier")
        shipped.get().asFile.deleteRecursively()
        val pins = pinFile.readLines().filter { it.isNotBlank() }.associate { line -> line.split(Regex(" +")).let { it[1] to it[0] } }
        for ((name, file) in sources) {
            val bytes = file.readBytes()
            val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            check(actual == pins[name]) { "$name does not match engine-glue/SHA256SUMS: $actual" }
            out.resolve(name).apply { parentFile.mkdirs() }.writeBytes(bytes)
        }
    }
}

sourceSets.main { resources.srcDir(files(shipped).builtBy(shipModules)) }

tasks.test {
    useJUnitPlatform()
    systemProperty("repo.root", repo.absolutePath)
    // node 22 or newer runs the glue and the modules (NodeEngine); without it the tests fail with its message, never skip
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
