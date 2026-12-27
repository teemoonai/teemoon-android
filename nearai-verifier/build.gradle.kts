// near.ai's own hardware verifiers, on the phone: the vendored SDK's Kotlin core, built here from
// vendor/nearai-inference-sdk-mobile/kotlin/verifier. It packages near.ai's two upstream WebAssembly modules (snp-tdx-verifier.wasm,
// dcap.wasm), byte for byte what near.ai's SDKs ship, with the SDK's pinned JavaScript glue (verifier-glue.js) and the engine's
// self-test requests. The modules run in V8: on the phone in Jetpack JavaScriptEngine (:nearai-verifier-android, the SDK's
// android/ adapter), in this module's tests under `node` through the same engine (NodeEngine, the SDK's test fixtures). Design:
// docs/JSENGINE_VERIFIER_DESIGN.md. No code is generated from the modules: they are resources.
//
// Pins, twice:
//  - build time: shipModules refuses to copy a module whose SHA-256 is not the one in the vendored wasm/SHA256SUMS, AND the one
//    this file names below (so a re-vendor that changes a module and its SHA256SUMS together still fails here until this file is
//    reviewed). tools/check_verifier_assets.py holds the packaged APK/AAB to the same pins, with the glue and self-test requests.
//    The glue and the six self-test requests (engine-glue/) are copied the same way, held to the vendored engine-glue/SHA256SUMS.
//  - run time: the engine hashes the shipped .wasm resource and refuses to hand over anything but the pin (VerifierModule.checkPin),
//    and does the same for the glue (VerifierGlue.SHA256) and each self-test request.
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

