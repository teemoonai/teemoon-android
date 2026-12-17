// Backlog #47 (the maintainer 2026-12-12): the composer's bottom row with a short model name ("grok 4.7") and a long one
// ("glm-5.3-flash"), dark and light, at 412 dp — "+", the where chip and "web" sit left at the row's gap whatever the
// label's length, send at the right edge. ComposerChipsTogetherTest measures it; these are the stills (proof/47/).
package ai.teemoon.app

import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

abstract class ComposerChipsTogetherShots(private val light: Boolean) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenWidth = 824, screenHeight = 272,
        density = com.android.resources.Density.XHIGH, orientation = com.android.resources.ScreenOrientation.LANDSCAPE,
        nightMode = if (light) com.android.resources.NightMode.NOTNIGHT else com.android.resources.NightMode.NIGHT), theme = paparazziTheme(light))

    private fun shot(model: String) = paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface {
        Column(Modifier.padding(16.dp)) {
            Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {},
                whereChip = { io -> WhereChip(model, "openrouter", WhereLocality.CLOUD, onClick = {}, iconOnly = io) },
                webChip = { io -> WebSearchChip(WebSearchChipState.OFF, onClick = {}, iconOnly = io) })
        }
    } } }

    @Test fun shortName() = shot("grok 4.7")
    @Test fun longName() = shot("glm-5.3-flash")
}

class ComposerChipsTogetherSnapshotTest : ComposerChipsTogetherShots(light = false)
class ComposerChipsTogetherLightSnapshotTest : ComposerChipsTogetherShots(light = true)
