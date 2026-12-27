// Paparazzi baselines for : the browser PUSHED from the where sheet leads with the back control "‹" (iOS's pushed
// navigation, ModelBrowserView.swift:20-21/:116-119 (iOS v1.3.0)), light and dark. The root-of-a-sheet look, with "cancel",
// is ModelBrowserSnapshotTest's and is unchanged.
package ai.teemoon.app

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.ModelBrowserDoor
import ai.teemoon.providers.NearAIModelCatalog
import androidx.compose.material3.Surface
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Before
import org.junit.Rule
import org.junit.Test

abstract class ModelBrowserPushedLooks(private val light: Boolean) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(DeviceConfig.PIXEL_5.copy(screenWidth = 320, screenHeight = 900, density = com.android.resources.Density.MEDIUM), light, null), theme = paparazziTheme(light))
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private val rows = listOf(
        KnownModel("x-ai/grok-4.5", "Grok 4.5", "xAI", "\$3/\$15", contextWindow = "256K"),
        KnownModel("deepseek/deepseek-v4-flash", "DeepSeek V4 Flash", "DeepSeek", "\$0.17/\$0.35", contextWindow = "1M"),
        KnownModel("anthropic/claude-opus-4-6", "Claude Opus 4.6", "Anthropic", "\$15/\$75", contextWindow = "200K"),
    )

    /** Pushed from the where sheet: "‹" at the leading edge, no "cancel". */
    @Test fun browser_pushed_leadsWithBack() {
        paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { ModelBrowserScreen(ModelBrowserDoor(models = rows, title = "openrouter"), onSelect = {}, onCancel = {}, onBack = {}, selectedModel = "x-ai/grok-4.5") } } }
    }
}

class ModelBrowserPushedSnapshotTest : ModelBrowserPushedLooks(light = false)
class ModelBrowserPushedLightSnapshotTest : ModelBrowserPushedLooks(light = true)
