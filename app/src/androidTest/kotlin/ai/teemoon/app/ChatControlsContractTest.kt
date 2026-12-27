// ports: teemoon/Views/Chat/ChatView.swift (iOS v1.3.0; the toolbar and the chip actions), teemoon/Views/Chat/E2EETitleBlock.swift
//        (iOS v1.3.0; one button, the trust ladder), teemoon/Views/Chat/MessageView.swift (iOS v1.3.0; the context menus, the
//        thinking disclosure), teemoon/Views/Chat/WebSearchChip.swift (iOS v1.3.0) — the interaction contract of the chat
//        screen, one test per control: what a tap opens, and what it must NOT open.
package ai.teemoon.app

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import android.content.Intent
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import org.junit.After
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Every control on the chat screen, and what it does — read off the Swift, not off the Android code. A control that
 * opens the wrong thing (the title block opened the where sheet from its title and the trust ladder from its caption,
 * 2026-09-09) is a divergence no screenshot comparison sees, because both screens look right.
 */
@RunWith(AndroidJUnit4::class)
class ChatControlsContractTest {
    @get:Rule val compose = emptyComposeRule()
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private var server: FakeSseServer? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    @After fun stop() { scenario?.close(); server?.close() }

    private fun tagExists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun exists(label: String) = compose.onAllNodes(hasText(label, substring = true) or hasContentDescription(label)).fetchSemanticsNodes().isNotEmpty()
    private fun tap(label: String) { compose.waitUntil(10_000) { exists(label) }; compose.onAllNodes(hasText(label, substring = true) or hasContentDescription(label))[0].performClick(); compose.waitForIdle(); Thread.sleep(700) }
    private fun tapTag(tag: String) { compose.waitUntil(10_000) { tagExists(tag) }; compose.onAllNodesWithTag(tag)[0].performClick(); compose.waitForIdle(); Thread.sleep(700) }
    /** [slow]: a reply that streams for ~30 s, so a test can act mid-stream — the default 3 lines at 4 ms is over in under a second. */
    private fun launch(thinking: Boolean = false, braveKey: Boolean = false, slow: Boolean = false, failStatus: Int? = null, developer: Boolean = false, lines: Int = 3, ollama: Boolean = false) {
        // slow = a word every 150 ms (~20 s): faster, the stream's main-thread recompositions leave the v1 Compose rule
        // no idle frame to sync on mid-stream, and the stop control "never appears" to a lookup
        server = if (slow) FakeSseServer(lines = 12, delayMs = 150, thinking = thinking) else FakeSseServer(lines = lines, delayMs = 4, thinking = thinking, failStatus = failStatus)
        val keys = File(ctx.filesDir, UiTestSeeding.KEY_DIR).apply { mkdirs() }
        File(keys, ".BRAVE_API_KEY").apply { delete(); if (braveKey) writeText("uitest-brave-key") }
        val intent = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); putExtra(UiTestSeeding.EXTRA_FLAG, true); putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
            putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, server!!.baseUrl); putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model")
            if (braveKey) putExtra(UiTestSeeding.EXTRA_GROUNDING, true) else putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)   // the device may hold a key from an earlier seed
            if (developer) putExtra(UiTestSeeding.EXTRA_DEVELOPER, true)
            if (ollama) putExtra(UiTestSeeding.EXTRA_LOCAL_KIND, "ollama")
        }
        scenario = ActivityScenario.launch(intent)
        compose.waitUntil(20_000) { tagExists("chat.composer") }; Thread.sleep(2_500)
    }
    /**
     * A reply: the node whose custom actions carry the reply menu's "copy" (MessageViews). Not "any node with custom
     * actions": since 1.2.0 the jump character carries the theme switch's (980df11d), and as the last such node in the tree
     * it took the long press and the double tap meant for the newest reply.
     */
    private val reply = SemanticsMatcher("a reply") { n ->
        n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.CustomActions) { null }?.any { it.label == ReplyMenu.COPY } == true
    }
    private fun sendAndWait(text: String) {
        tapTag("chat.composer"); compose.onAllNodesWithTag("chat.composer")[0].performTextInput(text); Thread.sleep(300); tapTag("chat.send")
        compose.waitUntil(30_000) { exists("Paragraph 2:") && !tagExists("chat.stop") }; Thread.sleep(1_500)
    }
    /** The [index]th row of the transcript, brought on screen: only rows on screen exist, and what fits beside the newest turn depends on the phone. */
    private fun showRow(index: Int) { compose.onAllNodesWithTag("chat.transcript")[0].performScrollToIndex(index); compose.waitForIdle(); Thread.sleep(500) }

    /** ToolbarItem(.topBarLeading) list.bullet → the chats list. */
    @Test fun theChatsButtonOpensTheChatsList() { launch(); tap("chats"); compose.waitUntil(5_000) { exists("search") && exists("close") }; assertTrue("the where sheet opened", !exists("ready now")) }

    /** E2EETitleBlock: one button → the trust ladder, in every state; never the where sheet. */
    @Test fun theTitleBlockOpensTheTrustLadder() { launch(); tapTag("chat.titleBlock"); compose.waitUntil(5_000) { exists("who can read this?") }; assertTrue("the where sheet opened", !exists("ready now")) }

    /** ToolbarItem(.topBarTrailing) gear → settings. */
    @Test fun theGearOpensSettings() { launch(); tap("settings"); compose.waitUntil(5_000) { exists("appearance") }; assertTrue("the chat is still in front", !tagExists("chat.send") || exists("appearance")) }

    /** WhereChip's action → the where sheet, with the selected place marked. */
    @Test fun theWhereChipOpensTheWhereSheet() { launch(); tapTag("chat.whereChip"); compose.waitUntil(5_000) { exists("ready now") && exists("selected") } }

    /** ChatView's chip Menu (iOS): a long press offers "model info" and "copy model id"; model info opens the card. */
    @Test fun theWhereChipLongPressOffersTheModelCard() {
        launch()
        compose.onAllNodesWithTag("chat.whereChip")[0].performTouchInput { longClick() }
        compose.waitUntil(5_000) { exists("model info") && exists("copy model id") }
        tap("model info")
        compose.waitUntil(10_000) { exists("what it costs") }
        assertTrue("the card names the model's id", exists("fake-model"))
    }

    /** WebSearchChip with no Brave key → the web search settings page (ChatView: `if settings.braveSearchKey.isEmpty { showSettingsSearch = true }`). */
    @Test fun theWebChipWithoutAKeyOpensWebSearchSettings() { launch(braveKey = false); tapTag("chat.webSearchChip"); compose.waitUntil(5_000) { exists("already have a key?") }; assertTrue("it stayed on the chat instead", exists("already have a key?")) }

    /** WebSearchChip with a key → toggles grounding in place; nothing opens. */
    @Test fun theWebChipWithAKeyTogglesInPlace() { launch(braveKey = true); tapTag("chat.webSearchChip"); Thread.sleep(800); assertTrue("something opened over the chat", tagExists("chat.send") && !exists("already have a key?") && !exists("brave api key") && !exists("ready now")) }

    /** The user bubble's context menu: copy. */
    /**
     * 1.0.6 (the maintainer, 2026-10-19; iOS ThinkHarderUITests): a reply's long press offers "think harder" on the NEWEST finished
     * reply only, above "copy" — and no "select text" (iOS: a double tap selects). Think Harder asks the question
     * again in place of that reply.
     */
    @Test fun theNewestReplyOffersThinkHarderAndAnEarlierOneDoesNot() {
        // On a server whose effort field takes effect (iOS): the fake, stored as an Ollama box.
        launch(ollama = true); sendAndWait("first question"); sendAndWait("second question")
        // rows: question, reply, question, reply. Each is scrolled to: on a shorter screen the first turn was above the list and not composed
        val answers = compose.onAllNodes(reply)
        showRow(1)
        assertTrue("the first reply carries the menu's actions", answers.fetchSemanticsNodes().isNotEmpty())
        answers[0].performTouchInput { down(center); advanceEventTime(1_000); up() }
        compose.waitUntil(5_000) { exists(ReplyMenu.COPY) }
        assertTrue("an earlier reply: no think harder", !exists(ReplyMenu.THINK_HARDER)); assertTrue("select text is gone", !exists("select text"))
        // the menu's own "copy" closes it (copying the earlier reply): a system back must not run on a phone (StayInApp)
        compose.onNodeWithText(ReplyMenu.COPY).performClick(); compose.waitUntil(5_000) { !exists(ReplyMenu.COPY) }
        showRow(3)
        answers[answers.fetchSemanticsNodes().size - 1].performTouchInput { down(center); advanceEventTime(1_000); up() }
        compose.waitUntil(5_000) { exists(ReplyMenu.THINK_HARDER) }
        compose.onNodeWithText(ReplyMenu.THINK_HARDER).performClick()
        compose.waitUntil(30_000) { server!!.turnBodies.size == 3 && !tagExists("chat.stop") }; Thread.sleep(1_500)
        // Read from the store: which replies are composed depends on the screen and the scroll
        val stored = kotlinx.coroutines.runBlocking { ai.teemoon.chat.ChatDatabase.get(ctx).chatDao().let { dao ->
            dao.observeThreads().first().flatMap { dao.messages(it.id) } } }
        assertEquals("the reply was replaced, not added to", 2, stored.count { it.role == "assistant" })
    }

    /** A custom endpoint takes no effort field, so Think Harder would only ask again: not offered (iOS). */
    @Test fun aCustomEndpointOffersNoThinkHarder() {
        launch(); sendAndWait("first question")
        val answers = compose.onAllNodes(reply)
        answers[answers.fetchSemanticsNodes().size - 1].performTouchInput { down(center); advanceEventTime(1_000); up() }
        compose.waitUntil(5_000) { exists(ReplyMenu.COPY) }
        assertTrue("think harder on a custom endpoint", !exists(ReplyMenu.THINK_HARDER))
    }

    @Test fun theUserBubbleLongPressOffersCopy() { launch(); sendAndWait("hello there"); compose.onAllNodes(hasText("hello there"))[0].performTouchInput { longClick() }; compose.waitUntil(5_000) { exists("copy") } }

    /** MessageView's thinking disclosure: collapsed after the turn ("thought for"), a tap opens the reasoning, a tap closes it. */
    @Test fun theThinkingDisclosureToggles() {
        launch(thinking = true); sendAndWait("why")
        compose.waitUntil(5_000) { exists("thought for") }
        assertTrue("the reasoning is open after the turn", !exists("Reasoning: weigh"))
        tap("thought for"); compose.waitUntil(5_000) { exists("Reasoning: weigh") }
        tap("thought for"); compose.waitUntil(5_000) { !exists("Reasoning: weigh") }
    }

    /**
     * 1.0.6 (iOS 57/58, the maintainer via 2026-10-21): the thinking block is not selectable — a double tap on the open
     * reasoning raises no selection toolbar — while the same double tap on the answer does (the control that proves the
     * toolbar would be seen). The toolbar is a platform window, so it is looked for through accessibility.
     */
    @Test fun theThinkingIsNotSelectableAndTheAnswerIs() {
        launch(thinking = true); sendAndWait("why")
        tap("thought for"); compose.waitUntil(5_000) { exists("Reasoning: weigh") }
        val ua = InstrumentationRegistry.getInstrumentation().uiAutomation
        fun toolbarCopy(): Boolean {
            ua.serviceInfo = ua.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
            fun find(n: android.view.accessibility.AccessibilityNodeInfo?): Boolean {
                if (n == null) return false
                if (n.text?.toString().equals("copy", ignoreCase = true) || n.contentDescription?.toString().equals("copy", ignoreCase = true)) return true
                return (0 until n.childCount).any { find(n.getChild(it)) }
            }
            return ua.windows.any { find(it.root) }
        }
        compose.onAllNodes(hasText("Reasoning: weigh", substring = true))[0].performTouchInput { doubleClick(percentOffset(0.2f, 0.5f)) }
        Thread.sleep(1_200)
        assertTrue("a double tap selected text in the thinking block", !toolbarCopy())
        val answer = compose.onAllNodes(reply)
        answer[answer.fetchSemanticsNodes().size - 1].performTouchInput { doubleClick(percentOffset(0.3f, 0.92f)) }
        compose.waitUntil(5_000) { toolbarCopy() }
    }

    /**
     * A failed turn: the error card stands directly under the prompt — the 36dp a reply gets, not a blank reply row's
     * worth more — and the settle pins it into view (ConversationView.items: the error is the last item; the follow
     * lands the end). The Brave 422 card on the Pixel sat a screen-height under its prompt, unscrolled (2026-09-17).
     */
    @Test fun aFailedTurnShowsTheErrorCardRightUnderThePrompt() {
        launch(failStatus = 500)
        tapTag("chat.composer"); compose.onAllNodesWithTag("chat.composer")[0].performTextInput("hello there"); Thread.sleep(300); tapTag("chat.send")
        compose.waitUntil(30_000) { exists("http 500") && !tagExists("chat.stop") }; Thread.sleep(2_000)
        val card = compose.onAllNodes(hasText("http 500", substring = true))[0]
        card.assertIsDisplayed()
        val prompt = compose.onAllNodes(hasText("hello there", substring = true))[0]
        // Text node to header node, so the bubble's and the card's own insets are inside the number: measured 54dp
        // with the placeholder row gone, 90dp with it left behind (Pixel 10 Pro, 2026-09-17). 12dp more since the retry ring hangs wholly
        // under the bubble (UserBubble's RETRY_DROP, the maintainer's call 2026-12-19): 66 in dark, 74 in light, whose turns stand 8dp wider.
        // Since the one failure block (2026-12-23) the card carries the retry and the ring is not drawn beside it: 46 in dark on the AVD
        // (2026-12-24), 54 in light; a blank reply row left behind would add 36 more.
        val gapDp = (card.getBoundsInRoot().top - prompt.getBoundsInRoot().bottom).value
        assertTrue("the error card sits ${gapDp}dp under the prompt; 46 (light: 54) with no blank row between them, 82 with one", gapDp in 38.0..64.0)
    }

    /**
     * Developer mode: the request card stands 32dp under the reply's last line (iOS pads the reply cell and the debug
     * cell 16 each), and scrolled to the end its bottom lands on the chrome — no band beneath it. The band was the anchor
     * reserve, measured from the reply row alone and never re-read once the card appeared under it (Pixel, 2026-09-17).
     */
    @Test fun theDebugCardStandsUnderTheReplyWithNoBandBeneathIt() {
        // ONE line of reply, as on the phone: a short reply leaves the turn-end reserve large, which is what the
        // opened card then has to be measured against. Three paragraphs already fill the band and hide the bug.
        launch(developer = true, lines = 1)
        tapTag("chat.composer"); compose.onAllNodesWithTag("chat.composer")[0].performTextInput("hello there"); Thread.sleep(300); tapTag("chat.send")
        compose.waitUntil(30_000) { exists("Paragraph 0:") && !tagExists("chat.stop") }; Thread.sleep(1_500)
        compose.waitUntil(10_000) { tagExists("chat.debugCard") }; Thread.sleep(1_500)
        // Two nodes carry the tag: AppearFade's wrapper (61a042df, the card's fade), whose box starts at the reply and holds the
        // 32dp padding, and the card itself inside it. The card is measured: the lower top of the two.
        val card = compose.onAllNodesWithTag("chat.debugCard").fetchSemanticsNodes().maxBy { it.boundsInRoot.top }.boundsInRoot
        val gapAbove = with(compose.density) { (card.top - compose.onAllNodes(hasText("Paragraph 0:", substring = true))[0].fetchSemanticsNode().boundsInRoot.bottom).toDp() }.value
        assertTrue("the card sits ${gapAbove}dp under the reply's last line; iOS gives it 32", gapAbove in 24.0..44.0)
        // Open the card the way it was on the phone: the request body and the response — ink past the viewport now,
        // so the reserve owes nothing. (A collapsed card under a three-line reply still leaves the geometry's reserve,
        // as iOS does; the bug was a reserve that never shrank once the ink grew.)
        for (row in listOf("request body", "response")) { compose.onAllNodes(hasText(row))[0].performClick(); compose.waitForIdle(); Thread.sleep(400) }
        repeat(4) { compose.onAllNodesWithTag("chat.transcript")[0].performTouchInput { swipeUp() }; Thread.sleep(400) }
        Thread.sleep(1_500)
        // Measured to the top of the chrome the list ends above: the jump character standing on the composer (1.2.0, 980df11d:
        // the list keeps its visible part clear) or else the composer's field. The where chip was the composer's top until the
        // one-panel composer (7e43b5b0) put it under the field, ~60dp lower, and the character's reserve adds ~55dp more.
        val chromeTop = (compose.onAllNodesWithTag("chat.jumpCharacter").fetchSemanticsNodes() + compose.onAllNodesWithTag("chat.composer").fetchSemanticsNodes())
            .minOf { it.boundsInRoot.top }
        val band = with(compose.density) { (chromeTop - compose.onAllNodesWithTag("chat.debugCard").fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }).toDp() }.value
        assertTrue("a ${band}dp band stands under the opened debug card at the end of the transcript", band in -8.0..48.0)
    }

    /** The stop button ends the turn quietly: no error card, and the next send works. (The bug: "StandaloneCoroutine was cancelled" as a card.) */
    @Test fun stopMidStreamShowsNoErrorCardAndTheNextSendWorks() {
        launch(slow = true); tapTag("chat.composer"); compose.onAllNodesWithTag("chat.composer")[0].performTextInput("a long one"); Thread.sleep(300); tapTag("chat.send")
        compose.waitUntil(10_000) { tagExists("chat.stop") }; Thread.sleep(2_000)   // streaming: the stop control is up and text is arriving
        tapTag("chat.stop"); Thread.sleep(800)
        assertTrue("a stop raised an error card", !exists("unexpected error") && !exists("cancelled"))
        sendAndWait("and again"); assertTrue("the next turn did not answer", exists("Paragraph 2:"))
        assertTrue("an error card appeared after the retry", !exists("unexpected error"))
    }
}
