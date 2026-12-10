// "Bug debug shows twice" (the maintainer's iPhone, 2026-11-30; pm's call for both platforms): the developer-mode title request drew a
// second full card under the turn's. It is ONE collapsed row inside the turn's card — "title request · 0.5s · 11tok" — that
// opens to the title request's own headers, body and response, and never changes the turn's figures.
package ai.teemoon.app

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class DebugCardFoldTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val turn = LastRequestDebugInfo(providerName = "fireworks", modelID = "accounts/fireworks/models/glm-5p3", url = "https://api.fireworks.ai/inference/v1/chat/completions",
        requestHeaders = mapOf("Content-Type" to "application/json"), requestBodyJson = "{\"model\":\"glm-5p3\",\"stream\":true}", responseBody = "the turn's reply",
        toolCalls = emptyList(), threadID = "t", totalDuration = 6.9, timeToFirstToken = 1.4, outputTokens = 412, isE2EEActive = false, teeVerification = null)
    private val title = LastRequestDebugInfo(providerName = "fireworks", modelID = "accounts/fireworks/models/glm-5p3", url = "https://api.fireworks.ai/inference/v1/chat/completions",
        requestHeaders = mapOf("Content-Type" to "application/json", "X-Title" to "yes"), requestBodyJson = "{\"model\":\"glm-5p3\",\"max_tokens\":24}", responseBody = "Lisbon Weekend Plan!",
        toolCalls = emptyList(), threadID = "t", totalDuration = 0.503, timeToFirstToken = 0.5, outputTokens = 11, isE2EEActive = false, teeVerification = null)

    private fun count(m: androidx.compose.ui.test.SemanticsMatcher) = rule.onAllNodes(m, useUnmergedTree = true).fetchSemanticsNodes().size
    /** The turn's card as the transcript holds it: its fade wrapper and the card inside carry the same tag, so count the outer. */
    private val card = hasTestTag("chat.debugCard") and !hasAnyAncestor(hasTestTag("chat.debugCard"))

    @Test fun aChatWithATitleRequestShowsOneDebugCardWithTheTitleAsARowInIt() {
        rule.setContent { TeemoonTheme { androidx.compose.foundation.layout.Column { LastReplyDebugCards(turn, title, onCopy = {}) } } }
        rule.mainClock.advanceTimeBy(2_000)
        assertEquals("one developer card under the reply", 1, count(card))
        assertEquals("no second card for the title request", 0, count(hasTestTag("chat.titleRequestCard")) + count(hasTestTag("chat.titleRequestCard.card")))
        val row = hasTestTag("chat.debugCard.titleRequest") and hasAnyAncestor(hasTestTag("chat.debugCard"))
        assertEquals("the title request is a row in the turn's card", 1, count(row))
        assertEquals(1, count(hasText("title request · 0.5s · 11tok") and hasAnyAncestor(hasTestTag("chat.debugCard.titleRequest"))))
        // the turn's figures are the turn's
        assertEquals(1, count(hasText("6.9s · ttft 1.4s · gen 5.5s · 412tok · 75tok/s", substring = true)))
        // collapsed: the title's reply is not drawn; opened: its own rows are, the turn's untouched
        assertEquals(0, count(hasText("Lisbon Weekend Plan!", substring = true)))
        rule.onAllNodes(row, useUnmergedTree = true)[0].performClick()
        rule.mainClock.advanceTimeBy(500)
        rule.onAllNodes(hasText("response") and hasAnyAncestor(hasTestTag("chat.debugCard.titleRequest")), useUnmergedTree = true)[0].performClick()
        rule.mainClock.advanceTimeBy(500)
        assertEquals("the opened row shows the title's own response", 1, count(hasText("Lisbon Weekend Plan!", substring = true)))
        assertTrue("the opened row lists the title's own headers", count(hasText("headers (2)") and hasAnyAncestor(hasTestTag("chat.debugCard.titleRequest"))) == 1)
        assertEquals("still one card", 1, count(card))
    }

    @Test fun noTitleRequestNoRow() {
        rule.setContent { TeemoonTheme { androidx.compose.foundation.layout.Column { LastReplyDebugCards(turn, null, onCopy = {}) } } }
        rule.mainClock.advanceTimeBy(2_000)
        assertEquals(1, count(card))
        assertEquals(0, count(hasTestTag("chat.debugCard.titleRequest")))
    }
}
