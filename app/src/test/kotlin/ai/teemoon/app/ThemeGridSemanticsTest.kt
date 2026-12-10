// The appearance grid's miniature chats are pictures: TalkBack reads one control per card, its theme name, and never the
// scaled chat inside ("ask anything", the sample reply). WCAG 1.4.3 exempts such incidental text in a picture, which is why the
// smoke tour's live-text contrast check skips ThemeGridGeometry.MINI_TAG.
package ai.teemoon.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class ThemeGridSemanticsTest {
    @get:Rule val rule = createComposeRule()

    @Test fun aCardExposesOnlyItsThemeName() {
        rule.setContent { TeemoonTheme(theme = Themes.all.first()) { ThemeGrid(selected = Themes.all.first(), onPick = {}) } }
        rule.waitForIdle()
        for (t in Themes.all) {
            val cell = rule.onAllNodes(hasTestTag("theme.grid.${t.id.stored}")).fetchSemanticsNodes().single()
            assertEquals(listOf(ThemeCopy.a11y(t.name)), cell.config.getOrNull(SemanticsProperties.ContentDescription))
            assertNull("${t.id.stored}'s card reads text", cell.config.getOrNull(SemanticsProperties.Text))
        }
        // nothing inside a miniature is in the tree TalkBack reads
        assertEquals(0, rule.onAllNodes(hasText(COMPOSER_PLACEHOLDER, substring = true)).fetchSemanticsNodes().size)
        // the unmerged tree (what the tour walks) still has one tagged miniature per card, so the exemption has a target
        val minis = rule.onAllNodes(hasTestTag(ThemeGridGeometry.MINI_TAG), useUnmergedTree = true).fetchSemanticsNodes().size
        assertTrue("a miniature per card, got $minis", minis == Themes.all.size)
    }
}
