// Modules mirror the iOS layout so every Kotlin file has one Swift reference
// file (docs/ANDROID_PORT.md §3, §9.1). :conformance holds vendored fixtures
// and no production code.

pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
// Downloads the JDK the root build declares when the machine has none — what makes a clean-room rebuild one command.
plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}

rootProject.name = "teemoon"

require(file("vendor/inference-sdk/kotlin").isDirectory) { "vendor/inference-sdk is empty: run git submodule update --init" }

include(":app", ":chat", ":providers", ":inference", ":confidential", ":conformance", ":ondevice")
// Android-only, test-only: the JVM tests' "no live host" guard (netguard/; root build.gradle.kts).
include(":netguard")
// near.ai's verifier modules and the vendored SDK's Kotlin core (vendor/inference-sdk), built as one JVM library.
include(":nearai-verifier")
// The SDK's Android adapter (vendor/inference-sdk/kotlin/android): the engine's seam over Jetpack JavaScriptEngine.
include(":nearai-verifier-android")
// The same vendored SDK's high-level layer (kotlin/sdk), its OkHttp transport (kotlin/okhttp) and its test support (kotlin/testing,
// on test classpaths only). docs/SDK_ADOPTION.md section 9.
// The same vendored SDK's Sigstore module (kotlin/sigstore): build attestations, checked offline. docs/SDK_ADOPTION.md section 16.
include(":sigstore")
include(":nearai-sdk", ":nearai-sdk-okhttp", ":nearai-sdk-testing")
// Android-only, no Swift counterpart: startup and scroll macrobenchmarks against :app's `benchmark` build type.
include(":macrobenchmark")
