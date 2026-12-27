// Paparazzi baselines: places & keys, one page (2026-12-26), light and dark, at the largest text and in another theme.
package ai.teemoon.app

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.compose.material3.Surface
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Before
import org.junit.Rule
import org.junit.Test

abstract class PlacesKeysLooks(private val light: Boolean, private val lightScale: Float?, private val fontScale: Float = 1f, private val theme: ThemeSpec = Themes.TEEMOON) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(DeviceConfig.PIXEL_5.copy(screenWidth = 320, screenHeight = if (fontScale > 1f) 2100 else 1000, density = com.android.resources.Density.MEDIUM, fontScale = fontScale), light, lightScale), useDeviceResolution = lightScale != null, theme = paparazziTheme(light))
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private val near = Provider.nearAI.copy(id = "n", name = "near.ai glm 5.2", equippedModels = listOf("z-ai/glm-5.2", "z-ai/glm-5.1"))
    private val grok = Provider.grok.copy(id = "g", model = "grok-4.5", equippedModels = listOf("grok-4.5"))
    private val mac = Provider(id = "h", name = "mac studio", endpoint = "http://mac-studio.local:1234/v1", model = "qwen3:14b", requiresAPIKey = false)
    private fun page(cloud: List<Provider>, home: List<Provider>) = paparazzi.snapshot { TeemoonTheme(dark = !light, theme = theme) { Surface {
        PlacesKeysScreen(cloud, home, subtitle = { placeManageSubtitle(it, ai.teemoon.providers.LocalServerKind.LM_STUDIO, it.id == "n") }, onFound = {}, onPickProvider = {}, onConnectComputer = {}, onEdit = {}, onDelete = {}, onBack = {}) } } }

    /** The drawing of 2026-12-26: the card, the other way in, the cloud setups (one with no key), the computers. */
    @Test fun placesAndKeys() = page(listOf(near, grok), listOf(mac))
    /** Nothing saved: no "cloud keys", and one row under "home machines". */
    @Test fun placesAndKeysEmpty() = page(emptyList(), emptyList())
}

class PlacesKeysSnapshotTest : PlacesKeysLooks(light = false, lightScale = null)
class PlacesKeysLargestTextSnapshotTest : PlacesKeysLooks(light = false, lightScale = null, fontScale = 2f)
class PlacesKeysMochiSnapshotTest : PlacesKeysLooks(light = false, lightScale = null, theme = Themes.MOCHI)
