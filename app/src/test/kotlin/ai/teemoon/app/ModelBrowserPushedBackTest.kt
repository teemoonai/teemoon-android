// Backlog #17 (pm, 1.2.1 plan): the browser PUSHED from another screen leads with the back control "‹", as iOS's pushed
// navigation does; as the root of its own sheet it closed with "cancel" (the shared X since #62). iOS: ModelBrowserView.swift:20-21 (iOS v1.2.1)
// ("False when pushed inside another stack (the where sheet, §4e): no stack of its own, the back arrow, no cancel"), the
// cancel only `if embedsNavigationStack` (:116-119); the where sheet pushes it (`.navigationDestination(item: $browseTarget)`,
// WhereSheetView.swift:350, `embedsNavigationStack: false` at WhereSheetView+Actions.swift:194), the trust ladder presents
// it as a sheet of its own (TrustLadderView+None.swift:266-270) and keeps cancel. Android drew "cancel" in both.
package ai.teemoon.app

import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.ModelBrowserDoor
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class ModelBrowserPushedBackTest {
    @get:Rule val rule = createComposeRule()

    private val models = listOf(KnownModel("vendor/model-1", "model 1", "vendor", "\$1/\$2"))
    private var backs = 0
    private var cancels = 0

    private fun show(pushed: Boolean, dark: Boolean = true) = rule.setContent {
        TeemoonTheme(dark = dark) {
            ModelBrowserScreen(ModelBrowserDoor(models = models), onSelect = {}, onCancel = { cancels++ },
                onBack = if (pushed) ({ backs++ }) else null)
        }
    }

    @Test fun pushed_leadsWithBack_andItPops() {
        show(pushed = true)
        rule.onNodeWithContentDescription("back").assertIsDisplayed().assertHasClickAction().performClick()
        rule.waitForIdle()
        assertEquals("back pops to the screen that pushed the browser", 1, backs)
        assertEquals("back is not a dismissal", 0, cancels)
        rule.onAllNodesWithText("cancel").assertCountEquals(0)
    }

    /** The glyph is drawn at iOS's 44pt; the touch target Android owes it is 48dp (Compose widens a smaller clickable's hit area). */
    @Test fun pushed_backHitTargetIsAtLeast48dp() {
        show(pushed = true)
        rule.onNodeWithContentDescription("back").assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
    }

    @Test fun pushed_light_leadsWithBackToo() {
        show(pushed = true, dark = false)
        rule.onNodeWithContentDescription("back").assertIsDisplayed()
        rule.onAllNodesWithText("cancel").assertCountEquals(0)
    }

    /** The root's close is the shared X since #62 (ModelBrowserRootCloseTest); it was "cancel" when #17 landed. */
    @Test fun root_closesWithX_andNoBack() {
        show(pushed = false)
        rule.onAllNodesWithContentDescription("back").assertCountEquals(0)
        rule.onAllNodesWithText("cancel").assertCountEquals(0)
        rule.onNodeWithContentDescription("close").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(1, cancels)
        assertEquals(0, backs)
    }
}
