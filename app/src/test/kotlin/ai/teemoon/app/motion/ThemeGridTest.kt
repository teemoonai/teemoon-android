// The appearance grid (ThemeGrid.kt, the maintainer's pick "A", 2026-12-01): theme first, every theme as its own mini chat; a tap
// applies the theme and it persists; the selected one carries the check and `selected`, labelled "<name> theme"; two
// columns at font 1.0 and one at 2.0; and the grid takes any number of themes (16 here, test-only; the shipped 8 in four rows
// of two, or one at 2.0; an odd count leaves the last one at the start). Robolectric, the motion JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.JumpCharacterState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import ai.teemoon.app.AppSettings
import ai.teemoon.app.AppearanceSettingsScreen
import ai.teemoon.app.InMemoryPrefs
import ai.teemoon.app.TeemoonColors
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeCopy
import ai.teemoon.app.ThemeGrid
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.Themes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.toSize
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
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class ThemeGridTest {
    @get:Rule val rule = createComposeRule()
    private val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

    private fun appearance(settings: AppSettings, fontScale: Float = 1f, dark: Boolean = true) = rule.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
            TeemoonTheme(theme = Themes.of(settings.appTheme), dark = dark) { Surface(color = TeemoonColors.groupedBackground) {
                AppearanceSettingsScreen(settings, onBack = {})
            } }
        }
    }

    @Test fun aTapAppliesTheThemeAndItPersists() {
        val prefs = InMemoryPrefs(); val settings = AppSettings(prefs)
        assertEquals(Themes.TEEMOON.id, settings.appTheme)
        appearance(settings)
        rule.onNodeWithTag("theme.grid.mochi").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(Themes.MOCHI.id, settings.appTheme)
        assertEquals("a fresh read of the store", Themes.MOCHI.id, AppSettings(prefs).appTheme)
        rule.onNodeWithTag("theme.grid.mochi").assertIsSelected()
        rule.onNodeWithTag("theme.grid.teemoon").assertIsNotSelected()
    }

    @Test fun theGridComesFirstAndShowsEveryThemeTheSelectedOneCheckedAndSelected() {
        val settings = AppSettings(InMemoryPrefs()).apply { appTheme = Themes.SHIBA.id }
        appearance(settings)
        // theme first: the grid above the mode row and the font group
        // unclipped positions: the page is taller than the screen
        val grid = rule.onNodeWithTag("appearance.theme").fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }
        val mode = rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(androidx.compose.ui.text.AnnotatedString("mode"))), useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
        assertTrue("the grid ($grid px) sits above mode ($mode px)", grid <= mode)
        assertEquals(Themes.all.size, rule.onAllNodes(radio).fetchSemanticsNodes().size)
        for (t in Themes.all) {
            val cell = rule.onNodeWithTag("theme.grid.${t.id.stored}")
            cell.assertExists()
            val desc = cell.fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
            assertEquals(listOf(ThemeCopy.a11y(t.name)), desc)
            if (t == Themes.SHIBA) cell.assertIsSelected() else cell.assertIsNotSelected()
        }
        // one check, under shiba
        val checks = rule.onAllNodes(hasTestTag("theme.grid.check"), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals(1, checks.size)
        // unclipped: shiba's row (the last) is below the fold
        fun box(n: androidx.compose.ui.semantics.SemanticsNode) = androidx.compose.ui.geometry.Rect(n.positionInRoot, n.size.toSize())
        val shiba = box(rule.onNodeWithTag("theme.grid.${Themes.SHIBA.id.stored}").fetchSemanticsNode())
        assertTrue("the check sits in shiba's cell", shiba.contains(box(checks[0]).center))
    }

    @Test fun twoColumnsAtFont1() = assertEquals(2, columnsAt(1f))
    @Test fun oneColumnAtFont2() = assertEquals(1, columnsAt(2f))

    /** The columns the page draws at [fontScale]: the grid tags itself with them. */
    private fun columnsAt(fontScale: Float): Int {
        appearance(AppSettings(InMemoryPrefs()), fontScale, dark = false)
        return listOf(1, 2).single { rule.onAllNodes(hasTestTag("theme.grid.columns.$it")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun sixteenThemesLayOutInEightFullRowsOfTwo() {
        // test-only themes: the shipping themes, then recoloured copies of them up to sixteen (a ThemeSpec is data; the grid
        // keys on the spec)
        val sixteen: List<ThemeSpec> = List(16) { i -> Themes.all[i % Themes.all.size].let { t -> if (i < Themes.all.size) t else t.copy(identity = Color(0xFF000001 + i)) } }
        var selected by mutableStateOf(sixteen[11])
        rule.setContent { TeemoonTheme(theme = Themes.TEEMOON, dark = true) { Surface {
            Column(Modifier.verticalScroll(rememberScrollState())) { ThemeGrid(selected, onPick = { selected = it }, themes = sixteen) }
        } } }
        val cells = rule.onAllNodes(radio).fetchSemanticsNodes()
        assertEquals(16, cells.size)
        assertEquals(1, cells.count { it.config.getOrElse(SemanticsProperties.Selected) { false } })
        // two across, row by row (unclipped positions; the grid is taller than the screen): eight full rows
        val rows = cells.map { it.positionInRoot }.groupBy { it.y }.toSortedMap().values.map { r -> r.map { it.x }.sorted() }
        assertEquals(List(8) { 2 }, rows.map { it.size })
        assertTrue(rows.all { it.first() == rows[0].first() })
        assertTrue(rows[0][1] > rows[0][0])
    }

    /**
     * The shipped seven (1.2.0: teemoon and six animals, the maintainer 2026-12-02, the planning notes:504; cloud sheep kept
     * for later 2026-12-03): three full rows of two and a last row of one at font 1.0, seven rows of one at 2.0, in
     * Themes.all's order.
     */
    @Test fun theSevenThemesInRowsOfTwoAndOfOne() {
        assertEquals(7, Themes.all.size)
        for ((scale, expected) in listOf(1f to listOf(2, 2, 2, 1), 2f to List(7) { 1 })) {
            appearanceAt(scale)
            val cells = Themes.all.map { rule.onNodeWithTag("theme.grid.${it.id.stored}").fetchSemanticsNode().positionInRoot }
            val rows = cells.groupBy { it.y }.toSortedMap().values.map { it.size }
            assertEquals("font $scale", expected, rows)
            // every row starts under the first column
            assertTrue("font $scale", cells.groupBy { it.y }.values.all { r -> r.minOf { it.x } == cells.first().x })
            // reading order: row by row, left to right
            assertEquals("font $scale", cells, cells.sortedWith(compareBy({ it.y }, { it.x })))
        }
    }

    private var gridScale by mutableStateOf(1f)
    private var gridSet = false
    private fun appearanceAt(scale: Float) {
        gridScale = scale
        if (!gridSet) { gridSet = true; rule.setContent { val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, gridScale)) {
                TeemoonTheme(theme = Themes.TEEMOON, dark = false) { Surface { Column(Modifier.verticalScroll(rememberScrollState())) {
                    ThemeGrid(Themes.TEEMOON, onPick = {})
                } } }
            } } }
        rule.waitForIdle()
    }
}
