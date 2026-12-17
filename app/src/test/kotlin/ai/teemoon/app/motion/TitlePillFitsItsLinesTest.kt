// The chat title's pill fits its lines (backlog #61, the maintainer 2026-12-13 on the Pixel, a7b5f04c1: "if you choose a provider that doesnt
// show a secondary line in the title bar, then the title capsule is still sized to accomodate two lines. for example, fireworks").
// A provider that cannot be attested (Fireworks, Kimi K3: TrustChipMode.NONE) has AttestationState.NONE's caption, "" ("no indicator
// shown"), and ChatScreen hands NavBar `trust.chip.label` as is: a NON-null empty subtitle. NavBar drew it as an empty Text, one
// caption line tall, under the title, so the pill kept the two-line height with the title pushed up into its top half. An empty caption
// is no caption: the pill is the one-line pill (the 44 dp minimum, the buttons', with the title centred in it), and a caption that
// arrives or leaves (a provider or model switch in the chat) resizes the pill with the theme's spatial motion, never a jump.
// Robolectric, so it lives in the motion check's JVM (app/build.gradle.kts).
package ai.teemoon.app.motion

import ai.teemoon.app.CircleButton
import ai.teemoon.app.EdgeMode
import ai.teemoon.app.NavBar
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TrustChipModel
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.TrustChipMode
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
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
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class TitlePillFitsItsLinesTest {
    @get:Rule val rule = createComposeRule()

    private val title = "fireworks chat"
    /** What ChatScreen hands NavBar for a Fireworks chat: the NONE chip's own caption (TrustChipModel.from, as TrustPresentation builds it). */
    private val fireworksCaption = TrustChipModel.from(TrustChipMode.NONE, AttestationState.NONE).label
    /** near.ai's second line. */
    private val nearCaption = AttestationState.OK.caption

    private var subtitle by mutableStateOf<String?>(null)
    private var scale by mutableStateOf(1f)

    private fun setBar() = rule.setContent {
        TeemoonTheme(dark = true) {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Box(Modifier.width(411.dp)) {
                    NavBar(title = title, subtitle = subtitle, wordArtTitle = true, titleChevron = true, onTitle = {}, titlePill = EdgeMode.BLUR,
                        leading = { CircleButton(Icons.AutoMirrored.Filled.List, "chats", {}) },
                        trailing = { CircleButton(Icons.Filled.Settings, "settings", {}) })
                }
            }
        }
    }

    private fun pill(): Rect = rule.onAllNodes(hasTestTag("chat.titleBlock"), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
    private fun titleText(): Rect = rule.onAllNodes(hasText(title), useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot
    private val px get() = rule.density.density

    private data class Look(val pillHeight: Float, val titleOffCentre: Float, val captionNodes: Int)
    private fun look(caption: String?, s: Float): Look {
        subtitle = caption; scale = s; rule.waitForIdle()
        val p = pill(); val t = titleText()
        return Look(p.height, abs(t.center.y - p.center.y), rule.onAllNodes(hasTestTag("chat.trustChip"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test fun aFireworksChatsPillIsTheOneLinePill() {
        assertEquals("the fixture: a Fireworks chat's caption is AttestationState.NONE's empty one", "", fireworksCaption)
        setBar()
        // the default size (the pill at the buttons' 44 dp either way: the title must be centred in it) and larger text, where the
        // two-line pill outgrows 44 dp and the one-line one does not
        val broken = listOf(1f, 1.3f, 2f).flatMap { s ->
            val one = look(null, s); val fw = look(fireworksCaption, s); val two = look(nearCaption, s)
            listOfNotNull(
                if (fw.captionNodes != 0) "×$s: an empty caption drew a caption line (${fw.captionNodes} chat.trustChip node)" else null,
                if (abs(fw.pillHeight - one.pillHeight) > 0.5f) "×$s: the Fireworks pill is ${fw.pillHeight / px} dp, the one-line pill ${one.pillHeight / px} dp (two lines: ${two.pillHeight / px} dp)" else null,
                if (fw.titleOffCentre > 0.75f * px) "×$s: the Fireworks title sits ${fw.titleOffCentre / px} dp off the pill's centre (one line: ${one.titleOffCentre / px} dp)" else null,
                if (s >= 1.3f && two.pillHeight <= one.pillHeight) "×$s: near.ai's two-line pill (${two.pillHeight / px} dp) is no taller than the one-line pill (${one.pillHeight / px} dp)" else null,
            )
        }
        assertEquals("the title pill sized for a caption it does not draw", emptyList<String>(), broken)
    }

    /** A provider or model switch in the chat (Fireworks ↔ near.ai) resizes the pill through the theme's spatial motion, never in one frame. */
    @Test fun aSwitchResizesThePillWithoutAJump() {
        scale = 1.3f   // the two pills differ in height here (at 1.0 both are the buttons' 44 dp)
        setBar()
        val broken = ArrayList<String>()
        for ((from, to) in listOf(fireworksCaption to nearCaption, nearCaption to fireworksCaption)) {
            subtitle = from; rule.mainClock.autoAdvance = true; rule.waitForIdle()
            val start = pill().height
            rule.mainClock.autoAdvance = false
            subtitle = to
            val heights = ArrayList<Float>()
            repeat(60) { rule.mainClock.advanceTimeByFrame(); heights += pill().height }
            rule.mainClock.autoAdvance = true; rule.waitForIdle()
            val end = pill().height
            val label = "${if (from.isEmpty()) "fireworks" else "near.ai"} → ${if (to.isEmpty()) "fireworks" else "near.ai"}"
            if (abs(end - start) < 4 * px) { broken += "$label: the pill went from ${start / px} to ${end / px} dp, no resize to watch"; continue }
            val between = heights.filter { abs(it - start) > 0.5f && abs(it - end) > 0.5f }
            val biggestStep = (listOf(start) + heights).zipWithNext { a, b -> abs(b - a) }.max()
            if (between.size < 3) broken += "$label: ${start / px} → ${end / px} dp in ${between.size} in-between frame(s): ${heights.map { it / px }}"
            if (biggestStep > abs(end - start) * 0.6f) broken += "$label: one frame moved ${biggestStep / px} of ${abs(end - start) / px} dp"
        }
        assertTrue("the pill jumped instead of resizing: $broken", broken.isEmpty())
    }
}
