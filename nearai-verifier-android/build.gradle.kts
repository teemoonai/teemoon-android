// The vendored SDK's Android adapter: vendor/nearai-inference-sdk-mobile/kotlin/android, compiled here as it is. It implements
// the engine's seam (SandboxConnector, Sandbox, SandboxIsolate) with Jetpack JavaScriptEngine: V8 in WebView's isolated sandbox
// process. Every decision is the SDK core's (JsSandboxEngine, in :nearai-verifier, tested on the JVM); this module only carries the
// androidx dependency, so :nearai-verifier stays a JVM library for its tests and :confidential's. The SDK's ready-made client entry
// point beside it (ai.teemoon.nearai.android.InferenceClient) is left out: the app seals and sends step by step, behind its own gate
// (docs/SDK_ADOPTION.md section 1), and only AppState may make the engine (JsEngineConfinementTest).
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "ai.teemoon.nearai.verifier.android"
    compileSdk = 37
    defaultConfig {
        minSdk = 34
        consumerProguardFiles(rootProject.file("vendor/nearai-inference-sdk-mobile/kotlin/android/consumer-rules.pro"))
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

the<com.android.build.api.dsl.LibraryExtension>().sourceSets.getByName("main").kotlin.directories.add(rootProject.file("vendor/nearai-inference-sdk-mobile/kotlin/android/src/main/kotlin/ai/teemoon/nearai/verifier").path)

// SandboxSeamDeviceTest (src/androidTest): the glue on the real sandbox through the internal seam, with the SDK's test modules
the<com.android.build.api.dsl.LibraryExtension>().sourceSets.getByName("androidTest").assets.directories.add(rootProject.file("vendor/nearai-inference-sdk-mobile/test-modules").path)

dependencies {
    api(project(":nearai-verifier"))
    implementation(libs.androidx.javascriptengine)
    // Guava arrives with JavaScriptEngine (its ListenableFuture). Pinned strictly, so no other module's graph can move the engine's
    // Guava; gradle/verification-metadata.xml verifies every com.google.guava artifact the build resolves (security review of,
    // round 3). The known advisories against 31.1-android are in SECURITY.md.
    constraints {
        implementation("com.google.guava:guava") { version { strictly("31.1-android") }; because("Jetpack JavaScriptEngine 1.0.0's Guava, reviewed") }
        implementation("com.google.guava:failureaccess") { version { strictly("1.0.1") }; because("Guava 31.1-android's failureaccess, reviewed") }
    }
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.kotlinx.serialization.json)
}

// The engine's seam (SandboxConnector, Sandbox, SandboxIsolate) and its factory (JsSandboxEngine.create) are `internal` to the SDK
// core, so app code cannot reach the one JavaScriptSandbox process except through AndroidVerifierEngine.create (security review of
// , round 3). The adapter is the other half of that seam and is compiled as a friend of :nearai-verifier, as the SDK's own build
// compiles it (kotlin/android/build.gradle.kts): its main and instrumented sources see the core's internals, and nothing else does.
// The friend path is the core's jar, the exact classpath entry this module compiles against.
val verifierCoreJar = project(":nearai-verifier").tasks.named<Jar>("jar").flatMap { it.archiveFile }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    friendPaths.from(verifierCoreJar)
}
