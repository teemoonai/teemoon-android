plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "ai.teemoon.confidential"
    compileSdk = 37
    defaultConfig {
        minSdk = 34
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    testOptions {
        managedDevices {
            localDevices {
                create("emu35") {
                    device = "Pixel 6"
                    apiLevel = 35
                    systemImageSource = "aosp"
                }
            }
        }
    }
    // 1.1.1 audit integ read, item 7: test doubles shared with :app and :inference (InMemorySealedModelStore)
    testFixtures { enable = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // AGP 9 removed kotlinOptions; the bytecode target stays 17 (Android), the build JDK is whatever runs Gradle.
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    // AttestationSummary reads Provider (direct-host routing); the verdict flows the other way via :chat.
    implementation(project(":providers"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.okhttp)
    // X25519 / Ed25519 / secp256k1 recovery / ChaCha20-Poly1305 — one deterministic implementation on both the JVM and Android.
    implementation(libs.bouncycastle)
    // The events of near.ai's Compose files (ComposeTree), read as Docker reads them: the library near.ai's SDK reads them with too
    implementation(libs.snakeyaml.engine)
    // near.ai's own hardware verifiers: its dcap.wasm and snp-tdx-verifier.wasm, pinned, through the vendored SDK's engine
    // (Jetpack JavaScriptEngine on the phone, installed by AppState; node in the JVM tests).
    // Replaces dcap-qvl-android (and with it JNA and its native libraries) and the app's own SEV-SNP certificate checks.
    implementation(project(":nearai-verifier"))
    // near.ai's shared SDK (docs/SDK_ADOPTION.md): NearSdk.kt is the adapter, over teemoon's own OkHttp client
    implementation(project(":nearai-sdk"))
    implementation(project(":nearai-sdk-okhttp"))
    // the images' build attestations (ProvenanceVerifier.kt)
    implementation(project(":sigstore"))
    // the root build opts every Kotlin compile into ExperimentalCoroutinesApi, which needs the artifact on the fixtures classpath (already a dependency)
    testFixturesImplementation(libs.kotlinx.coroutines.core)
    // UnboundRunningEvidence builds a report as JSON: the module's own dependencies, on the fixtures classpath
    testFixturesImplementation(libs.kotlinx.serialization.json)
    testFixturesImplementation(libs.okhttp)   // StubWire.kt
    testFixturesImplementation(libs.bouncycastle)   // ReferenceE2EE.kt, the tests' own reading of near.ai's format
    testFixturesImplementation(project(":providers"))
    // SdkAnswers: near.ai's SDK over scripted answers and its fixed clock, for this module's tests, the app's and the device tests
    testFixturesApi(project(":nearai-sdk-testing"))
    // SdkAnswers names the verifier core's engine: by the core's own name, as the module above does, not through the SDK, which will stop handing it on
    testFixturesImplementation(project(":nearai-verifier"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(project(":conformance"))
    // the SDK's engine over node, with the real glue and modules: TestEngine installs it
    testImplementation(testFixtures(project(":nearai-verifier")))
    // the SDK's scripted transport and fixed clock
    testImplementation(project(":nearai-sdk-testing"))
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

/**
 * The drift tripwires: tests that read the LIVE teemoon-ios checkout rather than the
 * sha ports.json pins. They are reports about another repo, so they must not sit in
 * `./gradlew test` — CONTRIBUTING.md names that as the loop and "green or it is not done"
 * as the standard, and a loop that goes red every time iOS ships cannot enforce either.
 * They are skipped there by an Assume and run on purpose here.
 *
 *     ./gradlew driftTripwire
 */
tasks.register<Test>("driftTripwire") {
    group = "verification"
    description = "Drift tripwires against the live teemoon-ios checkout (skipped in `test`)"
    testClassesDirs = files(tasks.named("testDebugUnitTest").map { (it as Test).testClassesDirs })
    classpath = files(tasks.named("testDebugUnitTest").map { (it as Test).classpath })
    systemProperty("teemoon.driftTripwire", "true")
    filter { includeTestsMatching("*SelfVerifyScriptTest*") }
    outputs.upToDateWhen { false }
}

// The kit's byte vectors for Intel's answers (collateral.json) run against the SDK's own extraction (CollateralTest), which is
// internal to :nearai-sdk. The unit tests alone see it.
evaluationDependsOn(":nearai-sdk")
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().matching { it.name.endsWith("UnitTestKotlin") || it.name.endsWith("TestFixturesKotlin") }.configureEach {
    friendPaths.from(project(":nearai-sdk").tasks.named("jar"))
}
