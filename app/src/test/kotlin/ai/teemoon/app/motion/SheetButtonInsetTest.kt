//  (the maintainer 2026-12-13: "in ios the corners are designed so that they look correct next to each other but in android,
// we're using the standard rounded corner and it doesnt look right next to the circle buttons"; the review's decision 2026-12-14:
// variant B with the sheet's corner still the display's). A sheet's round header buttons sit concentric with the sheet's
// corner: inset = corner − 22 (the 44 dp disc's radius), the same from the top and from the side, so the disc's centre is
// the corner arc's centre. The corner itself stays the display's radius less the sheet's float inset (screen → sheet → X,
// iOS's nesting). Held for three display radii, the X at the start and a trailing button at the end, through the shipped
// NavBar in a sheet page (GroupedPage under IosSheet's content inset), and once end to end through IosSheet.
package ai.teemoon.app.motion

import ai.teemoon.app.*

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class SheetButtonInsetTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theInsetIsTheCornerLessTheDiscsRadius() {
        assertEquals(22.dp, SheetButtons.RADIUS)
        // no display radius (Paparazzi): 52 - 8 = 44 at rest, so 22, the review's number
        assertEquals(22.dp, SheetButtons.inset(44.dp))
        assertEquals(30.dp, SheetButtons.inset(52.dp))
        // a corner too tight to nest in keeps today's 8
        assertEquals(SheetButtons.MIN_INSET, SheetButtons.inset(20.dp))
        assertEquals(8.dp, SheetButtons.MIN_INSET)
    }

    @Test fun theDiscsCentreIsTheCornerArcsCentre_forThreeDisplayRadii() {
        var corner by mutableStateOf(0.dp)
        var width: Float
        compose.setContent {
                // the sheet's frame: its top-left is the origin the corner is measured from
                Box(Modifier.size(395.dp, 600.dp).testTag("frame")) {
                    CompositionLocalProvider(LocalSheetCorner provides { corner }) {
                        Box(Modifier.fillMaxSize().padding(top = SHEET_CONTENT_TOP)) {
                            GroupedPage(header = {
                                NavBar("who can read this?", leading = { CircleButton(Icons.Filled.Close, "close", {}) },
                                    trailing = { CircleButton(Icons.Filled.Add, "new chat", {}) })
                            }) { Text("a page") }
                        }
                    }
                }
        }
        for (display in listOf(44.dp, 52.dp, 60.dp)) {
            corner = display - SHEET_SIDE_INSET   // at rest, as IosSheet works it out
            compose.waitForIdle()
            val frame = compose.onNodeWithTag("frame").getUnclippedBoundsInRoot()
            width = (frame.right - frame.left).value
            val x = compose.onNodeWithContentDescription("close", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val plus = compose.onNodeWithContentDescription("new chat", useUnmergedTree = true).getUnclippedBoundsInRoot()
            val xc = Offset(((x.left + x.right) / 2 - frame.left).value, ((x.top + x.bottom) / 2 - frame.top).value)
            val pc = Offset(((plus.left + plus.right) / 2 - frame.left).value, ((plus.top + plus.bottom) / 2 - frame.top).value)
            assertNear("display $display: the X's centre x on the top-start arc's centre", corner, xc.x)
            assertNear("display $display: the X's centre y on the top-start arc's centre", corner, xc.y)
            assertNear("display $display: the trailing button's centre x on the top-end arc's centre", width.dp - corner, pc.x)
            assertNear("display $display: the trailing button's centre y on the top-end arc's centre", corner, pc.y)
        }
    }

    @Test fun throughIosSheetAtRest() {
        // Robolectric reports no display radius, so IosSheet takes its 52 dp fallback: the corner at rest is 44, the X at 22
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                IosSheet(visible = true, tops = listOf(SheetDetents.MEDIUM), onDismiss = {}, grabber = true, containerColor = Color.Black, atRest = true) {
                    GroupedPage(header = { NavBar("where", leading = { CircleButton(Icons.Filled.Close, "close", {}) }) }) { Text("a page") }
                }
            }
        }
        compose.waitForIdle()
        val sheet = compose.onNodeWithTag("sheet").getUnclippedBoundsInRoot()
        val x = compose.onNodeWithContentDescription("close", useUnmergedTree = true).getUnclippedBoundsInRoot()
        // the sheet's tag sits outside its side padding: its frame starts SHEET_SIDE_INSET in
        val left = sheet.left + SHEET_SIDE_INSET
        assertNear("the X's centre x", 44.dp, ((x.left + x.right) / 2 - left).value)
        assertNear("the X's centre y", 44.dp, ((x.top + x.bottom) / 2 - sheet.top).value)
    }

    private fun assertNear(what: String, want: Dp, got: Float) =
        assertEquals("$what: want ${want.value}, got $got", want.value, got, 0.5f)
}
