// protects: : the reader doesn't move while a reply streams or finishes
//
// The maintainer 2026-12-16 (the ): "fix for the screen jumping around a few lines when generation is happening
// especially at end of generation. This has been happening on deepseek abliterated on near but may happen elsewhere."
//
// An offline replay: a reply stream, shaped like near.ai's DeepSeek output, handed to the REAL chat screen chunk by chunk
// (ChatViewModel → ChatScreen's transcript, no host anywhere), both clocks stepped a frame at a time, and the reader's anchor
// read on every frame by identifier:
//  - FOLLOWING: the transcript's end (the reply's bottom, or the developer card's under it) against the composer's top. Once
//    the follow has reached the end, the content may only move UP (the follow), and the end may not lift off the composer.
//  - SCROLLED UP (a real swipe, past the follow's 50 dp band): the answer's top — the text the reader is looking at — may not
//    move at all.
// A jump is a move of more than 1 dp between consecutive frames that is not the follow. Robolectric with native graphics: in
// the motion package, so it runs in testDebugMotionCheck's JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnReport
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class StreamJumpReplayTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    /** Partials as the test hands them over; the turn ends when the channel closes, with a near.ai-shaped sealed report. */
    private class Handed(val partials: Channel<String>) : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            var last = ""
            for (p in partials) { last = p; onPartial(p) }
            return TurnResult(content = last, finishReason = "stop", report = TurnReport(url = "https://cloud-api.near.ai/v1/chat/completions",
                requestHeaders = mapOf("Authorization" to "Bearer fake-key"), requestBodyJson = "{\"model\":\"fake\",\"stream\":true}", isE2eeActive = true))
        }
    }

    /** The chat's title request as near.ai answers it: its own sealed round trip, landing a while after the reply ended. */
    private object SlowTitle : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            kotlinx.coroutines.delay(1_500)
            return TurnResult(content = "Title: \"How The Enclave Seals Each Reply Before It Leaves\"", finishReason = "stop",
                report = TurnReport(url = "https://cloud-api.near.ai/v1/chat/completions", requestBodyJson = "{\"model\":\"fake\"}", isE2eeActive = true))
        }
    }

    // MARK: - the streams (synthetic, shaped like near.ai DeepSeek output: ~4-character tokens, a few per SSE batch)

    private val prose = "The attestation report is signed by the processor itself, and the phone checks that signature before it sends a single byte of your question. "

    private fun para(n: Int) = prose.repeat(n).trim()

    /** (a) a reasoning section, then the answer; at the end the think block folds. */
    private val thinkThenAnswer = "<think>\n" + List(4) { "Let me reason about what the user asked. " + para(2) }.joinToString("\n\n") + "\n</think>\n\n" +
        List(6) { para(3) }.joinToString("\n\n")

    /** (b) prose, then a code fence opened mid-stream and closed with the stream's last chunk. */
    private val codeFence = List(3) { para(2) }.joinToString("\n\n") + "\n\nHere is the check:\n\n```kotlin\n" +
        (1..28).joinToString("\n") { "val step$it = verify(quote, collateral, nonce = \"n$it\")  // leg $it" } + "\n```"

    /** (c) a markdown table and a list arriving piecewise, prose around them. */
    private val tableAndList = para(2) + "\n\n| leg | checked by | result |\n|---|---|---|\n" +
        (1..9).joinToString("\n") { "| gpu $it | nvidia nras | passed with a long note $it |" } + "\n\nWhat that means:\n\n" +
        (1..9).joinToString("\n") { "- **point $it** — the measurement matches the published build, so the image is the one reviewed." } + "\n\n" + para(3)

    /** (d) one long plain paragraph. */
    private val longParagraph = para(16)

    /** (e) a plain reply, then what lands at the finish: the developer card, the title row in it, the generated title. */
    private val finishExtras = List(6) { para(3) }.joinToString("\n\n")

    private fun chunks(text: String): List<String> {
        val out = ArrayList<String>(); var i = 0; var n = 0
        while (i < text.length) { val len = 8 + (n++ * 7) % 9; i = minOf(text.length, i + len); out += text.substring(0, i) }
        return out
    }

    // MARK: - the replay

    private fun oneFrame() {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }
    private fun step(ms: Long) { var t = 0L; while (t < ms) { oneFrame(); t += 16 } }

    /** One frame's reading, in dp from the root's top: unclipped (a row half above the viewport keeps its real top). */
    private data class Reading(val frame: Int, val phase: String, val replyTop: Float?, val answerTop: Float?, val end: Float?, val panelTop: Float, val replies: Int)

    private fun nodes(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().map { n ->
        val c = n.layoutInfo.coordinates; val b = c.findRootCoordinates().localBoundingBoxOf(c, clipBounds = false); val d = rule.density.density
        b.top / d to b.bottom / d
    }

    private fun read(frame: Int, phase: String): Reading {
        val replies = nodes("chat.turn.reply")
        val reply = replies.maxByOrNull { it.first }
        // the newest reply's answer only (an earlier reply's is not the text being streamed)
        val answer = nodes("chat.turn.answer").filter { reply != null && it.first >= reply.first - 1f && it.second <= reply.second + 1f }.maxByOrNull { it.first }
        val card = nodes("chat.debugCard").maxOfOrNull { it.second }
        val end = listOfNotNull(reply?.second, card).maxOrNull()
        return Reading(frame, phase, reply?.first, answer?.first, end, nodes("chat.panel").first().first, replies.size)
    }

    private class Replay(val readings: List<Reading>, val judgedFrom: Int)

    /**
     * Streams [text] into the chat and reads every frame from the send to [afterMs] past the turn's end. [scrollUpAt] (a
     * fraction of the chunks): the reader swipes up then, and is judged from a second after the swipe.
     */
    private fun replay(text: String, scrollUpAt: Double? = null, developerMode: Boolean = false, afterMs: Long = 3_500): Replay {
        ai.teemoon.app.ChatTitlesThisLaunch.reset()
        val partials = Channel<String>(Channel.UNLIMITED)
        val dao = ai.teemoon.app.FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t1", title = null, timestamp = 0)
        val clock = java.util.concurrent.atomic.AtomicLong(1_770_000_000_000L)
        val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t1", provider = { Provider.fireworks }, credential = { "fake-key" },
            systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }, now = { clock.addAndGet(1_000) }, makeTransport = { _, _, _, _, _, _, _ -> Handed(partials) },
            generatedTitlesEnabled = { developerMode }, makeTitleTransport = { _, _ -> SlowTitle })
        val base = 1_769_000_000_000L
        vm.restore((0 until 4).map { i -> MessageEntity("m$i", "t1", if (i % 2 == 0) "user" else "assistant", if (i % 2 == 0) "earlier question $i?" else para(4), base + i * 30_000L) })
        var title by mutableStateOf("new chat")
        rule.mainClock.autoAdvance = false
        rule.setContent { TeemoonTheme(theme = ai.teemoon.app.Themes.TEEMOON.copy(character = null)) {
            ChatScreen(focusOnEmpty = false, vm = vm, title = title, hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = "deepseek-r1-abliterated", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() },
                developerMode = developerMode)
        } }
        step(1_500)
        val readings = ArrayList<Reading>()
        var frame = 0
        fun record(phase: String) { oneFrame(); readings += read(frame++, phase) }
        rule.runOnIdle { vm.send("how is the reply sealed?") }
        val parts = chunks(text)
        val swipeAt = scrollUpAt?.let { (parts.size * it).toInt() }
        var judgedFrom = -1
        for ((i, p) in parts.withIndex()) {
            partials.trySend(p)
            if (i == swipeAt) {
                // a slow drag a quarter of the screen up that stops before it lifts: no fling, so the reader lands in the reply
                // being written, reading its earlier lines (past the follow's 50 dp band, so the follow lets them go)
                rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).performTouchInput {
                    down(center); repeat(20) { moveBy(androidx.compose.ui.geometry.Offset(0f, height / 80f), delayMillis = 16) }
                    advanceEventTime(200); up()
                }
                judgedFrom = frame + 30
            }
            record("stream"); record("stream")
        }
        partials.close()
        var t = 0L
        while (t < afterMs) {
            // the generated title lands in the chat's title as the app shows it (MainActivity reads the thread's stored title)
            if (developerMode && title == "new chat") dao.threads.firstOrNull()?.title?.let { title = it }
            record("finish"); t += 16
        }
        // following: judged once the reply has outgrown the screen and its end first sits on the follow's rest
        val rest = readings.last().let { r -> r.end?.let { r.panelTop - it } } ?: 0f
        if (scrollUpAt == null) judgedFrom = readings.indexOfFirst { r -> r.phase == "stream" && r.frame >= 40 && r.end != null && r.panelTop - r.end <= rest + 1f }
        return Replay(readings, judgedFrom)
    }

    private data class Jump(val frame: Int, val phase: String, val what: String, val dp: Float)

    /**
     * The follow, from the first frame the reply's end reached its rest above the composer: the text only moves UP, and only as
     * the follow moves it — a glide, never a SNAP: a step over [ai.teemoon.app.FollowGlide.START_THRESHOLD] (8 dp, the most the
     * follow may snap) that stands alone, more than twice the step on either side of it (a glide ramps; a cut-short glide's
     * last step and a snapped settle do not). And the end never lifts above its rest (the gap the follow leaves under the
     * last line, read at the end of the run).
     */
    private fun followJumps(r: Replay): List<Jump> {
        val rest = r.readings.last().let { it.end?.let { e -> it.panelTop - e } } ?: 0f
        // the upward step of the text into each frame (0 when the frame cannot say), on the same point on both frames
        val up = r.readings.zipWithNext().map { (a, b) ->
            val (ya, yb) = if (a.answerTop != null && b.answerTop != null) a.answerTop to b.answerTop else a.replyTop to b.replyTop
            if (ya != null && yb != null) ya - yb else 0f
        }
        val out = ArrayList<Jump>()
        for ((i, pair) in r.readings.zipWithNext().withIndex()) {
            val (a, b) = pair
            if (a.frame < r.judgedFrom) continue
            if (up[i] < -1f) out += Jump(b.frame, b.phase, "the text moved down", -up[i])
            val around = maxOf(up.getOrElse(i - 1) { 0f }, up.getOrElse(i + 1) { 0f })
            if (up[i] > ai.teemoon.app.FollowGlide.START_THRESHOLD.toFloat() && up[i] > 2 * around) out += Jump(b.frame, b.phase, "the text snapped up", -up[i])
            val gapA = a.end?.let { a.panelTop - it }; val gapB = b.end?.let { b.panelTop - it }
            if (gapA != null && gapB != null && gapB > rest + 1f && gapB - gapA > 1f) out += Jump(b.frame, b.phase, "the end lifted off its rest", gapB - gapA)
        }
        return out
    }

    /** The reader who scrolled up: the text they look at does not move. */
    private fun readerJumps(r: Replay): List<Jump> = r.readings.zipWithNext().filter { (a, _) -> a.frame >= r.judgedFrom }.mapNotNull { (a, b) ->
        val (ya, yb) = if (a.answerTop != null && b.answerTop != null) a.answerTop to b.answerTop else a.replyTop to b.replyTop
        if (ya != null && yb != null && kotlin.math.abs(yb - ya) > 1f) Jump(b.frame, b.phase, "the text under the reader moved", yb - ya) else null
    }

    private fun report(name: String, r: Replay, jumps: List<Jump>): String {
        val last = r.readings.last()
        val line = "[streamjump] $name: ${jumps.size} jump frame(s) over ${r.readings.size - r.judgedFrom} judged frames (stream ${r.readings.count { it.phase == "stream" }}, " +
            "finish ${r.readings.count { it.phase == "finish" }}); rest: end ${last.end?.let { last.panelTop - it }} dp above the composer" +
            (jumps.filter { it.phase == "stream" }.take(4) + jumps.filter { it.phase == "finish" }.take(6)).joinToString("") { "\n    frame ${it.frame} (${it.phase}): ${it.what} ${"%.1f".format(it.dp)} dp" }
        println(line)
        // every frame's numbers, for review only (never compared, never committed)
        java.io.File("build/streamjump").apply { mkdirs() }.resolve("${name.replace(Regex("[^a-z0-9]+"), "_")}.tsv").writeText(
            "frame\tphase\treplyTop\tanswerTop\tend\tpanelTop\tgap\n" + r.readings.joinToString("") { "${it.frame}\t${it.phase}\t${it.replyTop}\t${it.answerTop}\t${it.end}\t${it.panelTop}\t${it.end?.let { e -> it.panelTop - e }}\n" })
        return line
    }

    private fun assertFollow(name: String, text: String, developerMode: Boolean = false) {
        val r = replay(text, developerMode = developerMode)
        val jumps = followJumps(r)
        val line = report("$name, following", r, jumps)
        assertTrue("the follow never reached the end", r.judgedFrom > 0)
        assertTrue(line, jumps.isEmpty())
    }

    private fun assertReader(name: String, text: String, developerMode: Boolean = false) {
        val r = replay(text, scrollUpAt = 0.9, developerMode = developerMode)
        // the case is a reader in the reply being written: its answer runs across the top of the room when judging starts
        val at = r.readings[r.judgedFrom]
        assertTrue("$name: the reader is not inside the streaming answer (answer top ${at.answerTop}, reply bottom ${at.end})",
            at.answerTop != null && at.answerTop < 120f && (at.end ?: 0f) > 120f)
        val jumps = readerJumps(r)
        val line = report("$name, scrolled up", r, jumps)
        assertTrue(line, jumps.isEmpty())
    }

    @Test fun thinkThenAnswerFollowing() = assertFollow("(a) think then answer", thinkThenAnswer)
    @Test fun thinkThenAnswerScrolledUp() = assertReader("(a) think then answer", thinkThenAnswer)
    @Test fun codeFenceFollowing() = assertFollow("(b) code fence", codeFence)
    @Test fun codeFenceScrolledUp() = assertReader("(b) code fence", codeFence)
    @Test fun tableAndListFollowing() = assertFollow("(c) table and list", tableAndList)
    @Test fun tableAndListScrolledUp() = assertReader("(c) table and list", tableAndList)
    @Test fun longParagraphFollowing() = assertFollow("(d) long paragraph", longParagraph)
    @Test fun longParagraphScrolledUp() = assertReader("(d) long paragraph", longParagraph)
    @Test fun finishExtrasFollowing() = assertFollow("(e) finish extras", finishExtras, developerMode = true)
    @Test fun finishExtrasScrolledUp() = assertReader("(e) finish extras", finishExtras, developerMode = true)
}
