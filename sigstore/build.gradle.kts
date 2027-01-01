// Sigstore bundles, verified offline (ai.near.sigstore): the vendored vendor/nearai-inference-sdk-mobile/kotlin/sigstore, compiled here as it is,
// against this app's versions. It opens no connection of its own. In the app two files of :confidential name it: ProvenanceVerifier.kt, and SigstoreKeys.kt,
// which gives it the file and the connection for Sigstore's current keys. Its own suite runs here too.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

val sdk = rootProject.file("vendor/nearai-inference-sdk-mobile")

dependencies {
    implementation(libs.bouncycastle)
    // the updater's turns and time limits, at the version the module names
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinx.serialization.json)
}

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

val sharedSources = tasks.register<Copy>("sharedSources") {
    from(sdk.resolve("kotlin/sdk/src/main/kotlin/ai/near/inference")) { include("json/GoJson.kt", "json/RawJson.kt", "crypto/Bytes.kt") }
    into(layout.buildDirectory.dir("generated/shared"))
    filter { line -> if (line.startsWith("package ")) "package ai.near.sigstore.shared" else line }
}
sourceSets.main { kotlin.srcDir(sharedSources) }

kotlin {
    sourceSets.named("main") { kotlin.srcDir(sdk.resolve("kotlin/sigstore/src/main/kotlin")) }
    sourceSets.named("test") { kotlin.srcDir(sdk.resolve("kotlin/sigstore/src/test/kotlin")) }
}

tasks.test {
    useJUnitPlatform()
    workingDir = sdk.resolve("kotlin/sigstore")   // ReadmeAndJavaTest reads the module's README
    systemProperty("fixtures.root", sdk.absolutePath)
    // the bundles and the shared cases the module's tests read, so a re-vendoring runs them again
    inputs.dir(sdk.resolve("test-fixtures"))
    inputs.file(sdk.resolve("kotlin/sigstore/README.md"))
}

// The SDK's Android API scan on this library's jar and the Bouncy Castle classes it reaches, against the app's minSdk, as :nearai-sdk scans its own: a class that references an API above minSdk fails to link on an older
// phone, and every check there with it. Before this module's tests, so `./gradlew test` holds it.
val androidApiScan = tasks.register<Exec>("androidApiScan") {
    val script = sdk.resolve("kotlin/scripts/android-api-scan.py")
    val jar = tasks.named<Jar>("jar").flatMap { it.archiveFile }
    val libs: FileCollection = configurations.getByName("runtimeClasspath").filter { it.name.startsWith("bcprov-") }
    val appMinSdk = Regex("""minSdk = (\d+)""").find(rootProject.file("app/build.gradle.kts").readText())!!.groupValues[1]
    val sdkDir = (rootProject.file("local.properties").takeIf { it.exists() }?.readLines()?.firstOrNull { it.startsWith("sdk.dir=") }?.removePrefix("sdk.dir=")
        ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT"))?.let(::File)
    val apiVersions = sdkDir?.resolve("platforms")?.listFiles()?.sortedBy { it.name }?.map { it.resolve("data/api-versions.xml") }?.lastOrNull { it.exists() }
    inputs.file(jar); inputs.files(libs); inputs.file(script); inputs.property("minSdk", appMinSdk)
    apiVersions?.let { inputs.file(it) }
    val done = layout.buildDirectory.file("api-scan/done")
    outputs.file(done)
    val onCi = providers.environmentVariable("CI").orNull == "true"
    onlyIf("an Android SDK with api-versions.xml (required on CI)") { apiVersions != null || onCi }
    doFirst {
        if (apiVersions == null) throw GradleException("no platforms/*/data/api-versions.xml under the Android SDK: the API scan cannot run on CI")
        check(libs.files.size == 1) { "Bouncy Castle is not on the module's runtime classpath: update this task" }
        commandLine(listOf("python3", "-I", script.path, "--min-sdk", appMinSdk, "--api-versions", apiVersions.path, "--jar", jar.get().asFile.path) + libs.flatMap { listOf("--lib", it.path) })
    }
    doLast { done.get().asFile.writeText("") }
}
tasks.named("test") { dependsOn(androidApiScan) }

// Vendored sources, compiled as they are: the SDK's own build (Kotlin 2.5) holds them to its rules, and this build's compiler warns about
// other things.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach { compilerOptions { allWarningsAsErrors.set(false) } }
