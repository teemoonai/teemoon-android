// Back from a model's card returns to the list where it was (the maintainer, Pixel 4d7bec30, 2026-12-09: "Back doesn't go back to
// where I was scrolled to in model browser"). iOS pushes the card on the browser's NavigationStack
// (`.navigationDestination(item: $detailModel)`, ModelBrowserView.swift:90 (iOS v1.2.0)), so the List stays alive under it and
// keeps its offset, search text and filters. Android swapped the list out for the card, and the list's ScrollState —
// remembered inside the list — was dropped with it: back landed at the top.
package ai.teemoon.app

import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.ModelBrowserDoor
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class ModelBrowserBackScrollTest {
    @get:Rule val rule = createComposeRule()

    private val models = (1..120).map { KnownModel("vendor/model-$it", "model $it", "vendor", "\$1/\$2", contextWindow = "128K") }

    private fun show() = rule.setContent {
        TeemoonTheme(dark = true) { ModelBrowserScreen(ModelBrowserDoor(models = models), onSelect = {}, onCancel = {}) }
    }

    /** Scroll [row] into view, open its card, go back: the row is where it was on screen. */
    private fun roundTrip(row: String) {
        rule.onNodeWithText(row).performScrollTo()
        rule.waitForIdle()
        val before = rule.onNodeWithText(row).fetchSemanticsNode().boundsInRoot.top
        assertTrue("the list scrolled away from its top to reach $row (row at $before px)", before > 0f)
        rule.onNodeWithText(row).performTouchInput { longClick() }
        rule.onNodeWithText("model info").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("back").performClick()
        rule.waitForIdle()
        val after = rule.onNodeWithText(row).fetchSemanticsNode().boundsInRoot
        assertEquals("back returns to the list where it was: $row's top", before, after.top, 2f)
    }

    @Test fun backFromACardKeepsTheListsScroll() {
        show()
        roundTrip("model 87")
    }

    @Test fun backFromACardKeepsTheSearchAndItsScroll() {
        show()
        rule.onNode(hasSetTextAction()).performTextInput("model 1")
        rule.waitForIdle()
        roundTrip("model 117")
        rule.onNode(hasSetTextAction()).assert(hasText("model 1"))   // the search text is still in the field
    }
}
