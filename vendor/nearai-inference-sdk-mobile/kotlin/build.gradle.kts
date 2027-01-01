// The Gradle build of the Kotlin SDK:
//   :verifier  ai.near:inference-sdk-verifier   the verifier core: loaders, engine, pinned glue and modules
//   :sigstore  ai.near:sigstore-bundle-verification   Sigstore bundles, verified offline; knows nothing of the SDK
//   :sdk       ai.near:inference-sdk            the high-level layer; re-exports the core
//   :testing   ai.near:inference-sdk-testing    test support for the SDK and for apps' own tests
//   :okhttp    ai.near:inference-sdk-okhttp    an optional transport on OkHttp
//   :android   the AAR: the core plus the engine's seam over Jetpack JavaScriptEngine
plugins {
    kotlin("jvm") version "2.5.0" apply false
    kotlin("plugin.serialization") version "2.5.0" apply false
    id("com.android.application") version "9.5.3" apply false
    id("com.android.library") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
