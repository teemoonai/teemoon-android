// The BANNER title's trust caption (pm 2026-11-30, option a; from the coconut can v3 variants): ok and still checking sit in
// the banner; ANY degraded state leaves it, on the plain ground in its trust colour. An engine rule, never theme data.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Test

class BannerCaptionTest {
    @Test fun onlyOkAndCheckingSitInTheBanner() {
        val inBanner = TrustTone.entries.associateWith { BannerCaption.inBanner(it, incidentOrange = false) }
        assertEquals(mapOf(TrustTone.OK to true, TrustTone.VERIFYING to true, TrustTone.ADVISORY to false, TrustTone.FAILED to false, TrustTone.NEUTRAL to false), inBanner)
    }

    @Test fun anIncidentsOrangeLockTakesTheCaptionOffTheBanner() {
        for (tone in TrustTone.entries) assertEquals("$tone with the incident's orange lock", false, BannerCaption.inBanner(tone, incidentOrange = true))
    }

    @Test fun noTrustSnapshotIsNotInTheBanner() = assertEquals(false, BannerCaption.inBanner(null, incidentOrange = false))
}
