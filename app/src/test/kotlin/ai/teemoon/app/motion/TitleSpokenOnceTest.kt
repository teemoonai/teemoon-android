// How many times TalkBack reads the chat's title when swiping through the top of the screen (iOS and review, before the 1.2.0 cut:
// XCUITest found three title-carrying elements at iOS's title pill). TalkBack walks the MERGED semantics tree: each node that
// merges its descendants (the title pill is one clickable, so its title text and trust caption merge into it) or that speaks on
// its own is one swipe stop. Here: a seeded chat with a generated title and a verified trust caption, the merged tree's
// accessibility-focusable nodes in reading order (top to bottom, then start to end) down to the first transcript message, and
// how many of them speak the title as text, content description or state description. One: the pill. Prints the stops (A11YTITLE
// lines). Robolectric, the motion check's JVM (ChatViewModel on near.ai builds OkHttp clients).
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.SendGateFixtures
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class TitleSpokenOnceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** A title as the title request writes it (generated, lowercase, a few words). */
    private val generated = "lisbon weekend plan"
    private val firstMessage = "what should we see in lisbon this weekend?"

    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private fun speech(n: SemanticsNode): String {
        val c = n.config
        return (c.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + c.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            listOfNotNull(c.getOrNull(SemanticsProperties.EditableText)?.text, c.getOrNull(SemanticsProperties.StateDescription))).joinToString(" | ")
    }

    /** A TalkBack swipe stop in the merged tree: shown to the user, and either merging its descendants, actionable, or speaking. */
    @Suppress("DEPRECATION")   // InvisibleToUser: older modifiers still set it, and TalkBack skips either
    private fun isStop(n: SemanticsNode): Boolean {
        val c = n.config
        if (c.getOrNull(SemanticsProperties.InvisibleToUser) != null || c.getOrNull(SemanticsProperties.HideFromAccessibility) != null) return false
        if (n.boundsInRoot.width <= 0f || n.boundsInRoot.height <= 0f) return false
        return c.isMergingSemanticsOfDescendants || c.getOrNull(SemanticsActions.OnClick) != null || speech(n).isNotBlank()
    }

    @Test fun theTitleIsSpokenOnceAtTheTopOfAChat() {
        val now = System.currentTimeMillis()
        val trust = SendGateFixtures.snapshot { }
        rule.setContent {
            TeemoonTheme(dark = true) {
                val vm = androidx.compose.runtime.remember {
                    ChatViewModel(provider = { Provider.nearAI }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }).apply {
                        restore(listOf(MessageEntity("u0", "t1", "user", firstMessage, now - 60_000L),
                            MessageEntity("a0", "t1", "assistant", "Start in Alfama in the morning, then take the tram to Belém.", now - 58_000L)))
                    }
                }
                ChatScreen(focusOnEmpty = false, vm = vm, title = generated, renameTo = generated, onRename = {}, trust = trust, hasProvider = true,
                    onOpenSettings = {}, onBack = {}, webSearchState = WebSearchChipState.OFF, whereModel = "glm-5.3", wherePlace = "near.ai",
                    whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
            }
        }
        rule.waitForIdle()
        val root = rule.onRoot().fetchSemanticsNode()   // the MERGED tree: what TalkBack traverses
        val all = ArrayList<SemanticsNode>()
        fun walk(n: SemanticsNode) { if (n.id != root.id && isStop(n)) all += n; n.children.forEach(::walk) }
        walk(root)
        val ordered = all.sortedWith(compareBy<SemanticsNode>({ it.boundsInRoot.top }, { it.boundsInRoot.left }))
        val end = ordered.indexOfFirst { speech(it).contains(firstMessage) }
        assertTrue("the first transcript message is not a stop: ${ordered.map { speech(it) }}", end >= 0)
        val stops = ordered.subList(0, end + 1)
        stops.forEachIndexed { i, n -> println("A11YTITLE stop $i: \"${speech(n)}\" at ${n.boundsInRoot} merging=${n.config.isMergingSemanticsOfDescendants}") }
        val speaking = stops.filter { speech(it).contains(generated) }
        assertEquals("stops that speak the title \"$generated\": ${speaking.map { "\"${speech(it)}\" at ${it.boundsInRoot}" }}", 1, speaking.size)
    }
}
