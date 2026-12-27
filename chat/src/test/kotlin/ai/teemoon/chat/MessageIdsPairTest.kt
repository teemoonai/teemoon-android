//  lows2: a send's question and reply share one stamp, so a reply names its question by id (MessageIds.questionOfReply).
package ai.teemoon.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageIdsPairTest {
    @Test fun aSendsReplyNamesItsQuestion() {
        val s = MessageIds.stamp(1_700_000_000_000L)
        assertEquals(MessageIds.question(s), MessageIds.questionOfReply(MessageIds.reply(s)))
    }

    @Test fun anyOtherIdNamesNone() {
        for (id in listOf("m-123", "a-", "a-x1", "near:chat:msg", "", "aa-123")) assertNull(id, MessageIds.questionOfReply(id))
    }
}
