// android-first: iOS port pending (1.2.2)
//
// The second security review of the add and key forms (2026-12-22), on the screens themselves: what a tap, a typed character
// or a leave does while an answer is out. Fake keys, a fake wire; nothing here opens a socket.
package ai.teemoon.app.motion

import ai.teemoon.app.AddEditProviderScreen
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.IosAlertCard
import ai.teemoon.app.IosSheet
import ai.teemoon.app.SheetDetents
import ai.teemoon.app.SheetLeaving
import ai.teemoon.app.LocalSheetLeaving
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.app.WhereChip
import ai.teemoon.app.chooseWhereAlert
import ai.teemoon.app.layout
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddEditProviderModel.CustomStart
import ai.teemoon.providers.AddEditProviderModel.Mode
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.EndpointScheme
import ai.teemoon.providers.FirstRunScreensCopy
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.OllamaDownloadCenter
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h740dp-xhdpi", application = android.app.Application::class)
class AddFormsParityScreensTest {
    @get:Rule val rule = createComposeRule()

    /** The drag below takes ~0.4 s from the tap; the slide away ~0.3 s: the check answers between the two. */
    private val CHECK_MS = 640L
    private val near = "sk-9f2TESTtestTESTtestTESTc81a"
    private val listed = EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("gemma4:e4b", "gemma4:e4b", "", "")))

    /** Every request the forms made, whichever surface it went through. */
    private val asked = ArrayList<String>()
    private fun wire(ms: Long = 400, report: Int = 200, models: EndpointModelCatalog.ProbeResult = listed, check: EndpointModelCatalog.ProbeResult = models): EndpointProbe.Catalog {
        suspend fun ask(what: String) { asked += what; delay(ms) }
        return EndpointProbe.Catalog(checkWireKey = { _, _ -> 400 to ByteArray(0) }, detectKind = { ask("kind $it"); LocalServerKind.UNKNOWN }, listOllama = { ask("ollama $it"); models }, listLMStudio = { ask("lm studio $it"); models },
            liveCatalog = { _, base, key, _ -> ask("list $base $key"); models }, loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
            validateKey = { key, _ -> ask("validate $key"); ProviderKeyValidator.ValidationResult.SUCCESS },
            checkModels = { base, key, _ -> ask("check $base $key"); check }, checkAttestation = { url, _ -> ask("report $url"); report },
            checkKeyStatus = { url, _ -> ask("status $url"); report }, checkMessagesKey = { url, _ -> ask("messages $url"); report })
    }
    private class Store(override var providers: List<Provider> = emptyList(), private val key: String = "") : AddEditProviderModel.Store {
        override var currentProviderID: String? = null
        val keys = HashMap<String, String>()
        override fun credential(provider: Provider) = keys[provider.id] ?: key
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) { providers = providers.map { if (it.id == provider.id) provider else it } }
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey }
    }
    private fun show(content: @Composable () -> Unit) {
        rule.setContent { TeemoonTheme(dark = false) { content() } }
        rule.mainClock.advanceTimeBy(600)
    }
    private fun texts(part: String) = rule.onAllNodes(hasText(part, substring = true), useUnmergedTree = true).fetchSemanticsNodes().size

    // 6. "cancel" or back while the save's check is out

    /**
     * The form stays drawn while its sheet slides away, and its check is still out. The answer that arrived then saved the setup
     * and made it active, behind a "cancel".
     */
    @Test fun cancelWhileTheSavesCheckIsOutSavesNothing() {
        val store = Store(); var done = 0; var cancelled = 0
        val model = AddEditProviderModel(Mode.Add, initialKey = near, initialPreset = Provider.nearAI).also { it.probeCatalog = wire(900); it.store = store }
        show { AddEditProviderScreen(model, onDone = { done++ }, onCancel = { cancelled++ }, focusOnOpen = false) }
        rule.onNodeWithTag("provider.save").performClick(); rule.mainClock.advanceTimeBy(200)
        assertTrue("the check is out", model.checkingKeyForSave)
        rule.onNodeWithContentDescription("back").performClick(); rule.mainClock.advanceTimeBy(3_000)
        assertEquals(1, cancelled)
        assertTrue("a setup was saved after cancel", store.providers.isEmpty()); assertTrue(store.keys.isEmpty())
        assertNull("it was made active after cancel", store.currentProviderID)
        assertEquals("the form closed itself a second time", 0, done)
    }

    /** Back is the host's: it tells the form it was left (MainActivity, on the route), and the form is still drawn while it slides away. */
    @Test fun backWhileTheSavesCheckIsOutSavesNothing() {
        val store = Store(); var done = 0
        val model = AddEditProviderModel(Mode.Add, initialKey = near, initialPreset = Provider.nearAI).also { it.probeCatalog = wire(900); it.store = store }
        show { AddEditProviderScreen(model, onDone = { done++ }, focusOnOpen = false) }
        rule.onNodeWithTag("provider.save").performClick(); rule.mainClock.advanceTimeBy(200)
        rule.runOnIdle { model.leave() }; rule.mainClock.advanceTimeBy(3_000)
        assertTrue(store.providers.isEmpty()); assertNull(store.currentProviderID); assertEquals(0, done)
        assertEquals("the save button is itself again", AddEditProviderModel.SaveButton.SAVE, model.saveButton)
    }

    /**
     * The form in its sheet, dragged by its header and let go [by] pixels lower with its save's check still out. The route moves
     * only when the slide ends (onDismiss), so the host is not told before that.
     */
    private fun dragged(by: Float = 0f, part: Float? = null): Triple<Store, AddEditProviderModel, () -> Boolean> {
        val store = Store(); var dismissed = false
        val model = AddEditProviderModel(Mode.Add, initialKey = near, initialPreset = Provider.nearAI).also { it.probeCatalog = wire(CHECK_MS); it.store = store }
        var open by mutableStateOf(true)
        show { IosSheet(visible = open, tops = listOf(SheetDetents.LARGE), onDismiss = { dismissed = true; open = false }, grabber = false, containerColor = Color.DarkGray, atRest = true) {
            AddEditProviderScreen(model, onDone = {}, focusOnOpen = false) } }
        rule.onNodeWithTag("provider.save").performClick(); rule.mainClock.advanceTimeBy(100)
        assertTrue("the check is out", model.checkingKeyForSave)
        // [part] of the screen's height instead: let go where the sheet is still on the screen, to be caught
        val by = part?.let { it * rule.onRoot().fetchSemanticsNode().size.height } ?: by
        rule.onNodeWithTag("sheet").performTouchInput { val x = width / 2f; down(Offset(x, 40f)); for (i in 1..20) moveTo(Offset(x, 40f + by * i / 20)); advanceEventTime(100); up() }
        assertTrue("precondition: let go before the check answered", model.checkingKeyForSave)
        return Triple(store, model) { dismissed }
    }

    /**
     * Leaving begins when the release decides to dismiss, not when the slide ends: an answer that came during the slide saved
     * the setup of a sheet the user had just put away. The scrim's tap slides the same way.
     */
    @Test fun aCheckThatAnswersWhileTheSheetSlidesAwaySavesNothing() {
        val (store, model, dismissed) = dragged(by = 1_300f)
        assertFalse("precondition: still sliding", dismissed())
        rule.mainClock.advanceTimeUntil(3_000) { !model.checkingKeyForSave }
        assertFalse("precondition: the check answered during the slide", dismissed())
        rule.mainClock.advanceTimeBy(3_000)
        assertTrue("the sheet went", dismissed())
        assertTrue("a setup was saved after its sheet was let go to leave", store.providers.isEmpty()); assertTrue(store.keys.isEmpty())
        assertNull(store.currentProviderID); assertTrue(model.left)
    }

    /** A drag that springs back is not leaving: the check it left running still saves. */
    @Test fun aDragThatSpringsBackStillSaves() {
        val (store, model, dismissed) = dragged(by = 200f)
        assertFalse("a drag that springs back is not leaving", model.left)
        rule.mainClock.advanceTimeBy(3_000)
        assertFalse(dismissed())
        assertEquals("the save the user asked for", 1, store.providers.size)
    }

    /**
     * Let go to leave, then caught on its way out and put back: it has not left, and the form saves again. The check that was
     * out when it was let go is not this save's: it was dropped as the sheet left.
     */
    @Test fun aSheetCaughtOnItsWayOutAndPutBackHasNotLeft() {
        rule.mainClock.autoAdvance = false   // the slide is stepped by hand: any look at the tree would run it to its end
        val (store, model, dismissed) = dragged(part = 0.7f)
        assertTrue("precondition: let go to leave", model.left)
        rule.mainClock.advanceTimeBy(32)
        val top = rule.onNodeWithTag("sheet").fetchSemanticsNode().boundsInRoot.top
        rule.onRoot().performTouchInput { val x = width / 2f; down(Offset(x, top + 30f)); for (i in 1..20) moveTo(Offset(x, top + 30f - top * i / 20)); advanceEventTime(300); up() }
        rule.mainClock.advanceTimeBy(3_000)
        assertFalse("precondition: it was caught", dismissed())
        assertFalse("caught and put back, it read as left", model.left)
        assertTrue("the check dropped as it left saved all the same", store.providers.isEmpty())
        rule.onNodeWithTag("provider.save").performClick(); rule.mainClock.advanceTimeBy(3_000)
        assertEquals("the save asked for once it was back", 1, store.providers.size)
    }

    /** A sheet put away and shown again is not leaving: the form in it would never save again (its host reads this as it draws). */
    @Test fun aSheetShownAgainIsNotLeaving() {
        var open by mutableStateOf(true); var leaving: SheetLeaving? = null
        show { IosSheet(visible = open, tops = listOf(0.5f), onDismiss = { open = false }, grabber = false, containerColor = Color.DarkGray, atRest = true) {
            leaving = LocalSheetLeaving.current; Box(Modifier.fillMaxSize()) } }
        assertFalse(leaving!!.now)
        rule.onNodeWithTag("sheet.scrim").performTouchInput { click(Offset(width / 2f, 4f)) }
        assertTrue("the scrim's tap is a leave, from the tap", leaving!!.now)
        rule.mainClock.advanceTimeBy(3_000)
        assertFalse("precondition: it went", open)
        rule.runOnIdle { open = true }; rule.waitForIdle(); rule.mainClock.advanceTimeBy(3_000)
        rule.onNodeWithTag("sheet").assertExists()
        assertFalse("shown again, it read as still leaving", leaving!!.now)
    }

    // 4. The key footer under a key that couldn't be checked, or was refused, on the full form

    private val fireworks = Provider.fireworks.copy(id = "fw")
    private fun editing(wire: EndpointProbe.Catalog) = AddEditProviderModel(Mode.Edit(fireworks)).also { it.probeCatalog = wire; it.store = Store(listOf(fireworks), key = "fw-TESTtestTESTtest0123456789") }

    @Test fun theEditFormNeverSaysStoredUnderAKeyItCouldNotCheck() {
        val model = editing(wire(50, check = EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE)))
        show { AddEditProviderScreen(model, onDone = {}, focusOnOpen = false) }
        assertEquals("at rest it says where the key is kept", 1, texts("encrypted by the Android keystore"))
        rule.runOnIdle { model.apiKey = "fw-TESTtestTESTtest-another-one"; model.onAnimatedChange {} }; rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithTag("provider.save").performClick(); rule.mainClock.advanceTimeBy(1_500)
        assertTrue(model.couldNotCheckKey); assertEquals(1, rule.onAllNodesWithTag("key.couldNotCheck").fetchSemanticsNodes().size)
        assertEquals("\"stored\" under a key that was not", 0, texts("encrypted by the Android keystore"))
        assertEquals(1, texts(FirstRunScreensCopy.nothingSaved("api.fireworks.ai")))
        // an edit of the key is a new key: the question and its footer go
        rule.runOnIdle { model.apiKey = "fw-TESTtestTESTtest-a-third-one"; model.onAnimatedChange {} }; rule.mainClock.advanceTimeBy(300)
        assertEquals(1, texts("encrypted by the Android keystore")); assertEquals(0, texts("nothing was saved"))
    }

    @Test fun theEditFormNeverSaysStoredUnderAKeyTheServerRefused() {
        val model = editing(wire(50, models = EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)))
        show { AddEditProviderScreen(model, onDone = {}, focusOnOpen = false) }
        rule.onNodeWithText("fetch models").performClick(); rule.mainClock.advanceTimeBy(1_500)
        assertTrue(model.keyRefused)
        assertEquals("\"stored\" under a refused key", 0, texts("encrypted by the Android keystore"))
        assertEquals(1, texts(FirstRunScreensCopy.nothingSaved("api.fireworks.ai")))
    }

    // 1. Nothing is asked before "connect", "save", "try again" or a finished edit (already right; pinned)

    @Test fun typingAnAddressAsksNothing() {
        val computer = AddEditProviderModel(Mode.Add, startsCustom = true, customStart = CustomStart.COMPUTER).also { it.probeCatalog = wire(50); it.store = Store() }
        show { AddEditProviderScreen(computer, onDone = {}, focusOnOpen = false, advancedOpen = true) }
        rule.runOnIdle { computer.apiKey = "token-0123456789"; computer.onAnimatedChange {} }
        for (part in listOf("192", ".168", ".1.2")) { rule.onNodeWithTag("computer.address").performTextInput(part); rule.mainClock.advanceTimeBy(1_000) }
        assertEquals("192.168.1.2", computer.endpointHost)
        rule.onNodeWithText(FirstRunScreensCopy.USE_HTTPS).performClick(); rule.mainClock.advanceTimeBy(1_000)
        assertEquals(EndpointScheme.HTTPS, computer.scheme)
        rule.runOnIdle { computer.pickEngine(ai.teemoon.providers.ComputerEngine.LM_STUDIO); computer.onAnimatedChange {} }; rule.mainClock.advanceTimeBy(1_000)
        assertEquals("a half-typed address was asked, with the key", emptyList<String>(), asked)
    }

    @Test fun typingAKnownProvidersAddressUnderAdvancedAsksNothing() {
        val key = AddEditProviderModel(Mode.Add, initialKey = near, initialPreset = Provider.nearAI).also { it.probeCatalog = wire(50); it.store = Store() }
        show { AddEditProviderScreen(key, onDone = {}, focusOnOpen = false, advancedOpen = true) }
        for (part in listOf(".exam", "ple.com")) { rule.onNodeWithTag("form.address").performTextInput(part); rule.mainClock.advanceTimeBy(1_000) }
        rule.runOnIdle { key.switchScheme(EndpointScheme.HTTP); key.onAnimatedChange {} }; rule.mainClock.advanceTimeBy(1_000)
        assertEquals(emptyList<String>(), asked)
    }

    /** A download that ends on the computer asks it again, on the address that answered. An address edited since is not that computer. */
    @Test fun aDownloadThatEndsDoesNotAskAnAddressEditedSince() {
        var pulls by mutableStateOf(listOf(OllamaDownloadCenter.Download("gemma4:e4b", "http://192.168.1.20:11434", "downloading…", 0.4)))
        val computer = AddEditProviderModel(Mode.Add, startsCustom = true, customStart = CustomStart.COMPUTER).also {
            it.probeCatalog = wire(50).copy(detectKind = { base -> asked += "kind $base"; LocalServerKind.OLLAMA }); it.store = Store() }
        show { AddEditProviderScreen(computer, onDone = {}, focusOnOpen = false, downloads = pulls) }
        rule.onNodeWithTag("computer.address").performTextInput("192.168.1.20"); rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithTag("form.connect").performClick(); rule.mainClock.advanceTimeBy(1_500)
        assertEquals(AddEditProviderModel.ConnState.Connected, computer.conn)
        asked.clear()
        rule.onNodeWithTag("computer.address").performTextInput("9"); rule.mainClock.advanceTimeBy(500)
        rule.runOnIdle { computer.apiKey = "token-0123456789"; computer.onAnimatedChange {} }
        rule.runOnIdle { pulls = emptyList() }; rule.mainClock.advanceTimeBy(2_000)
        assertEquals("the download's end asked an address nobody connected to", emptyList<String>(), asked)
    }

    // 9. The http warning on the key form's main card (already right; pinned)

    @Test fun aProvidersAddressEditedToHttpWarnsOnTheMainCard() {
        val key = AddEditProviderModel(Mode.Add, initialKey = near, initialPreset = Provider.nearAI).also { it.probeCatalog = wire(50); it.store = Store() }
        show { AddEditProviderScreen(key, onDone = {}, focusOnOpen = false) }
        assertEquals(0, texts(FirstRunScreensCopy.HTTP_WARNING))
        rule.runOnIdle { key.switchScheme(EndpointScheme.HTTP); key.onAnimatedChange {} }; rule.mainClock.advanceTimeBy(300)
        assertEquals("\"advanced\" is closed", 0, rule.onAllNodesWithTag("form.address").fetchSemanticsNodes().size)
        rule.onNodeWithTag("key.footer").assertTextContains(FirstRunScreensCopy.HTTP_WARNING, substring = true)
    }
}

