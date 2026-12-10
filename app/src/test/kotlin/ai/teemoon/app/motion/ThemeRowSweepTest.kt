// The theme row's sweep (the layout sweep's rules, ThemeSweep.kt): the row open over the real chat in each of the shipped
// themes, dark and light, sliding to the next theme (live, as a person sees it). Findings: a slot or the name label off the
// screen; the label over the panel; the label's name under its contrast floor on its plate, measured on the rendered pixels
// (SweepCollector.renderedContrast). Zero expected. (The wheel's sweep, retired with it, held its bubbles' outlines too; the
// row's characters stand on the chat itself, as the seated one does.)
package ai.teemoon.app.motion

import ai.teemoon.app.MotionReadout
import ai.teemoon.app.Themes
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class ThemeRowSweepTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun theRowInEveryThemeAndModeHasNoFindings() {
        MotionReadout.on = false
        val c = RowChat(rule)
        val sweep = SweepCollector(rule)
        val all = Themes.all
        val findings = ArrayList<Finding>()
        var cases = 0
        for ((i, t) in all.withIndex()) for (dark in listOf(true, false)) {
            val case = "${t.id.stored} ${if (dark) "dark" else "light"} row"
            cases++
            c.open(t, dark)
            c.press(); c.slide((i + 1) % all.size, settle = 700)
            val root = rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().boundsInRoot
            val panel = c.panel()
            for (tag in all.map { "themeRow.slot.${it.id.stored}" } + "themeRow.name") {
                val b = c.box(c.node(tag))
                if (b.left < root.left || b.right > root.right || b.top < root.top) findings += Finding(FindingKind.TARGET, case, "$tag $b is off the screen")
            }
            if (c.box(c.node("themeRow.name")).bottom > panel.top) findings += Finding(FindingKind.TARGET, case, "the label reaches the panel")
            findings += sweep.renderedContrast(case, ContrastScope.Tag("themeRow.name"))
            c.slide(i); c.release()
        }
        println("[row sweep] $cases cases, ${findings.size} findings")
        findings.forEach { println("[row sweep] ${it.kind} ${it.case}: ${it.detail}") }
        assertEquals(Themes.all.size * 2, cases)
        assertEquals(findings.joinToString("\n") { "${it.kind} ${it.case}: ${it.detail}" }, 0, findings.size)
    }
}
