// ports: teemoonTests/LiftLayoutTests.swift (iOS v1.2.0; testThePlaceShowsWholeOrDropsBeforeTheName only; ANDROID LEADS: 64042a0f, iOS ported)
// The where chip's place is whole or absent (pm 2026-12-01, after the model chip moved to the body face: "gemma 4 e2b · on
// thi…" must never appear — a place cut mid-word reads as broken, and the locality glyph already says where). Light draws
// `model · place`; with no room for the whole place, the place and its " · " go together and the model keeps its own rule.
package ai.teemoon.app

import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class ChipPlaceWholeTest {
    @get:Rule val rule = createComposeRule()

    private data class Case(val theme: ThemeSpec, val width: Int, val scale: Float, val place: String)

    @Test fun thePlaceIsWholeWithItsSeparatorOrAbsent() {
        val cases = listOfNotNull(Themes.TEEMOON, AxisThemes.NAP_CAT_POSTER, LaterInTests.coconutCan).flatMap { t -> listOf(360, 411).flatMap { w -> listOf(1f, 2f).flatMap { s ->
            listOf("on this device", "the home server in the attic", "home").map { Case(t, w, s, it) } } } }
        var case by mutableStateOf(cases.first())
        rule.setContent { val c = case
            TeemoonTheme(theme = c.theme, dark = false) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, c.scale)) {
                    Box(Modifier.width(c.width.dp)) {
                        Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {},
                            whereChip = { io -> WhereChip("gemma 4 e2b", c.place, WhereLocality.PHONE, onClick = {}, iconOnly = io) },
                            webChip = { io -> WebSearchChip(WebSearchChipState.OFF, onClick = {}, iconOnly = io) })
                    }
                }
            }
        }
        var wholeSeen = 0
        val broken = cases.mapNotNull { c ->
            case = c; rule.waitForIdle()
            val nodes = rule.onAllNodes(hasTestTag("chip.place"), useUnmergedTree = true).fetchSemanticsNodes()
            val label = "${c.theme.id.stored} ${c.width}dp ×${c.scale} \"${c.place}\""
            // a dropped place is composed but never measured or placed: not drawn
            val node = nodes.singleOrNull()?.takeIf { it.layoutInfo.isPlaced } ?: return@mapNotNull null
            val text = node.config[SemanticsProperties.Text].joinToString("") { it.text }
            val out = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
            val layout = out.single()
            val cut = layout.hasVisualOverflow || layout.isLineEllipsized(0) || node.size.width < layout.size.width
            when {
                text != "· ${c.place}" -> "$label: drew \"$text\""
                cut -> "$label: \"$text\" cut to ${node.size.width}px of ${layout.size.width}px"
                else -> { wholeSeen++; null }
            }
        }
        assertEquals("a place drawn cut, or without its separator", emptyList<String>(), broken)
        assertTrue("no case drew the place at all: the test reads nothing", wholeSeen > 0)
    }
}
