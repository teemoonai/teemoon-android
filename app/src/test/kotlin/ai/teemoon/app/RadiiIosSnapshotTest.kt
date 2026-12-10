// pm 2026-12-09, match iOS (and the maintainer 2026-12-09: "26, like iOS today", "iOS's red row in a group"): the surfaces this change
// moves that had no golden of their own, dark and light: the web-search offer (a 16 continuous card), a swapped alert (IosAlert's
// card), the incident sheet on IosSheet, a settings group and a trust card, and the filtered chats list with "delete these chats" as a red row in a grouped card.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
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

abstract class RadiiIosLooks(private val light: Boolean) {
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

    private fun shoot(content: @Composable () -> Unit) = paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { content() } } }

    /** A settings group (InsetGroup, 26 in both modes) and a trust ladder card (12 in both modes), side by side in one shot. */
    @Test fun groupAndTrustCard() = shoot {
        androidx.compose.foundation.layout.Column(Modifier.padding(vertical = 24.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(24.dp)) {
            InsetGroup { InsetRow("appearance", chevron = true); InsetRow("chats", chevron = true) }
            Box(Modifier.padding(horizontal = 16.dp)) { EvidenceCard("evidence", "a trust ladder card") { androidx.compose.material3.Text("sealed") } }
        }
    }

    @Test fun webSearchOffer() = shoot { Box(Modifier.padding(16.dp)) { WebSearchOffer("weather in lisbon today", check = { error("not in a snapshot") }) } }

    /** The card IosAlert draws (a snapshot cannot draw the dialog's window), for the chats list's "delete this chat?". */
    @Test fun alert_deleteChat() = shoot {
        val s = ThreadsAlerts.deleteChat({}, {})
        Box(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 300.dp)) { IosAlertCard(s.title, s.message, s.actions, s.destructive) }
    }

    @Test fun incidentSheet() = shoot {
        val s = f.snapshot(open = true)
        Box(Modifier.fillMaxSize()) { IncidentSheetHost(s.incidentSheet, exposedCount = 3, onClosed = {}, onShowExposed = {}, animate = false) }
    }

    @Test fun chatsList_filtered() = shoot {
        val e = f.exposure()
        ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, exposure = e, initialFiltering = true)
    }
}

class RadiiIosSnapshotTest : RadiiIosLooks(light = false)
class RadiiIosLightSnapshotTest : RadiiIosLooks(light = true)
