rootProject.name = "inference-sdk"

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

// The verifier core, the high-level layer and its test support, and the Android library (design section 3.0).
include(":verifier")
// Sigstore bundle verification, a module of its own: the SDK depends on it, it depends on nothing here.
include(":sigstore")
include(":android")
include(":sdk")
include(":testing")
// An optional transport on OkHttp; nothing else depends on it.
include(":okhttp")
// NEAR AI's examples in Kotlin: an app that CI builds. Not published, not part of the AAR.
include(":example-kotlin")
project(":example-kotlin").projectDir = file("../examples/example-kotlin")
