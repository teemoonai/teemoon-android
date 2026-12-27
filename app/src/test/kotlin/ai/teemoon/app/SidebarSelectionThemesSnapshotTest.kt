//  call 4 (2026-12-18, revised for every theme): the sidebar with the open chat selected, every theme in light (left)
// and dark (right), at the sidebar's real 375 dp width — the solid accent with white text where white reads at 4.5:1 on it,
// else the 18 % wash with the theme's ink and the 3 dp leading bar. docs/35-duo-polish/themes-selected-row.png is these
// seven goldens stacked.
//
// ONE WINDOW PER THEME (2026-12-18: a grey smudge under the compose button in light pond, slow sloth, axolotl and shiba).
// The smudge was this test's, not the app's: a 10 dp control's spot shadow is cast from a light at the window's top centre,
// so the further down the window a button sits, the further below it its shadow falls. The old sheet stacked all seven
// themes in one 2.5k-dp window and the lower a theme's row, the further its shadow slid off its button. The app's sidebar
// header is always at the window's top, so every theme here sits there too, and its shadow is teemoon's
// (SidebarComposeShadowTest reads these goldens and holds each theme's shadow to teemoon's).
// The 330 dp cell is shorter than the list, so each golden also shows the list's foot fading out above the search field
// (2026-12-18: "earlier" was cut in half by the field's edge; SidebarListFootTest).
package ai.teemoon.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.TimeZone

/** One theme's window: its measures, shared with SidebarComposeShadowTest, which reads the goldens at them. */
internal object SidebarThemeSheet {
    const val CELL_W = 375; const val CELL_H = 330; const val LABEL = 28; const val GAP = 8
    const val WIDTH = 2 * CELL_W + 3 * GAP; const val HEIGHT = GAP + LABEL + CELL_H + GAP
    /** The golden's name for [theme] (Paparazzi lowercases it). */
    fun golden(theme: ThemeSpec) = "src/test/snapshots/images/ai.teemoon.app_SidebarSelectionThemesSnapshotTest_everyThemeLightAndDark_${theme.id.stored.lowercase()}.png"
}

class SidebarSelectionThemesSnapshotTest {
    private val s = SidebarThemeSheet
    @get:Rule val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenWidth = s.WIDTH * 2, screenHeight = s.HEIGHT * 2,
        density = Density.XHIGH, orientation = ScreenOrientation.LANDSCAPE), useDeviceResolution = true, theme = paparazziTheme(false))
    private val f = TrustUi112Fixtures
    // The row times render in the default zone; pin UTC so the goldens read the same on every machine (as DuoPolishSnapshotTest).
    private var savedZone: TimeZone? = null
    @Before fun setUp() { savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC")) }
    @After fun tearDown() { savedZone?.let { TimeZone.setDefault(it) } }

    @Test fun everyThemeLightAndDark() { for (t in Themes.all) paparazzi.snapshot(t.id.stored) { SnapshotLanding {
        Row(Modifier.background(Color(0xFF8E8E93)).padding(s.GAP.dp), horizontalArrangement = Arrangement.spacedBy(s.GAP.dp)) {
            for (d in listOf(false, true)) Column {
                Text("${t.name} · ${if (d) "dark" else "light"}", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 4.dp).size(s.CELL_W.dp, s.LABEL.dp))
                Box(Modifier.size(s.CELL_W.dp, s.CELL_H.dp)) {
                    TeemoonTheme(dark = d, theme = t) {
                        ThreadsScreen(f.threads.take(4), onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, sidebar = true, selectedId = "t1")
                    }
                }
            }
        }
    } } }
}
