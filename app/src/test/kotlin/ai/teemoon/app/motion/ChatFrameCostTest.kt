// android-only. protects: "the chat screen's typing, scrolling and streaming cost must not rise" through DuoChatFrame, which since
// 1.2.2 hosts the chat on EVERY phone: laid under the split, measured while placing, inside a subcomposition (the 1.2.2 review,
// 2026-12-22). Counted on the JVM per typed character, per scroll step and per streamed partial: composable bodies started (Compose's
// tracer), layout nodes measured (every node whose measure result is a new object after the step; LayoutNode is internal, so by
// reflection, and -1 where a Compose upgrade hides it), and the chat root's own measures and placements. The same counts on the
// frame before that change and after it: 0 / 12 nodes over 12 keys, 1443 / 2 over 12 scroll steps, 3920 / 71 over 12 partials, and
// the chat root never measured or placed again. What the frame itself can add is asserted: nothing of the chat is measured, placed
// or composed from the frame's side on a key, a scroll step or a partial. Robolectric (the motion package).
@file:OptIn(androidx.compose.runtime.InternalComposeTracingApi::class)

package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.DuoChatFrame
import ai.teemoon.app.DuoLayout
import ai.teemoon.app.SidebarFold
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import kotlinx.coroutines.channels.Channel
import org.junit.After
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
@Config(qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
class ChatFrameCostTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class Counts : CompositionTracer {
        @Volatile var on = false
        @Volatile var total = 0
        val runs = java.util.concurrent.ConcurrentHashMap<String, Int>()
        override fun isTraceInProgress() = on
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) { if (on) { total++; runs.merge(info, 1, Int::plus) } }
        override fun traceEventEnd() {}
        fun top(n: Int) = runs.entries.sortedByDescending { it.value }.take(n).joinToString("\n") { "  ${it.value}  ${it.key}" }
    }
    private object Off : CompositionTracer {
        override fun isTraceInProgress() = false
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {}
        override fun traceEventEnd() {}
    }
    @After fun tearDown() { Composer.setTracer(Off) }

    private class Handed(val partials: Channel<String>) : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            var last = ""
            for (p in partials) { last = p; onPartial(p) }
            return TurnResult(content = last)
        }
    }

    private fun oneFrame() {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }
    private fun step(ms: Long) { var t = 0L; while (t < ms) { oneFrame(); t += 16 } }

    // every layout node under the root, by reflection (LayoutNode is internal): its measure result is a new object after each measure
    private fun children(node: Any): List<Any> {
        val m = node.javaClass.methods.firstOrNull { it.name.startsWith("getChildren\$") && it.parameterCount == 0 } ?: run { blind = true; return emptyList() }
        @Suppress("UNCHECKED_CAST") return m.invoke(node) as List<Any>
    }
    private fun result(node: Any): Any? {
        val inner = node.javaClass.methods.firstOrNull { it.name.startsWith("getInnerCoordinator\$") && it.parameterCount == 0 }?.invoke(node) ?: run { blind = true; return null }
        var c: Class<*>? = inner.javaClass
        while (c != null) { c.declaredMethods.firstOrNull { it.name.startsWith("getMeasureResult\$") && it.parameterCount == 0 }?.let { it.isAccessible = true; return runCatching { it.invoke(inner) }.getOrNull() }; c = c.superclass }
        blind = true; return null
    }
    /** The tree could not be read: the node count is not a number then. */
    private var blind = false
    private fun root(): Any { var n: androidx.compose.ui.layout.LayoutInfo = rule.onRoot().fetchSemanticsNode().layoutInfo; while (true) n = n.parentInfo ?: return n }
    private fun snapshot(): java.util.IdentityHashMap<Any, Any?> {
        val out = java.util.IdentityHashMap<Any, Any?>(); val stack = ArrayDeque<Any>(); stack += root()
        while (stack.isNotEmpty()) { val n = stack.removeLast(); out[n] = result(n); stack.addAll(children(n)) }
        return out
    }
    private var before = java.util.IdentityHashMap<Any, Any?>()
    private var nodesMeasured = 0
    private fun mark() { before = snapshot() }
    private fun tally() { val now = snapshot(); nodesMeasured += now.count { (n, r) -> !before.containsKey(n) || before[n] !== r }; before = now }

    private var rootMeasures = 0; private var rootPlaces = 0; private var chatBodies = 0
    private var hostTick by mutableIntStateOf(0)

    private class Cost(val composables: Int, val nodes: Int, val rootMeasures: Int, val rootPlaces: Int, val chatBodies: Int)
    private fun run(label: String, steps: Int, counts: Counts, each: (Int) -> Unit): Cost {
        rootMeasures = 0; rootPlaces = 0; chatBodies = 0; nodesMeasured = 0; counts.runs.clear(); counts.total = 0
        mark(); counts.on = true
        repeat(steps) { each(it); tally() }
        counts.on = false
        val cost = Cost(counts.total, if (blind) -1 else nodesMeasured, rootMeasures, rootPlaces, chatBodies)
        println("[chatcost] $label x$steps: composables ${cost.composables}, nodes measured ${cost.nodes}, chat root measures $rootMeasures, places $rootPlaces, chat lambda runs $chatBodies")
        println(counts.top(8))
        return cost
    }
    private fun assertTheFrameAddsNothing(label: String, cost: Cost) {
        assertEquals("$label: the frame measured the chat again", 0, cost.rootMeasures)
        assertEquals("$label: the frame placed the chat again", 0, cost.rootPlaces)
        assertEquals("$label: the frame composed the chat again", 0, cost.chatBodies)
    }

    @Test fun costPerKeyPartialAndScrollStep() {
        val partials = Channel<String>(Channel.UNLIMITED)
        val vm = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }, makeTransport = { _, _, _, _, _, _, _ -> Handed(partials) })
        val base = 1_770_000_000_000L
        val reply = "## reply\n\nWhat to check, in order:\n\n1. **The quote** — fetch it with `attest --raw`.\n2. **The measurement** — compare `mrtd`.\n\n" + "Then the prose goes on. ".repeat(6)
        vm.restore((0 until 24).map { i -> MessageEntity("m$i", "t1", if (i % 2 == 0) "user" else "assistant", if (i % 2 == 0) "question $i?" else reply, base + i * 30_000L) })
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(theme = ai.teemoon.app.Themes.TEEMOON.copy(character = null)) {
            val tick = hostTick   // the host recomposing hands a new chat lambda, as Root does
            DuoChatFrame(DuoLayout.expanded(412f, 915f), remember { SidebarFold() }, DuoLayout.split(412f, null), forceFold = false, inspector = null, list = { Box(Modifier.fillMaxSize()) }, chat = {
                chatBodies += 1 + 0 * tick
                Box(Modifier.layout { m, c -> rootMeasures++; val p = m.measure(c); layout(p.width, p.height) { rootPlaces++; p.place(0, 0) } }) {
                    ChatScreen(focusOnEmpty = false, vm = vm, title = "thread", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                        whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                }
            })
        } }
        step(3_300)
        val counts = Counts().also { Composer.setTracer(it) }

        // typing
        val field = rule.onNodeWithTag("chat.composer")
        field.performClick(); step(300); field.performTextInput("a"); step(500)
        val typed = run("typed character", 12, counts) { field.performTextInput("x"); oneFrame(); oneFrame() }
        step(500)

        // scrolling, a reader's small steps up
        val list = rule.onNodeWithTag("chat.transcript", useUnmergedTree = true)
        val scrolled = run("scroll step", 12, counts) { list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -48f) }; oneFrame(); oneFrame() }
        val scrolledBack = run("scroll step back", 12, counts) { list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 48f) }; oneFrame(); oneFrame() }
        step(500)

        // the host recomposing with nothing changed in the chat
        val host = run("host recomposition", 10, counts) { rule.runOnUiThread { hostTick++ }; oneFrame(); oneFrame() }

        // streaming
        rule.runOnUiThread { vm.send("one more?") }
        val text = StringBuilder("The answer starts")
        partials.trySend(text.toString()); step(1_500)
        val streamed = run("streamed partial", 12, counts) { text.append(" and goes on"); partials.trySend(text.toString()); repeat(4) { oneFrame() } }
        partials.close(); step(500)
        assertTheFrameAddsNothing("a typed character", typed); assertTheFrameAddsNothing("a scroll step", scrolled)
        assertTheFrameAddsNothing("a scroll step back", scrolledBack); assertTheFrameAddsNothing("a streamed partial", streamed)
        assertEquals("a key composed something: the composer's rule (ChatTypingRecomposeTest) no longer holds inside the frame", 0, typed.composables)
        assertTrue("the scroll never ran: ${scrolled.composables}", scrolled.composables > 0)
        assertTrue("the stream never ran: ${streamed.composables}", streamed.composables > 0)
        // the host handing a new chat lambda runs it, as before; it must not measure or place the chat again
        assertEquals(10, host.chatBodies); assertEquals(0, host.rootMeasures); assertEquals(0, host.rootPlaces)
    }
}
