// android leads; iOS ports from this commit (1.1.2 launch frame).
package ai.teemoon.app

import android.app.Application
import android.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The system draws the launch frame from the manifest theme before any app code runs, so the first start after an upgrade
 * can't read the settled mode. The maintainer, on the 81c12253 dev build (2026-11-27): the first open showed a white ground with
 * the moon's black tile around it, on a light phone, for a user who keeps dark (upgrades keep dark, 2026-10-30). So the
 * manifest theme's ground is dark whatever the phone says; automatic hands the NEXT start to the phone through
 * Theme.Teemoon.Auto (API 33+, MainActivity.applySplashTheme).
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class LaunchFrameTest {
    private fun colour(theme: Int, attr: Int): Int {
        val ctx = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Application>(), theme)
        val a = ctx.obtainStyledAttributes(intArrayOf(attr))
        return try { a.getColor(0, 0) } finally { a.recycle() }
    }

    @Test @Config(qualifiers = "notnight")
    fun theFirstStartOnALightPhoneIsDark() {
        assertEquals("splash ground", 0xFF000000.toInt(), colour(R.style.Theme_Teemoon, android.R.attr.windowSplashScreenBackground))
        assertEquals("window ground", 0xFF000000.toInt(), colour(R.style.Theme_Teemoon, android.R.attr.windowBackground))
    }

    @Test @Config(qualifiers = "notnight")
    fun automaticHandsTheNextStartToALightPhone() {
        assertEquals(R.style.Theme_Teemoon_Auto, splashThemeFor(AppAppearanceMode.AUTOMATIC))
        assertEquals(0xFFF5F4F2.toInt(), colour(R.style.Theme_Teemoon_Auto, android.R.attr.windowSplashScreenBackground))
    }

    @Test @Config(qualifiers = "night")
    fun automaticOnADarkPhoneIsDark() {
        assertEquals(0xFF000000.toInt(), colour(R.style.Theme_Teemoon_Auto, android.R.attr.windowSplashScreenBackground))
    }

    @Test fun aPickedModeKeepsItsOwnGround() {
        assertEquals(R.style.Theme_Teemoon_Dark, splashThemeFor(AppAppearanceMode.DARK))
        assertEquals(R.style.Theme_Teemoon_Light, splashThemeFor(AppAppearanceMode.LIGHT))
    }
}
