// backlog #9 (pm's follow-up, after the maintainer 2026-12-12: "the attestation lock and the title lock should have same color"): the trust
// page's hero in its orange state (a review that warns, unchecked provenance, a flagged run) beside the title's verified lock under
// that hero, dark and light. Orange MARKS — the hero's shield, the lock — are Palette.warningMark; the proof crops for #9 (proof/9/).
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.TimeZone

abstract class TrustHeroOrangeLooks(private val light: Boolean) {
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 411, screenHeight = 300, density = Density.MEDIUM)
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

    /** The orange hero (its shield, title, subtitle, stamp line) and, under it, the title's verified lock as that hero colours it. */
    @Test fun orangeHeroAndLock() = paparazzi.snapshot {
        TeemoonTheme(dark = !light) {
            Surface(color = TeemoonColors.groupedBackground) {
                val s = f.snapshot(incidents = false).copy(heroTone = TrustTone.ADVISORY)
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    Hero(s, onReverify = {})
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        VerifyingLock(verifying = false, hero = TrustTone.ADVISORY)
                        Text(s.modelName, color = TeemoonColors.label)
                    }
                }
            }
        }
    }
}

class TrustHeroOrangeSnapshotTest : TrustHeroOrangeLooks(light = false)
class TrustHeroOrangeLightSnapshotTest : TrustHeroOrangeLooks(light = true)
