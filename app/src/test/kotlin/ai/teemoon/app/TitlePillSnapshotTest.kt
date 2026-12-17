// The chat title's pill (TitlePill.kt; iOS, the maintainer 2026-12-05 "Good"), in every theme Android ships, light and dark: the title in the theme's display
// font and ink, the lock and the chevron kept, the caption under it, all in one 44 dp pill between the round buttons, over a line of reply text that
// stands for the transcript behind it (Paparazzi draws no blur: the glass is the pill's fill, the blurred band is the device's). Plus the SOLID mode's
// pill (the plain ground: API 29-30 and the high-contrast stand-in), a long title, which ends inside the pill, and a Fireworks chat's
// pill, which has no caption and is the one-line pill with the title centred (backlog #61).
package ai.teemoon.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.Rule
import org.junit.Test

abstract class TitlePillLooks(private val light: Boolean) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(DeviceConfig.PIXEL_5.copy(screenWidth = 411 * 2, screenHeight = 110 * 2, density = Density.XHIGH, orientation = com.android.resources.ScreenOrientation.LANDSCAPE), light, null), useDeviceResolution = true, theme = paparazziTheme(light))

    @Composable private fun bar(mode: EdgeMode, title: String, caption: String) {
        Column(Modifier.fillMaxWidth().background(TeemoonColors.background)) {
            // a line of the transcript scrolled up behind the bar
            Text("start in alfama, then walk down to the river", color = TeemoonColors.label, modifier = Modifier.padding(start = 24.dp, top = 6.dp))
            NavBar(title = title, subtitle = caption, titleLeading = if (caption.isEmpty()) null else ({ VerifyingLock(verifying = false) }), titleChevron = true, onTitle = {}, titlePill = mode,
                leading = { CircleButton(Icons.AutoMirrored.Filled.List, "chats", {}) }, trailing = { CircleButton(Icons.Filled.Settings, "settings", {}) })
        }
    }

    private fun shot(theme: ThemeSpec, mode: EdgeMode, name: String, title: String = "two days in lisbon", caption: String = "end-to-end encrypted") =
        paparazzi.snapshot(name) { SnapshotLanding { TeemoonTheme(theme = theme, dark = !light) { bar(mode, title, caption) } } }

    @Test fun everyTheme() { for (t in Themes.all) shot(t, EdgeMode.BLUR, "pill_${t.id.stored}") }
    @Test fun solidMode() = shot(Themes.TEEMOON, EdgeMode.SOLID, "pill_solid_teemoon")
    /** A provider with no second line (Fireworks: AttestationState.NONE's caption is ""): the one-line pill, the title centred, no lock (backlog #61). */
    @Test fun noCaption() = shot(Themes.TEEMOON, EdgeMode.BLUR, "pill_noCaption_teemoon", caption = ai.teemoon.confidential.AttestationState.NONE.caption)
    @Test fun longTitle() = shot(Themes.NAP_CAT, EdgeMode.BLUR, "pill_long_napCat", title = "the slow way from alfama down to the river, the tram, and where to eat after dark")
}

class TitlePillSnapshotTest : TitlePillLooks(light = false)
class TitlePillLightSnapshotTest : TitlePillLooks(light = true)
