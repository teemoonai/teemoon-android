// ports: teemoon/Chat/ChatViewModel.swift (iOS v1.2.0; titleTurnEnd, completedReplies)
package ai.teemoon.app

import ai.teemoon.chat.ChatTitleTrigger
import ai.teemoon.chat.ReplyState
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ChatTitleWiringTest {
    @Before fun fresh() = ChatTitlesThisLaunch.reset()

    @Test fun aTurnEndMapsAsIosMapsIt() {
        assertEquals(ChatTitleTrigger.TurnEnd.COMPLETE, titleTurnEnd(ReplyState.COMPLETE))
        assertEquals(ChatTitleTrigger.TurnEnd.CANCELLED, titleTurnEnd(ReplyState.STOPPED))
        assertEquals(ChatTitleTrigger.TurnEnd.CANCELLED, titleTurnEnd(ReplyState.INTERRUPTED))
        for (s in listOf(ReplyState.FAILED, ReplyState.CUT_OFF, ReplyState.DECRYPT_FAILED, ReplyState.RETURNED, ReplyState.RESTORED))
            assertEquals("$s", ChatTitleTrigger.TurnEnd.FAILED, titleTurnEnd(s))
    }

    @Test fun onlyCompletedRepliesWithTextCount() {
        val msgs = listOf(
            ChatMessage("user", "q"),
            ChatMessage("assistant", "a", status = "complete"),
            ChatMessage("assistant", "from before the status column", status = null),
            ChatMessage("assistant", "cut", status = "cutOff"),
            ChatMessage("assistant", "stopped", status = "stopped"),
            ChatMessage("assistant", "   ", status = "complete"),
            ChatMessage("assistant", "tool", toolCall = "web_search", status = "complete"))
        assertEquals(2, completedReplies(msgs))
    }

    @Test fun oneTryPerChatPerLaunch() {
        assertEquals(false, ChatTitlesThisLaunch.contains("a")); ChatTitlesThisLaunch.add("a")
        assertEquals(true, ChatTitlesThisLaunch.contains("a")); assertEquals(false, ChatTitlesThisLaunch.contains("b"))
    }
}