plugins {
    `java-test-fixtures`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

val sdk = rootProject.file("vendor/nearai-inference-sdk-mobile")
val wasmDir = sdk.resolve("wasm")
val glueDir = sdk.resolve("engine-glue")
val shipped = layout.buildDirectory.dir("generated/modules")

/** The pins this build accepts: the same values as the vendored wasm/SHA256SUMS and the SDK's VerifierModule. */
val reviewedPins = mapOf(
    "snp-tdx-verifier.wasm" to "8530ddabda45fe16136783576d2510f93042fba938acda8abfbb640ad6842bc3",
    "dcap.wasm" to "754c950896785f37bc64a50f84da5f3dbccd1675cea3f1d9386c1036f8e1b65e",
)

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testFixturesImplementation(libs.kotlinx.serialization.json)
    // the SDK's own test support, in its fixtures
    testFixturesImplementation(kotlin("test"))
    // the vendored SDK's own suite, run here against this build of it: upstream's fixtures, the engine rules, the public surface
    testImplementation(kotlin("test"))
    testImplementation(kotlin("reflect"))
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

/** The pinned glue and the engine's six self-test requests, as the SDK's own build ships them. */
val glueFiles = listOf("verifier-glue.js") + listOf("verify-turin-embedded.snp", "verify-turin-tampered.snp", "deploy-v2.snp", "deploy-v2-tampered.snp",
    "verify.dcap", "verify-tampered.dcap").map { "self-test/$it.json" }

/** The two pinned modules, the glue and the self-test requests, copied into the library's resources only when every pin holds. */
val shipModules = tasks.register("shipModules") {
    // locals, not script properties: the configuration cache cannot serialize a reference to the script
    val wasmDir = wasmDir
    val glueDir = glueDir
    val glueFiles = glueFiles
    val shipped = shipped
    val reviewedPins = reviewedPins
    inputs.files(reviewedPins.keys.map { wasmDir.resolve(it) } + wasmDir.resolve("SHA256SUMS"))
    inputs.files(glueFiles.map { glueDir.resolve(it) } + glueDir.resolve("SHA256SUMS"))
    inputs.property("reviewedPins", reviewedPins)
    outputs.dir(shipped)
    doLast {
        fun pinsOf(dir: File) = dir.resolve("SHA256SUMS").readLines().filter { it.isNotBlank() }
            .associate { line -> line.split(Regex(" +")).let { it[1] to it[0] } }
        fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val pins = pinsOf(wasmDir)
        val gluePins = pinsOf(glueDir)
        val out = shipped.get().asFile.resolve("ai/teemoon/nearai/verifier")
        shipped.get().asFile.deleteRecursively()
        out.mkdirs()
        for (file in reviewedPins.keys) {
            val bytes = wasmDir.resolve(file).readBytes()
            val actual = sha256(bytes)
            check(actual == pins[file]) { "$file does not match the vendored wasm/SHA256SUMS: $actual" }
            check(actual == reviewedPins[file]) { "$file is not the reviewed pin in nearai-verifier/build.gradle.kts: $actual" }
            out.resolve(file).writeBytes(bytes)
        }
        for (file in glueFiles) {
            val bytes = glueDir.resolve(file).readBytes()
            check(sha256(bytes) == gluePins[file]) { "$file does not match the vendored engine-glue/SHA256SUMS: ${sha256(bytes)}" }
            out.resolve(file).apply { parentFile.mkdirs() }.writeBytes(bytes)
        }
    }
}

kotlin {
    sourceSets.named("main") { kotlin.srcDir(sdk.resolve("kotlin/verifier/src/main/kotlin")) }
    sourceSets.named("test") { kotlin.srcDir(sdk.resolve("kotlin/verifier/src/test/kotlin")) }
    // NodeEngine: the SDK's engine over `node`, for this module's tests and :confidential's
    sourceSets.named("testFixtures") { kotlin.srcDir(sdk.resolve("kotlin/verifier/src/testFixtures/kotlin")) }
}
sourceSets.main {
    resources.srcDir(files(shipped).builtBy(shipModules))
}
sourceSets.test { java.srcDir(sdk.resolve("kotlin/verifier/src/test/java")) }
sourceSets.testFixtures { resources.srcDir(sdk.resolve("kotlin/verifier/src/testFixtures/resources")) }

/** The cross-check's requests (the SDK's verifier-fixtures/requests/make-requests.py), written from the vendored fixtures. */
val crossCheckRequests = tasks.register<Exec>("crossCheckRequests") {
    val script = sdk.resolve("verifier-fixtures/requests/make-requests.py")
    val out = layout.buildDirectory.dir("cross-check/requests")
    inputs.file(script)
    inputs.dir(sdk.resolve("verifier-fixtures")); inputs.dir(sdk.resolve("test-fixtures"))
    outputs.dir(out)
    doFirst { out.get().asFile.deleteRecursively() }
    commandLine("python3", "-I", script.path, out.get().asFile.path)
}

/**
 * `node` 22 or newer runs the glue and the modules in this module's tests and :confidential's (NodeEngine). It is required: the
 * tests fail with this message when it is missing, they never skip. A tool on the build machine (and CI), not a dependency.
 */
fun requireNode(task: Task) = task.doFirst {
    val node = System.getenv("NODE") ?: "node"
    val version = try {
        ProcessBuilder(node, "--version").redirectErrorStream(true).start().let { p -> p.inputStream.bufferedReader().readText().trim().also { p.waitFor() } }
    } catch (e: Exception) {
        throw GradleException("the verifier tests need node 22 or newer on the PATH (or NODE=/path/to/node), to run near.ai's modules in V8 (#137): $e")
    }
    val major = Regex("""^v(\d+)\.""").find(version)?.groupValues?.get(1)?.toInt()
    if (major == null || major < 22) throw GradleException("the verifier tests need node 22 or newer; found '$version' (#137)")
}

tasks.test {
    useJUnitPlatform()
    // the SDK's tests read upstream's fixtures and the test modules from the vendored tree
    systemProperty("repo.root", sdk.absolutePath)
    dependsOn(crossCheckRequests)
    inputs.dir(crossCheckRequests.map { it.outputs.files.singleFile })
    systemProperty("verifier.crossCheckRequests", layout.buildDirectory.dir("cross-check/requests").get().asFile.path)
    requireNode(this)
}
// The SDK's own build (Kotlin 2.5) lets Java call a constructor whose parameters include a value class with its defaults
// (VerifierLimits' Duration). Under this build's Kotlin (2.4) that needs this flag; without it Java could not write
// `new VerifierLimits()` and the SDK's own JavaSurfaceTest fails. It adds Java-visible boxed overloads only; the SDK's surface tests
// (no internal member visible to Java, what Java app code cannot do) pass with it.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach { compilerOptions { freeCompilerArgs.add("-Xjvm-expose-boxed") } }

// The SDK's Android API scan (vendor/.../ci/android-api-scan.py), on this library's jar as an AAR's classes.jar, against the app's
// minSdk and the SDK platform's api-versions.xml. A class that references an API above minSdk fails to link on an older phone, and
// then every verification there fails (closed). Runs before this module's tests, so `./gradlew test` holds it. On CI (CI=true) a
// missing api-versions.xml fails the task; on a developer's machine with no Android SDK it is skipped, saying so. (Until 's
// JavaScriptEngine change it also scanned Chicory's jars; the library now has no third-party runtime but kotlinx.serialization.)
val androidApiScan = tasks.register<Exec>("androidApiScan") {
    val sdk = sdk   // a local, not the script's: the configuration cache cannot serialize the script
    val jar = tasks.named<Jar>("jar").flatMap { it.archiveFile }
    val aar = layout.buildDirectory.file("api-scan/nearai-verifier.aar")
    val script = sdk.resolve("ci/android-api-scan.py")
    // the app's own minSdk, read from its build file: one source
    val appMinSdk = Regex("""minSdk = (\d+)""").find(rootProject.file("app/build.gradle.kts").readText())!!.groupValues[1]
    val sdkDir = (rootProject.file("local.properties").takeIf { it.exists() }?.readLines()?.firstOrNull { it.startsWith("sdk.dir=") }?.removePrefix("sdk.dir=")
        ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT"))?.let(::File)
    val apiVersions = sdkDir?.resolve("platforms")?.listFiles()?.sortedBy { it.name }?.map { it.resolve("data/api-versions.xml") }?.lastOrNull { it.exists() }
    inputs.file(jar); inputs.file(script); inputs.property("minSdk", appMinSdk)
    apiVersions?.let { inputs.file(it) }
    outputs.file(aar)
    val onCi = providers.environmentVariable("CI").orNull == "true"
    onlyIf("an Android SDK with api-versions.xml (required on CI)") { apiVersions != null || onCi }
    doFirst {
        if (apiVersions == null) throw GradleException("no platforms/*/data/api-versions.xml under the Android SDK: the API scan cannot run on CI")
        val out = aar.get().asFile
        out.parentFile.mkdirs()
        ZipOutputStream(out.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.jar")); jar.get().asFile.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
        }
        commandLine(listOf("python3", "-I", script.path, "--min-sdk", appMinSdk, "--api-versions", apiVersions!!.path, "--aar", out.path))
    }
}
tasks.named("test") { dependsOn(androidApiScan) }
