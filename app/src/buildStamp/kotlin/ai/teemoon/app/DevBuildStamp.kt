package ai.teemoon.app

// Android-only (no Swift source; iOS port pending (1.2.2)): when the dev app was built, for its version line (VersionLine).

/**
 * Compiled only into the dev app's variants (`-Pteemoon.devId=true`, ai.teemoon.dev; app/build.gradle.kts, buildStamp).
 * [BuildConfig.DEV_BUILD_TIME] is the build's minute in epoch millis, read at execution time, so a reused configuration
 * cache never freezes it. src/buildStampOff holds every other variant's, the store build's above all: no field, null.
 */
internal object DevBuildStamp {
    val builtAt: Long? get() = BuildConfig.DEV_BUILD_TIME
}
