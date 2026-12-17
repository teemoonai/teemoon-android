// backlog #9 "Incident sheet colours" (the maintainer 2026-12-10 on the 1.2.0 near.ai incident sheet, light: "Why is the color that awful";
// pm's design call for 1.2.1): the one-time sheet at rest in three themes, dark and light — teemoon, mochi and nap cat — so the
// warning orange (Palette.warningMark), the link (the theme's accent, underlined) and the buttons are pinned per theme.
// The proof crops for #9 (proof/9/) are these goldens before and after.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.TimeZone

abstract class IncidentSheetThemesLooks(private val light: Boolean) {
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 411, screenHeight = 891, density = Density.MEDIUM)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(phone, light, null), useDeviceResolution = true, theme = paparazziTheme(light))
    private val f = TrustUi112Fixtures

    private var savedZone: TimeZone? = null
    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; savedZone?.let { TimeZone.setDefault(it) } }

    /** The open incident's sheet at rest over an empty ground, in [theme]: the triangle, title, summary, link and both buttons. */
    private fun sheet(theme: ThemeSpec) = paparazzi.snapshot {
        TeemoonTheme(dark = !light, theme = theme) {
            Surface(color = TeemoonColors.background) {
                val s = f.snapshot(open = true)
                Box(Modifier.fillMaxSize()) { IncidentSheetHost(s.incidentSheet, exposedCount = 3, onClosed = {}, onShowExposed = {}, animate = false) }
            }
        }
    }

    @Test fun teemoon() = sheet(Themes.TEEMOON)
    @Test fun mochi() = sheet(Themes.MOCHI)
    @Test fun napCat() = sheet(Themes.NAP_CAT)
}

class IncidentSheetThemesSnapshotTest : IncidentSheetThemesLooks(light = false)
class IncidentSheetThemesLightSnapshotTest : IncidentSheetThemesLooks(light = true)
