package ai.teemoon.app

import ai.teemoon.chat.ChatDatabase
import ai.teemoon.chat.ChatRepository
import ai.teemoon.app.imaging.ImageDecodeFrame
import android.content.Intent
import android.graphics.Bitmap
import android.util.Base64
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit.DAYS
import java.util.concurrent.TimeUnit.MINUTES
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyUseJourneysTest : Journey() {
    private fun row(title: String) = hasAnyAncestor(hasTestTag("threads.list")) and hasText(title, substring = true)
    private fun waitForRow(title: String) = waitUntil(10_000) { compose.onAllNodes(row(title)).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForEnd() = waitUntil(30_000) { !tagExists("chat.stop") }
    private fun inside(tag: String) = hasAnyAncestor(hasTestTag(tag))
    private fun draft() = compose.onAllNodesWithTag("chat.composer").fetchSemanticsNodes().first().config.getOrNull(SemanticsProperties.EditableText)?.text

    // protects: a chat the user named keeps that name, and searching for it finds the chat
    @Test fun aRenamedChatIsFoundByItsNameAndOpens() {
        launch(*local())
        send("where is the lighthouse"); waitForReply(); waitForEnd()
        val (_, title) = threadOf("where is the lighthouse")
        tap("chats"); waitForRow(title)
        compose.onAllNodes(row(title))[0].performTouchInput { longClick() }
        val rename = hasText(TitleCopy.RENAME) and hasAnyAncestor(isPopup())
        waitUntil(10_000) { compose.onAllNodes(rename).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(rename)[0].performClick()
        waitUntil(10_000) { tagExists("rename.sheet") }
        compose.onAllNodes(hasSetTextAction() and inside("rename.sheet"))[0].performTextReplacement("lisbon weekend"); settle(300)
        compose.onAllNodes(hasText(TitleCopy.SAVE) and inside("rename.sheet"))[0].performClick(); settle(800)
        waitForRow("lisbon weekend")
        tap("new chat"); tap("chats")
        sheetField(0).performTextInput("zzqx-nowhere"); waitUntil(10_000) { exists("no results") }
        sheetField(0).performTextReplacement("lisbon"); settle(1_200); hideKeyboard()
        waitForRow("lisbon weekend")
        compose.onAllNodes(row("lisbon weekend"))[0].performClick()
        waitUntil(10_000) { exists("Paragraph 5:") }
    }

    // protects: the chats list keeps every chat, the newest first
    @Test fun olderChatsStayInTheListNewestFirst() {
        launch(*local())
        val now = System.currentTimeMillis()
        val ages = listOf("this morning's plan" to MINUTES.toMillis(1), "last month's trip" to DAYS.toMillis(30), "last year's taxes" to DAYS.toMillis(400))
        runBlocking {
            val repo = ChatRepository(ChatDatabase.get(ctx).chatDao())
            for ((i, a) in ages.reversed().withIndex()) { repo.createThread("seed-$i", now - a.second); repo.addMessage("m-$i", "seed-$i", "user", a.first, now - a.second) }
        }
        tap("chats")
        for ((title, _) in ages) waitForRow(title)
        val tops = ages.map { (title, _) -> compose.onAllNodes(row(title)).fetchSemanticsNodes().first().boundsInRoot.top }
        assertEquals("newest first", tops.sorted(), tops)
    }

    // protects: a half-written question is still there after a look at the settings
    @Test fun aHalfWrittenQuestionSurvivesALookAtSettings() {
        assumeEmulator("system back")
        launch(*local())
        tapTag("chat.composer"); field(0).performTextInput("half a thought"); settle(300); hideKeyboard()
        tap("settings"); waitUntil(5_000) { exists("appearance") }
        back()
        waitUntil(10_000) { tagExists("chat.composer") }
        assertEquals("half a thought", draft())
        scenario!!.recreate(); waitUntil(20_000) { tagExists("chat.composer") }; settle(1_000)
        assertEquals("half a thought", draft())
    }

    // protects: stop ends the reply, keeps what arrived, and the next question goes out
    @Test fun stopEndsTheReplyAndTheNextQuestionIsAnswered() {
        server.close(); server = FakeSseServer(lines = 20, delayMs = 150)
        launch(*local())
        send("a long one, please")
        waitUntil(15_000) { exists("Paragraph 1:") }
        tapTag("chat.stop")
        waitUntil(5_000) { !tagExists("chat.stop") }
        assertTrue("what had arrived is gone", exists("Paragraph 0:"))
        never("the reply went on after stop", 5_000) { exists("Paragraph 3:") }
        send("and now this")
        waitUntil(15_000) { server.turnBodies.size == 2 }
        assertTrue(server.turnBodies[1].contains("and now this"))
    }

    // protects: a reply's menu offers think harder, and it asks the same question again
    @Test fun thinkHarderAsksTheSameQuestionAgain() {
        launch(*local(UiTestSeeding.EXTRA_LOCAL_KIND to "ollama"))
        send("why is the sky blue"); waitForReply(); waitForEnd()
        val reply = SemanticsMatcher("a reply") { n -> n.config.getOrNull(SemanticsActions.CustomActions)?.any { it.label == ReplyMenu.COPY } == true }
        val replies = compose.onAllNodes(reply)
        replies[replies.fetchSemanticsNodes().size - 1].performTouchInput { longClick() }
        tapTag("chat.thinkHarder")
        waitUntil(15_000) { server.turnBodies.size == 2 }
        waitForReply(); waitForEnd()
        assertTrue(server.turnBodies[1].contains("why is the sky blue"))
        assertEquals("the question is asked once on screen", 1, compose.onAllNodesWithTag("chat.turn.user").fetchSemanticsNodes().size)
    }

    // protects: text shared from another app lands in a new chat as a draft and is not sent
    @Test fun sharedTextOpensAsADraftAndIsNotSent() {
        launch(*local())
        scenario!!.onActivity { a -> InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(a, Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "https://example.com/tides")) }
        waitUntil(10_000) { draft() == "https://example.com/tides" }
        never("a share was sent by itself", 3_000) { server.turnBodies.isNotEmpty() }
    }

    // protects: a picture in the composer goes out with its question and stays in the chat
    @Test fun aPictureGoesOutWithItsQuestion() {
        assumeEmulator("system back")
        server.close(); server = FakeSseServer(ollama = true, ollamaVision = true)
        launch(*local(UiTestSeeding.EXTRA_LOCAL_KIND to "ollama"))
        tapTag("chat.whereChip"); waitUntil(10_000) { exists("fake-model") }; settle(2_000); back()
        val png = ByteArrayOutputStream().also { Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            appState.openChats.values.single().draftImagesState.value = listOf(ImageDecodeFrame.Decoded("image/png", 40, 30, png, png))
        }
        waitUntil(5_000) { tagExists("chat.image.remove") }
        send("what is this?"); waitForReply(); waitForEnd()
        assertTrue("the picture was left behind", server.turnBodies.single().contains(Base64.encodeToString(png, Base64.NO_WRAP).take(60)))
        assertFalse("the sent picture is still in the composer", tagExists("chat.image.remove"))
    }

    // protects: a long reply is followed to its end, and a reader who scrolls up mid-reply is left where they are
    @Test fun aReplyIsFollowedUntilTheReaderScrollsUp() {
        server.close(); server = FakeSseServer(lines = 12, delayMs = 150)
        launch(*local(UiTestSeeding.EXTRA_LONG_THREAD to 20))
        tap("chats"); tap("long thread")
        send("one more, please")
        waitUntil(20_000) { exists("Paragraph 3:") }
        assertFalse("the reply runs on below the screen", exists(JUMP_TO_LATEST_LABEL))
        repeat(3) { compose.onRoot().performTouchInput { swipeDown(startY = height * 0.25f, endY = height * 0.85f, durationMillis = 150) }; settle(150) }
        waitUntil(5_000) { exists(JUMP_TO_LATEST_LABEL) }
        waitForEnd(); settle(2_000)
        assertTrue("the reader was pulled back down", exists(JUMP_TO_LATEST_LABEL))
    }

    // protects: with "generate chat titles" switched off in settings, nothing but the question is sent
    @Test fun withTitlesSwitchedOffOnlyTheQuestionIsSent() {
        assumeEmulator("system back")
        launch(*local())
        tap("settings"); waitUntil(5_000) { exists("appearance") }
        tapLast("chats"); tap(TitleCopy.SETTING)
        back(); back(); waitUntil(10_000) { !exists("appearance") }
        send("no title please"); waitForReply(); waitForEnd()
        never("a title was asked for", 3_000) { server.bodies.size > server.turnBodies.size }
    }

    // protects: at the end of a reply longer than the screen, the reader is at its end
    @Test fun aLongReplyEndsWithItsEndOnScreen() {
        server.close(); server = FakeSseServer(lines = 40)
        launch(*local())
        send("a long one, please")
        waitUntil(60_000) { exists("Paragraph 39:") }; waitForEnd(); settle(2_000)
        val lastWords = compose.onAllNodes(hasText("Paragraph 39:", substring = true)).fetchSemanticsNodes().last()
        assertTrue("the reply's end is below the screen", lastWords.boundsInRoot.height > 0)
    }
}
