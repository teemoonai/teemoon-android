package ai.teemoon.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A chat's name before and after 1.2.0 (iOS onward; the maintainer via pm, 2026-11-30). These three tests used to hold the
 * "a chat is named by its first question" rule on what the SEND wrote (`titleFromFirstMessage`: the first line, at most 60 characters,
 * only when none stood — the maintainer, 2026-10-25, "a"). iOS stores no title at send: the list and the header derive "first user
 * text, else image" at display ([ThreadListTitle]), and the generated-title rules read a stored title with no source as IMPORTED
 * ([ChatTitleWrite.effectiveSource]) — so a first-words title written at send would block every new chat's generated title.
 * The send no longer writes one (ChatViewModel.send; ChatTitleRequestTest.aFirstSendWritesNoTitle), and what these tests pin is the same behaviour for the person:
 * the first question names the chat and later ones do not, an imported title survives, and a blank question names nothing.
 */
class ChatTitleTest {
    private fun first(text: String?, saw: Boolean = true) = ThreadFirstUser("t", text, saw)

    @Test fun theFirstQuestionNamesTheChatAtDisplayAndLaterOnesDoNot() {
        // no title stored: the row and the header read the first user text, whatever is asked after it
        assertEquals("Why is the sky blue?\nOne sentence.", ThreadListTitle.text(null, first("Why is the sky blue?\nOne sentence.")))
        assertEquals("Why is the sky blue?", ThreadListTitle.text(null, first("  Why is the sky blue?  ")))
        // the title stays derived from the FIRST question: the query for it already returns the earliest user text (ChatDao.observeFirstUserTexts)
        assertEquals("Why is the sky blue?", ThreadListTitle.header(null, first("Why is the sky blue?")))
    }

    @Test fun anImportedTitleSurvivesTheNextQuestionAndIsNeverRetitled() {
        // an imported chat keeps its own title at display, and the generated-title rules never overwrite it
        assertEquals("Two days in Lisbon", ThreadListTitle.text("Two days in Lisbon", first("hi")))
        assertNull(ChatTitleWrite.apply("porto", "Two days in Lisbon", ChatTitleSource.IMPORTED))
        // a chat written before 1.2.0 carries its first words as a stored title and NO source: it reads as imported, so it is never retitled
        // (no backfill, no migration)
        assertEquals(ChatTitleSource.IMPORTED, ChatTitleWrite.effectiveSource("Why is the sky blue?", null))
        assertNull(ChatTitleWrite.apply("sky colour", "Why is the sky blue?", null))
        assertFalse(ChatTitleTrigger.shouldRequest(ChatTitleTrigger.State(ChatTitleTrigger.TurnEnd.COMPLETE, completedReplies = 1, storedTitle = "Why is the sky blue?",
            source = null, settingOn = true, sendClear = true, triedThisLaunch = false)))
    }

    @Test fun aBlankQuestionNamesNothing() {
        // no user text at all names nothing: an image-only send reads "image", no user message reads "untitled"; never a stored "" or "N images"
        assertEquals(ThreadListTitle.IMAGE_ONLY, ThreadListTitle.text(null, first(null)))
        assertEquals(ThreadListTitle.UNTITLED, ThreadListTitle.text(null, null as ThreadFirstUser?))
        assertNull("a chat with no user message", ThreadListTitle.messageText(emptyList()))
        // text then arrives: that names it
        assertEquals("Now a real one", ThreadListTitle.text(null, first("Now a real one")))
        // and a new chat reads as titleless to the trigger: no stored title, no source
        assertNull(ChatTitleWrite.effectiveSource(null, null))
        assertNull(ChatTitleWrite.effectiveSource("   ", null))
    }
}
