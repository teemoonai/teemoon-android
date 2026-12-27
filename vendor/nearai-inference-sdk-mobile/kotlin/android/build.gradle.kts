// The Android library (AAR): the JVM core's jar (the engine, the verifiers, the pinned glue and modules), the high-level SDK's jar
// (the inference client and everything under it), the engine's seam over Jetpack JavaScriptEngine (src/main/kotlin,
// AndroidSandboxConnector) and the Android entry point, InferenceClient(context, apiKey, …). The modules run in V8 in WebView's
// sandbox process; nothing is translated or generated from them.
plugins {
    id("com.android.library")
}

android {
    namespace = "ai.teemoon.nearai.verifier.android"
    compileSdk = 36

    defaultConfig {
        // Jetpack JavaScriptEngine's floor is 26; WebView decides the rest at run time (EngineSupport).
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
        // The emulator job's TransportConformance run (.github/workflows/android-conformance.yml).
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    // Every public declaration says so, and its type (the maintainer's call, 2026-12-22).
    explicitApi()
    // The public API of this module's own classes is written to api/ and compared in CI: ./gradlew :android:checkKotlinAbi; after
    // an intended change, :android:updateKotlinAbi. (The two jars inside the AAR have their own dumps, verifier/api and sdk/api.)
    @OptIn(org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation::class)
    abiValidation {
        // The built-in Kotlin of the Android plugin gives the dump no place by default; the same place as the other modules'.
        referenceDumpDir.set(layout.projectDirectory.dir("api"))
    }
}

// :verifier and :sdk are configured first, so their jar tasks and dependency lists exist to be named here.
evaluationDependsOn(":verifier")
evaluationDependsOn(":sdk")
evaluationDependsOn(":sigstore")
val coreJar = project(":verifier").tasks.named<Jar>("jar")
val sdkJar = project(":sdk").tasks.named<Jar>("jar")
// What the SDK verifies image provenance with. In the AAR's libs/, so on the compile class path of an app that has the AAR.
val sigstoreJar = project(":sigstore").tasks.named<Jar>("jar")
// The SDK's own external dependencies, by the configuration it declares them in (see below).
val sdkExternal: Map<String, List<String>> = listOf("api", "implementation").associateWith { name ->
    project(":sdk").configurations.getByName(name).dependencies.filterIsInstance<ExternalModuleDependency>().map { "${it.group}:${it.name}:${it.version}" }
}

dependencies {
    // Local jars are packaged inside the AAR (libs/), so the AAR is the whole library: the verifier core, and the high-level
    // layer (the maintainer's call, 2026-12-22: "engine included, so the AAR carries the high-level layer"). Each is there once;
    // ci/check-aar.py refuses a class or a resource that is packaged twice.
    implementation(files(coreJar.flatMap { it.archiveFile }))
    implementation(files(sdkJar.flatMap { it.archiveFile }))
    implementation(files(sigstoreJar.flatMap { it.archiveFile }))
    // What the SDK's jar needs at run time is not inside it, and a local jar carries no dependency metadata, so the SDK's own
    // external dependencies are repeated here from its build, at its versions: kotlinx-coroutines as `api` (the client's
    // functions suspend and its streams are Flows, so an app compiles against it and must resolve the same version), Bouncy
    // Castle, Nimbus JOSE+JWT and snakeyaml-engine as `implementation` (no type of theirs is in the public API; they only have to be on the app's
    // run-time classpath).
    for ((configuration, notations) in sdkExternal) notations.forEach { add(configuration, it) }
    // Pinned by exact version: it runs trust-path code. Bump only through review.
    implementation("androidx.javascriptengine:javascriptengine:1.0.0")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
}

tasks.named("preBuild") { dependsOn(coreJar, sdkJar, sigstoreJar) }

// The instrumented tests: the verifier engine on a device (AndroidVerifierEngineTest), and TransportConformance, which needs the
// SDK's test support. That is not part of the AAR.
dependencies {
    // :testing brings :sdk, which re-exports :verifier. The AAR already holds both jars, so the two projects are left out
    // here: one copy of the classes and of the pinned resources, the AAR's.
    androidTestImplementation(project(":testing")) {
        exclude(group = "ai.teemoon.nearai", module = "verifier")
        exclude(group = "ai.teemoon.nearai", module = "sdk")
    }
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("junit:junit:4.13.2")
}

// The engine's seam (SandboxConnector, Sandbox, SandboxIsolate) and JsSandboxEngine.create are internal to the core: an app gets the
// engine from AndroidVerifierEngine.create and nothing that evaluates its own JavaScript. This module is the seam's other half, so it
// compiles as the core's friend (the core jar is the exact classpath entry above).
// It is no friend of the SDK's jar: the entry point calls the SDK's public constructor, as an app does.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach { friendPaths.from(coreJar.flatMap { it.archiveFile }) }

// Fails the build if the AAR references an Android API above minSdk (ci/android-api-scan.py, against the SDK's api-versions.xml).
// A class that does not link on an older device fails every call there.
val apiScan by tasks.registering(Exec::class) {
    val aar = layout.buildDirectory.file("outputs/aar/android-release.aar")
    val script = rootDir.parentFile.resolve("ci/android-api-scan.py")
    val apiVersions = androidComponents.sdkComponents.sdkDirectory.map { it.file("platforms/android-36/data/api-versions.xml") }
    val minSdk = android.defaultConfig.minSdk!!
    dependsOn("bundleReleaseAar")
    inputs.files(aar, script)
    doFirst {
        commandLine(listOf("python3", script.path, "--min-sdk", "$minSdk", "--api-versions", apiVersions.get().asFile.path, "--aar", aar.get().asFile.path))
    }
}

// The same for the high-level SDK's jar by itself, with the classes it reaches of :sigstore, and of Bouncy Castle, Nimbus JOSE+JWT and snakeyaml-engine, which are not in the AAR and run
// on the same devices. (Kotlin's standard library and kotlinx-coroutines are built for Android and are not followed, as above.)
val sdkOnAndroid by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies { sdkOnAndroid(project(":sdk")) }
val sdkApiScan by tasks.registering(Exec::class) {
    val script = rootDir.parentFile.resolve("ci/android-api-scan.py")
    val apiVersions = androidComponents.sdkComponents.sdkDirectory.map { it.file("platforms/android-36/data/api-versions.xml") }
    val minSdk = android.defaultConfig.minSdk!!
    val classpath: FileCollection = sdkOnAndroid
    inputs.files(classpath, script)
    doFirst {
        val sdkJar = classpath.files.single { it.name.startsWith("inference-sdk-") && !it.name.startsWith("inference-sdk-verifier") }
        val reached = classpath.files.filter { it.name.startsWith("bcprov-") || it.name.startsWith("nimbus-jose-jwt-") || it.name.startsWith("snakeyaml-engine-") || it.name.startsWith("sigstore-bundle-verification-") }
        check(reached.size == 4) { "the SDK's Bouncy Castle, Nimbus JOSE+JWT and snakeyaml-engine jars and :sigstore's are not on its classpath: update this task" }
        commandLine(
            listOf("python3", script.path, "--min-sdk", "$minSdk", "--api-versions", apiVersions.get().asFile.path, "--jar", sdkJar.path) +
                reached.flatMap { listOf("--lib", it.path) },
        )
    }
}
tasks.matching { it.name == "assembleRelease" || it.name == "check" }.configureEach { finalizedBy(apiScan, sdkApiScan) }
// The dump. The Kotlin plugin's ABI validation makes the tasks here too (checkKotlinAbi, updateKotlinAbi), but with the Android
// plugin's built-in Kotlin it is told of no classes and writes an empty dump. Its dump task is given the release variant's
// compiled classes here. The class that names them is not part of the Kotlin plugin's public API, so it is reached by
// reflection, and this fails loudly, not silently, if a plugin update changes it: an empty dump is refused below.
// The Android plugin registers its compile tasks after this script has run, so the directory is named as that task writes it.
val releaseClasses = layout.buildDirectory.dir("intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes")
tasks.named("internalDumpKotlinAbi") {
    dependsOn("compileReleaseKotlin")
    val target = Class.forName("org.jetbrains.kotlin.gradle.tasks.abi.KotlinAbiDumpTaskImpl\$JvmTargetInfo")
        .getConstructor(String::class.java, FileCollection::class.java).newInstance("", files(releaseClasses))
    @Suppress("UNCHECKED_CAST")
    (javaClass.getMethod("getJvm").invoke(this) as ListProperty<Any>).add(target)
    val dumps = layout.buildDirectory.dir("kotlin/abi")
    doLast {
        val written = dumps.get().asFileTree.files.filter { it.name.endsWith(".api") }
        check(written.isNotEmpty() && written.all { "AndroidVerifierEngine" in it.readText() }) { "the API dump of the Android module is empty: $written" }
    }
}

// On a device (2026-12-23): two JVM tests that must hold on Android's runtime too (Bouncy Castle beside the platform's own
// copy, and the platform's providers), copied from :sdk's tests at build time with the vectors they read, as assets; and the
// OkHttp transport, whose version is the `okhttpVersion` property as in :okhttp. The androidTest sources reach the internals
// of both jars, as :sdk's own tests do.
val jvmTestsOnDevice by tasks.registering(Sync::class) {
    from(project(":sdk").file("src/test/kotlin/ai/teemoon/nearai")) { include("CryptoTest.kt") }
    from(rootDir.parentFile.resolve("workbench/kotlin/sdk")) { include("DifferentialTest.kt") }
    // JUnit 4 runs instrumented tests: the copies take its @Test, and kotlin.test's assertions as before.
    filter { it.replace("import kotlin.test.Test", "import org.junit.Test") }
    into(layout.buildDirectory.dir("generated/deviceTests/kotlin"))
}
val vectorsOnDevice by tasks.registering(Sync::class) {
    from(rootDir.parentFile) {
        include("verifier-fixtures/high-level/vectors/primitives.json", "verifier-fixtures/high-level/vectors/differential.json")
    }
    into(layout.buildDirectory.dir("generated/deviceTests/assets/repo"))
}
android.sourceSets.getByName("androidTest") {
    kotlin.srcDir(layout.buildDirectory.dir("generated/deviceTests/kotlin").get().asFile)
    kotlin.srcDir(rootDir.parentFile.resolve("workbench/kotlin/android"))
    assets.srcDir(layout.buildDirectory.dir("generated/deviceTests/assets").get().asFile)
}
tasks.named("preBuild") { dependsOn(jvmTestsOnDevice, vectorsOnDevice) }
dependencies {
    androidTestImplementation(project(":okhttp")) {
        exclude(group = "ai.teemoon.nearai", module = "verifier")
        exclude(group = "ai.teemoon.nearai", module = "sdk")
    }
    androidTestImplementation(kotlin("test"))
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    if (name.contains("AndroidTest")) friendPaths.from(sdkJar.flatMap { it.archiveFile })
}
