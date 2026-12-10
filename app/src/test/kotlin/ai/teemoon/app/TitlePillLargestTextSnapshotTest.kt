// The chat's title pill at 200% on the narrow phones (pm 2026-12-05, from iOS's SE report, 4b8c76f6): the hard block's caption,
// the longest the pill draws, at 320 and 360 dp, dark and light. The pill grows down from the bar's top and the caption is drawn
// whole; TitlePillTopBarFitTest measures it under a status bar (Paparazzi draws none).
package ai.teemoon.app

import ai.teemoon.confidential.NrasVerification
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import androidx.compose.material3.Surface
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Before
import org.junit.Rule
import org.junit.Test

abstract class TitlePillLargestTextLooks(width: Int, private val light: Boolean) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(DeviceConfig.PIXEL_5.copy(screenWidth = width, screenHeight = 360, density = com.android.resources.Density.MEDIUM, fontScale = 2f), light, null),
        theme = paparazziTheme(light))
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    /** "verification failed — sending blocked": NVIDIA's genuine rejection, the red lock. */
    @Test fun titlePill_hardBlock_largestText() {
        val t = SendGateFixtures.snapshot { it.gpuAttestation = NrasVerification.Failed("nvidia rejected the gpu evidence") }
        paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { ChatScreen(focusOnEmpty = false, vm = ChatViewModel(provider = { null }), title = "lisbon weekend plan", trust = t, hasProvider = true,
            onOpenSettings = {}, onRename = {}, whereLocality = ai.teemoon.providers.WhereLocality.CLOUD) } } }
    }
}

class TitlePillLargestText320Test : TitlePillLargestTextLooks(320, light = false)
class TitlePillLargestText320LightTest : TitlePillLargestTextLooks(320, light = true)
class TitlePillLargestText360Test : TitlePillLargestTextLooks(360, light = false)
class TitlePillLargestText360LightTest : TitlePillLargestTextLooks(360, light = true)
