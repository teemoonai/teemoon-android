// android-first: iOS port pending (1.2.2)
//
// The first-run screens' motion, frame by frame (the maintainer's list, 2026-12-22): autodetect's sweep and rows with no two texts
// over each other, checks and the save count; one key's spinner to checkmark, one shake on a refused key; a computer's port, tips
// and check; the chip's ring to a checkmark. The values are OnboardingMotion's. Strips go to build/motion for review. With
// TEEMOON_PROOF=1 the last two tests also write the frames of the proof GIFs (fake keys, taps recorded beside them).
package ai.teemoon.app.motion

import ai.teemoon.app.AddEditProviderScreen
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.CloudKeyProviderPickerScreen
import ai.teemoon.app.LocalReduceMotion
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.app.WhereChip
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddEditProviderModel.CustomStart
import ai.teemoon.providers.AddEditProviderModel.Mode
import ai.teemoon.providers.AddKeysModel
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import ai.teemoon.providers.WhereLocality
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp-xhdpi", application = android.app.Application::class)
class FirstRunMotionScreensTest {
    @get:Rule val rule = createComposeRule()

    private val near = "sk-9f2TESTtestTESTtestTESTc81a"
    private val four = "HOME=/Users/someone\nOPENROUTER_API_KEY=sk-or-v1-0a1b2c3d4e5f60718293a4b5c6d7e8f9\nXAI_API_KEY=xai-TESTxTESTxTESTxTEST0123456789\n" +
        "FIREWORKS_API_KEY=fw_TESTtestTESTtest0123456789ab\nNEAR_AI_API_KEY=$near\n"

