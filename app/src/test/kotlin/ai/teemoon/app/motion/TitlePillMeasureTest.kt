// The title pill composes nothing while it is measured (fix/120-ime-dark, 2026-12-05). 86f7abd3/344d035c decided the trust
// caption's centring in a BoxWithConstraints, a subcomposition, so every measure of the title bar with new constraints ran a
// composition INSIDE the layout pass. A composition takes a snapshot, which hands the pending state changes to every
// snapshotFlow; under the Compose test runtime those collectors resume on the spot, and ChatScreen's room-loss scroll then
// called LazyListState.scrollBy -> forceRemeasure from inside that measure: "performMeasureAndLayout called during measure
// layout" (FollowContractTest 11/11, ScreenInvariantsTest on the Pixel), the composer's focus dropped as the keyboard rose (the
// scroll had begun), and the next activity drew nothing (the smoke tour, every theme, e9fb2c08). Before the caption wrap the
// title bar had no subcomposition at all; this holds it there: the global snapshot does not move while the bar is measured.
package ai.teemoon.app.motion

import ai.teemoon.app.CircleButton
import ai.teemoon.app.EdgeMode
import ai.teemoon.app.NavBar
import ai.teemoon.app.SendGateFixtures
import ai.teemoon.app.TeemoonColors
import ai.teemoon.app.TeemoonTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class TitlePillMeasureTest {
    @get:Rule val rule = createComposeRule()

    @Test fun theTitlePillComposesNothingWhileItIsMeasured() {
        val captions = listOf("on your own machine", SendGateFixtures.snapshot(SendGateFixtures.nvidiaOutage).chip.label)
        var width by mutableStateOf(411)
        var caption by mutableStateOf(captions[0])
        val moved = ArrayList<String>(); var measured = 0
        rule.setContent {
            TeemoonTheme(dark = true) {
                // the bar measured at the width the state names; the snapshot id read either side of that measure
                Layout(content = {
                    NavBar(title = "lisbon weekend plan", subtitle = caption, subtitleColor = TeemoonColors.secondaryLabel, titleChevron = true, onTitle = {},
                        titlePill = EdgeMode.BLUR,
                        leading = { CircleButton(Icons.AutoMirrored.Filled.List, "chats", {}) },
                        trailing = { CircleButton(Icons.Filled.Settings, "settings", {}) })
                }) { ms, c ->
                    val w = width.dp.roundToPx()
                    val before = Snapshot.current.snapshotId
                    val p = ms.single().measure(Constraints(maxWidth = w, maxHeight = c.maxHeight))
                    val after = Snapshot.current.snapshotId
                    measured++
                    if (after != before) moved += "$w px, \"$caption\": the snapshot moved $before -> $after"
                    layout(p.width, p.height) { p.place(0, 0) }
                }
            }
        }
        rule.waitForIdle()
        moved.clear(); measured = 0
        // new widths (the keyboard, a rotation, a sheet resizing the window) and a caption that changes ("checking …" → the verdict)
        for (w in listOf(360, 320, 411)) for (c in captions) { width = w; caption = c; rule.waitForIdle() }
        assertTrue("the bar was never re-measured (the test reads nothing)", measured >= 6)
        assertEquals("the title bar ran a composition inside its measure", emptyList<String>(), moved)
    }
}
