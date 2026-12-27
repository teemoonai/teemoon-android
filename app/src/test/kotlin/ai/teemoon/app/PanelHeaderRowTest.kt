// protects: the list's, the chat's and the panel's headers are one row (the maintainer 2026-12-27: the panel's X and title sat about 5 dp high, its
// title centred). The panel's title stands beside its button as "chats" does, on every page of the panel; a phone's sheet keeps its bar.
package ai.teemoon.app

import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasAnyAncestor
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
class PanelHeaderRowTest {
    @get:Rule val rule = createComposeRule()

    private enum class Page { WHERE, TRUST, LEVELS, FORM }
    private data class Case(val theme: ThemeSpec, val dark: Boolean, val scale: Float, val panel: Page?, val width: Int = 951) {
        override fun toString() = "${theme.id.stored} ${if (dark) "dark" else "light"}, $width dp, x$scale, ${panel ?: "list"}"
    }
    private var case by mutableStateOf(Case(Themes.TEEMOON, false, 1f, null))

    @Composable private fun page(p: Page) = when (p) {
        Page.WHERE -> WhereSheet(providers = listOf(Provider.nearAI), selectedId = Provider.nearAI.id, problem = null, onSelect = {}, onBack = {}, hasKey = { true }, showClose = true)
        Page.TRUST -> TrustScreen(remember { TrustUi112Fixtures.snapshot(incidents = false) }, onBack = {}, onReverify = {})
        Page.LEVELS -> GroupedPage(header = { NavBar("reasoning", leading = { BackButton({}) }) }) {}
        Page.FORM -> GroupedPage(header = { NavBar("add near.ai key", leading = { BackButton({}) }, trailing = { PillButton("save", {}) }) }) {}
    }
    private fun show() = rule.setContent { val c = case
        key(c) { TeemoonTheme(theme = c.theme, dark = c.dark) { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, c.scale)) {
            Box(Modifier.requiredSize(c.width.dp, 669.dp)) {
                DuoChatFrame(true, remember { SidebarFold() }, DuoLayout.split(c.width.toFloat(), null), forceFold = c.panel != null && DuoLayout.inspectorFoldsSidebar(c.width.toFloat(), null),
                    inspector = c.panel?.let { p -> { page(p) } }, onNew = {},
                    list = { ThreadsScreen(emptyList(), onOpen = {}, onNew = {}, onClose = {}, sidebar = true) }, chat = {
                        ChatScreen(focusOnEmpty = false, vm = remember { ChatViewModel(provider = { null }) }, title = "a chat", trust = remember { TrustUi112Fixtures.snapshot(incidents = false) },
                            hasProvider = true, onOpenSettings = {}, whereModel = "glm-5.1", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                    })
            }
        } } }
    }
    private fun box(tag: String): Rect? = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
    private fun panelButton(name: String): Rect? = rule.onAllNodes(hasContentDescription(name) and hasAnyAncestor(hasTestTag("panel.header"))).fetchSemanticsNodes().firstOrNull()?.boundsInRoot

    private fun wrong(c: Case): List<String> {
        case = c; rule.waitForIdle()
        val listShown = c.panel == null || !DuoLayout.inspectorFoldsSidebar(c.width.toFloat(), null)
        val items = buildMap {
            if (listShown) { put("the list button", box("sidebar.toggle")); put("chats", box("sidebar.title")); put("the list's compose", box("sidebar.compose")) }
            else { put("the list button", box("chat.sidebarToggle")); put("the chat's compose", box("chat.compose")) }
            put("the title pill", box("chat.titleBlock")); put("settings", box("chat.settings"))
            if (c.panel != null) { put("the panel's button", panelButton(if (c.panel == Page.WHERE || c.panel == Page.TRUST) "close" else "back")); put("the panel's title", box("panel.title")) }
        }
        val missing = items.filterValues { it == null }.keys
        if (missing.isNotEmpty()) return listOf("$c: not drawn: $missing")
        val line = items.getValue("the list button")!!.center.y
        val off = items.filterValues { abs(it!!.center.y - line) > 0.5f }.map { (k, v) -> "$c: $k at ${v!!.center.y}, the list button at $line" }
        if (c.panel == null) return off
        val x = items.getValue("the panel's button")!!; val toggle = items.getValue("the list button")!!; val title = items.getValue("the panel's title")!!; val header = box("panel.header")!!
        return off + listOfNotNull("$c: the panel's button is ${x.size}, the list's ${toggle.size}".takeIf { x.size != toggle.size },
            "$c: the title starts ${title.left - x.right} after its button, not 12".takeIf { abs(title.left - x.right - 12f) > 0.5f },
            "$c: the button is ${x.left - header.left} in, not 8".takeIf { abs(x.left - header.left - 8f) > 0.5f })
    }

    @Test fun theThreeHeadersAreOneRowInEveryTheme() {
        show()
        val cases = Themes.all.flatMap { t -> listOf(false, true).flatMap { d -> listOf(1f, 1.3f).flatMap { s -> (listOf(null) + Page.entries).map { Case(t, d, s, it) } } } }
        assertEquals("the headers", emptyList<String>(), cases.flatMap(::wrong))
    }

    /** Wide enough for all three: list, chat and panel at once. */
    @Test fun allThreeAtOnce() {
        show()
        assertEquals("the headers", emptyList<String>(), Themes.all.flatMap { t -> listOf(1f, 1.3f).flatMap { s -> listOf(Page.WHERE, Page.TRUST).map { Case(t, true, s, it, 1376) } } }.flatMap(::wrong))
    }

    /** On a phone the same page is a sheet's: its own bar, the title in the middle. */
    @Test fun aSheetKeepsItsBar() {
        rule.setContent { TeemoonTheme(dark = true) { Box(Modifier.requiredSize(411.dp, 800.dp)) { page(Page.WHERE) } } }
        rule.waitForIdle()
        assertEquals(0, rule.onAllNodes(hasTestTag("panel.header"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
