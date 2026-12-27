//  (2026-12-18): the sidebar's list ends ABOVE its search field. "earlier", the last section header, was cut in half
// where the list met the field at the sidebar's foot (themes-selected-row.png): the list ran to the field's top edge and its
// clip cut whatever line stood there. While more of the list lies below, the foot draws the ground with a 16 dp fade over
// the list's last stretch (sheetFooterBand, the phone sheet's search band), so the edge cuts nothing a reader can see.
// This sweeps the sidebar's height so lines of every kind meet the edge and reads the drawn pixels just above the field.
package ai.teemoon.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w951dp-h669dp-xhdpi", application = android.app.Application::class)
class SidebarListFootTest {
    @get:Rule val rule = createComposeRule()
    private val f = TrustUi112Fixtures
    private var heightDp by mutableIntStateOf(300)

    private fun near(a: Color, b: Color) = abs(a.red - b.red) < 0.02f && abs(a.green - b.green) < 0.02f && abs(a.blue - b.blue) < 0.02f

    @Test fun noLineIsCutWhereTheListMeetsTheSearchField() {
        rule.setContent { TeemoonTheme(dark = false) { Box(Modifier.width(375.dp).height(heightDp.dp)) {
            ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, sidebar = true, selectedId = "t4")
        } } }
        // the sidebar's own ground: its pane tone (sidebar tone, 2026-12-20), not the chat's
        val ground = TeemoonPalette.light(AppTintColor.ORANGE).pane().groupedBackground
        val density = 2   // xhdpi
        val cut = ArrayList<String>()
        for (h in 220..440 step 4) {
            heightDp = h
            rule.waitForIdle()
            val img = rule.onNodeWithTag("sidebar").captureToImage().toPixelMap()
            val sidebarTop = rule.onNodeWithTag("sidebar").getBoundsInRoot().top
            // the list's own bottom edge is the field's top: the clip that cut "earlier"
            val footTop = ((rule.onNodeWithTag("threads.list").getBoundsInRoot().bottom - sidebarTop).value * density).toInt()
            // the list's last 2 dp above the field: nothing but the ground
            val ink = (footTop - 2 * density until footTop).sumOf { y -> (0 until img.width).count { x -> !near(img[x, y], ground) } }
            if (ink > 0) cut += "${h} dp: $ink pixels of the list drawn at the field's edge"
        }
        assertTrue("a line is cut where the list meets the search field:\n" + cut.joinToString("\n"), cut.isEmpty())
    }
}
