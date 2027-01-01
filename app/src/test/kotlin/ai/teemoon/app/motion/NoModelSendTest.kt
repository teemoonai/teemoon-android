// protects: a send to a place saved without a model opens that place's models, sends nothing and keeps the message; after the pick the same
// message goes, once, by the user's own tap (iOS blockedNoModel).
// Robolectric, so it lives in the motion package (its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.FakeChatDao
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.app.imaging.ImageDecodeFrame
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
class NoModelSendTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var place by mutableStateOf(Provider(id = "bare", name = "mistral", endpoint = "https://api.mistral.ai/v1/chat/completions", model = ""))
    /** What the screen is told, which the place can fall behind: a model gone while the gate's question was up. */
    private var saysItHasOne by mutableStateOf(false)
    private var opened = 0
    private val sent = ArrayList<Pair<String, String>>()

    private fun idle() = repeat(3) { shadowOf(android.os.Looper.getMainLooper()).idle(); rule.waitForIdle() }
    private fun tapSend() { rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick(); idle() }
    private fun composerHolds(text: String) = rule.onAllNodes(hasSetTextAction() and hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun screen(): ChatViewModel {
        val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }; lateinit var vm: ChatViewModel
        rule.runOnUiThread {
            vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, generatedTitlesEnabled = { false }, canSeeImages = { false },
                makeTransport = { permit, _, _, _ -> val to = permit.place; val model = permit.place.model; object : GenerationTransport {
                    override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                        sent += to.id to model; onPartial("an answer"); return TurnResult(content = "an answer")
                    }
                } }).apply { restore(emptyList()) }
        }
        rule.setContent { TeemoonTheme {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "a chat", trust = null, hasProvider = true, hasModel = saysItHasOne, onChooseModel = { opened++ }, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = place.model, wherePlace = place.name, whereLocality = WhereLocality.CLOUD, onOpenWhere = { error("not the where sheet") })
        } }
        idle(); return vm
    }

    @Test fun theModelsOpenAndTheMessageStays() {
        screen()
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput("a question"); idle()
        tapSend(); assertEquals(1, opened); assertTrue(sent.isEmpty()); assertTrue("the message was lost", composerHolds("a question"))
        rule.runOnIdle { saysItHasOne = true }; idle()
        tapSend(); assertEquals("the turn asks for the model itself", 2, opened); assertTrue(sent.isEmpty()); assertTrue(composerHolds("a question"))
        rule.runOnIdle { place = place.equipping("picked") }; idle()
        assertTrue("a pick sends nothing by itself", sent.isEmpty())
        tapSend(); assertEquals(listOf("bare" to "picked"), sent); assertEquals(2, opened)
    }

    /** protects: with a photo too, the model is asked for first; whether it sees the photo is a question for a model (iOS prepareSend, 2026-12-26). */
    @Test fun aPhotoWaitsForTheModelToo() {
        val vm = screen(); rule.runOnUiThread { vm.draftImages = listOf(ImageDecodeFrame.Decoded("image/jpeg", 64, 48, byteArrayOf(1), byteArrayOf(1))) }; idle()
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput("what is this"); idle(); tapSend()
        assertEquals("the models open", 1, opened); assertTrue(sent.isEmpty() && composerHolds("what is this")); assertEquals("the photo stays", 1, vm.draftImages.size)
        assertEquals("no question about images", 0, rule.onAllNodes(hasText("can't see images", substring = true)).fetchSemanticsNodes().size)
    }
}
