// Android-only (no Swift source): the "couldn't save chat" line's retry, at the UI level (4a; the maintainer's
// call, 2026-12-19). A send whose phone-only mark can't be saved is refused before its turn: the question goes back to the
// composer and the line shows. Its "retry" sends what is in the composer to where the question was meant to go — its phone
// model, on the phone route — never to the active place; with that model not usable, the control is off, with its reason.
// Robolectric, so it lives in the motion package (its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.FakeChatDao
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.HeldSendMachine
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class NoticeRetryTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun idle() { repeat(3) { shadowOf(android.os.Looper.getMainLooper()).idle(); rule.waitForIdle() } }

    @Test fun theNoticesRetrySendsToThePhoneModelWithACloudPlaceActive() = check(phoneReady = true)

    @Test fun theNoticesRetryIsOffWhenThePhoneModelIsNotUsable() = check(phoneReady = false)

    private fun check(phoneReady: Boolean) {
        val gemmaModel = LocalModelCatalog.all[0]
        val phone = Provider.local(gemmaModel)
        var refusing = false
        val storage = object : HeldSendMachine.Storage {
            var v: String? = null
            override fun read() = v
            override fun write(json: String?): Boolean { if (refusing) return false; v = json; return true }
        }
        val machine = HeldSendMachine(storage)
        val dao = FakeChatDao().also { it.threads += ThreadEntity(id = "t", title = null, timestamp = 0) }
        val asked = mutableListOf<Pair<String, String?>>()   // place id, the question
        fun transport(place: Provider) = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                asked += place.id to (messages.lastOrNull { it["role"] == "user" }?.get("content") as? String)
                onPartial("an answer")
                return TurnResult(content = "an answer")
            }
        }
        var active: Provider = phone
        var ready = true
        lateinit var vm: ChatViewModel
        rule.runOnUiThread {
            vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { active },
                makeTransport = { p, _, _, _, _, _, _ -> transport(p) }, heldSends = machine,
                phonePlace = { id -> if (id == gemmaModel.id && ready) phone else null }, phoneCanRun = { true }).apply { restore(emptyList()) }
        }
        rule.setContent {
            TeemoonTheme {
                ChatScreen(focusOnEmpty = false, vm = vm, title = "a chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                    whereModel = "gemma", wherePlace = "this phone", whereLocality = WhereLocality.PHONE, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
            }
        }
        idle()
        rule.runOnUiThread { assertTrue(vm.hold("held private question", gemmaModel.id)) }
        idle()
        // a phone send that carries the held question needs its reply's mark: it can't be saved — refused before its turn
        rule.runOnUiThread { refusing = true; ready = phoneReady; vm.send("and another") }
        idle()
        refusing = false
        assertTrue("nothing sent: $asked", asked.isEmpty())
        assertNotNull("the line shows", vm.state.value.notice)
        assertNull("the composer took the question back", vm.state.value.returnedQuestion)
        // a cloud place is active now: the line's retry must still go to the phone model the question was meant for
        rule.runOnUiThread { active = Provider.fireworks }
        idle()
        rule.onNodeWithTag("chat.noticeRetry", useUnmergedTree = true).performClick()
        idle()
        if (!phoneReady) {
            assertTrue("nothing sent: $asked", asked.isEmpty())
            rule.onNodeWithTag("chat.noticeRetryBlocked", useUnmergedTree = true).assertExists()
            assertNotNull("the line stays", vm.state.value.notice)
            return
        }
        assertEquals("sent to the phone model, never the active cloud place", listOf(phone.id to "and another"), asked)
        assertNull("the line goes with the send", vm.state.value.notice)
        assertTrue(vm.state.value.messages.any { it.role == "user" && it.text == "and another" })
    }
}
