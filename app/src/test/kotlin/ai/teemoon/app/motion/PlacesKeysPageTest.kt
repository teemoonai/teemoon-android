// protects: the maintainer, 2026-12-26: places & keys is one page with one paste, and its note, "teemoon checks keys with their provider. nothing else
// leaves your phone." Robolectric (the motion package: its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.CloudKeyProviderPickerScreen
import ai.teemoon.app.PlacesKeysScreen
import ai.teemoon.app.Route
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.FoundKeys
import ai.teemoon.app.FoundKeysPage
import ai.teemoon.app.PasteHandoff
import ai.teemoon.app.SheetPages
import ai.teemoon.app.routeParent
import ai.teemoon.app.placeManageSubtitle
import ai.teemoon.providers.AddKeysModel
import ai.teemoon.providers.EndpointModelCatalog.FailureKind
import ai.teemoon.providers.EndpointModelCatalog.ProbeResult
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.FirstRunScreensCopy
import ai.teemoon.providers.KeyPaste
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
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
@Config(qualifiers = "w360dp-h1400dp-xhdpi", application = android.app.Application::class)
class PlacesKeysPageTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val near = Provider.nearAI.copy(id = "n"); private val grok = Provider.grok.copy(id = "g")
    private val mac = Provider(id = "h", name = "mac studio", endpoint = "http://mac-studio.local:1234/v1", model = "m", requiresAPIKey = false)
    private var cloud by mutableStateOf(listOf(near, grok)); private var home by mutableStateOf(listOf(mac))
    private var route by mutableStateOf<Route>(Route.PlacesHub); private var backActive by mutableStateOf(false)
    private val did = ArrayList<String>(); private val found = ArrayList<KeyPaste.Layout>()
    private fun page() = rule.setContent { TeemoonTheme(dark = false) { PlacesKeysScreen(cloud, home, subtitle = { placeManageSubtitle(it, LocalServerKind.LM_STUDIO, true) }, onFound = { found += it }, onPickProvider = { did += "pick" },
        onConnectComputer = { did += "computer" }, onEdit = { did += "edit $it" }, onDelete = { id -> did += "delete $id"; cloud = cloud.filter { it.id != id }; home = home.filter { it.id != id } }, onBack = { did += "back" }, isShown = { route == Route.PlacesHub }, held = { backActive }) } }
    /** Every text of the page, in the order TalkBack walks it. */
    private fun spoken(): List<String> { val out = ArrayList<String>()
        fun walk(n: SemanticsNode) { n.config.getOrNull(SemanticsProperties.Text)?.let { t -> out += t.map { it.text } }; n.children.forEach(::walk) }
        rule.waitForIdle(); rule.onAllNodes(isRoot()).fetchSemanticsNodes().forEach(::walk); return out }

    @Test fun thePageReadsFromTheCardDownAndEveryRowOpensItsOwn() {
        page()
        val order = listOf("autodetect keys", FirstRunScreensCopy.PASTE_A_KEY, "Paste", "teemoon checks keys with their provider. nothing else leaves your phone.", "pick a provider instead", "then type or paste its key",
            "cloud keys", "near.ai", "grok", "home machines", "mac-studio", "connect a computer")
        assertEquals(order, spoken().filter { it in order })
        rule.onNodeWithTag("places.pickProvider").performScrollTo().performClick(); rule.onNodeWithText("grok").performScrollTo().performClick()
        rule.onNodeWithText("mac-studio").performScrollTo().performClick(); rule.onNodeWithText("connect a computer").performScrollTo().performClick()
        assertEquals(listOf("pick", "edit g", "edit h", "computer"), did)
    }

    @Test fun deletingAsksFirstAndAnEmptySectionIsNotThere() {
        page()
        fun delete(row: String) { rule.onNodeWithText(row).performScrollTo().performTouchInput { longClick() }; rule.waitForIdle(); rule.onNodeWithText("delete").performClick(); rule.waitForIdle() }
        delete("grok"); assertTrue("delete grok?" in spoken()); rule.onNodeWithText("keep").performClick(); assertTrue("kept", did.isEmpty() && "grok" in spoken())
        for ((row, id) in listOf("grok" to "g", "near.ai" to "n", "mac-studio" to "h")) { delete(row); rule.onNodeWithText("delete").performClick(); rule.waitForIdle(); assertEquals("delete $id", did.last()) }
        spoken().let { assertFalse("no cloud setup: no section", "cloud keys" in it); assertTrue("home machines" in it && "connect a computer" in it) }
    }

    /** protects: a landing paste and a tap on a row never open two pages: once one is up, the page sliding away under it opens nothing more. */
    @Test fun aPageOnItsWayOutOpensNothing() {
        page(); rule.runOnIdle { route = Route.AddKeys }
        rule.onNodeWithTag("places.pickProvider").performScrollTo().performClick(); rule.onNodeWithText("grok").performScrollTo().performClick(); rule.onNodeWithText("connect a computer").performScrollTo().performClick()
        (rule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("k", "sk-or-v1-0a1b2c3d4e5f60718293a4b5c6d7e8f9"))
        rule.onNodeWithTag("key.paste").performScrollTo().performClick(); rule.waitForIdle()
        assertTrue("$did", did.isEmpty() && found.isEmpty())
    }

    /** A clipboard that answers when the test says so. */
    private class Slow : androidx.compose.ui.platform.Clipboard {
        var coming = CompletableDeferred<androidx.compose.ui.platform.ClipEntry?>()
        override suspend fun getClipEntry() = coming.await()
        override suspend fun setClipEntry(clipEntry: androidx.compose.ui.platform.ClipEntry?) {}
        @Suppress("OVERRIDE_DEPRECATION") override val nativeClipboard get() = error("not used")
    }
    private fun slowPage(): Slow { val slow = Slow(); rule.mainClock.autoAdvance = false
        rule.setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalClipboard provides slow) { TeemoonTheme(dark = false) { PlacesKeysScreen(cloud, home, subtitle = { null }, onFound = { found += it }, onPickProvider = {},
            onConnectComputer = {}, onEdit = {}, onDelete = {}, onBack = {}, isShown = { route == Route.PlacesHub }, held = { backActive }) } } }
        frames(); return slow }
    private fun frames() = repeat(60) { rule.mainClock.advanceTimeByFrame(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }
    private val clip = androidx.compose.ui.platform.ClipEntry(ClipData.newPlainText("k", "sk-or-v1-0a1b2c3d4e5f60718293a4b5c6d7e8f9"))

    /** protects: a paste that lands under the finger of a back gesture opens nothing and checks nothing meanwhile; let go with the page still there, what was found is shown; gone with the page, it is nobody's. */
    @Test fun aPasteUnderABackGestureWaitsForTheRelease() {
        val slow = slowPage(); rule.onNodeWithTag("key.paste").performClick(); frames()
        fun nothingArrived() = rule.onAllNodesWithTag("addKeys.nothingArrived", useUnmergedTree = true).fetchSemanticsNodes().size
        rule.runOnUiThread { backActive = true }; frames(); rule.runOnUiThread { slow.coming.complete(clip) }; frames(); assertTrue("the page may be leaving", found.isEmpty())
        rule.runOnUiThread { backActive = false }; frames(); assertEquals("what the text held", 1, found.size); assertEquals(0, nothingArrived())
        slow.coming = CompletableDeferred(); rule.onNodeWithTag("key.paste").performClick(); frames(); rule.runOnUiThread { backActive = true; slow.coming.complete(clip) }; frames()
        rule.runOnUiThread { route = Route.Settings; backActive = false }; frames(); assertEquals("the gesture went through", 1, found.size)
    }

    /** protects: while a paste is read the ring stands where the word was: never one over the other, the pill's size kept, and TalkBack told. */
    @Test fun theRingTakesTheWordsPlace() {
        val slow = slowPage()
        fun pill() = rule.onNodeWithTag("key.paste").fetchSemanticsNode()
        fun words() = rule.onAllNodes(hasText("Paste"), useUnmergedTree = true).fetchSemanticsNodes()
        val before = pill().size; assertEquals(null, pill().config.getOrNull(SemanticsProperties.StateDescription))
        rule.onNodeWithTag("key.paste").performClick(); frames()
        assertEquals(1, rule.onAllNodesWithTag("addKeys.reading", useUnmergedTree = true).fetchSemanticsNodes().size); assertEquals(before, pill().size); assertEquals("reading", pill().config.getOrNull(SemanticsProperties.StateDescription))
        assertEquals("the word keeps its room and is not drawn", listOf("key.paste.word"), words().map { it.config.getOrNull(SemanticsProperties.TestTag) })
        rule.runOnUiThread { slow.coming.complete(null) }; frames(); assertEquals(before, pill().size); assertEquals(null, words().single().config.getOrNull(SemanticsProperties.TestTag))
    }

    /** protects: no row menu opens while a paste is on its way: the found page would come up under it. */
    @Test fun aRowOpensNoMenuWhileAPasteIsRead() {
        val slow = slowPage()
        fun menus() = rule.onAllNodes(hasText("delete")).fetchSemanticsNodes().size
        val none = menus()
        fun hold() { rule.onNodeWithText("grok").performTouchInput { longClick() }; frames() }
        rule.onNodeWithTag("key.paste").performClick(); frames(); hold(); assertEquals(none, menus())
        rule.runOnUiThread { slow.coming.complete(null) }; frames(); hold(); assertEquals(none + 1, menus())
    }

    /** protects: back, then another paste while the found page still slides away: the new paste's page, and the last one's dropped keys are never asked again. */
    @Test fun aPasteDuringThePopIsItsOwnPage() {
        val slow = Slow(); rule.mainClock.autoAdvance = false; val pasted = PasteHandoff(); val app = ai.teemoon.app.AppState(rule.activity.also { it.applicationInfo.nativeLibraryDir = it.cacheDir.path }, keyCipher = AutodetectKeepsMySetupTest.PlainCipher)
        val asked = ArrayList<String>(); val list = ProbeResult.Failed(FailureKind.OFFLINE); val made = ArrayList<FoundKeys>()
        val catalog = EndpointProbe.Catalog(detectKind = { LocalServerKind.UNKNOWN }, listOllama = { list }, listLMStudio = { list }, liveCatalog = { _, _, _, _ -> list }, loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
            validateKey = { k, _ -> asked += k; ProviderKeyValidator.ValidationResult.SUCCESS }, checkModels = { _, _, _ -> list }, checkAttestation = { _, _ -> 500 })
        rule.setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalClipboard provides slow) { TeemoonTheme(dark = false) { SheetPages(route, { routeParent(it, false, { Route.Where }, { null }) }, seeking = false, progress = 0f) { page ->
            if (page == Route.AddKeys) FoundKeysPage(pasted, { FoundKeys(app, catalog).also { made += it } }, isShown = { route == page }, onDone = {}, onBack = { route = Route.PlacesHub })
            else PlacesKeysScreen(cloud, home, subtitle = { null }, onFound = { pasted.land(it); route = Route.AddKeys }, onPickProvider = {}, onConnectComputer = {}, onEdit = {}, onDelete = {}, onBack = {}, isShown = { route == page }, held = { backActive })
        } } } }
        fun paste(key: String) { slow.coming = CompletableDeferred(androidx.compose.ui.platform.ClipEntry(ClipData.newPlainText("k", key))); rule.onNodeWithTag("key.paste").performClick() }
        val a = "sk-or-v1-aaaa2c3d4e5f60718293a4b5c6d7e8f9"; val b = "sk-or-v1-bbbb2c3d4e5f60718293a4b5c6d7e8f9"
        frames(); paste(a); frames(); assertEquals(listOf(a), asked)
        rule.runOnUiThread { route = Route.PlacesHub }; repeat(4) { rule.mainClock.advanceTimeByFrame() }
        assertEquals("precondition: the found page still slides away", 1, made.size); paste(b); frames(); frames()
        assertEquals("each paste's key once", listOf(a, b), asked); assertEquals(b, made.last().model.rows.single().found.key); assertEquals(2, made.size); assertTrue(made.first().model.rows.isEmpty())
    }

    /**
     * protects: a turned phone, a fold or a dark mode change keeps the found keys and what was picked, in memory only (2026-12-27: the page was gone and the keys had
     * to be pasted again). Drawn in another column, and in an activity made anew: nothing a check answered is asked again, a check that was cut off is.
     * Left, or in a new process, they are gone, and nothing of a key is in what the system saves.
     */
    @Test fun aRedrawnPageKeepsItsKeysAndALeftOneDoesNot() {
        val wide = mutableStateOf(false); val asked = java.util.Collections.synchronizedList(ArrayList<String>()); val hangs = CompletableDeferred<Unit>()
        val a = "sk-or-v1-aaaa2c3d4e5f60718293a4b5c6d7e8f9"; val b = "sk-or-v1-bbbb2c3d4e5f60718293a4b5c6d7e8f9"; val x = "xai-TESTxTESTxTESTxTEST0123456789"
        val list = ProbeResult.Failed(FailureKind.OFFLINE); var saved: android.os.Bundle? = null
        val catalog = EndpointProbe.Catalog(detectKind = { LocalServerKind.UNKNOWN }, listOllama = { list }, listLMStudio = { list }, liveCatalog = { _, _, _, _ -> list }, loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
            validateKey = { k, _ -> asked += k; ProviderKeyValidator.ValidationResult.SUCCESS }, checkModels = { _, k, _ -> asked += k; if (asked.count { it == x } == 1) hangs.await(); list }, checkAttestation = { _, _ -> 500 })
        val app = ai.teemoon.app.AppState(rule.activity.also { it.applicationInfo.nativeLibraryDir = it.cacheDir.path }, keyCipher = AutodetectKeepsMySetupTest.PlainCipher)
        var pasted: PasteHandoff? = null; val shown = ArrayList<FoundKeys>(); var backs = 0
        fun content(activity: ComponentActivity, land: Boolean) { val held = androidx.lifecycle.ViewModelProvider(activity)[PasteHandoff::class.java].also { pasted = it }; if (land) held.land(KeyPaste.redact("$a\n$b\n$x"))
            activity.setContent { TeemoonTheme(dark = false) { if (route == Route.AddKeys) { val page = @androidx.compose.runtime.Composable { FoundKeysPage(held, { FoundKeys(app, catalog).also { shown += it } }, isShown = { route == Route.AddKeys }, onDone = {}, onBack = { backs += 1 }) }
                if (wide.value) androidx.compose.foundation.layout.Row { page() } else androidx.compose.foundation.layout.Column { page() } } } } }
        fun until(what: String, done: () -> Boolean) { for (i in 0 until 400) { rule.waitForIdle(); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); if (done()) return; Thread.sleep(5) }; throw AssertionError(what) }
        route = Route.AddKeys; rule.activityRule.scenario.onActivity { content(it, land = true) }
        until("checked: $asked") { asked.size == 3 }; val model = shown.single().model; rule.runOnUiThread { model.pick(1) }; rule.waitForIdle()
        rule.runOnIdle { wide.value = true }; until("the check that was cut off is made afresh: $asked") { asked.count { it == x } == 2 }
        rule.activityRule.scenario.onActivity { act -> saved = android.os.Bundle().also { b -> androidx.lifecycle.ViewModelProvider(act); org.robolectric.util.ReflectionHelpers.callInstanceMethod<Any>(android.app.Activity::class.java, act, "performSaveInstanceState", org.robolectric.util.ReflectionHelpers.ClassParameter.from(android.os.Bundle::class.java, b)) } }
        rule.activityRule.scenario.recreate(); rule.activityRule.scenario.onActivity { content(it, land = false) }; rule.waitForIdle()
        assertEquals("one page's keys throughout", 1, shown.size); assertTrue(model === pasted!!.keys { error("made again") }.model)
        assertEquals(listOf(a, b, x), model.rows.map { it.found.key }); assertTrue("the pick stands", model.isPicked(model.rows[1])); assertEquals("each answered once", listOf(1, 1), listOf(a, b).map { k -> asked.count { it == k } }); assertEquals(0, backs)
        assertTrue(rule.onAllNodesWithTag("addKeys.row.1").fetchSemanticsNodes().isNotEmpty())
        val out = android.os.Parcel.obtain().also { it.writeBundle(saved) }.marshall(); val text = String(out, Charsets.UTF_16LE) + String(out, 1, out.size - 1, Charsets.UTF_16LE) + String(out, Charsets.ISO_8859_1)
        assertTrue("something was saved at all", out.size > 100); for (k in listOf(a, b, x)) assertFalse("in saved state", k.takeLast(12) in text)
        rule.runOnIdle { route = Route.PlacesHub }; rule.waitForIdle(); assertTrue("left: nothing is kept", model.rows.isEmpty())
        rule.runOnIdle { route = Route.AddKeys }; until("with none to show it goes back") { backs > 0 }
    }

    /** The same card on "add cloud key", and none when places & keys, which has it, opened that page. */
    @Test fun addCloudKeyHasTheCardUnlessThePageBeforeHadIt() {
        var card by mutableStateOf(true)
        rule.setContent { TeemoonTheme(dark = false) { CloudKeyProviderPickerScreen(Provider.presets, {}, {}, {}, onFound = if (card) ({ found += it }) else null) } }
        spoken().let { assertTrue("or pick a provider" in it && FirstRunScreensCopy.PASTE_A_KEY in it); assertTrue("custom server last", it.indexOf("custom server") > it.indexOf("openrouter")) }
        (rule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("k", "sk-or-v1-0a1b2c3d4e5f60718293a4b5c6d7e8f9"))
        rule.onNodeWithTag("key.paste").performClick(); rule.waitForIdle(); assertEquals(1, found.single().result.found.size)
        rule.runOnIdle { card = false }; assertFalse("or pick a provider" in spoken()); assertEquals(0, rule.onAllNodesWithTag("addKeys.card").fetchSemanticsNodes().size)
    }

    /**
     * What goes out for a paste, until "save": each key's own check at its provider and that provider's list; never the text, a key at another's address,
     * a key that asks something first, or anything to the address the text names.
     */
    @Test fun nothingButTheKeysChecksAndTheirListsGoesOut() {
        val or = "sk-or-v1-0a1b2c3d4e5f60718293a4b5c6d7e8f9"; val xai = "xai-TESTxTESTxTESTxTEST0123456789"
        val out = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>()); val list = ProbeResult.Connected(listOf(KnownModel("m", "m", "v", "")))
        fun host(base: String) = java.net.URI(base).host
        val catalog = EndpointProbe.Catalog(detectKind = { out += host(it) to "kind"; LocalServerKind.UNKNOWN }, listOllama = { out += host(it) to "ollama"; list }, listLMStudio = { out += host(it) to "lm"; list },
            liveCatalog = { h, _, k, _ -> out += h!! to k; list }, loadedOllama = { out += "loaded" to ""; emptySet() }, loadedLMStudio = { out += "loaded" to ""; emptySet() },
            validateKey = { k, _ -> out += "openrouter.ai" to k; ProviderKeyValidator.ValidationResult.SUCCESS }, checkModels = { b, k, _ -> out += host(b) to k; list }, checkAttestation = { u, _ -> out += host(u) to "report"; 200 },
            checkKeyStatus = { u, _ -> out += host(u) to "status"; 200 }, checkMessagesKey = { u, _ -> out += host(u) to "messages"; 200 }, checkWireKey = { u, _ -> out += host(u) to "wire"; 400 to ByteArray(0) },
            askServer = { b, k, w, h -> out += host(b) to k; ai.teemoon.providers.ServerApi.Answer(w, h, ProbeResult.Failed(FailureKind.UNAUTHORIZED)) })
        val model = AddKeysModel(catalog).also { it.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) {} } }
        (rule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("k", "SECRETWORD=hunter2\nOPENROUTER_API_KEY=$or\nXAI_API_KEY=$xai\nACME_API_KEY=TESTtestACME0123456789abcd\nACME_BASE_URL=https://llm.acme.example/v1\n"))
        rule.setContent { TeemoonTheme(dark = false) { PastePages(model) } }
        rule.onNodeWithTag("key.paste").performClick(); rule.waitForIdle()
        assertEquals(3, model.rows.size)
        assertEquals("openrouter's list is open and is asked without the key", setOf("openrouter.ai" to or, "openrouter.ai" to "", "api.x.ai" to xai), out.toSet())
    }

    /** protects: found keys shown after a back gesture that was let go are on the screen whole, however far the page had moved. */
    @Test fun theFoundPageComesUpAfterAGestureLetGo() {
        val slow = Slow(); rule.mainClock.autoAdvance = false; var progress by mutableStateOf(0f); val pasted = PasteHandoff()
        rule.setContent { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalClipboard provides slow) { TeemoonTheme(dark = false) { SheetPages(route, { routeParent(it, false, { Route.Where }, { null }) }, seeking = backActive, progress = progress) { page ->
            if (page == Route.AddKeys) androidx.compose.material3.Text("found page") else if (page == Route.PlacesHub) PlacesKeysScreen(cloud, home, subtitle = { null }, onFound = { pasted.land(it); route = Route.AddKeys }, onPickProvider = {}, onConnectComputer = {}, onEdit = {}, onDelete = {}, onBack = {}, isShown = { route == page }, held = { backActive })
        } } } }
        frames(); rule.onNodeWithTag("key.paste").performClick(); frames(); rule.runOnUiThread { backActive = true; progress = 0.4f }; frames(); rule.runOnUiThread { slow.coming.complete(clip) }; frames()
        rule.runOnUiThread { backActive = false; progress = 0f }; frames(); frames()
        assertEquals(Route.AddKeys, route); assertEquals(0f, rule.onNodeWithText("found page").fetchSemanticsNode().positionInRoot.x, 0.5f); assertEquals("alone", 0, rule.onAllNodesWithTag("addKeys.card").fetchSemanticsNodes().size)
    }
}
