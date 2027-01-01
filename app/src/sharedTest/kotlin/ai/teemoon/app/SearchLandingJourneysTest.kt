package ai.teemoon.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchLandingJourneysTest : Journey() {
    private val linked = (1..25).joinToString("\n") { "- [source $it](https://example.org/reports/2026/archive/a-very-long-address-nobody-sees/$it)" }
    private fun paragraphs(name: String, count: Int) = (1..count).joinToString("\n\n") { "$name $it says a few plain things about the coast, the weather and the boats that left this morning." }
    private val reply = listOf("# The harbour", linked, paragraphs("Early part", 14),
        "1. The ferry is late.\n2. The **lighthouse** keeper waves.\n3. The tide turns.", paragraphs("Late part", 40)).joinToString("\n\n")

    private fun openWithALongReply() {
        server.close(); server = FakeSseServer(reply = reply, delayMs = 0, titleReply = "keeper notes")
        launch(*local())
        send("tell me about the harbour")
        waitUntil(60_000) { server.turnBodies.size == 1 && !tagExists("chat.stop") }
        threadOf("tell me about the harbour")
        settle(1_500)
    }

    private fun lineInView(word: String): String? {
        val transcript = compose.onNode(hasTestTag("chat.transcript"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val composer = compose.onNode(hasTestTag("chat.composer"), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val room = Rect(transcript.left, transcript.top, transcript.right, composer.top)
        return compose.onAllNodes(hasText(word, substring = true) and hasAnyAncestor(hasTestTag("chat.transcript")), useUnmergedTree = true).fetchSemanticsNodes().firstNotNullOfOrNull { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
            val layout = layouts.firstOrNull() ?: return@firstNotNullOfOrNull null
            val text = node.config[SemanticsProperties.Text].first().text
            val line = layout.getLineForOffset(text.indexOf(word))
            val top = node.positionInRoot.y + layout.getLineTop(line)
            val bottom = node.positionInRoot.y + layout.getLineBottom(line)
            text.takeIf { top >= room.top && bottom <= room.bottom }
        }
    }

    private fun searchAndOpen(word: String, snippet: String = "") {
        tap("chats")
        compose.onAllNodes(hasSetTextAction()).let { it[it.fetchSemanticsNodes().size - 1] }.performTextInput(word); settle(1_200)
        hideKeyboard()
        val row = hasText("keeper notes") and hasAnyAncestor(hasTestTag("threads.list"))
        waitUntil(10_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(10_000) { compose.onAllNodes(hasText(snippet, substring = true) and hasAnyAncestor(hasTestTag("threads.list"))).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(row)[0].performClick(); compose.waitForIdle()
        waitUntil(10_000) { !tagExists("threads.list") && tagExists("chat.transcript") }
        waitUntil(10_000) { lineInView(word) != null }
        settle(2_500)
    }

    // protects: a search result opened from another chat shows the line that has the word, not the top of its message
    @Test fun aResultFromAnotherChatOpensAtTheLineWithTheWord() {
        openWithALongReply()
        tap("chats"); tap("new chat")
        searchAndOpen("lighthouse", snippet = "keeper waves")
        assertEquals("The lighthouse keeper waves.", lineInView("lighthouse"))
    }

    // protects: a result found by its chat's name still opens at the line with the typed letters
    @Test fun aResultTheIndexMissesOpensAtTheLineWithTheLetters() {
        openWithALongReply()
        tap("chats"); tap("new chat")
        searchAndOpen("eeper")
        assertEquals("The lighthouse keeper waves.", lineInView("eeper"))
    }

    // protects: a search result in the chat already open moves that chat to the line that has the word
    @Test fun aResultInTheOpenChatMovesToTheLineWithTheWord() {
        openWithALongReply()
        assertNull("the word was on screen before the search", lineInView("lighthouse"))
        searchAndOpen("lighthouse", snippet = "keeper waves")
        assertEquals("The lighthouse keeper waves.", lineInView("lighthouse"))
    }
}
