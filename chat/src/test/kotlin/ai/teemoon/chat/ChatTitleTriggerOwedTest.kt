// The owed title (backlog #46, milestone 1.2.1): not in kit chattitles 0.1.0, whose 12 cases ChatTitleKitTest keeps green
// (every kit case reads owed = false). ChatTitleOwedTest drives the same rule through the chat view model.
package ai.teemoon.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTitleTriggerOwedTest {
    private val clearFirst = ChatTitleTrigger.State(turnEnd = ChatTitleTrigger.TurnEnd.COMPLETE, completedReplies = 1, storedTitle = null,
        source = null, settingOn = true, sendClear = true, triedThisLaunch = false)

    @Test fun aFirstReplyThatWasNotClearOwesTheTitleAndDoesNotAsk() {
        val s = clearFirst.copy(sendClear = false)
        assertFalse(ChatTitleTrigger.shouldRequest(s))
        assertTrue(ChatTitleTrigger.owesTitle(s))
    }

    @Test fun theNextClearCompletedReplyOfAnOwedChatAsks() {
        assertTrue(ChatTitleTrigger.shouldRequest(clearFirst.copy(completedReplies = 2, owed = true)))
        assertTrue(ChatTitleTrigger.shouldRequest(clearFirst.copy(completedReplies = 5, owed = true)))
    }

    @Test fun anOwedChatStillNeverAsksWhenTheSendIsNotClear() {
        val s = clearFirst.copy(completedReplies = 2, owed = true, sendClear = false)
        assertFalse(ChatTitleTrigger.shouldRequest(s))
        assertTrue("still owed", ChatTitleTrigger.owesTitle(s))
    }

    @Test fun anOwedChatKeepsEveryOtherGuard() {
        val owed = clearFirst.copy(completedReplies = 2, owed = true)
        assertFalse("failed turn", ChatTitleTrigger.shouldRequest(owed.copy(turnEnd = ChatTitleTrigger.TurnEnd.FAILED)))
        assertFalse("cancelled turn", ChatTitleTrigger.shouldRequest(owed.copy(turnEnd = ChatTitleTrigger.TurnEnd.CANCELLED)))
        assertFalse("tried this launch", ChatTitleTrigger.shouldRequest(owed.copy(triedThisLaunch = true)))
        assertFalse("setting off", ChatTitleTrigger.shouldRequest(owed.copy(settingOn = false)))
        assertFalse("renamed meanwhile", ChatTitleTrigger.shouldRequest(owed.copy(storedTitle = "my trip", source = ChatTitleSource.MANUAL)))
        assertFalse("manual cleared", ChatTitleTrigger.shouldRequest(owed.copy(source = ChatTitleSource.MANUAL)))
        assertFalse("already generated", ChatTitleTrigger.shouldRequest(owed.copy(storedTitle = "lisbon", source = ChatTitleSource.GENERATED)))
        assertFalse("imported", ChatTitleTrigger.shouldRequest(owed.copy(storedTitle = "Two days in Lisbon")))
    }

    @Test fun nothingIsOwedForAReasonOtherThanTheSend() {
        val notClear = clearFirst.copy(sendClear = false)
        assertFalse("a second reply of a chat that owed nothing", ChatTitleTrigger.owesTitle(notClear.copy(completedReplies = 2)))
        assertFalse("setting off", ChatTitleTrigger.owesTitle(notClear.copy(settingOn = false)))
        assertFalse("failed turn", ChatTitleTrigger.owesTitle(notClear.copy(turnEnd = ChatTitleTrigger.TurnEnd.FAILED)))
        assertFalse("titled", ChatTitleTrigger.owesTitle(notClear.copy(storedTitle = "x", source = ChatTitleSource.GENERATED)))
        assertFalse("tried", ChatTitleTrigger.owesTitle(notClear.copy(triedThisLaunch = true)))
        assertFalse("a clear send owes nothing", ChatTitleTrigger.owesTitle(clearFirst))
    }
}
