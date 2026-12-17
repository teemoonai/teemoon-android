// android-only: what one keystroke in the composer re-runs (Pixel 10 Pro 2026-11-29: ~40% of 120 Hz frames late while
// typing, in every chat and on every provider; iOS's lead 8dc80d62, the image-refusal alert reading the draft in
// ChatView.body). Here the draft was ChatScreen's own state, read in ChatScreen's body for the composer's value and its
// send button, so each key re-ran the whole chat screen: the title bar, the transcript's list and the composer block.
// A near.ai chat with a settled seal and the 1.1.2 incident, three turns of markdown replies; fake records only.
// Counted with Compose's composition tracer (every composable body the compiler instruments reports its start), so the
// test needs no hook in the app. Robolectric (the motion package: its own JVM, never beside Paparazzi).
@file:OptIn(androidx.compose.runtime.InternalComposeTracingApi::class)

package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TrustUi112Fixtures
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class ChatTypingRecomposeTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** Every composable body that started, by the compiler's name for it ("ai.teemoon.app.ChatScreen (ChatScreen.kt:121)"). */
    private class Counts : CompositionTracer {
        @Volatile var on = false
        val runs = java.util.concurrent.ConcurrentHashMap<String, Int>()
        override fun isTraceInProgress() = on
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) { if (on) runs.merge(info, 1, Int::plus) }
        override fun traceEventEnd() {}
        fun of(name: String) = runs.entries.filter { it.key.startsWith("$name (") }.sumOf { it.value }
        fun top(n: Int) = runs.entries.sortedByDescending { it.value }.take(n).joinToString("\n") { "  ${it.value}  ${it.key}" }
    }

    private object Silent : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit) = TurnResult(content = "")
    }

    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((ai.teemoon.confidential.AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; Composer.setTracer(Off) }
    private object Off : CompositionTracer {
        override fun isTraceInProgress() = false
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {}
        override fun traceEventEnd() {}
    }

    private fun vm(): ChatViewModel {
        val vm = ChatViewModel(provider = { Provider.nearAI }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }, makeTransport = { _, _, _, _, _, _, _ -> Silent })
        val now = 1_756_900_000_000L
        val reply = "## what the seal covers\n\nA trusted execution environment keeps the model's work **sealed** inside the processor:\n\n" +
            "- the operator sees ciphertext going in and out\n- the attestation is what lets the phone check that\n\n" +
            "| part | sealed |\n|---|---|\n| prompt | yes |\n| reply | yes |\n\n```kotlin\nval sealed = true\n```\n\nThat is the whole claim, and [the audit](https://teemoon.ai) says how it was checked."
        vm.restore((0 until 3).flatMap { i -> listOf(MessageEntity("u$i", "t1", "user", "question ${i + 1}: is it private?", now - 60_000L + i * 2_000), MessageEntity("a$i", "t1", "assistant", reply, now - 59_000L + i * 2_000)) })
        return vm
    }

    @Test fun aKeystrokeReRunsTheComposerNotTheChatScreen() {
        val vm = vm()
        val trust = TrustUi112Fixtures.snapshot()
        assertTrue("the fixture is a near.ai chat under the incident", trust.everydayIncident != null)
        rule.setContent { TeemoonTheme {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "is it private?", trust = trust, hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = "glm-5.3-flash", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        } }
        rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
        val field = rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0]
        field.performTextInput("a"); rule.mainClock.advanceTimeBy(500); rule.waitForIdle()   // the first key flips send on: not counted

        val keys = "is it sealed"
        val counts = Counts().also { Composer.setTracer(it) }
        counts.on = true
        for (c in keys) { field.performTextInput(c.toString()); rule.mainClock.advanceTimeBy(16); rule.waitForIdle() }
        rule.mainClock.advanceTimeBy(500); rule.waitForIdle()
        counts.on = false
        val n = keys.length
        val report = "over $n keystrokes:\n  ChatScreen ${counts.of("ai.teemoon.app.ChatScreen")}, NavBar ${counts.of("ai.teemoon.app.NavBar")}, " +
            "AssistantMessageView ${counts.of("ai.teemoon.app.AssistantMessageView")}, MarkdownBody ${counts.of("ai.teemoon.app.MarkdownBody")}, " +
            "UserBubble ${counts.of("ai.teemoon.app.UserBubble")}, Composer ${counts.of("ai.teemoon.app.Composer")}, WhereChip ${counts.of("ai.teemoon.app.WhereChip")}\n" +
            "most run:\n${counts.top(25)}"
        println(report)
        // the keys reached the field (the composer no longer recomposes for them: aKeystrokeReRunsNothingOfTheComposerPanel)
        field.assertTextEquals("a$keys")
        assertEquals("the chat screen re-ran on a keystroke\n$report", 0, counts.of("ai.teemoon.app.ChatScreen"))
        assertEquals("the title bar re-ran on a keystroke\n$report", 0, counts.of("ai.teemoon.app.NavBar"))
        assertEquals("a reply row re-ran on a keystroke\n$report", 0, counts.of("ai.teemoon.app.AssistantMessageView") + counts.of("ai.teemoon.app.MarkdownBody"))
        assertEquals("a question row re-ran on a keystroke\n$report", 0, counts.of("ai.teemoon.app.UserBubble"))
        assertEquals("the where chip re-ran on a keystroke\n$report", 0, counts.of("ai.teemoon.app.WhereChip"))
    }

    /**
     * After 63804518 a key re-ran only the composer, but the WHOLE composer: its body (the strip's bookkeeping and
     * AnimatedVisibility, the cap's text measurer, the bottom row and send), the text field's own composition from the
     * top (cursor and selection handles, its decorator), and four effects restarted — the draft String was a parameter,
     * so every key changed it. And it came a frame late: the field's text reached the draft through a snapshotFlow, so
     * each key was a second frame of composition after the field's own (Pixel 10 Pro 2026-11-29: ~31-36% of 120 Hz
     * frames still late, p50 14-15 ms). Now the draft goes in as a read, not a value: a key that leaves send as it was
     * composes nothing of the panel.
     */
    @Test fun aKeystrokeReRunsNothingOfTheComposerPanel() {
        val vm = vm()
        val trust = TrustUi112Fixtures.snapshot()
        var edges = 0
        rule.setContent { TeemoonTheme {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "is it private?", trust = trust, hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = "glm-5.3-flash", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() }, onEdges = { _, _ -> edges++ })
        } }
        rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
        val field = rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0]
        field.performTextInput("a"); rule.mainClock.advanceTimeBy(500); rule.waitForIdle()   // the first key flips send on: not counted
        val keys = "is it sealed"
        val counts = Counts().also { Composer.setTracer(it) }
        edges = 0
        counts.on = true
        for (c in keys) { field.performTextInput(c.toString()); rule.mainClock.advanceTimeBy(16); rule.waitForIdle() }
        rule.mainClock.advanceTimeBy(500); rule.waitForIdle()
        counts.on = false
        val panel = counts.runs.filterKeys { it.startsWith("ai.teemoon.app.Composer") }.values.sum()
        val report = "over ${keys.length} keystrokes: ${counts.runs.values.sum()} composable starts; the panel's own $panel, " +
            "BasicTextField ${counts.of("androidx.compose.foundation.text.BasicTextField")}, LaunchedEffect ${counts.of("androidx.compose.runtime.LaunchedEffect")}, " +
            "AnimatedVisibility ${counts.of("androidx.compose.animation.AnimatedVisibility")}, the panel re-placed $edges\nmost run:\n${counts.top(40)}"
        println(report)
        // the keys reached the field and the draft: what a send would take
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].assertTextEquals("a$keys")
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].assertIsEnabled()
        assertEquals("the composer panel re-ran on a keystroke\n$report", 0, panel)
        assertEquals("the text field recomposed on a keystroke (its own text is not a recomposition)\n$report", 0, counts.of("androidx.compose.foundation.text.BasicTextField"))
        assertEquals("an effect restarted on a keystroke\n$report", 0, counts.of("androidx.compose.runtime.LaunchedEffect"))
        assertEquals("the photo strip re-ran on a keystroke\n$report", 0, counts.of("androidx.compose.animation.AnimatedVisibility"))
        assertEquals("a keystroke re-placed the panel (a layout write-back)\n$report", 0, edges)
    }

    /** An outside change still reaches the field: a send clears it, and the draft still follows the keys after. */
    @Test fun aSendStillClearsTheField() {
        val vm = vm()
        rule.setContent { TeemoonTheme {
            ChatScreen(focusOnEmpty = false, vm = vm, title = "is it private?", trust = TrustUi112Fixtures.snapshot(), hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = "glm-5.3-flash", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        } }
        rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
        val field = rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0]
        field.performTextInput("is it sealed"); rule.mainClock.advanceTimeBy(500); rule.waitForIdle()
        field.assertTextEquals("is it sealed")
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].performClick(); rule.mainClock.advanceTimeBy(500); rule.waitForIdle()
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].assertTextEquals("")
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].assertIsNotEnabled()
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].performTextInput("and"); rule.mainClock.advanceTimeBy(500); rule.waitForIdle()
        rule.onAllNodesWithTag("chat.composer", useUnmergedTree = true)[0].assertTextEquals("and")
        rule.onAllNodesWithTag("chat.send", useUnmergedTree = true)[0].assertIsEnabled()
    }
}
