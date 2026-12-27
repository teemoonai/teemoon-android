// iOS (wording go: the maintainer 2026-12-06 in review, private notes): the everyday rung of "who can read
// this?" after a v3 sealed send, its sealed step naming near.ai's encryption (v3). Dark and light; the production
// snapshot from TrustUi112Fixtures with ConfidentialSession.lastSealedE2EEVersion = "3".
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.compose.material3.Surface
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.TimeZone

abstract class EverydayV3PhraseLooks(private val light: Boolean) {
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 411, screenHeight = 1300, density = Density.MEDIUM)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(phone, light, null), useDeviceResolution = true, theme = paparazziTheme(light))

    private var savedZone: TimeZone? = null
    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; savedZone?.let { TimeZone.setDefault(it) } }

    @Test fun everyday_v3() {
        val s = TrustUi112Fixtures.snapshot(incidents = false, sealedVersion = "3")
        paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { TrustScreen(s, onBack = {}, onReverify = {}) } } }
    }
}

class EverydayV3PhraseSnapshotTest : EverydayV3PhraseLooks(light = false)
class EverydayV3PhraseLightSnapshotTest : EverydayV3PhraseLooks(light = true)
