// android-only: the settings page's version line (backlog #64; iOS builds the same line in parallel to one spec)
package ai.teemoon.app

/**
 * The quiet line at the foot of settings that says which build this is (backlog #64, the maintainer 2026-12-14: there was no way
 * to tell which dev build was on the Pixel). The words are drafts; the maintainer sets the final wording.
 *
 * A store build reads "teemoon 1.2.1 (47)". A debug or dev build adds " · dev <short sha>", read from
 * [BuildConfig.DEV_SHA]. That field is null in every variant that can ship. The release variant must stay a function of
 * the tag alone: release-verify.yml rebuilds a tag and compares the APK byte for byte, so a sha or a timestamp in it would
 * break the verified build. So the release variant gets no sha at all, not even the tag's own (app/build.gradle.kts, DEV_SHA).
 */
object VersionLine {
    /** What a dev build says when it was built where git was absent (the gradle fallback writes the same word). */
    const val UNKNOWN_SHA = "unknown"

    /** [devSha] null: a release build. Blank: a dev build whose sha is missing, which reads [UNKNOWN_SHA]. */
    fun format(versionName: String, versionCode: Int, devSha: String?): String {
        val base = "teemoon $versionName ($versionCode)"
        if (devSha == null) return base
        return "$base · dev ${devSha.trim().ifEmpty { UNKNOWN_SHA }}"
    }

    /** This build's line. Read by MainActivity only: snapshots pass a fixed line, so a commit never moves a golden. */
    val current: String get() = format(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEV_SHA)
}