    /** Answers after [ms] for the first provider asked and a little more for each next one, so checks land one by one. */
    private fun wire(ms: Long = 400, report: Int = 200, models: EndpointModelCatalog.ProbeResult = EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("gemma4:e4b", "gemma4:e4b", "", ""), KnownModel("qwen3:14b", "qwen3:14b", "", "")))): EndpointProbe.Catalog {
        var asked = 0
        suspend fun wait() { delay(ms + 220L * asked++) }
        return EndpointProbe.Catalog(checkWireKey = { _, _ -> 400 to ByteArray(0) }, detectKind = { LocalServerKind.OLLAMA }, listOllama = { wait(); models }, listLMStudio = { models }, liveCatalog = { _, _, _, _ -> wait(); models },
            loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() }, validateKey = { _, _ -> wait(); ProviderKeyValidator.ValidationResult.SUCCESS },
            checkModels = { _, _, _ -> wait(); models }, checkAttestation = { _, _ -> wait(); report })
    }
    private val store = object : AddEditProviderModel.Store {
        override var providers: List<Provider> = emptyList()
        override var currentProviderID: String? = null
        override fun credential(provider: Provider) = ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) {}
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) {}
    }
    private fun keys(ms: Long = 400) = AddKeysModel(wire(ms)).also { it.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) {} } }
    private fun copy(text: String) = (RuntimeEnvironment.getApplication().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("k", text))
    private fun show(reduce: Boolean = false, content: @Composable () -> Unit) {
        rule.setContent { TeemoonTheme(dark = false) { CompositionLocalProvider(LocalReduceMotion provides reduce) { content() } } }
        rule.mainClock.advanceTimeBy(600)
    }
    private fun keyForm(report: Int) = AddEditProviderModel(Mode.Add, initialKey = near, initialPreset = Provider.nearAI).also { it.probeCatalog = wire(report = report); it.store = store }
    private fun computer(models: EndpointModelCatalog.ProbeResult) = AddEditProviderModel(Mode.Add, startsCustom = true, customStart = CustomStart.COMPUTER).also { it.probeCatalog = wire(models = models); it.store = store }
    private fun shown(f: List<Frame>, tag: String) = f.map { it.shots[tag].orEmpty().size }

    // autodetect

    @Test fun theSweepLeavesBeforeTheRowsArriveSoNoTwoTextsOverlap() {
        copy(four); val model = keys()
        show { PastePages(model) }
        val rec = MotionRecorder(rule, listOf("addKeys.paste", "addKeys.redacted", "addKeys.row.0", "addKeys.row.3", "addKeys.save"))
        val f = rec.record(2_400) { rule.onNodeWithTag("key.paste").performClick() }
        rec.writeStrip("autodetect", count = 150)
        assertTrue("the paste is drawn, keys as text", shown(f, "addKeys.redacted").any { it == 1 })
        assertTrue("never the paste and the rows in one frame", f.none { it.shots.containsKey("addKeys.redacted") && it.shots.containsKey("addKeys.row.0") })
        val fade = f.filter { it.shots.containsKey("addKeys.redacted") }.map { it.shots.getValue("addKeys.paste").single().alpha }
        assertTrue("it only fades, never back for a frame: ${fade.takeLast(6)}", fade.zipWithNext().all { (a, b) -> b <= a + 0.001f } && fade.last() < 0.3f)
        val gone = f.last { it.shots.containsKey("addKeys.redacted") }.ms
        assertTrue("the sweep runs, and nothing waits after it: $gone ms", gone in 450..750)
        val settled = f.last { it.ms < 1_300 }.shots["addKeys.row.3"]?.singleOrNull()
        assertEquals("the fourth row is where it stays by 1.2 s and a frame", f.last().shots.getValue("addKeys.row.3").single().left, settled!!.left, 0.5f)
        assertEquals(4, model.saveCount)
    }

    /** protects: "parsing runs off the main thread" for a long paste (the maintainer's call, 2026-12-22): the card is there until it is read and the rows follow. */
    @Test fun aLongPasteIsReadOffTheMainThreadAndItsKeysStillArrive() {
        copy((1..4_000).joinToString("\n") { "SOME_VAR_$it=/usr/local/share/$it" } + "\n" + four); val model = keys()
        show(reduce = true) { PastePages(model) }
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("key.paste").performClick()
        val until = System.nanoTime() + 20_000_000_000L
        while (model.rows.isEmpty() && System.nanoTime() < until) { Thread.sleep(5); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); rule.mainClock.advanceTimeByFrame() }
        assertEquals(4, model.rows.size); assertEquals(4_001, model.ignoredLines)
        val f = MotionRecorder(rule, listOf("addKeys.card", "addKeys.row.3"), pictures = false).record(900) {}
        assertTrue(f.last().shots.containsKey("addKeys.row.3") && !f.last().shots.containsKey("addKeys.card"))
    }

    @Test fun withReduceMotionThePasteIsSwappedForTheList() {
        copy(four)
        show(reduce = true) { PastePages(remember { keys() }) }
        val f = MotionRecorder(rule, listOf("addKeys.redacted", "addKeys.row.0"), pictures = false).record(900) { rule.onNodeWithTag("key.paste").performClick() }
        val tops = f.mapNotNull { it.shots["addKeys.row.0"]?.singleOrNull()?.top }.distinct()
        assertEquals("a row never moves: $tops", 1, tops.size)
    }

    // one key

    @Test fun saveIsASpinnerThenACheckmarkInPlaceThenTheChat() {
        var done = -1L; var now = 0L; val model = keyForm(200)
        show { AddEditProviderScreen(model, onDone = { done = now }, focusOnOpen = false) }
        val rec = MotionRecorder(rule, listOf("provider.save", "provider.save.checking", "provider.save.saved"))
        val f = rec.record(1_600, onFrame = { now = it }) { rule.onNodeWithTag("provider.save").performClick() }
        rec.writeStrip("save-one-key", count = 100)
        val order = f.mapNotNull { fr -> listOf("provider.save", "provider.save.checking", "provider.save.saved").firstOrNull { fr.shots.containsKey(it) } }.fold(emptyList<String>()) { a, s -> if (a.lastOrNull() == s) a else a + s }
        assertEquals(listOf("provider.save", "provider.save.checking", "provider.save.saved"), order.take(3))
        val spin = f.first { it.shots.containsKey("provider.save.checking") }.shots.getValue("provider.save.checking").single(); val check = f.first { it.shots.containsKey("provider.save.saved") }
        assertEquals("the same place", spin.right, check.shots.getValue("provider.save.saved").single().right, 0.5f)
        assertTrue("then the chat, after the check was seen: ${done - check.ms} ms", done - check.ms in 550..700)
    }

    @Test fun aRefusedKeyShakesOnceAndItsTipExpandsUnderIt() {
        show { AddEditProviderScreen(keyForm(401), onDone = {}, focusOnOpen = false) }
        val rec = MotionRecorder(rule, listOf("key.row", "key.rejected", "key.get"))
        val f = rec.record(1_600) { rule.onNodeWithTag("provider.save").performClick() }
        rec.writeStrip("refused-key", count = 100)
        val lefts = f.mapNotNull { it.shots["key.row"]?.singleOrNull()?.left }
        val rest = lefts.first(); val away = lefts.map { kotlin.math.abs(it - rest) > 0.5f }
        assertTrue("it shakes", away.any { it }); assertEquals("and rests where it was", rest, lefts.last(), 0.1f)
        assertTrue("one shake, over in 0.4 s: ${away.count { it }} frames", away.count { it } in 8..27)
        val get = f.mapNotNull { it.shots["key.get"]?.singleOrNull()?.top }
        assertTrue("the row under it moves down, not in one frame", get.zipWithNext { a, b -> b - a }.max() < (get.last() - get.first()) * 0.7f && get.last() > get.first())
    }

    @Test fun withReduceMotionNothingShakes() {
        show(reduce = true) { AddEditProviderScreen(keyForm(401), onDone = {}, focusOnOpen = false) }
        val f = MotionRecorder(rule, listOf("key.row", "key.rejected"), pictures = false).record(1_000) { rule.onNodeWithTag("provider.save").performClick() }
        assertEquals(1, f.mapNotNull { it.shots["key.row"]?.singleOrNull()?.left }.distinct().size)
        assertEquals("the message is there all the same", 1, shown(f, "key.rejected").last())
    }

    // a computer

    @Test fun thePortRollsAndTheTipsRiseOneByOne() {
        val m = computer(EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING))
        show { AddEditProviderScreen(m, onDone = {}, focusOnOpen = false) }
        rule.runOnIdle { m.endpointEdited("192.168.1.20"); m.onAnimatedChange {} }; rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithTag("computer.engine").performClick(); rule.mainClock.advanceTimeBy(500)
        val rec = MotionRecorder(rule, listOf("computer.port", "computer.nothingAnswered"))
        rec.record(600) { rule.onNodeWithTag("computer.engine.lm studio", useUnmergedTree = true).performClick() }
        assertEquals(1234, m.filledPort)
        val f = rec.record(1_500) { rule.onNodeWithTag("form.connect").performClick() }
        rec.writeStrip("computer-nothing-answered", count = 140)
        val heights = f.mapNotNull { it.shots["computer.nothingAnswered"]?.singleOrNull()?.let { s -> s.bottom - s.top } }
        assertTrue("it grows as its tips arrive: ${heights.distinct().size} heights", heights.distinct().size > 4)
        assertEquals("no reply from 192.168.1.20:1234", m.nothingAnswered!!.title)
    }

    @Test fun connectBecomesAGreenCheck() {
        val m = computer(EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("gemma4:e4b", "gemma4:e4b", "", ""))))
        show { AddEditProviderScreen(m, onDone = {}, focusOnOpen = false) }
        rule.runOnIdle { m.endpointEdited("192.168.1.20"); m.onAnimatedChange {} }; rule.mainClock.advanceTimeBy(500)
        val rec = MotionRecorder(rule, listOf("form.connect"))
        val f = rec.record(1_200) { rule.onNodeWithTag("form.connect").performClick() }
        rec.writeStrip("computer-connected", count = 75)
        assertEquals("the button is gone once it answered", 0, shown(f, "form.connect").last()); assertTrue(m.canTapSave)
    }

    /**
     * A computer's key that couldn't be checked (security review, 2026-12-22): the form's words offer "try again, or save it
     * unchecked", so both buttons are there, and the second saves. The computer form drew the words with no button.
     */
    @Test fun aComputersUncheckedKeyHasTheButtonsItsWordsOffer() {
        val listed = EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("gemma4:e4b", "gemma4:e4b", "", "")))
        val m = computer(listed).also { it.probeCatalog = wire(ms = 50, models = listed).copy(detectKind = { LocalServerKind.UNKNOWN },
            checkModels = { _, _, _ -> EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) }) }
        show { AddEditProviderScreen(m, onDone = {}, focusOnOpen = false) }
        rule.runOnIdle { m.endpointEdited("192.168.1.20"); m.apiKey = "token-0123456789"; m.onAnimatedChange {} }; rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithTag("form.connect").performClick(); rule.mainClock.advanceTimeBy(1_500)
        assertTrue(m.canTapSave)
        rule.onNodeWithTag("provider.save").performClick(); rule.mainClock.advanceTimeBy(1_500)
        assertTrue("nothing answered about the key", m.couldNotCheckKey); assertTrue(store.providers.isEmpty())
        assertEquals(1, rule.onAllNodesWithTag("key.tryAgain").fetchSemanticsNodes().size)
        rule.onNodeWithTag("key.saveUnchecked").performClick(); rule.mainClock.advanceTimeBy(300)
        assertEquals("192.168.1.20", store.providers.single().let { Provider.parsedHost(it.endpoint) })
    }

    // the download

    @Test fun theRingBecomesACheckmarkThenGoes() {
        var progress by mutableStateOf<Double?>(0.98); var needs by mutableStateOf(false)
        show { Box(Modifier.fillMaxSize().padding(40.dp), contentAlignment = Alignment.Center) { WhereChip("gemma 4 e2b", "on this device", WhereLocality.PHONE, {}, progress = progress, needsDownload = needs) } }
        val rec = MotionRecorder(rule, listOf("chip.ring", "chip.percent", "chip.landed"))
        val a = rec.record(400) { progress = 0.99 }.size
        rec.record(64) { progress = null; needs = true }   // the job ended; the file is not seen yet
        val f = rec.record(2_400) { needs = false }.drop(a)
        rec.writeStrip("chip-download", count = 160)
        assertEquals("the ring goes with the download", 0, shown(f, "chip.ring").last())
        val checked = shown(f, "chip.landed"); val ms = checked.count { it == 1 } * 16
        assertTrue("a check for about 1.6 s: $ms", ms in 1_450..1_800); assertEquals("then the chip is itself", 0, checked.last())
    }

    @Test fun aStoppedDownloadLeavesNoCheckmark() {
        var progress by mutableStateOf<Double?>(0.4); var needs by mutableStateOf(false)
        show { WhereChip("gemma 4 e2b", "on this device", WhereLocality.PHONE, {}, progress = progress, needsDownload = needs) }
        val f = MotionRecorder(rule, listOf("chip.landed"), pictures = false).record(800) { progress = null; needs = true }
        assertTrue(shown(f, "chip.landed").all { it == 0 })
    }

    // the proof GIFs' frames

    private inner class Film(name: String) {
        private val dir = File("build/motion/$name").apply { deleteRecursively(); mkdirs() }
        private var n = 0; private var at = 0L; private val taps = StringBuilder()
        private val clock = MotionRecorder(rule, emptyList(), pictures = false)
        fun run(ms: Long) { val until = at + ms; while (at < until) { repeat(4) { clock.frame() }; at += 64
            File(dir, "%04d.png".format(n++)).outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } } }
        fun tap(tag: String) {
            val b = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            taps.append("$n\t${b.center.x}\t${b.center.y}\n"); run(256); rule.onNodeWithTag(tag, useUnmergedTree = true).performClick()
        }
        fun end() = File(dir, "taps.tsv").writeText(taps.toString())
    }
    private fun proof() = assumeTrue("set TEEMOON_PROOF=1 to write the proof GIFs' frames", System.getenv("TEEMOON_PROOF") == "1")

    @Composable private fun Chat(model: String) = ChatScreen(focusOnEmpty = false, vm = remember { ChatViewModel(provider = { null }) }, title = "chat", trust = null, hasProvider = true, hasAnySetup = true, onOpenSettings = {},
        webSearchState = WebSearchChipState.OFF, whereModel = model, wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })

    @Test fun filmAutodetectWithFourKeys() {
        proof(); copy(four); var page by mutableStateOf("list"); val model = keys(500)
        show { when (page) {
            "list" -> PastePages(model, onDone = { page = "chat" })
            else -> Chat("glm-5.3-flash")
        } }
        Film("gif-autodetect").run { run(900); tap("key.paste"); run(3_400); tap("addKeys.showAll"); run(900); tap("addKeys.save"); run(900); end() }
        assertEquals("chat", page)
    }

    @Test fun filmSavingOneKey() {
        proof(); copy(near); var page by mutableStateOf("list")
        val model = AddEditProviderModel(Mode.Add, initialPreset = Provider.nearAI).also { it.probeCatalog = wire(900); it.store = store }
        show { when (page) {
            "list" -> CloudKeyProviderPickerScreen(Provider.presets, { page = "form" }, {}, {}, onFound = {})
            "form" -> AddEditProviderScreen(remember { model }, onDone = { page = "chat" }, focusOnOpen = false)
            else -> Chat("glm-5.3-flash")
        } }
        Film("gif-one-key").run { run(900); tap("cloudKey.preset.near.ai"); run(900); tap("key.paste"); run(1_000); tap("provider.save"); run(2_600); end() }
        assertEquals("chat", page); assertFalse(store.providers.isEmpty())
    }
}
