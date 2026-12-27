package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 1.2.0 chat filter B's TalkBack labels: approved by the maintainer 2026-12-01 in review ("Yes, both as written";
 * the planning notes, WORDING GO 2026-12-01, both apps). A change here is a new go.
 */
class ApprovedChatFilterLabels120Test {
    @Test fun filterButtonLabel() = assertEquals("filter chats", ChatFilterCopy.BUTTON)
    @Test fun tokenRemoveLabel() = assertEquals("remove filter", ChatFilterCopy.CLEAR)
}
