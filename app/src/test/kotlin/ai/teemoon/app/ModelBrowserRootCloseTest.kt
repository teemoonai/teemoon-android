// Backlog #62 (the maintainer, Pixel a7b5f04c1, 2026-12-13): "if i choose fireworks, click title, click on choose e2ee models, then
// the browse models has cancel button instead of X". That path is the trust sheet's encrypted picker (MainActivity's
// Route.Browse(encryptedOnly)): the browser as the ROOT of its own sheet, onBack null. It led with the text pill
// "cancel"; every other sheet root here closes with the shared X (DesignKit's CircleButton(Icons.Filled.Close, "close"):
// the trust sheet it came from, where, settings, chats, sources). The pushed browser (#17) keeps its back "‹".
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
class ModelBrowserRootCloseTest {
    @get:Rule val rule = createComposeRule()

    private val models = listOf(
        KnownModel("vendor/model-1", "model 1", "vendor", "\$1/\$2"),
        KnownModel("vendor/model-2", "model 2", "vendor", "\$3/\$4"),
    )
    private var closes = 0
    private val picked = mutableListOf<KnownModel>()

    /** As MainActivity presents the trust sheet's encrypted picker: no onBack, the sheet's own root. */
    private fun showRoot(dark: Boolean = true, selected: String = "") = rule.setContent {
        TeemoonTheme(dark = dark) {
            ModelBrowserScreen(ModelBrowserDoor(models = models), onSelect = { picked += it }, onCancel = { closes++ },
                selectedModel = selected)
        }
    }

    @Test fun root_closesWithTheSharedX_notACancelPill() {
        showRoot()
        rule.onNodeWithContentDescription("close").assertIsDisplayed().assertHasClickAction()
        rule.onAllNodesWithText("cancel").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("back").assertCountEquals(0)
    }

    @Test fun root_light_closesWithTheSharedXToo() {
        showRoot(dark = false)
        rule.onNodeWithContentDescription("close").assertIsDisplayed()
        rule.onAllNodesWithText("cancel").assertCountEquals(0)
    }

    @Test fun root_xDismisses_withoutChangingTheSelection() {
        showRoot(selected = "vendor/model-1")
        rule.onNodeWithContentDescription("close").performClick()
        rule.waitForIdle()
        assertEquals("the X dismisses the sheet", 1, closes)
        assertEquals("closing picks nothing: the selection stays as it was", emptyList<KnownModel>(), picked)
    }

    /** Same 44dp chrome circle as the other sheets' X; the touch target Android owes it is 48dp. */
    @Test fun root_xHitTargetIsAtLeast48dp() {
        showRoot()
        rule.onNodeWithContentDescription("close").assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
    }
}