/** 13. The narrowest width teemoon supports (320 dp): the where chip in the chat's own row, and the "send with nothing set up" alert. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h640dp-xhdpi", application = android.app.Application::class)
class NarrowestWhereChipTest {
    @get:Rule val rule = createComposeRule()

    /** The chat with a web search key saved, so the web chip has a claim on the row too. */
    @Composable private fun Chat(model: String?, progress: Double? = null, web: WebSearchChipState = WebSearchChipState.ON) =
        ChatScreen(focusOnEmpty = false, vm = remember { ChatViewModel(provider = { null }) }, title = "chat", trust = null, hasProvider = model != null, hasAnySetup = model != null, onOpenSettings = {},
            webSearchState = web, whereModel = model, wherePlace = if (model != null) "on this device" else null, whereLocality = if (model != null) WhereLocality.PHONE else null,
            whereProgress = progress, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })

    @Test fun aDownloadingModelsNameIsWhole() {
        // every name the phone catalogue can put on the chip, with its file's suffix
        val names = (LocalModelCatalog.all.map { it.displayName } + LocalModelCatalog.all.flatMap { m -> listOf("Tensor", "Snapdragon").map { "${m.displayName} · $it" } }).map { it.lowercase() }
        var name by mutableStateOf(names.first()); var dark by mutableStateOf(false); var progress by mutableStateOf(0.37); var web by mutableStateOf(WebSearchChipState.ON)
        rule.setContent { TeemoonTheme(dark = dark) { Chat(name, progress, web) } }
        for (n in names) for (d in listOf(false, true)) for (p in listOf(0.07, 1.0)) for (w in listOf(WebSearchChipState.ON, WebSearchChipState.UNCONFIGURED)) {
            name = n; dark = d; progress = p; web = w; rule.mainClock.advanceTimeBy(1_000); rule.waitForIdle()
            val at = "$n ${if (d) "dark" else "light"} ${(p * 100).toInt()}% web $w"
            val drawn = rule.onNodeWithTag("chip.model", useUnmergedTree = true); val laid = drawn.layout()
            assertEquals(at, n.substringBefore(" ·"), laid.layoutInput.text.text)
            assertFalse("$at: the name is cut (${laid.size.width} px of ${laid.multiParagraph.maxIntrinsicWidth})", laid.isLineEllipsized(0) || laid.size.width + 1 < laid.multiParagraph.maxIntrinsicWidth)
            val percent = rule.onNodeWithTag("chip.percent", useUnmergedTree = true).getBoundsInRoot()
            assertTrue("$at: the percent is clear of the name", percent.left >= drawn.getBoundsInRoot().right)
            assertTrue("$at: the percent is inside the chip", percent.right <= rule.onNodeWithTag("chat.whereChip", useUnmergedTree = true).getBoundsInRoot().right)
        }
    }

    @Test fun chooseWhereStaysOnOneLine() {
        var web by mutableStateOf(WebSearchChipState.ON)
        rule.setContent { TeemoonTheme(dark = false) { Box(Modifier.fillMaxSize()) {
            Chat(null, web = web)
            Box(Modifier.padding(horizontal = 40.dp).testTag("narrow.alert")) { chooseWhereAlert({}, {}).let { IosAlertCard(it.title, it.message, it.actions, it.destructive, it.prominent) } }
        } } }
        for (w in listOf(WebSearchChipState.ON, WebSearchChipState.UNCONFIGURED)) {
            web = w; rule.mainClock.advanceTimeBy(1_000); rule.waitForIdle()
            for (inside in listOf("narrow.alert", "chat.whereChip")) {
                val laid = rule.onNode(hasText(FirstRunScreensCopy.CHOOSE_WHERE) and hasAnyAncestor(hasTestTag(inside)), useUnmergedTree = true).layout()
                val whole = laid.multiParagraph.maxIntrinsicWidth
                assertEquals("$inside, web $w: one line", 1, laid.lineCount)
                assertFalse("$inside, web $w: ellipsized", laid.isLineEllipsized(0))
                assertTrue("$inside, web $w: ${laid.size.width} px drawn of $whole", laid.size.width + 1 >= whole)
            }
        }
    }
}
