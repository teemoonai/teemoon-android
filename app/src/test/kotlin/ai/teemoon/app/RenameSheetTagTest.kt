// The rename sheet's tags are contract (TitlesJourneyTest, SmokeTourTest): in every theme, the sheet is `rename.sheet` and its
// field `rename.field`. A theme's pattern (ThemeDecor.themePattern, theme-all-views 9a2e3213) tags its node "theme.pattern"; set
// OUTSIDE the sheet's own tag it took the node's tag, and the four patterned themes' sheets had none (the smoke tour on install
// e3019c72, 2026-11-30: butter tin, mochi, nap cat and cloud sheep timed out "waiting for the rename sheet" with it on screen).
package ai.teemoon.app

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class RenameSheetTagTest {
    @get:Rule val rule = createComposeRule()

    @Test fun everyThemesRenameSheetCarriesItsTags() {
        var theme by mutableStateOf(Themes.all.first())
        rule.setContent { TeemoonTheme(theme = theme) { RenameSheetContent(RenameState("lisbon weekend plan"), onCancel = {}, onSave = {}) } }
        val missing = Themes.all.filter { t ->
            theme = t; rule.waitForIdle()
            val sheet = rule.onAllNodes(hasTestTag("rename.sheet"), useUnmergedTree = true).fetchSemanticsNodes().size
            val field = rule.onAllNodes(hasSetTextAction() and hasAnyAncestor(hasTestTag("rename.field")), useUnmergedTree = true).fetchSemanticsNodes().size
            sheet != 1 || field != 1
        }.map { it.id.stored }
        assertEquals("themes whose rename sheet lost a tag", emptyList<String>(), missing)
    }
}
