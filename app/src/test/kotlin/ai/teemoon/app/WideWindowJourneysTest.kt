package ai.teemoon.app

import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RuntimeEnvironment

class WideWindowJourneysTest : Journey() {
    // protects: on a tablet or an unfolded phone the chats list stays beside the open chat, and both work
    @Test fun aWideWindowKeepsTheListBesideTheChat() {
        RuntimeEnvironment.setQualifiers("w1000dp-h800dp-mdpi")
        launch(*local())
        send("the first question"); waitForReply(); waitUntil(30_000) { !tagExists("chat.stop") }
        val (_, title) = threadOf("the first question")
        assertTrue("the list is not beside the chat", tagExists("sidebar") && tagExists("chat.composer"))
        tapTag("sidebar.compose")
        waitUntil(10_000) { !tagExists("chat.lastQuestion") }
        compose.onAllNodes(hasAnyAncestor(hasTestTag("sidebar")) and hasText(title))[0].performClick()
        waitUntil(10_000) { tagExists("chat.lastQuestion") }
        assertTrue("opening a chat closed the list", tagExists("sidebar"))
    }
}
