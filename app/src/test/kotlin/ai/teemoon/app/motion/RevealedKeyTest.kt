// android-first: iOS port pending (1.2.2)
//
// protects: "autodetect keys" takes a paste and nothing else, and a key shown in full is masked again when the app leaves the foreground, with
// the window kept out of captures while one is shown, there and on the key form (the maintainer's call, 2026-12-23). Robolectric (the motion
// package: its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.AddEditProviderScreen
import ai.teemoon.app.AddKeysScreen
import ai.teemoon.app.A11yLabels
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddKeysModel
import ai.teemoon.providers.KeyPaste
import ai.teemoon.providers.EndpointModelCatalog.FailureKind
import ai.teemoon.providers.EndpointModelCatalog.ProbeResult
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Parcel
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h740dp-xhdpi", application = android.app.Application::class)
class RevealedKeyTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val key = "sk-or-v1-0a1b2c3d4e5f60718293a4b5c6d7e8f9"
    private val masked = "sk-or-…e8f9"
    private val catalog = EndpointProbe.Catalog(detectKind = { LocalServerKind.UNKNOWN }, listOllama = { offline }, listLMStudio = { offline }, liveCatalog = { _, _, _, _ -> offline },
        loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() }, validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.SUCCESS }, checkModels = { _, _, _ -> offline }, checkAttestation = { _, _ -> 500 })
    private val offline get() = ProbeResult.Failed(FailureKind.OFFLINE)

    private fun copy(clip: ClipData) = (rule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
    private fun page() = rule.setContent { TeemoonTheme(dark = false) { PastePages(androidx.compose.runtime.remember {
        AddKeysModel(catalog).also { it.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) {} } } }) } }

    /** Every word the page gives to the screen and to TalkBack. A field's own text ([SemanticsProperties.InputText]) goes to neither: what it draws does. */
    private fun words(): String = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().joinToString("\n") { root ->
        fun all(n: SemanticsNode): String = n.config.filter { it.key != SemanticsProperties.InputText }.joinToString(" ") { (k, v) -> "${k.name}=$v" } + "\n" + n.children.joinToString("") { all(it) }
        all(root)
    }
    private val secure get() = rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    private fun shows(whole: Boolean) { rule.waitForIdle(); words().let { assertEquals(whole, key in it); assertEquals(!whole, masked in it) } }

    /** Shown, then the three ways it stops being shown: a tap, the app going away, the page going away. */
    private fun masksAndGuards(show: () -> Unit, hide: () -> Unit) {
        shows(false); assertFalse("nothing is shown yet", secure)
        show(); shows(true); assertTrue("a key is on the screen", secure)
        hide(); shows(false); assertFalse(secure)
        show(); shows(true)
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        assertTrue("until the masked page has been drawn", secure)
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED); rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        shows(false); assertFalse("back, and masked", secure)
    }

    @Test fun autodetectMasksAShownKeyWhenTheAppIsLeft() {
        copy(ClipData.newPlainText("k", "OPENROUTER_API_KEY=$key\n")); page()
        rule.onNodeWithTag("key.paste").performClick(); rule.waitForIdle()
        // TalkBack is told that the key is shown, never the key (the review of 2026-12-24)
        fun state(shown: Boolean) { rule.waitForIdle(); words().let { assertFalse(key in it); assertEquals(!shown, masked in it); assertEquals(shown, "the openrouter key is shown" in it) }; assertEquals(shown, secure) }
        val tap = { rule.onNodeWithTag("addKeys.showAll").performClick(); Unit }
        state(false); tap(); state(true); tap(); state(false); tap(); state(true)
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED); assertTrue("until the masked page has been drawn", secure)
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED); rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        state(false); tap(); state(true)
        rule.onNodeWithTag("addKeys.again").performClick(); rule.waitForIdle()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200)); assertFalse("the key left the page", secure)
    }

    @Test fun theKeyFormMasksAShownKeyWhenTheAppIsLeft() {
        val model = AddEditProviderModel(AddEditProviderModel.Mode.Add, initialKey = key, initialPreset = Provider.openRouter).also { it.probeCatalog = catalog }
        rule.setContent { TeemoonTheme(dark = false) { AddEditProviderScreen(model, onDone = {}, focusOnOpen = false) } }
        masksAndGuards({ rule.onNodeWithContentDescription(A11yLabels.SHOW_KEY).performClick() }, { rule.onNodeWithContentDescription(A11yLabels.HIDE_KEY).performClick() })
    }

    /** The web search key has the same eye (the review of 2026-12-24): it stayed shown, and in captures. */
    @Test fun theWebSearchKeyMasksAShownKeyWhenTheAppIsLeft() {
        rule.setContent { TeemoonTheme(dark = false) { ai.teemoon.app.SearchSettingsScreen(activeProviderHasBuiltInGrounding = false, storedKey = key, groundingEnabled = true, onSaveKey = { null }, onSetEnabled = {}, onCopySensitive = {}, onBack = {}) } }
        fun shown(whole: Boolean) { rule.waitForIdle(); assertEquals(whole, key in words()); assertEquals(whole, secure) }
        shown(false); rule.onNodeWithContentDescription(A11yLabels.SHOW_KEY).performClick(); shown(true)
        rule.onNodeWithContentDescription(A11yLabels.HIDE_KEY).performClick(); shown(false)
        rule.onNodeWithContentDescription(A11yLabels.SHOW_KEY).performClick(); shown(true)
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED); rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED); shown(false)
    }

    /** protects: no frame has a whole key before the window is kept out of captures: the flag came with the key's own first frame. */
    @Test fun theWindowIsSecureAFrameBeforeTheKeyIsDrawn() {
        val model = AddEditProviderModel(AddEditProviderModel.Mode.Add, initialKey = key, initialPreset = Provider.openRouter).also { it.probeCatalog = catalog }
        rule.setContent { TeemoonTheme(dark = false) { AddEditProviderScreen(model, onDone = {}, focusOnOpen = false) } }
        rule.waitForIdle(); rule.mainClock.autoAdvance = false
        rule.onNodeWithContentDescription(A11yLabels.SHOW_KEY).performClick()
        var before = secure; var drawn = false
        repeat(20) { rule.mainClock.advanceTimeByFrame(); if (!drawn && key in words()) { drawn = true; assertTrue("the frame before the key's own", before) }; before = secure }
        assertTrue(drawn)
    }

    /** The drawing a paste becomes for its first half second had every key in it whole. */
    @Test fun noFrameAfterAPasteHasAWholeKey() {
        copy(ClipData.newPlainText("k", "HOME=/Users/someone\nOPENROUTER_API_KEY=$key\n")); page()
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("key.paste").performClick()
        var drawn = 0
        repeat(120) { rule.mainClock.advanceTimeByFrame(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (rule.onAllNodesWithTag("addKeys.redacted").fetchSemanticsNodes().isNotEmpty()) drawn += 1
            assertFalse("frame $it", key in words()) }
        assertTrue("the paste was drawn", drawn > 5)
    }

    @Test fun thePageHasNoTextFieldAndSavesNothingOfThePaste() {
        copy(ClipData.newPlainText("k", "CANARYWORD=hunter2-hunter2\nno key in this line\n")); page()
        fun fields() = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetText), useUnmergedTree = true).fetchSemanticsNodes().size +
            rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText), useUnmergedTree = true).fetchSemanticsNodes().size
        fun kept(): String { val b = Bundle(); rule.runOnUiThread { androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(rule.activity, b) }
            return Parcel.obtain().let { p -> p.writeBundle(b); String(p.marshall(), Charsets.UTF_16LE) + String(p.marshall().copyOfRange(1, p.dataSize()), Charsets.UTF_16LE) + String(p.marshall(), Charsets.ISO_8859_1) } }
        assertEquals(0, fields())
        rule.onNodeWithTag("key.paste").performClick(); rule.waitForIdle()
        assertTrue("no keys found" in words()); assertFalse("CANARYWORD" in words())
        copy(ClipData.newPlainText("k", "CANARYWORD=1\nOPENROUTER_API_KEY=$key\n"))
        rule.onNodeWithTag("key.paste").performClick(); rule.waitForIdle()
        assertEquals(0, fields()); assertTrue(masked in words())
        val canaries = listOf("CANARYWORD", key, key.takeLast(12)); val drawn = words()
        for (canary in canaries) assertFalse(canary, canary in drawn)
        val saved = kept(); for (canary in canaries) assertFalse("$canary in the saved state", canary in saved)
    }

    /** protects: a paste that brings nothing, or fails, says so (2026-12-26), and the next one can still bring the keys. */
    @Test fun aPasteThatBringsNothingSaysSo() {
        copy(ClipData.newPlainText("k", "  \n")); page()
        fun tap() { rule.onNodeWithTag("key.paste").performClick(); rule.waitForIdle() }
        assertFalse("nothing arrived" in words()); tap()
        assertTrue("nothing arrived" in words()); assertTrue("copy the text again, then tap paste. from another device it can take a moment." in words())
        copy(ClipData.newPlainText("k", "no key in this line")); tap()
        assertTrue("no keys found" in words()); assertFalse("nothing arrived" in words())
        copy(ClipData.newPlainText("k", key)); tap(); assertTrue(masked in words())
    }

    /** protects: text on its way from another device shows the spinner, and is dropped when the page was left before it came, for good (2026-12-26). */
    @Test fun aLatePasteWaitsAndIsDroppedOnceThePageIsLeft() {
        var coming = CompletableDeferred<ClipEntry?>(); val found = ArrayList<KeyPaste.Layout>(); var here by mutableStateOf(true); val sheet = ai.teemoon.app.SheetLeaving()
        val slow = object : Clipboard {
            override suspend fun getClipEntry() = coming.await()
            override suspend fun setClipEntry(clipEntry: ClipEntry?) = Unit
            @Deprecated("Compose's own") override val nativeClipboard get() = rule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        }
        rule.setContent { TeemoonTheme(dark = false) { CompositionLocalProvider(LocalClipboard provides slow, ai.teemoon.app.LocalSheetLeaving provides sheet) { ai.teemoon.app.GroupedPage { ai.teemoon.app.KeyPasteCard({ found += it }, isShown = { here }) } } } }
        rule.mainClock.autoAdvance = false   // the spinner never rests
        fun frames() = repeat(60) { rule.mainClock.advanceTimeByFrame(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }
        fun reading() = rule.onAllNodesWithTag("addKeys.reading", useUnmergedTree = true).fetchSemanticsNodes().size
        fun tap(): CompletableDeferred<ClipEntry?> { coming = CompletableDeferred(); rule.onNodeWithTag("key.paste").performClick(); frames(); assertEquals("it says it is reading", 1, reading()); return coming }
        val clip = ClipEntry(ClipData.newPlainText("k", key))
        // in the same call as the text, before anything is drawn again: another page, or the sheet let go
        tap().let { rule.runOnUiThread { here = false; it.complete(clip) } }; frames(); assertTrue("another page is up", found.isEmpty())
        rule.runOnUiThread { here = true }; frames(); assertEquals(0, reading())
        assertTrue("back on the page: the paste its going ended is not dropped in silence", "nothing arrived" in words())
        tap().let { rule.runOnUiThread { sheet.set(true); it.complete(clip); sheet.set(false) } }; frames(); assertTrue("the sheet was let go", found.isEmpty())
        assertTrue("caught again: it says so", "nothing arrived" in words())
        // a read still out when the page was left, and back, is not the next tap's
        val late = tap(); rule.runOnUiThread { here = false }; frames(); rule.runOnUiThread { here = true }; frames(); val mine = tap()
        late.complete(clip); frames(); assertTrue("an earlier visit's", found.isEmpty()); assertEquals("this tap still waits", 1, reading())
        mine.completeExceptionally(SecurityException("not in front")); frames(); assertTrue("a read that fails says so", "nothing arrived" in words())
        tap().complete(clip); frames(); assertEquals("this visit's own arrives, once", 1, found.size)
    }

    /** protects: the paste is given once and kept nowhere: a page opened again with none (the app was closed under it) goes back to the card. */
    @Test fun aPageWithNoPasteGoesBack() {
        var back = 0; val model = AddKeysModel(catalog)
        rule.setContent { TeemoonTheme(dark = false) { AddKeysScreen(model, onDone = {}, onBack = { back++ }) } }
        rule.waitForIdle(); assertEquals(1, back)
    }

    /** protects: a found key's model list opens over the page and closes back onto it as it was; only leaving the page drops its keys (2026-12-26). */
    @Test fun aModelListIsNoWayOutOfThePage() {
        copy(ClipData.newPlainText("k", "OPENROUTER_API_KEY=$key\nXAI_API_KEY=xai-TESTxTESTxTESTxTEST0123456789\n")); var asked = 0; var up by mutableStateOf(true)
        val list = ProbeResult.Connected(listOf("model-a", "model-b").map { ai.teemoon.providers.KnownModel(it, it, "v", "") })
        val model = AddKeysModel(catalog.copy(liveCatalog = { _, _, _, _ -> asked++; list }, checkModels = { _, _, _ -> list }, checkWireKey = { _, _ -> 400 to ByteArray(0) }))
            .also { it.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) {} } }
        rule.setContent { TeemoonTheme(dark = false) { if (up) PastePages(model) } }
        fun tap(tag: String) { rule.onNodeWithTag(tag).performScrollTo().performClick(); rule.waitForIdle() }
        rule.onNodeWithTag("key.paste").performClick(); rule.waitForIdle()
        assertEquals(2, asked); assertEquals("said once", 2, words().split("the model you'll start with. switch any time.").size)
        fun texts() = Regex("Text=\\[(.*?)]").findAll(words()).map { it.groupValues[1] }.toList()
        val before = texts()
        tap("addKeys.model.0"); assertTrue("the provider's name, and what is listed for TalkBack", "search models" in words() && "ContentDescription=[openrouter, models]" in words()); assertFalse(masked in words())
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle()
        assertEquals("as it was", before, texts()); assertEquals(2, model.rows.size)
        tap("addKeys.model.1"); rule.onNodeWithText("model-b", substring = true).performClick(); rule.waitForIdle()
        assertEquals("model-b", model.startingModel(model.rows[1])?.id); assertTrue(masked in words()); assertEquals("a list once read is not asked again", 2, asked)
        assertFalse(key in words())
        tap("addKeys.model.0"); rule.runOnUiThread { up = false }; rule.waitForIdle()
        assertTrue("the sheet closed from the list: nothing is kept", model.rows.isEmpty())
    }

    /** protects: a provider with no rule waits for the user's model: its row asks, save is off and TalkBack says why there; no line on the page does (the maintainer, 2026-12-26). */
    @Test fun aKeyWithNoModelWaitsForThePick() {
        copy(ClipData.newPlainText("k", "MISTRAL_API_KEY=TESTtest01abcdef0123456789aa\n")); val list = ProbeResult.Connected(listOf("model-a", "model-b").map { ai.teemoon.providers.KnownModel(it, it, "v", "") }); var saved: Provider? = null
        val model = AddKeysModel(catalog.copy(askServer = { _, key, known, header -> ai.teemoon.providers.ServerApi.Answer(known ?: Provider.WireFormat.OPENAI_CHAT, header, if (key.isEmpty()) ProbeResult.Failed(FailureKind.UNAUTHORIZED) else list) }))
            .also { it.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) { saved = preset } } }
        rule.setContent { TeemoonTheme(dark = false) { PastePages(model) } }
        fun tap(tag: String) { rule.onNodeWithTag(tag).performScrollTo().performClick(); rule.waitForIdle() }
        fun save() = rule.onNodeWithTag("addKeys.save").fetchSemanticsNode().config
        tap("key.paste"); val why = "choose a model for mistral before saving"
        assertTrue("choose a model" in words()); assertTrue(SemanticsProperties.Disabled in save()); assertEquals(why, save().getOrNull(SemanticsProperties.StateDescription))
        assertFalse("nothing on the page says it", Regex("(?<!State)(?<!Content)Text=\\[$why").containsMatchIn(words()))
        tap("addKeys.model.0"); rule.onNodeWithText("model-b", substring = true).performClick(); rule.waitForIdle()
        assertFalse(SemanticsProperties.Disabled in save()); assertEquals(null, save().getOrNull(SemanticsProperties.StateDescription))
        tap("addKeys.save"); assertEquals("model-b", saved?.model)
    }

    /** protects: a model list opens on a tap only: gone with its row, it never comes back by itself, on this paste or the next; and a sheet let go to leave is heard at the release. */
    @Test fun aModelListNeverOpensByItselfAndTheReleaseIsHeard() {
        copy(ClipData.newPlainText("k", "OPENROUTER_API_KEY=$key\n")); val list = ProbeResult.Connected(listOf(ai.teemoon.providers.KnownModel("model-a", "model-a", "v", "")))
        val model = AddKeysModel(catalog.copy(liveCatalog = { _, _, _, _ -> list })).also { it.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = "an-older-key-0123456789"; override fun connect(preset: Provider, apiKey: String) {} } }
        val sheet = ai.teemoon.app.SheetLeaving(); var here = true
        rule.setContent { CompositionLocalProvider(ai.teemoon.app.LocalSheetLeaving provides sheet) { TeemoonTheme(dark = false) { PastePages(model, isShown = { here }) } } }
        fun act(f: () -> Unit) { rule.runOnUiThread(f); rule.waitForIdle() }
        rule.onNodeWithTag("key.paste").performClick(); rule.waitForIdle()
        act { model.decideReplace(0, true); kotlinx.coroutines.runBlocking { model.readLists() } }
        rule.onNodeWithTag("addKeys.model.0").performScrollTo().performClick(); rule.waitForIdle(); assertTrue("search models" in words())
        act { model.decideReplace(0, false) }; assertFalse("search models" in words())
        act { model.decideReplace(0, true) }; assertFalse("its row is back, not its list", "search models" in words()); assertTrue(masked in words())
        rule.onNodeWithTag("addKeys.again").performScrollTo().performClick(); rule.waitForIdle(); rule.onNodeWithTag("key.paste").performClick(); rule.waitForIdle()
        act { model.decideReplace(0, true); kotlinx.coroutines.runBlocking { model.readLists() } }; assertFalse("another paste's row", "search models" in words())
        rule.runOnUiThread { sheet.set(true); assertTrue("in the same call", model.left); sheet.set(false); assertFalse("caught and brought back", model.left)
            here = false; sheet.set(true); sheet.set(false); assertTrue("its host has moved on", model.left) }
    }
}
