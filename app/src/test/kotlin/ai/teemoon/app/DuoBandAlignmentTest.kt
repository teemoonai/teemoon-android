//  Duo / foldables polish, call 2 (2026-12-18): ONE top band across both panes, DuoLayout.BAR (58 dp), every bar item
// centred on its one line within ±0.5 dp — the reference is Apple Messages and teemoon iOS unfolded on the iPhone Duo
// simulator (951 x 669 pt): 58 pt bars, every item on y 48. This reads the laid-out bounds of the real panes (DuoPanes,
// ThreadsScreen(sidebar = true), ChatScreen) and fails when any item leaves the line, so the band cannot drift again. It
// was red on e903fc9d: the sidebar's 56 dp header put its items on 28, the chat's 44 dp bar on 22.
// Also call 6 (the toggle at the band's leading edge; folded, compose beside it in the chat bar; settings the chat bar's
// trailing item) and call 8 (the composer on the message column's edges).
package ai.teemoon.app

import ai.teemoon.chat.MessageEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.DpRect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w951dp-h669dp-xhdpi", application = android.app.Application::class)
class DuoBandAlignmentTest {
    @get:Rule val rule = createComposeRule()
    private val f = TrustUi112Fixtures
    /** The band's height, review call 2 (the iPhone Duo reference's 58 pt): pinned here, not read from DuoLayout, so the test holds the spec. */
    private val BAR = 58f
    private var savedZone: TimeZone? = null

    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; savedZone?.let { TimeZone.setDefault(it) } }

    private val lease = listOf("summarise the lease agreement I pasted",
        "The lease runs 12 months from 1 December, rent is due on the 1st, and either side can end it with 60 days' notice.")

    private var themeNow by androidx.compose.runtime.mutableStateOf<ThemeSpec?>(null)
    private var darkNow by androidx.compose.runtime.mutableStateOf(true)
    private var foldedNow by androidx.compose.runtime.mutableStateOf(false)

    @Composable private fun Panes(folded: Boolean, dark: Boolean = true, theme: ThemeSpec? = null) {
        val settled = remember { f.settled().second }
        val trust = remember { f.snapshot(incidents = false) }
        val vm = remember { ChatViewModel(provider = { settled }).apply {
            restore(lease.mapIndexed { i, text -> MessageEntity("t4-m$i", "t4", if (i % 2 == 0) "user" else "assistant", text, f.now - (lease.size - i) * 40_000L, isE2EE = true) })
        } }
        TeemoonTheme(dark = dark, theme = theme) { Surface(color = TeemoonColors.background) { Box(Modifier.fillMaxSize()) {
            DuoPanes(SidebarFold(folded), DuoLayout.split(951f, null),
                list = { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, sidebar = true, selectedId = "t4") },
                chat = { ChatScreen(focusOnEmpty = false, vm = vm, title = "summarise the lease agreement", trust = trust, hasProvider = true, onOpenSettings = {},
                    webSearchState = WebSearchChipState.OFF, whereModel = trust.modelName, wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {},
                    pickImages = { _, _ -> emptyList() }) },
                onNew = {})
        } } }
    }

    private fun SemanticsNodeInteraction.box(): DpRect = getBoundsInRoot()
    private fun centreY(r: DpRect) = (r.top.value + r.bottom.value) / 2f

    /** The band's line: the panes' top (no status bar under Robolectric) plus half of [DuoLayout.BAR]. */
    private fun line(): Float = rule.onNodeWithTag("duo.detail").box().top.value + BAR / 2f

    private fun assertOnLine(name: String, r: DpRect, line: Float) =
        assertEquals("$name is centred at ${centreY(r)} dp; the band's line is $line dp (±0.5)", line, centreY(r), 0.5f)

    @Test fun everyBarItemSitsOnTheBandsOneLineWithTheListShown() {
        rule.setContent { Panes(folded = false) }
        rule.waitForIdle()
        val line = line()
        // the sidebar half: the toggle at the band's leading edge, the title, compose
        assertOnLine("the sidebar toggle", rule.onNodeWithContentDescription(SidebarGlyphs.HIDE).box(), line)
        assertOnLine("the sidebar's title", rule.onNodeWithText("chats").box(), line)
        assertOnLine("compose", rule.onNodeWithContentDescription(SidebarGlyphs.NEW_CHAT).box(), line)
        // the chat half: the title block and settings, its trailing item
        assertOnLine("the chat's title block", rule.onNodeWithTag("chat.titleBlock").box(), line)
        assertOnLine("settings", rule.onNodeWithContentDescription("settings").box(), line)
        // one band: both halves end on the same edge, BAR below the panes' top
        val top = rule.onNodeWithTag("duo.detail").box().top.value
        assertEquals("the chat bar's band", top + BAR, rule.onNodeWithTag("chat.titleBar", useUnmergedTree = true).box().bottom.value, 0.5f)
        assertEquals("the sidebar's band", top + BAR, rule.onNodeWithTag("sidebar.header", useUnmergedTree = true).box().bottom.value, 0.5f)
    }

    @Test fun foldedTheToggleAndComposeJoinTheChatBarOnTheSameLine() {
        rule.setContent { Panes(folded = true) }
        rule.waitForIdle()
        val line = line()
        val toggle = rule.onNodeWithContentDescription(SidebarGlyphs.SHOW).box()
        assertOnLine("the toggle", toggle, line)
        val compose = rule.onNodeWithContentDescription(SidebarGlyphs.NEW_CHAT).box()
        assertOnLine("compose", compose, line)
        assertTrue("compose follows the toggle in the leading group", compose.left > toggle.left)
        assertOnLine("the chat's title block", rule.onNodeWithTag("chat.titleBlock").box(), line)
        assertOnLine("settings", rule.onNodeWithContentDescription("settings").box(), line)
        // the toggle is the band's leading edge: the window's leading 8 dp
        assertEquals(8f, toggle.left.value, 0.5f)
    }

    @Test fun settingsIsTheChatBarsTrailingItemNeverALoneButton() {
        rule.setContent { Panes(folded = false) }
        rule.waitForIdle()
        assertEquals("one settings button", 1, rule.onAllNodesWithTag("chat.settings").fetchSemanticsNodes().size)
        val bar = rule.onNodeWithTag("chat.titleBar", useUnmergedTree = true).box()
        val settings = rule.onNodeWithContentDescription("settings").box()
        assertEquals("settings ends 8 dp in from the chat bar's trailing edge", bar.right.value - 8f, settings.right.value, 0.5f)
    }

    @Test fun theComposerSpansTheChatColumn() {
        rule.setContent { Panes(folded = true) }
        rule.waitForIdle()
        // the composer on the transcript's edges, 24 dp in from the pane's
        val row = rule.onNodeWithTag("chat.panel", useUnmergedTree = true).box()
        assertEquals("the composer's leading edge is the pane's, less the side margin", 24f, row.left.value, 0.5f)
        assertEquals("the composer's trailing edge is the pane's, less the side margin", 951f - 24f, row.right.value, 0.5f)
    }

    /** Every theme (its fonts, title faces and chrome), light and dark, list shown and folded: the band's items stay on one line. */
    @Test fun everyThemeKeepsTheBandsOneLine() {
        rule.setContent { androidx.compose.runtime.key(foldedNow) { Panes(folded = foldedNow, dark = darkNow, theme = themeNow) } }
        val off = ArrayList<String>()
        for (t in Themes.all) for (d in listOf(false, true)) for (folded in listOf(false, true)) {
            themeNow = t; darkNow = d; foldedNow = folded
            rule.waitForIdle()
            val line = line()
            val name = "${t.id.stored} ${if (d) "dark" else "light"}${if (folded) " folded" else ""}"
            val items = buildList {
                add("toggle" to rule.onNodeWithContentDescription(if (folded) SidebarGlyphs.SHOW else SidebarGlyphs.HIDE).box())
                add("compose" to rule.onNodeWithContentDescription(SidebarGlyphs.NEW_CHAT).box())
                if (!folded) add("sidebar title" to rule.onNodeWithText("chats").box())
                add("chat title" to rule.onNodeWithTag("chat.titleBlock").box())
                add("settings" to rule.onNodeWithContentDescription("settings").box())
            }
            for ((what, r) in items) if (kotlin.math.abs(centreY(r) - line) > 0.5f) off += "$name: $what at ${centreY(r)}, line $line"
        }
        assertTrue(off.joinToString("\n"), off.isEmpty())
    }
}
