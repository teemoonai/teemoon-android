// Android leads (1.1.2); iOS ports from this commit. The maintainer 2026-10-30 ("Your rec", private notes): settings →
// appearance → mode = automatic / dark / light. An install that has run teemoon before keeps dark after the update until
// the user changes the mode; a new install takes automatic, which follows the phone. The key and its values are iOS's
// (75682e84, `appColorScheme` = "automatic" | "dark" | "light"; reverted there in 941da701 for 1.1.0), so the two apps
// store the same thing. Without this, 1.1.2's Lift followed the system with no setting: a light-mode phone that had
// only ever shown teemoon dark opened light after the update.
package ai.teemoon.app

import android.content.res.Resources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceDefaultTest {
    @Test fun aNewInstallIsAutomaticAndStaysSoOnLaterLaunches() {
        val s = AppSettings(InMemoryPrefs())
        s.recordLaunch(); assertEquals(AppAppearanceMode.AUTOMATIC, s.appAppearanceMode)
        s.recordLaunch(); assertEquals("a second launch must not turn a new install into an upgrade", AppAppearanceMode.AUTOMATIC, s.appAppearanceMode)
        assertEquals(2, s.numberOfVisits)
    }

    @Test fun anUpgradeKeepsDarkUntilTheUserChangesTheMode() {
        val prefs = InMemoryPrefs().apply { putInt(UserDefaultsKey.NUMBER_OF_VISITS, 27) }   // 1.0.0–1.1.1 counted every launch
        val s = AppSettings(prefs)
        s.recordLaunch(); assertEquals(AppAppearanceMode.DARK, s.appAppearanceMode)
        assertEquals("written, so it never flips later", "dark", prefs.getString(UserDefaultsKey.APP_COLOR_SCHEME))
        s.appAppearanceMode = AppAppearanceMode.AUTOMATIC
        s.recordLaunch(); assertEquals("the user's choice is never settled over", AppAppearanceMode.AUTOMATIC, s.appAppearanceMode)
    }

    /** The regression on line/112 as it was: an upgrade on a light-mode phone drew Lift. */
    @Test fun anUpgradeOnALightModePhoneStillDrawsDark() {
        val s = AppSettings(InMemoryPrefs().apply { putInt(UserDefaultsKey.NUMBER_OF_VISITS, 3) })
        s.recordLaunch()
        assertTrue(resolvesDark(s.appAppearanceMode, systemDark = false))
    }

    @Test fun aStoredModeIsNeverReplaced() {
        val upgrade = AppSettings(InMemoryPrefs().apply { putInt(UserDefaultsKey.NUMBER_OF_VISITS, 3); putString(UserDefaultsKey.APP_COLOR_SCHEME, "light") })
        upgrade.recordLaunch(); assertEquals(AppAppearanceMode.LIGHT, upgrade.appAppearanceMode)
        val fresh = AppSettings(InMemoryPrefs().apply { putString(UserDefaultsKey.APP_COLOR_SCHEME, "dark") })
        fresh.recordLaunch(); assertEquals(AppAppearanceMode.DARK, fresh.appAppearanceMode)
        // a value this build cannot read is still a stored choice: shown as automatic, never rewritten by the settle
        val odd = InMemoryPrefs().apply { putInt(UserDefaultsKey.NUMBER_OF_VISITS, 3); putString(UserDefaultsKey.APP_COLOR_SCHEME, "sepia") }
        AppSettings(odd).apply { recordLaunch(); assertEquals(AppAppearanceMode.AUTOMATIC, appAppearanceMode) }
        assertEquals("sepia", odd.getString(UserDefaultsKey.APP_COLOR_SCHEME))
    }

    @Test fun theKeyAndValuesAreIOSs() {
        assertEquals("appColorScheme", UserDefaultsKey.APP_COLOR_SCHEME)
        assertEquals("iOS AppColorScheme.allCases order", listOf("automatic", "dark", "light"), AppAppearanceMode.entries.map { it.stored })
        val prefs = InMemoryPrefs(); val s = AppSettings(prefs)
        for (m in AppAppearanceMode.entries) { s.appAppearanceMode = m; assertEquals(m.stored, prefs.getString(UserDefaultsKey.APP_COLOR_SCHEME)); assertEquals(m, s.appAppearanceMode) }
    }

    @Test fun aModeWriteRecomposesTheTheme() {
        val s = AppSettings(InMemoryPrefs()); val before = s.appearanceChanges.value
        s.appAppearanceMode = AppAppearanceMode.LIGHT
        assertEquals(before + 1, s.appearanceChanges.value)
    }

    @Test fun eachModeAppliesToTheTheme() {
        // automatic follows the system; light forces Lift; dark forces dark
        assertTrue(resolvesDark(AppAppearanceMode.AUTOMATIC, systemDark = true)); assertFalse(resolvesDark(AppAppearanceMode.AUTOMATIC, systemDark = false))
        assertFalse(resolvesDark(AppAppearanceMode.LIGHT, systemDark = true)); assertFalse(resolvesDark(AppAppearanceMode.LIGHT, systemDark = false))
        assertTrue(resolvesDark(AppAppearanceMode.DARK, systemDark = true)); assertTrue(resolvesDark(AppAppearanceMode.DARK, systemDark = false))
    }

    @Test fun aPickedModeSetsTheNextSplashAndAutomaticHandsItToThePhone() {
        assertEquals(R.style.Theme_Teemoon_Auto, splashThemeFor(AppAppearanceMode.AUTOMATIC))
        assertEquals(R.style.Theme_Teemoon_Dark, splashThemeFor(AppAppearanceMode.DARK))
        assertEquals(R.style.Theme_Teemoon_Light, splashThemeFor(AppAppearanceMode.LIGHT))
    }

    @Test fun theUpgradeHalfShipsOn() { assertTrue("The maintainer chose dark for upgrades (2026-10-30)", UPGRADES_KEEP_DARK) }

    @Test fun theRowsWordsAreTheApprovedOnes() {
        // theme-strings, approved on the review page 2026-10-30 22:45Z: "mode", "automatic · dark · light"
        assertEquals("mode", AppearanceCopy.MODE)
        assertEquals(listOf("automatic", "dark", "light"), AppAppearanceMode.entries.map { it.label })
    }
}
