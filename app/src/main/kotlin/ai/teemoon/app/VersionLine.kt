// android-only: the settings page's version line (backlog #64, the beta line #138; iOS port pending (1.2.2))
package ai.teemoon.app

import android.content.Context
import android.text.format.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The quiet line at the foot of settings that says which build this is (backlog #64: there was no way to tell which dev
 * build was on the Pixel). Copying it (long press) copies the same string.
 *
 * A store build reads "teemoon 1.2.2 (3921)". A build that carries a commit ([BuildConfig.DEV_SHA]: debug, and the dev app
 * ai.teemoon.dev) reads "teemoon 1.2.2 beta · Dec 18, 08:10 · ba6e646" (the maintainer's call, 2026-12-18: "(73) · dev
 * e79066555" did not say which build it was). "beta" stands for the build number and "dev": versionName is the release this
 * line will ship, and versionCode only moves at the cut. The date and time are when the build was made
 * ([DevBuildStamp.builtAt], the dev app only), in the phone's own zone, locale and 12/24-hour setting.
 *
 * The release variant must stay a function of the tag alone: release-verify.yml rebuilds a tag and compares the APK byte for
 * byte, so a sha or a timestamp in it would break the verified build. So the release variant gets no sha at all, not even the
 * tag's own, and no build-time field: its DevBuildStamp is the constant null of src/buildStampOff (app/build.gradle.kts).
 */
object VersionLine {
    /** What a dev build says when it was built where git was absent (the gradle fallback writes the same word). */
    const val UNKNOWN_SHA = "unknown"
    /** The sha's length on the line, whatever git printed (`--short` grows it when a prefix is ambiguous). */
    const val SHA_LENGTH = 7

    /**
     * [devSha] null: a store build, name and code only, and [builtAt] is ignored. Blank: a dev build whose sha is missing,
     * which reads [UNKNOWN_SHA]. [builtAt] (epoch millis) null leaves the date out. [pattern] is the phone's own date-time
     * pattern for a short month, day, hour and minute ([current] asks Android for it); the default is the en-US one.
     */
    fun format(
        versionName: String, versionCode: Int, devSha: String?, builtAt: Long? = null,
        zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault(), is24Hour: Boolean = true,
        pattern: String = if (is24Hour) "MMM d, HH:mm" else "MMM d, h:mm a",
    ): String {
        if (devSha == null) return "teemoon $versionName ($versionCode)"
        val sha = devSha.trim().ifEmpty { UNKNOWN_SHA }.take(SHA_LENGTH)
        val parts = listOfNotNull("teemoon $versionName beta",
            builtAt?.let { DateTimeFormatter.ofPattern(pattern, locale).format(Instant.ofEpochMilli(it).atZone(zone)) }, sha)
        return parts.joinToString(" · ")
    }

    /** This build's line. Read by MainActivity only: snapshots pass a fixed line, so neither a commit nor a clock moves a golden. */
    fun current(context: Context): String {
        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        val is24Hour = DateFormat.is24HourFormat(context)
        val pattern = DateFormat.getBestDateTimePattern(locale, if (is24Hour) "MMMdHm" else "MMMdhm")
        return format(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.DEV_SHA, DevBuildStamp.builtAt,
            ZoneId.systemDefault(), locale, is24Hour, pattern)
    }
}
