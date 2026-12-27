package ai.teemoon.app

// Android-only (no Swift source; iOS port pending (1.2.2)): the build time of every variant but the dev app's, which is none.

/**
 * The store build (Play AAB, GitHub APK), debug on the AVD and the e2e app compile this (app/build.gradle.kts, buildStamp):
 * their BuildConfig has no build-time field, so release-verify.yml's byte-for-byte rebuild of a tag still matches.
 */
internal object DevBuildStamp {
    val builtAt: Long? get() = null
}
