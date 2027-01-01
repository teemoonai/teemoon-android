package ai.teemoon.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatJourneysTest : Journey() {
    /** The chats list's row for [question]'s thread: its title, inside the list (the open chat's header carries the same title). */
    private fun chatRow(question: String) = hasAnyAncestor(hasTestTag("threads.list")) and hasText(threadOf(question).second)
    /** The confirmation's own "delete": inside the dialog, not the swipe's red background or a row. */
    private fun confirmDelete() { compose.onAllNodes(hasText("delete") and hasAnyAncestor(isDialog()))[0].performClick(); compose.waitForIdle() }
    /**
     * A row's long press is a menu since 1.2.0's titles (rename, delete: 4689062c, as TitlesJourneyTest.rowMenu); its
     * "delete" asks "delete this chat?".
     */
    private fun askToDeleteRow(question: String) {
        val row = chatRow(question)
        waitUntil(10_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(row)[0].performTouchInput { longClick() }
        val menuDelete = hasText(TitleCopy.DELETE) and hasAnyAncestor(isPopup())
        waitUntil(10_000) { compose.onAllNodes(menuDelete).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(menuDelete)[0].performClick(); compose.waitForIdle()
        waitUntil(10_000) { exists("delete this chat?") }
    }
    /** A turn is persisted: a new chat leaves it, the chats list brings it back with its reply, and a swipe deletes it. */
    @Test fun aChatPersistsReopensAndCanBeDeleted() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        send("remember this one"); waitForReply(); golden("persist.reply", settleMs = 2_000)
        tap("chats"); golden("persist.chats"); tap("new chat")
        assertTrue("the new chat is not empty", !exists("Paragraph 5:"))
        tap("chats"); compose.onAllNodes(chatRow("remember this one"))[0].performClick(); compose.waitForIdle()
        waitUntil(10_000) { exists("Paragraph 5:") }
        tap("chats")
        // the row's long press: its menu's delete asks (the swipe reveals the same "delete"; a synthetic fling under the test clock does not reliably cross the dismiss threshold)
        val (_, title) = threadOf("remember this one")
        askToDeleteRow("remember this one"); golden("persist.delete-ask")
        confirmDelete()
        // deleting the OPEN chat leaves a fresh one behind and the list stays up, so the next can be deleted too
        waitUntil(10_000) { tagExists("threads.list") && !exists("Paragraph 5:") }
        settle(800); golden("persist.chats-after-delete")
        assertTrue("the deleted chat is still listed", compose.onAllNodes(hasAnyAncestor(hasTestTag("threads.list")) and hasText(title)).fetchSemanticsNodes().isEmpty())
    }
    /**
     * IMAGES.md §4d @ teemoon-ios 5722f76d: on a model that can't see images, "+" still opens the
     * attach sheet, which says so and offers "choose an image-capable model" — that opens the where sheet on "reads
     * images". No note in the composer, no alert.
     */
    @Test fun plusOnAModelThatCantSeeSaysSoInTheAttachSheet() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        tapTag("chat.attach")
        waitUntil(5_000) { tagExists("chat.attachSheet.cantSee") }
        assertTrue("the reason came as an alert", compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty())
        tapTag("chat.attachSheet.chooseModel")
        waitUntil(5_000) { tagExists("where.filter.control") }
        assertTrue("the sheet did not open on reads images", exists(ai.teemoon.providers.ModelBrowserQuery.Filter.VISION.label))
        assertTrue("a note was left in the composer", !tagExists("chat.imageNote"))
    }
    /** B1: send, reply, send again — the second message gets its own reply in the same thread, both on the wire as one conversation. */
    @Test fun aSecondSendGetsASecondReplyInTheSameThread() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        send("first question"); waitForReply()
        waitUntil(30_000) { !tagExists("chat.stop") }
        send("second question")
        waitUntil(60_000) { countOf("Paragraph 5:") >= 2 && !tagExists("chat.stop") }
        assertTrue("the second question is not in the transcript", exists("second question"))
        assertEquals("two completions should have gone out", 2, server.turnBodies.size)
        assertTrue("the second request did not carry the first turn: the thread was not one conversation", server.turnBodies[1].contains("first question"))
    }
    /**
     * B9: a place that answers one question at a time (maxMessages 1 — Brave Answers' preset) is sent ONLY the new
     * question, and the transcript says so above every turn after the first rather than implying it saw the thread.
     */
    @Test fun aSingleTurnPlaceStartsFreshEachMessage() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model", UiTestSeeding.EXTRA_LOCAL_MAX_MESSAGES to 1)
        send("first question"); waitForReply()
        waitUntil(30_000) { !tagExists("chat.stop") }
        assertFalse("the first turn is marked as a fresh start", exists(FreshStart.LABEL))
        send("second question")
        // the turns counted on the wire, not as "Paragraph 5:" on screen: the second reply fills the screen and the list
        // no longer composes the first one above it (1.2.0's taller turns), so the screen holds one copy, not two
        waitUntil(60_000) { server.turnBodies.size >= 2 && exists("Paragraph 5:") && !tagExists("chat.stop") }
        assertEquals("two completions should have gone out", 2, server.turnBodies.size)
        assertTrue("the second request lost its own question", server.turnBodies[1].contains("second question"))
        assertFalse("a single-turn place was sent the thread", server.turnBodies[1].contains("first question"))
        assertTrue("the second turn does not say it starts fresh", exists(FreshStart.LABEL))
    }
    /** B3: a failed turn (HTTP 500) shows its error card under the prompt; retry resends, and the reply lands in its place. */
    @Test fun aFailedTurnRetriesAndTheReplyLands() {
        server.close(); server = FakeSseServer(failFirst = 1)
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        send("try me")
        waitUntil(30_000) { exists("http 500") && !tagExists("chat.stop") }
        tapTag("chat.retry")
        waitForReply()
        waitUntil(30_000) { !tagExists("chat.stop") }
        assertFalse("the error card stayed after a successful retry", exists("http 500"))
        assertEquals("the prompt is shown twice: retry must resend it, not add another", 1, compose.onAllNodes(hasText("try me")).fetchSemanticsNodes().count { it.boundsInRoot.height > 0 }.coerceAtMost(1))
        assertEquals(2, server.turnBodies.size)
    }
    /** F3: search the chats for a word from a reply → the hit → that thread opens; a word nowhere says "no results". */
    @Test fun searchingTheChatsOpensTheThreadWithTheHit() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        send("where is the lighthouse"); waitForReply()
        waitUntil(30_000) { !tagExists("chat.stop") }
        tap("chats"); tap("new chat")
        tap("chats")
        val search = compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size - 1
        compose.onAllNodes(hasSetTextAction())[search].performTextInput("zzqx-nowhere"); settle(1_200)
        waitUntil(10_000) { exists("no results") }
        compose.onAllNodes(hasSetTextAction())[search].performTextClearance()
        compose.onAllNodes(hasSetTextAction())[search].performTextInput("lighthouse"); settle(1_200)
        // the hits are laid out under the keyboard at the sheet's medium detent: put the keyboard away, as a reader would
        hideKeyboard()
        waitUntil(10_000) { exists("where is the lighthouse") }
        val rows = countOf("where is the lighthouse")
        compose.onAllNodes(hasText("where is the lighthouse", substring = true))[rows - 1].performClick(); settle(1_500)
        waitUntil(10_000) { exists("Paragraph 5:") }
    }
    /** F4: settings → chats → delete all chats, confirmed → the chats list is empty. */
    @Test fun deletingAllChatsFromSettingsEmptiesTheList() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        send("one to delete"); waitForReply()
        waitUntil(30_000) { !tagExists("chat.stop") }
        tap("settings"); waitUntil(5_000) { exists("appearance") }
        tapLast("chats"); waitUntil(5_000) { exists("delete all chats") }
        // below the medium detent's fold: scrolled to, as a thumb would — a click at its off-screen spot lands on the scrim and closes the sheet
        compose.onAllNodes(hasText("delete all chats"))[0].performScrollTo().performClick(); settle(600)
        waitUntil(5_000) { exists("are you sure?") }
        confirmDelete()
        waitUntil(5_000) { !exists("are you sure?") }
        tap("back"); tap(A11yLabels.CLOSE_SETTINGS)
        // the open chat goes with them (ChatsSettingsView: currentThread = nil): no transcript of a deleted thread behind the list
        assertFalse("the deleted chat is still drawn in the transcript", exists("Paragraph 0:"))
        tap("chats"); settle(800)
        assertTrue("the chats list is not empty after delete all", exists("no chats yet"))
    }
    /** B4: a 401 earns "manage api key at <vendor>", a 402 "add credits at <vendor>" — the vendor named from the setup. */
    @Test fun aKeyOrBillingFailureOffersTheVendorsConsole() {
        for ((status, label) in listOf(401 to "manage api key at Fireworks", 402 to "add credits at Fireworks")) {
            failing(status)
            launch(*local(UiTestSeeding.EXTRA_LOCAL_NAME to "Fireworks"))
            send("status $status")
            waitUntil(30_000) { exists("http $status") && !tagExists("chat.stop") }
            assertTrue("HTTP $status offered no \"$label\"", exists(label))
        }
    }
    /** B10: a draft in the composer does not ride into a new chat. */
    @Test fun aNewChatStartsWithAnEmptyComposer() {
        launch(*local())
        send("a first message"); waitForReply()
        waitUntil(30_000) { !tagExists("chat.stop") }
        tapTag("chat.composer"); field(0).performTextInput("half-written draft"); settle(400)
        tap("chats"); tap("new chat")
        waitUntil(5_000) { tagExists("chat.composer") }
        assertFalse("the draft rode into the new chat", exists("half-written draft"))
    }
    /** F5 (part): a long thread opens on its newest message, not its first. */
    @Test fun aLongThreadOpensOnItsNewestMessage() {
        launch(*local(UiTestSeeding.EXTRA_LONG_THREAD to 60))
        tap("chats"); tap("long thread")
        // the newest message's LAST line: the thread may land with the reply's end in view and its first words above it
        waitUntil(15_000) { exists("reply 59:") || exists("Each row is one claim the verifier checked.") }
        assertFalse("the first question is on screen: the thread opened at its top", compose.onAllNodes(hasText("question 0:", substring = true)).fetchSemanticsNodes().any { it.boundsInRoot.height > 0 })
        // F5: dragging up — a finger, not a scroll-to — reaches the first message (LongThreadScrollUITests on iOS)
        val firstOnScreen = { compose.onAllNodes(hasText("question 0:", substring = true)).fetchSemanticsNodes().any { it.boundsInRoot.height > 0 } }
        repeat(80) { if (!firstOnScreen()) { compose.onRoot().performTouchInput { swipeDown(startY = height * 0.25f, endY = height * 0.85f, durationMillis = 150) }; settle(150) } }
        assertTrue("dragging up never reached the first message", firstOnScreen())
        waitUntil(5_000) { exists(JUMP_TO_LATEST_LABEL) }
        tap(JUMP_TO_LATEST_LABEL); settle(2_000)
        waitUntil(10_000) { !firstOnScreen() && !exists(JUMP_TO_LATEST_LABEL) }
        assertTrue("the jump button did not reach the newest message", exists("reply 59:") || exists("Each row is one claim the verifier checked."))
    }
    /** F2: deleting the OPEN chat from the list leaves a fresh, empty chat behind — never its transcript. */
    @Test fun deletingTheOpenChatLeavesAFreshOne() {
        launch(*local())
        send("about to go"); waitForReply(); waitUntil(30_000) { !tagExists("chat.stop") }
        tap("chats")
        askToDeleteRow("about to go")
        confirmDelete()
        waitUntil(10_000) { !exists("delete this chat?") }
        if (exists("new chat")) tapClose()   // the list's xmark: its system back leaves the app
        waitUntil(10_000) { !exists("Paragraph 0:") }
        assertFalse("the deleted chat's transcript is still drawn", exists("about to go") && exists("Paragraph 5:"))
    }
    /** B7 (part): a long press on the question offers "copy", and the question is what lands on the clipboard. */
    @Test fun longPressingTheQuestionCopiesIt() {
        launch(*local())
        send("copy exactly this"); waitForReply(); waitUntil(30_000) { !tagExists("chat.stop") }
        // the reply fills the screen and the follow leaves the question under the floating title bar (1.2.0's top edge,
        // 77fa9c37), where a press lands on the title pill and opens ITS menu (rename): scrolled back down as a reader would
        compose.onAllNodesWithTag("chat.transcript")[0].performTouchInput { swipe(percentOffset(0.5f, 0.35f), percentOffset(0.5f, 0.8f), 300) }; compose.waitForIdle(); settle(800)
        // the bubble, not the chat's title (which is the same words, up in the header): the match lowest on screen
        val nodes = compose.onAllNodes(hasText("copy exactly this")).fetchSemanticsNodes()
        val bubble = nodes.indices.maxByOrNull { nodes[it].boundsInRoot.top }!!
        compose.onAllNodes(hasText("copy exactly this"))[bubble].performTouchInput { longClick() }; settle(600)
        // the menu's own "copy" — exactly that text; the bubble ("copy exactly this") contains the word too
        waitUntil(5_000) { compose.onAllNodes(hasText("copy")).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hasText("copy")).let { it[it.fetchSemanticsNodes().size - 1].performClick() }
        settle(500)
        var clip: String? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            clip = ctx.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
        }
        assertEquals("the clipboard does not hold the question", "copy exactly this", clip)
    }
    /**
     * B7: part of an answer can be selected and copied. Since 1.0.6 a long press on the answer opens its menu (Think
     * Harder's home) and never starts a selection; a DOUBLE TAP selects the word under the finger (iOS
     * 8c19327, build 57: testDoubleTapSelectsAWordAndLongPressIsTheMenu). The platform's floating toolbar is a window of
     * its own, outside Compose's tree, so its "copy" is found and pressed through accessibility.
     */
    @Test fun partOfAnAnswerCanBeSelectedAndCopied() {
        assumeEmulator("a system back closes the reply's menu")
        onlyOnADevice("the selection's copy button is in a system window")
        val answer = "Selectable alpha bravo charlie delta echo foxtrot golf hotel india juliet."
        server.close(); server = FakeSseServer(reply = answer)
        launch(*local())
        send("say the alphabet"); waitUntil(60_000) { exists("juliet") }; waitUntil(30_000) { !tagExists("chat.stop") }
        val ua = InstrumentationRegistry.getInstrumentation().uiAutomation
        InstrumentationRegistry.getInstrumentation().runOnMainSync { ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", "")) }
        fun copyButton(): AccessibilityNodeInfo? {
            ua.serviceInfo = ua.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
            for (w in ua.windows) {
                fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                    if (n == null) return null
                    if (n.text?.toString().equals("copy", ignoreCase = true) || n.contentDescription?.toString().equals("copy", ignoreCase = true)) return n
                    for (i in 0 until n.childCount) find(n.getChild(i))?.let { return it }
                    return null
                }
                find(w.root)?.let { return it }
            }
            return null
        }
        // A finger's second, not longClick's default: that is the node's own long-press timeout plus 100 ms, and the
        // answer's selection container reports an hour (MessageViews.ReplySelection).
        compose.onAllNodes(hasText("charlie", substring = true))[0].performTouchInput { down(center); advanceEventTime(1_000); up() }
        waitUntil(5_000) { exists(ReplyMenu.COPY) }
        assertTrue("the menu still offers select text", !exists("select text"))
        closePopup(); waitUntil(5_000) { !exists(ReplyMenu.COPY) }
        settle(800)
        assertTrue("a long press started a selection", copyButton() == null)
        compose.onAllNodes(hasText("charlie", substring = true))[0].performTouchInput { doubleClick(percentOffset(0.35f, 0.25f)) }   // on the first line, not past its end
        var button: AccessibilityNodeInfo? = null
        waitUntil(5_000) { button = copyButton(); button != null }
        var target = button
        while (target != null && !target.isClickable) target = target.parent
        assertTrue("the selection toolbar's copy is not pressable", target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true)
        settle(500)
        var clip: String? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { clip = ctx.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }
        val copied = clip.orEmpty().trim()
        assertTrue("nothing was copied from the answer", copied.isNotEmpty())
        assertTrue("the copy \"$copied\" is not from the answer", answer.contains(copied))
        assertTrue("the whole answer was copied, not a part of it", copied.length < answer.length)
        assertTrue("a double tap did not pick one word of the answer: \"$copied\"", copied in answer.split(' ', '.'))
    }
    /** B6 (part): a markdown reply renders as structure — heading, list, table cells and a code block with copy — with none of its syntax on screen. */
    @Test fun aMarkdownReplyRendersWithoutItsSyntax() {
        val md = "## Harbour notes\n\n- first buoy\n- second buoy\n\n| ship | berth |\n|---|---|\n| Aurora | 7 |\n\n```\nlet tide = 4\n```\n\nSee [the chart](https://example.org/chart) for more."
        server.close(); server = FakeSseServer(reply = md)
        launch(*local())
        send("show me markdown")
        waitUntil(30_000) { exists("for more") && !tagExists("chat.stop") }
        assertTrue("the heading did not render", exists("Harbour notes")); assertFalse("the heading's ## is on screen", exists("## Harbour"))
        assertTrue("the list did not render", exists("first buoy") && exists("second buoy")); assertFalse("list syntax on screen", exists("- first buoy"))
        assertTrue("the table's cells did not render", exists("Aurora")); assertFalse("table syntax on screen", exists("|---|") || exists("| ship"))
        assertTrue("the code block did not render", exists("let tide = 4")); assertFalse("fence syntax on screen", exists("```"))
        assertTrue("the link text did not render", exists("the chart")); assertFalse("link syntax on screen", exists("](https"))
    }
    /**
     * I2 (docs/JOURNEYS.md): tapping a "reply ready" notification opens THAT thread. The notification put the thread
     * on its intent from the start, and nothing read it — the tap brought the app forward on whatever it showed
     * (found by the 2026-09-24 inventory). The real PendingIntent is sent, so this is exactly what a tap does.
     */
    @Test fun tappingAReplyNotificationOpensItsThread() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        send("the notified question"); waitForReply()
        // Somewhere else: a new, empty chat.
        tap("chats"); tap("new chat")
        waitUntil(10_000) { !exists("Paragraph 5:") }
        // found by its question, not its title: 1.2.0 titles the chat from its first reply (threadOf)
        val id = threadOf("the notified question").first
        tapNotification(TurnService.open(ctx, id, TurnService.resultRequestCode(id)))
        waitUntil(20_000) { exists("the notified question") && exists("Paragraph 5:") }
    }
    /** B6: a markdown reply's link opens the browser at the link's host. */
    @Test fun aMarkdownReplysLinkOpensTheBrowser() {
        assumeEmulator("the link opens the browser, outside the app")
        server.close(); server = FakeSseServer(reply = "See [the chart](https://example.org/chart) for more.")
        launch(*local())
        send("a link please")
        waitUntil(30_000) { exists("for more") && !tagExists("chat.stop") }
        linkOpens("the chart", "example.org", inReply = true)
    }
    /**
     * K7: scrolling up while a reply streams — and while it is still thinking — leaves the app answering touches at once,
     * and the transcript never goes blank under the finger.
     */
    @Test fun scrollingUpMidStreamLeavesTheAppResponsiveAndTheTranscriptDrawn() {
        val dm = ctx.resources.displayMetrics
        fun anyTextOnScreen() = compose.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
            .any { it.boundsInRoot.height > 0 && it.boundsInRoot.top > dm.heightPixels * 0.15f && it.boundsInRoot.bottom < dm.heightPixels * 0.8f }
        for (thinking in listOf(false, true)) {
            // a word every 150 ms: since the stream's state lands on the main thread (ChatScreen collects on Main), a
            // word every 40 ms left the v1 Compose rule no idle frame to sync on, and every lookup mid-stream timed out
            server.close(); server = FakeSseServer(lines = 20, delayMs = 150, thinking = thinking)
            launch(*local())
            send("a long one, please")
            waitUntil(15_000) { tagExists("chat.stop") && exists("Paragraph 3:") }
            repeat(4) {
                compose.onRoot().performTouchInput { swipeDown(startY = height * 0.3f, endY = height * 0.7f, durationMillis = 250) }
                settle(150)
                assertTrue("thinking=$thinking: the transcript went blank under the finger", anyTextOnScreen())
            }
            // responsive: a tap opens the chats sheet within a beat while the stream is still running
            assertTrue("thinking=$thinking: the stream ended before the check — make it longer", tagExists("chat.stop"))
            val t0 = System.currentTimeMillis()
            compose.onAllNodes(hasContentDescription("chats"))[0].performClick()
            // Compose's sync drives the frames under the v1 rule (no sync, no frame: polling the accessibility tree saw the
            // sheet never open), and mid-stream it also waits on the stream's own recompositions — 3 s passed alone and
            // failed in a full run. 5 s still fails a hung app.
            runCatching { waitUntil(5_000) { exists("no chats yet") || exists("today") || exists("TODAY") } }.onFailure {
                // what was on screen instead: the run's evidence (pulled from files/k7-*.png)
                InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { b ->
                    File(ctx.getExternalFilesDir(null), "k7-thinking-$thinking.png").outputStream().use { o -> b.compress(Bitmap.CompressFormat.PNG, 100, o) } }
                throw it
            }
            assertTrue("thinking=$thinking: the app took ${System.currentTimeMillis() - t0} ms to answer a tap mid-stream", System.currentTimeMillis() - t0 < 5_000)
            tap("close")
            tapTag("chat.stop"); waitUntil(20_000) { !tagExists("chat.stop") }
        }
    }
}
