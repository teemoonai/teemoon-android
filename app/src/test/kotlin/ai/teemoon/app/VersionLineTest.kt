// The settings version line's format (the beta line,, the maintainer's call 2026-12-18).
package ai.teemoon.app

import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionLineTest {
    private val utc = ZoneId.of("UTC")
    /** 2026-12-18 08:10 UTC, the brief's example build. */
    private val built = ZonedDateTime.of(2026, 12, 18, 8, 10, 0, 0, utc).toInstant().toEpochMilli()
    private fun dev(sha: String?, builtAt: Long? = built, zone: ZoneId = utc, locale: Locale = Locale.US, is24Hour: Boolean = true) =
        VersionLine.format("1.2.2", 3921, devSha = sha, builtAt = builtAt, zone = zone, locale = locale, is24Hour = is24Hour)

    /** A store build: name and code only. Nothing that varies between two builds of one tag (release-verify compares bytes). */
    @Test fun aReleaseBuildIsNameAndCode() =
        assertEquals("teemoon 1.2.2 (3921)", VersionLine.format("1.2.2", 3921, devSha = null))

    /** A release build ignores a build time even if one were handed in: the store line never carries one. */
    @Test fun aReleaseBuildNeverShowsATime() =
        assertEquals("teemoon 1.2.2 (3921)", dev(sha = null))

    /** The dev app (ai.teemoon.dev): "beta" for the build number and "dev", then when it was built, then the commit. */
    @Test fun aDevBuildReadsBetaTimeAndSha() =
        assertEquals("teemoon 1.2.2 beta · Dec 18, 08:10 · ba6e646", dev(sha = "ba6e646"))

    /** The sha is seven characters, whatever git printed (`--short` grows it when a prefix is ambiguous). */
    @Test fun theShaIsSevenCharacters() =
        assertEquals("teemoon 1.2.2 beta · Dec 18, 08:10 · ba6e646", dev(sha = "ba6e6461aca4"))

    /** The phone's 12-hour setting. */
    @Test fun twelveHourWhenThePhoneIsSet() =
        assertEquals("teemoon 1.2.2 beta · Dec 18, 8:10 AM · ba6e646", dev(sha = "ba6e646", is24Hour = false))

    /** The phone's own zone: the same build read in Los Angeles is the evening before. */
    @Test fun thePhonesTimeZone() {
        assertEquals("teemoon 1.2.2 beta · Dec 18, 00:10 · ba6e646", dev(sha = "ba6e646", zone = ZoneId.of("America/Los_Angeles")))
        assertEquals("teemoon 1.2.2 beta · Dec 18, 17:10 · ba6e646", dev(sha = "ba6e646", zone = ZoneId.of("Asia/Tokyo")))
    }

    /** The phone's own locale names the month. */
    @Test fun thePhonesLocaleNamesTheMonth() =
        assertTrue(dev(sha = "ba6e646", locale = Locale.GERMANY, is24Hour = true).contains("Dez"))

    /** A dev build made where git was absent: the gradle fallback reads "unknown", and a blank sha reads the same. */
    @Test fun aDevBuildWithNoShaSaysUnknown() {
        assertEquals("teemoon 1.2.2 beta · Dec 18, 08:10 · unknown", dev(sha = "unknown"))
        assertEquals("teemoon 1.2.2 beta · Dec 18, 08:10 · unknown", dev(sha = ""))
        assertEquals("teemoon 1.2.2 beta · Dec 18, 08:10 · unknown", dev(sha = "  "))
    }

    /** A debug build outside the dev app (the AVD's ai.teemoon, the e2e app) carries a sha but no build time: no date part. */
    @Test fun aShaWithoutATimeLeavesTheDateOut() =
        assertEquals("teemoon 1.2.2 beta · ba6e646", dev(sha = "ba6e646", builtAt = null))

    /**
     * Outside the dev app (here: the debug variant the unit tests run on; `-Pteemoon.testRelease=true` runs them on the
     * release-like `benchmark`) no build time is compiled in: src/buildStampOff. The store's own APK and AAB are held by
     * tools/check_release_seeds.py (f) inside `assembleRelease` / `bundleRelease`: no DEV_BUILD_TIME in their dex.
     */
    @Test fun noBuildTimeOutsideTheDevApp() {
        if (BuildConfig.APPLICATION_ID.endsWith(".dev")) return
        assertNull(DevBuildStamp.builtAt)
        if (BuildConfig.BUILD_TYPE != "debug") assertNull(BuildConfig.DEV_SHA)
    }
}
