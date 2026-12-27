// The verifier core (ai.teemoon.nearai:inference-sdk-verifier): the engine (JsSandboxEngine, over a sandbox seam), the verifiers, and the pinned glue (engine-glue/) and modules (wasm/) as
// resources. `android/` packages the same jar as an Android library (AAR) with the seam over Jetpack JavaScriptEngine. The tests run
// here, the modules under `node` through the same engine (NodeEngine, src/testFixtures). No code is generated from the modules.
import java.security.MessageDigest

plugins {
    `java-test-fixtures`
    kotlin("jvm")
    kotlin("plugin.serialization")
}

group = "ai.teemoon.nearai"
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
    // Every public declaration says so, and its type (the maintainer's call, 2026-12-22).
    explicitApi()
    // The public API is written to api/ and compared in CI: ./gradlew checkKotlinAbi; after an intended change, updateKotlinAbi.
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation()
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

val wasmDir = rootDir.parentFile.resolve("wasm")
val shipped = layout.buildDirectory.dir("generated/modules")

val glueDir = rootDir.parentFile.resolve("engine-glue")

// Copies the two pinned modules, the pinned glue and the self-test requests into the library's resources, where the engine reads them. Refuses to run unless
// each file's SHA-256 matches its list (wasm/SHA256SUMS, engine-glue/SHA256SUMS). The engine checks the same pins again at run time,
// on the bytes it hands over.
val shipModules by tasks.registering {
    // the glue, and the engine's six self-test requests (workbench/tools/make-self-test-vectors.py writes them and their pins)
    val selfTest = listOf("verify-turin-embedded.snp", "verify-turin-tampered.snp", "deploy-v2.snp", "deploy-v2-tampered.snp", "verify.dcap", "verify-tampered.dcap").map { "self-test/$it.json" }
    val sources = listOf(wasmDir to listOf("snp-tdx-verifier.wasm", "dcap.wasm"), glueDir to listOf("verifier-glue.js") + selfTest)
    inputs.files(sources.flatMap { (dir, files) -> files.map { dir.resolve(it) } + dir.resolve("SHA256SUMS") })
    outputs.dir(shipped)
    doLast {
        val out = shipped.get().asFile.resolve("ai/teemoon/nearai/verifier")
        shipped.get().asFile.deleteRecursively()
        out.mkdirs()
        for ((dir, files) in sources) {
            val pins = dir.resolve("SHA256SUMS").readLines().filter { it.isNotBlank() }
                .associate { line -> line.split(Regex(" +")).let { it[1] to it[0] } }
            for (file in files) {
                val bytes = dir.resolve(file).readBytes()
                val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                check(actual == pins[file]) { "$file does not match ${dir.name}/SHA256SUMS: $actual" }
                out.resolve(file).apply { parentFile.mkdirs() }.writeBytes(bytes)
            }
        }
    }
}

sourceSets.main { resources.srcDir(files(shipped).builtBy(shipModules)) }

// The cross-check's requests, for the reply-hash test (NodeGlueTest).
val crossCheckRequests by tasks.registering(Exec::class) {
    val out = layout.buildDirectory.dir("cross-check/requests")
    // built again whenever the script or a fixture it reads changes
    inputs.file(rootDir.parentFile.resolve("verifier-fixtures/requests/make-requests.py"))
    inputs.dir(rootDir.parentFile.resolve("test-fixtures"))
    inputs.dir(rootDir.parentFile.resolve("verifier-fixtures"))
    outputs.dir(out)
    doFirst { out.get().asFile.deleteRecursively() }
    commandLine("python3", rootDir.parentFile.resolve("verifier-fixtures/requests/make-requests.py").path, out.get().asFile.path)
}

// The maintainers' own tests, where their folder is.
sourceSets.test { kotlin.srcDir(rootDir.parentFile.resolve("workbench/kotlin/verifier")) }

tasks.test {
    useJUnitPlatform()
    dependsOn(crossCheckRequests)
    systemProperty("repo.root", rootDir.parentFile.absolutePath)
    systemProperty("verifier.crossCheckRequests", layout.buildDirectory.dir("cross-check/requests").get().asFile.path)
    // node 22 or newer runs the glue and the modules (NodeEngine); without it the tests fail with its message, never skip
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
