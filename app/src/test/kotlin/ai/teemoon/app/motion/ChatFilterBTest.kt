// ports: teemoonTests/ChatFilterListHostedTests.swift (iOS v1.3.0; the "what happened" link and the empty result; iOS merge 4631e8f7)
// android leads (1.2.0 chat filter, the maintainer's pick B, "i like B", 2026-12-01 in review): the chats list's filter button, its menu, the
// token in search, as a user meets them; the incident sheet's link still opens the list filtered; the row badges stay. TalkBack
// names the button and the token, and the token's remove is an action. Robolectric (the motion package: its own JVM).
package ai.teemoon.app.motion

import ai.teemoon.app.ChatFilterCopy
import ai.teemoon.app.ChatsListEntry
import ai.teemoon.app.IncidentSheetHost
import ai.teemoon.app.IncidentSheetRule
import ai.teemoon.confidential.IncidentNotice
import ai.teemoon.confidential.IncidentWarning
import ai.teemoon.providers.Provider
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThreadsScreen
import ai.teemoon.app.TrustUi112Fixtures
import ai.teemoon.chat.ExposureFilter
import ai.teemoon.chat.ExposureFilterCopy
import ai.teemoon.chat.IncidentExposureCopy
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toPixelMap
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
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class ChatFilterBTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val f = TrustUi112Fixtures
    private val e = f.exposure()

    /** The live incident's everyday notice, as IncidentSheetHostTest builds it. */
    private fun everyday(): IncidentNotice.Notice {
        val nowMs = f.NOW.toEpochMilli()
        return IncidentNotice.shown(IncidentWarning.evaluate(f.audit(), Provider.nearAI, null, null, nowMs), nowMs).first { it.everyday }
    }

    @Before fun utc() { TimeZone.setDefault(TimeZone.getTimeZone("UTC")) }

    private fun list(initialFilter: String? = null) = rule.setContent {
        TeemoonTheme { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, exposure = e,
            filters = listOf(e.chatFilter()), initialFilter = initialFilter) }
    }

    private val inMenu = hasAnyAncestor(isPopup())
    private fun row(title: String) = rule.onAllNodes(hasText(title) and hasAnyAncestor(SemanticsMatcher("in the list") { n -> n.config.getOrNull(SemanticsProperties.TestTag) == "threads.list" }))
    private fun assertListed(vararg titles: String, not: List<String> = emptyList()) {
        rule.waitForIdle()
        for (t in titles) assertTrue("$t is listed", row(t).fetchSemanticsNodes().isNotEmpty())
        for (t in not) assertTrue("$t is not listed", row(t).fetchSemanticsNodes().isEmpty())
    }
    private val marked = listOf("what is a trusted execution environment?", "summarise the lease agreement", "symptoms of iron deficiency")
    private val unmarked = listOf("packing list for lisbon", "rewrite my cover letter")

    @Test fun theButtonOpensTheMenu() {
        list()
        rule.onNodeWithTag("threads.filterToken").assertDoesNotExist()
        rule.onNodeWithTag("threads.filterButton").assertIsDisplayed().assertIsNotSelected().performClick()
        rule.waitForIdle()
        rule.onNode(hasText(ExposureFilterCopy.ALL) and inMenu).assertIsDisplayed()
        rule.onNode(hasText(IncidentExposureCopy.FILTER_LABEL, substring = true) and inMenu).assertIsDisplayed()
    }

    @Test fun pickingAFilterShowsTheTokenAndNarrowsTheList() {
        list()
        rule.onNodeWithTag("threads.filterButton").performClick(); rule.waitForIdle()
        rule.onNode(hasText(IncidentExposureCopy.FILTER_LABEL, substring = true) and inMenu).performClick(); rule.waitForIdle()
        rule.onNode(isPopup()).assertDoesNotExist()
        rule.onNodeWithTag("threads.filterToken").assertIsDisplayed()
        rule.onNodeWithTag("threads.filterButton").assertIsSelected()
        rule.onNodeWithText(e.qualifier!!.qualifier(e.count)).assertIsDisplayed()
        assertListed(*marked.toTypedArray(), not = unmarked)
    }

    @Test fun removingTheTokenClearsTheFilter() {
        list(initialFilter = ExposureFilter.CHAT_FILTER_ID)
        rule.onNodeWithTag("threads.filterToken").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("threads.filterToken").assertDoesNotExist()
        rule.onNodeWithTag("threads.filterButton").assertIsNotSelected()
        assertListed(*(marked + unmarked).toTypedArray())
    }

    /** Both ways in during an incident: the row badges on the marked chats, with no filter on. */
    @Test fun theMarkedRowsCarryTheirBadges() {
        list()
        rule.waitForIdle()
        assertEquals(e.count, rule.onAllNodesWithTag("threads.exposedBadge", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    // ── "what happened" and the empty result (iOS ChatFilterListHostedTests; 2026-12-06) ───────────────────────

    /** Filtered with matches: the qualifier ends with the divider's "what happened". */
    @Test fun theQualifierEndsWithWhatHappened() {
        list(initialFilter = ExposureFilter.CHAT_FILTER_ID)
        rule.waitForIdle()
        rule.onNodeWithText(e.qualifier!!.qualifier(e.count)).assertIsDisplayed()
        rule.onNodeWithTag("threads.filterLink").assertIsDisplayed()
        rule.onNodeWithText(IncidentExposureCopy.DIVIDER_LINK).assertIsDisplayed()
    }

    /**
     * The exposure-show-rule proof clip's whole flow, tag by tag and in its order (ProofClipsTest.exposureShowRule): the list as seeded
     * (marked chats and their badges), the filter button, "exposed" in the menu, the matches (qualifier, link, the marked rows; NO badges
     * while filtered, as iOS ChatFilterBar.showsExposureBadges), then the marked chats go and the empty result shows its link.
     */
    @Test fun theShowRuleClipFlow() {
        val none = ExposureFilter.state(ExposureFilter.incidents(f.audit()), emptyMap(), nearaiUser = true, nowMs = f.now)
        var threads by mutableStateOf(f.threads); var exposure by mutableStateOf(e)
        rule.setContent { TeemoonTheme { ThreadsScreen(threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, exposure = exposure,
            filters = listOf(exposure.chatFilter())) } }
        fun badges() = rule.onAllNodesWithTag("threads.exposedBadge", useUnmergedTree = true).fetchSemanticsNodes().size
        rule.waitForIdle()
        rule.onNodeWithTag("threads.filterButton").assertIsDisplayed()
        assertEquals("badges on the unfiltered list", e.count, badges())
        rule.onNodeWithTag("threads.filterButton").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("threads.filterMenu.exposed").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("threads.filterLink").assertIsDisplayed()
        assertListed(*marked.toTypedArray(), not = unmarked)
        assertEquals("filtered: every row is marked, so no badge", 0, badges())
        rule.runOnUiThread { threads = f.threads.filter { it.title !in marked }; exposure = none }
        rule.waitForIdle()
        rule.onNodeWithTag("threads.filterLink").assertIsDisplayed()
        rule.onNodeWithText(none.qualifier!!.qualifier(0)).assertIsDisplayed()
        rule.onNodeWithText("no results").assertDoesNotExist()
        assertTrue("the marked chats are gone", marked.all { row(it).fetchSemanticsNodes().isEmpty() })
    }

    /**
     * "delete these chats" is iOS's red row in a grouped card (the maintainer 2026-12-09: "iOS's red row in a group"; iOS ChatsListView.swift:271,
     * a destructive Button in its own Section): the same words, drawn in the palette's red, inside an inset group; a tap still asks first.
     */
    @Test fun deleteTheseIsARedRowInAGroupedCardThatStillAsks() {
        var red = androidx.compose.ui.graphics.Color.Unspecified
        rule.setContent {
            // the row's ink: the palette red, or Apple's Increase-Contrast red where the palette's is the system red (DestructiveInk, baf08937)
            TeemoonTheme { red = ai.teemoon.app.DestructiveInk.of(ai.teemoon.app.TeemoonColors.palette)
                ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, exposure = e,
                    filters = listOf(e.chatFilter()), initialFilter = ExposureFilter.CHAT_FILTER_ID) }
        }
        rule.waitForIdle()
        val inGroup = androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("threads.deleteExposedGroup"))
        rule.onNode(androidx.compose.ui.test.hasTestTag("threads.deleteExposed") and inGroup).assertIsDisplayed()
        rule.onNode(hasText(ExposureFilterCopy.DELETE_THESE) and inGroup).assertIsDisplayed()
        // the label's ink is the row's destructive red
        val px = rule.onNodeWithTag("threads.deleteExposed").captureToImage().toPixelMap()
        var reddest = Float.MAX_VALUE
        for (y in 0 until px.height) for (x in 0 until px.width) { val c = px[x, y]
            val d = kotlin.math.abs(c.red - red.red) + kotlin.math.abs(c.green - red.green) + kotlin.math.abs(c.blue - red.blue)
            if (d < reddest) reddest = d }
        assertTrue("the label is drawn in the red (closest ${"%.3f".format(reddest)})", reddest < 0.06f)
        rule.onNodeWithTag("threads.deleteExposed").performClick()
        rule.waitForIdle()
        rule.onNode(hasText(ExposureFilterCopy.deleteTitle(marked.size)) and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("iosAlert"))).assertIsDisplayed()
    }

    /** TalkBack: the qualifier offers "remove filter" as an action, and it clears the filter (iOS accessibilityAction(named: removeFilter), 0770d3a8). */
    @Test fun theQualifierOffersRemoveFilterToTalkBack() {
        list(initialFilter = ExposureFilter.CHAT_FILTER_ID)
        rule.waitForIdle()
        val q = rule.onNodeWithTag("threads.filterQualifier")
        val actions = q.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertEquals(listOf(ChatFilterCopy.CLEAR), actions.map { it.label })
        rule.runOnUiThread { actions.single().action() }
        rule.waitForIdle()
        rule.onNodeWithTag("threads.filterToken").assertDoesNotExist()
        rule.onNodeWithTag("threads.filterQualifier").assertDoesNotExist()
    }

    /** iOS: with a filter on and no search, nothing sits under the qualifier but the list ("no chats yet" and "no results" would overclaim); a search with no hit still says "no results". */
    @Test fun noPlaceholderUnderAnEmptyResultUnlessSearching() {
        val none = ExposureFilter.state(ExposureFilter.incidents(f.audit()), emptyMap(), nearaiUser = true, nowMs = f.now)
        rule.setContent { TeemoonTheme { ThreadsScreen(emptyList(), onOpen = {}, onNew = {}, onClose = {}, nowMs = { f.now }, exposure = none,
            filters = listOf(none.chatFilter()), initialFilter = ExposureFilter.CHAT_FILTER_ID) } }
        rule.waitForIdle()
        rule.onNodeWithTag("threads.filterLink").assertIsDisplayed()
        rule.onNodeWithText("no chats yet").assertDoesNotExist()
        rule.onNodeWithText("no results").assertDoesNotExist()
    }

    /** Filtered with nothing marked: the approved empty state and "what happened" are the result, never "no results". */
    @Test fun nothingMarkedFilteredIsAResultWithWhatHappened() {
        val none = ExposureFilter.state(ExposureFilter.incidents(f.audit()), emptyMap(), nearaiUser = true, nowMs = f.now)
        rule.setContent { TeemoonTheme { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, exposure = none,
            filters = listOf(none.chatFilter()), initialFilter = ExposureFilter.CHAT_FILTER_ID) } }
        rule.waitForIdle()
        rule.onNodeWithText(none.qualifier!!.qualifier(0)).assertIsDisplayed()
        rule.onNodeWithTag("threads.filterLink").assertIsDisplayed()
        rule.onNodeWithText("no results").assertDoesNotExist()
        assertTrue("every row is filtered out", unmarked.all { row(it).fetchSemanticsNodes().isEmpty() })
    }

    /** The incident sheet's "show chats that may have been exposed" opens the list filtered (Q1), through the app's ChatsListEntry. */
    @Test fun theIncidentLinkOpensTheListFiltered() {
        val entry = ChatsListEntry()
        rule.setContent {
            var listOpen by remember { mutableStateOf(false) }
            TeemoonTheme { Box(Modifier.fillMaxSize()) {
                if (listOpen) ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, exposure = e,
                    filters = listOf(e.chatFilter()), initialFilter = entry.initialFilter)
                else IncidentSheetHost(IncidentSheetRule.sheet(listOf(everyday()), { false }), exposedCount = e.count, onClosed = {}, onShowExposed = { entry.showExposed(); listOpen = true }, animate = false)
            } }
        }
        rule.onNodeWithTag("incidentSheet.showExposed").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("threads.filterToken").assertIsDisplayed()
        assertListed(*marked.toTypedArray(), not = unmarked)
    }

    /** TalkBack: the button and the token have names; the token's remove is an action with its own label. */
    @Test fun theButtonAndTheTokenAreNamedForTalkBack() {
        list(initialFilter = ExposureFilter.CHAT_FILTER_ID)
        val button = rule.onNodeWithTag("threads.filterButton").fetchSemanticsNode()
        assertEquals("the approved name (the planning notes)", listOf("filter chats"), button.config.getOrNull(SemanticsProperties.ContentDescription))
        assertEquals(Role.Button, button.config.getOrNull(SemanticsProperties.Role))
        val token = rule.onNodeWithTag("threads.filterToken").fetchSemanticsNode()
        val said = (token.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + token.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text })
        assertTrue("the token says its filter: $said", said.any { IncidentExposureCopy.FILTER_LABEL in it })
        assertEquals(Role.Button, token.config.getOrNull(SemanticsProperties.Role))
        assertEquals("the approved action (the planning notes)", "remove filter", token.config[SemanticsActions.OnClick].label)
        rule.onNodeWithTag("threads.filterToken").performSemanticsAction(SemanticsActions.OnClick); rule.waitForIdle()
        rule.onNodeWithTag("threads.filterToken").assertDoesNotExist()
    }
}
