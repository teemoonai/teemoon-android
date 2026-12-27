// protects: the chat's title pill stays in the room between the bar's buttons (2026-12-27: with the panel open on the unfolded phone it lay
// over the new-chat button in every theme with a wide title face), at every width, title and text size; centred when there is room.
package ai.teemoon.app

import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w1376dp-h1032dp-mdpi", application = android.app.Application::class)
class TitlePillRoomTest {
    @get:Rule val rule = createComposeRule()

    private enum class Beside { LIST, PANEL, NEITHER }
    private data class Case(val theme: ThemeSpec, val dark: Boolean, val beside: Beside, val title: String, val scale: Float = 1f, val width: Int = 951) {
        override fun toString() = "${theme.id.stored} ${if (dark) "dark" else "light"}, $width dp, $beside, x$scale, \"${title.take(12)}\""
    }
    private val short = "chat"; private val usual = "summarise the lease agreement"
    private val long = "summarise the lease agreement and everything the landlord wrote about it since the spring, then draft a reply"
    private var case by mutableStateOf(Case(Themes.TEEMOON, false, Beside.LIST, short))

    private fun show() = rule.setContent { val c = case
        key(c) { TeemoonTheme(theme = c.theme, dark = c.dark) { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, c.scale)) {
            Box(Modifier.requiredSize(c.width.dp, 669.dp)) {
                DuoChatFrame(DuoLayout.expanded(c.width.toFloat(), 669f), remember { SidebarFold(c.beside != Beside.LIST) }, DuoLayout.split(c.width.toFloat(), null), forceFold = false,
                    inspector = if (c.beside == Beside.PANEL) ({ Box(Modifier.fillMaxSize()) }) else null, list = { Box(Modifier.fillMaxSize()) }, onNew = {}, chat = {
                        ChatScreen(focusOnEmpty = false, vm = remember { ChatViewModel(provider = { null }) }, title = c.title, trust = remember { TrustUi112Fixtures.snapshot(incidents = false) },
                            hasProvider = true, onOpenSettings = {}, onBack = {}, whereModel = "glm-5.1", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                    })
            }
        } } }
    }

    private fun nodes(tag: String): List<SemanticsNode> = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()
    /** What is wrong with the pill in [c]: over a button or nearer than the bar's 8 dp gap, or off the middle with room to be there. */
    private fun wrong(c: Case): List<String> {
        case = c; rule.waitForIdle()
        val bar = nodes("chat.titleBar").single().boundsInRoot; val pill = nodes("chat.titleBlock").single().boundsInRoot
        val leading = (nodes("chat.sidebarToggle") + nodes("chat.compose") + rule.onAllNodes(hasContentDescription("chats"), useUnmergedTree = true).fetchSemanticsNodes()).map { it.boundsInRoot }
        val trailing = nodes("chat.settings").map { it.boundsInRoot }
        val wide = DuoLayout.expanded(c.width.toFloat(), 669f)
        assertEquals("$c: the buttons in front of the title", if (!wide) 1 else if (c.beside == Beside.LIST) 0 else 2, leading.size); assertEquals("$c: settings", 1, trailing.size)
        val from = (leading.maxOfOrNull { it.right } ?: (bar.left)); val to = trailing.minOf { it.left }
        val middle = (bar.left + bar.right) / 2; val half = pill.width / 2
        return listOfNotNull("$c: the pill ${pill.left}..${pill.right} is not between ${from + 8} and ${to - 8}".takeIf { pill.left < from + 7.5f || pill.right > to - 7.5f },
            "$c: room in the middle, yet the pill sits ${(pill.left + pill.right) / 2 - middle} off it".takeIf { middle - half >= from + 9 && middle + half <= to - 9 && abs((pill.left + pill.right) / 2 - middle) > 1f },
            "$c: the title is cut to nothing (${pill.width})".takeIf { pill.width < 90 })
    }

    @Test fun thePillNeverLiesOverAButtonInAnyTheme() {
        show()
        val cases = Themes.all.flatMap { t -> listOf(false, true).flatMap { d -> Beside.entries.flatMap { b -> listOf(short, usual, long).map { Case(t, d, b, it) } } } }
        assertEquals("the pill and the buttons", emptyList<String>(), cases.flatMap(::wrong))
    }

    @Test fun norAtAnyWidthOrTextSize() {
        show()
        val cases = listOf(Themes.TEEMOON, Themes.MOCHI).flatMap { t -> listOf(1f, 1.3f, 2f).flatMap { s -> listOf(usual, long).flatMap { title ->
            listOf(320, 360, 411, 720).map { Case(t, true, Beside.NEITHER, title, s, it) } + listOf(840, 951, 1376).flatMap { w -> Beside.entries.map { Case(t, true, it, title, s, w) } } } } }
        assertEquals("the pill and the buttons", emptyList<String>(), cases.flatMap(::wrong))
    }
}
