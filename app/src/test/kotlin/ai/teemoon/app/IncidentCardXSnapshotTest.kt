// ports: the looks of teemoon/Views/Chat/TrustUi112Views.swift (iOS v1.3.0; the iOS repo).
// The incident card with its X, as the trust sheet draws it (20 in from the sheet's edges): dark, light, and at the largest text
// size, where the title wraps and must stay clear of the X's 44 target (the text column's end padding, 44 − cardPad).
// IncidentCardXLayoutTest (motion) measures the same: the wrapped title's bounds never meet the target's.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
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

abstract class IncidentCardXLooks(private val light: Boolean, private val fontScale: Float = 1f) {
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 411, screenHeight = if (fontScale > 1f) 600 else 440, density = Density.MEDIUM, fontScale = fontScale)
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

    private fun card(open: Boolean) = paparazzi.snapshot {
        TeemoonTheme(dark = !light) {
            Surface(color = TeemoonColors.groupedBackground) {
                val n = f.snapshot(open = open).everydayIncident!!
                Box(Modifier.fillMaxWidth().padding(20.dp)) { IncidentCard(n, onDismiss = {}) }
            }
        }
    }

    /** The live 6–8 november record: closed. */
    @Test fun closed() = card(open = false)
    /** The same record still open: "since 6 november". */
    @Test fun open() = card(open = true)
}

class IncidentCardXSnapshotTest : IncidentCardXLooks(light = false)
class IncidentCardXLightSnapshotTest : IncidentCardXLooks(light = true)
/** The largest text size (200%): the title wraps beside the X, never under it. */
class IncidentCardXLargestTextSnapshotTest : IncidentCardXLooks(light = false, fontScale = 2f)
