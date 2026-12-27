// protects: "autodetect keys" offers the model a setup starts with, as the single key page does (the maintainer, 2026-12-26), under the page's
// rules: a key goes to its own provider only and after its check, a list is read once, a pasted address is asked nothing before the save tap,
// a place already set up keeps its model unless one is picked, and nothing goes on once the page is left.
package ai.teemoon.providers

import ai.teemoon.providers.EndpointModelCatalog.ProbeResult
import ai.teemoon.providers.HostKeyWire.Companion.BSA
import ai.teemoon.providers.HostKeyWire.Companion.FW
import ai.teemoon.providers.HostKeyWire.Companion.NV
import ai.teemoon.providers.HostKeyWire.Companion.OR1
import ai.teemoon.providers.HostKeyWire.Companion.XAI
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AddKeysModelChoiceTest {
    private val mistral = "TESTtest01abcdef0123456789aa"
    private fun models(vararg ids: String) = ProbeResult.Connected(ids.map { KnownModel(it, "Name $it", "v", "") })

    /** The store as the app's is: one setup a place, keys by address. */
    private class Store(vararg val setups: Provider, val keys: MutableMap<String, String> = HashMap()) : AddKeysModel.Store {
        val saved = ArrayList<Triple<Provider, String, Boolean>>()
        override fun credential(endpoint: String) = keys[endpoint]
        override fun setup(endpoint: String) = setups.firstOrNull { it.endpoint == endpoint }
        override fun connect(preset: Provider, apiKey: String) = error("the page says whether the model was picked")
        override fun connect(preset: Provider, apiKey: String, pickedModel: Boolean) { saved += Triple(preset, apiKey, pickedModel) }
    }

    /** Every list asked for: host and the key it was asked with. */
    private val listed = ArrayList<Pair<String?, String>>()
    private val asks = ArrayList<Pair<String, String>>()
    private fun model(store: Store, status: Map<String, Int> = HostKeyWire.allWork, list: suspend (String?) -> ProbeResult = { models("first-$it", "second-$it") }) =
        AddKeysModel(HostKeyWire(status).catalog.copy(
            liveCatalog = { host, _, key, _ -> listed += host to key; list(host) },
            askServer = { base, key, known, header -> asks += base to key
                ServerApi.Answer(known ?: Provider.WireFormat.OPENAI_CHAT, header, if (key.isEmpty()) ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED) else models("its-first", "its-second")) })).also { it.store = store }
    private fun AddKeysModel.shown() = rows.mapNotNull { r -> startingModel(r)?.let { r.title to it.id } }.toMap()

    @Test fun onlyAnAcceptedKeyThatIsSavedShowsAModelAndItsListIsReadOnce() = runTest {
        val store = Store(); val m = model(store, HostKeyWire.allWork + ("api.fireworks.ai" to 401))
        m.paste("$OR1\n$XAI\n$FW\n$NV\nBRAVE_SEARCH_API_KEY=$BSA\nMISTRAL_API_KEY=$mistral\nACME_API_KEY=${mistral}2\nACME_BASE_URL=https://llm.acme.example/v1\n")
        assertTrue("a paste asks nothing", listed.isEmpty() && asks.isEmpty())
        m.checkAll(); m.readLists(); m.readLists()
        assertEquals("each provider's rule, on its live list, and no guess at mistral", mapOf("openrouter" to "first-openrouter.ai", "grok" to "first-api.x.ai", "nvidia" to "first-integrate.api.nvidia.com", "mistral" to ""), m.shown())
        assertEquals("choose a model for mistral before saving", m.chooseModelLine); assertTrue("one waits, none is saved", !m.canSave && m.withoutAModel == listOf("mistral") && m.saveCount == 6)
        assertEquals("each key to its own host once, a list open to anyone without one", setOf("openrouter.ai" to "", "api.x.ai" to XAI, "integrate.api.nvidia.com" to ""), listed.toSet()); assertEquals(3, listed.size)
        assertTrue("a pasted address is asked nothing before the save tap: $asks", asks.none { "acme" in it.first }); val asked = asks.size
        val row = m.rows.first { it.title == "mistral" }; val door = m.modelDoor(row)!!
        assertEquals(listOf("its-first", "its-second"), door.models.map { it.id }); assertNull("opening a list asks nothing", door.liveLoader)
        assertEquals("each list is titled with its provider", listOf("openrouter", "grok", "mistral"), listOf("openrouter", "grok", "mistral").map { t -> m.modelDoor(m.rows.first { it.title == t })!!.title })
        m.chooseModel(row.id, door.models[1]); assertEquals("name its-second", m.startingModel(m.rows[row.id])?.name); assertEquals(asked, asks.size)
        assertEquals("the address from the text brings its list at the tap, and asks", 0, m.checkAndSave()); assertTrue(store.saved.isEmpty())
        assertEquals("choose a model for llm.acme.example before saving", m.chooseModelLine); m.rows.first { "acme" in it.title }.let { m.chooseModel(it.id, it.list!!.first()) }
        assertEquals("all but the refused one", 6, m.checkAndSave())
        assertEquals("its-second", store.saved.single { "mistral" in it.first.endpoint }.let { assertTrue(it.third); assertEquals(listOf("its-second"), it.first.equipped); it.first.model })
        assertEquals("untouched: saved as before", Provider.grok.equipping("first-api.x.ai"), store.saved.single { it.second == XAI }.first)
    }

    @Test fun aListThatCantBeReadShowsNoRowAndTheKeyIsStillSaved() = runTest {
        val store = Store(); val m = model(store) { throw java.io.IOException("offline") }
        m.paste("$XAI\n"); m.checkAll()
        assertTrue(m.shown().isEmpty()); assertNull(m.modelDoor(m.rows.single()))
        assertEquals(1, m.checkAndSave()); assertEquals(Provider.grok, store.saved.single().first)
    }

    @Test fun aPlaceAlreadySetUpKeepsItsModelUnlessOneIsPicked() = runTest {
        for (pick in listOf(false, true)) {
            listed.clear(); asks.clear()
            val mine = Provider.grok.copy(id = "mine", model = "grok-of-mine")
            val store = Store(mine, keys = hashMapOf(mine.endpoint to "xai-OLDxOLDxOLDxOLD0123456789"))
            val m = model(store); m.paste("$XAI\n"); m.checkAll()
            assertTrue("nobody said to replace: nothing to save, nothing to show", m.shown().isEmpty() && listed.isEmpty())
            m.decideReplace(0, true); m.readLists()
            assertEquals(mapOf("grok" to "grok-of-mine"), m.shown())
            if (pick) m.chooseModel(0, m.rows[0].list!![1])
            assertEquals(1, m.checkAndSave()); val (setup, key, picked) = store.saved.single()
            assertEquals(if (pick) "second-api.x.ai" else "grok-of-mine", setup.model); assertEquals(XAI, key); assertEquals(pick, picked)
            // as the app folds it (AppState.addKeysStore)
            val folded = ProviderHealing.rekeyed(mine, setup, picked)
            assertEquals(if (pick) listOf("grok-of-mine", "second-api.x.ai") else listOf("grok-of-mine"), folded.equipped); assertEquals(setup.model, folded.model)
        }
    }

    @Test fun aCustomServersOwnModelMovesOnlyOnAPick() {
        val mine = Provider("mine", "work", "https://api.acme.example/v1/chat/completions", "old"); val found = mine.copy(id = "x", name = "api.acme.example", model = "new")
        assertEquals("old", ProviderHealing.rekeyed(mine, found).model)
        ProviderHealing.rekeyed(mine, found, pickedModel = true).let { assertEquals("new", it.model); assertEquals("work", it.name); assertEquals(listOf("old", "new"), it.equipped) }
    }

    @Test fun leavingStopsAListAndKeepsNothingAndComingBackReadsItAgain() = runTest {
        var gate = CompletableDeferred<ProbeResult>(); val m = model(Store()) { gate.await() }
        m.paste("$XAI\n"); val work = launch { m.checkAll() }; runCurrent()
        assertEquals(1, listed.size); m.leave(); runCurrent(); assertTrue("cut off", work.isCompleted)
        gate.complete(models("late")); runCurrent(); assertTrue(m.shown().isEmpty())
        m.readLists(); assertEquals("none is started once left", 1, listed.size)
        gate = CompletableDeferred(models("a")); m.returned(); m.checkAll()
        assertEquals(mapOf("grok" to "a"), m.shown()); assertEquals(2, listed.size)
        m.chooseModel(0, KnownModel("a", "A", "", "")); m.clear(); assertTrue(m.rows.isEmpty())
    }

    /** protects: a list still coming holds the save of a setup with no model of its own, so it is saved with the rule's; and nothing saved is asked about again. */
    @Test fun aSetupWithNoModelIsSavedOnlyOnceItsListHasLanded() = runTest {
        val gate = CompletableDeferred<ProbeResult>(); val store = Store(); val sk = HostKeyWire.ANT; var out = 0
        val m = AddKeysModel(HostKeyWire(HostKeyWire.allWork + ("api.anthropic.com" to 200)).catalog.copy(liveCatalog = { _, _, _, _ -> out++; gate.await() }, checkModels = { _, _, _ -> models("x") },
            askServer = { _, _, known, header -> out++; ServerApi.Answer(known ?: Provider.WireFormat.ANTHROPIC_MESSAGES, header, gate.await()) })).also { it.store = store }
        m.paste("$sk\n"); launch { m.checkAll() }; runCurrent()
        assertEquals("its list is out", 1, out); assertTrue(!m.canSave); assertEquals("a tap now saves nothing", 0, m.checkAndSave())
        gate.complete(models("claude-of-the-list")); runCurrent()
        assertEquals(1, m.checkAndSave()); assertEquals("claude-of-the-list", store.saved.single().first.model)
        store.keys[store.saved.single().first.endpoint] = sk; val asked = out
        m.leave(); m.returned(); m.checkAll(); m.readLists(); assertEquals("saved: its list is not asked for again", asked, out)
    }

    @Test fun aListSlowToStopDoesNotKeepTheNextVisitFromReadingIt() = runTest {
        val slow = CompletableDeferred<ProbeResult>(); var asked = 0
        val m = model(Store()) { if (asked++ == 0) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { slow.await() } else models("second") }
        m.paste("$XAI\n"); launch { m.checkAll() }; runCurrent(); m.leave(); m.returned(); launch { m.checkAll() }; runCurrent()
        assertEquals(2, asked); assertEquals("second", m.rows.single().list!!.single().id)
        slow.complete(models("late")); runCurrent(); assertEquals("second", m.rows.single().list!!.single().id)
    }

    /** protects: a key not saved yet goes to its check only: never to a list or a model card's offers that anyone may read, nor again to a list that said 402. */
    @Test fun anUnsavedKeyIsNotSentWhereNoneIsNeeded() = runTest {
        val m = model(Store(), HostKeyWire.allWork + ("openrouter.ai" to 402) + ("api.x.ai" to 402)); m.paste("$OR1\n$XAI\n"); m.checkAll(); m.readLists()
        assertEquals(listOf(AddKeysModel.Check.NoCredit, AddKeysModel.Check.NoCredit), m.rows.map { it.check })
        assertEquals(listOf<Pair<String?, String>>("openrouter.ai" to ""), listed)
        val headers = ArrayList<Map<String, String>>()
        WhereProviderPresentation.offersLoader(m.startingModel(m.rows[0])!!.setup, "") { _, h, _ -> headers += h; 500 to ByteArray(0) }!!("a/b")
        assertTrue(headers.isNotEmpty() && headers.none { h -> h.keys.any { it.equals("Authorization", ignoreCase = true) } })
    }

    @Test fun theModelTheRowShowsIsTheOneSaved() = runTest {
        val blank = Provider("mine", "work", "https://api.mistral.ai/v1/chat/completions", "")
        val store = Store(blank, keys = hashMapOf(blank.endpoint to "TESTold0123456789abcdefTESTold01")); val m = model(store)
        m.paste("MISTRAL_API_KEY=$mistral\n"); m.checkAll(); m.decideReplace(0, true); m.readLists()
        val shown = m.startingModel(m.rows.single())!!.id; assertEquals("a setup with no model and no rule: the user picks", "", shown); m.chooseModel(0, m.rows[0].list!!.last())
        val picked = m.startingModel(m.rows.single())!!.id; assertEquals("its-second", picked)
        assertEquals(1, m.checkAndSave()); assertEquals(picked, store.saved.single().first.model); assertEquals(picked, ProviderHealing.rekeyed(blank, store.saved.single().first, store.saved.single().third).model)
    }

    @Test fun anAnswerOnThePageLeftAsksNothing() = runTest {
        val wire = HostKeyWire(HostKeyWire.allWork); val m = AddKeysModel(wire.catalog); m.paste("sk-0123456789abcdefTESTtest0123456789ab\n")
        assertTrue(m.rows.single().choices.isNotEmpty()); m.leave(); m.answer(0, m.rows.single().choices.first())
        assertTrue(wire.asked.isEmpty()); assertNull(m.rows.single().answer)
    }

    private fun tableModel(store: Store, answer: ProbeResult) = AddKeysModel(HostKeyWire(HostKeyWire.allWork).catalog.copy(liveCatalog = { _, _, _, _ -> models("first", "second") },
        askServer = { _, key, known, header -> ServerApi.Answer(known ?: Provider.WireFormat.OPENAI_CHAT, header, if (key.isEmpty()) ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED) else answer) })).also { it.store = store }

    /** protects: a provider with no rule never starts on a guess (the maintainer, 2026-12-26): only its row asks, and save says why it waits. */
    @Test fun aProviderWithNoRuleWaitsForAPick() = runTest {
        val store = Store(); val m = tableModel(store, models("mistral-large", "mistral-small")); m.paste("MISTRAL_API_KEY=$mistral\nXAI_API_KEY=$XAI\n")
        assertNull("nothing is asked before the check", m.chooseModelLine); m.checkAll()
        assertEquals(listOf("choose a model" to true, "first" to false), m.rows.map { r -> m.startingModel(r)!!.let { (if (it.needsPick) it.name else it.id) to it.needsPick } })
        assertTrue(m.saveCount == 2 && !m.canSave); assertEquals(0, m.checkAndSave()); assertTrue(store.saved.isEmpty())
        m.chooseModel(0, m.rows[0].list!![1]); assertNull(m.chooseModelLine); assertEquals(2, m.checkAndSave())
        assertEquals(listOf("mistral-small", "first"), store.saved.map { it.first.model })
    }

    /** protects: nothing to choose, nothing asked: a list of one is taken; a setup's own model stays; and a list that can't be read is no dead end. */
    @Test fun aListOfOneAndASetupsOwnModelAndNoListAtAllAskNothing() = runTest {
        suspend fun saved(answer: ProbeResult, vararg mine: Provider): String {
            val store = Store(*mine, keys = HashMap(mine.associate { it.endpoint to "TESTold0123456789abcdefTESTold01" })); val m = tableModel(store, answer)
            m.paste("MISTRAL_API_KEY=$mistral\n"); m.checkAll(); if (mine.isNotEmpty()) m.decideReplace(0, true); m.readLists()
            assertNull(m.chooseModelLine); assertTrue("$answer", m.canSave); assertEquals(1, m.checkAndSave()); return store.saved.single().first.model
        }
        assertEquals("mistral-large", saved(models("mistral-large")))
        assertEquals("of-mine", saved(models("a", "b"), Provider("s", "work", "https://api.mistral.ai/v1/chat/completions", "of-mine")))
        assertEquals("saved with none, and none guessed: the first send asks", "", saved(ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING)))
    }

    @Test fun theLineNamesEveryKeyThatWaits() {
        assertEquals("choose a model for openai before saving", KeyAddCopy.chooseModelFirst(listOf("openai")))
        assertEquals("choose a model for openai, deepseek and groq before saving", KeyAddCopy.chooseModelFirst(listOf("openai", "deepseek", "groq")))
    }

    /** protects: with nothing in use yet, the first setup WITH a model is the one the store starts on: it is handed over first (the maintainer, 2026-12-26). */
    @Test fun theStoreIsGivenASetupWithAModelFirst() = runTest {
        val store = Store(); val m = tableModel(store, ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING))
        m.paste("MISTRAL_API_KEY=$mistral\nXAI_API_KEY=$XAI\nDEEPSEEK_API_KEY=${mistral}3\n"); m.checkAll(); assertEquals(3, m.checkAndSave())
        assertEquals(listOf("grok" to true, "mistral" to false, "deepseek" to false), store.saved.map { it.first.name.lowercase() to it.first.model.isNotEmpty() })
    }
}
