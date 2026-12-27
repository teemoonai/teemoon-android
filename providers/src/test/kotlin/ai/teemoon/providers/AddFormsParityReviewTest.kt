// android-first: iOS port pending (1.2.2)
//
// The second security review of the add and key forms (2026-12-22, the list iOS's review of the same forms produced, each checked
// here). The cases that failed before their fix: an edit form's suggestions, the mask on a short key, the chip's name before any
// list is saved. The rest pin what was already right and had no test.
package ai.teemoon.providers

import ai.teemoon.providers.AddEditProviderModel.CustomStart
import ai.teemoon.providers.AddEditProviderModel.Mode
import ai.teemoon.providers.HostKeyWire.Companion.listing
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AddFormsParityReviewTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Store(override var providers: List<Provider> = emptyList(), val saved: Map<String, String> = emptyMap()) : AddEditProviderModel.Store {
        override var currentProviderID: String? = null
        val keys = HashMap<String, String>()
        override fun credential(provider: Provider) = keys[provider.id] ?: ""
        override fun credential(endpoint: String): String? = saved[endpoint]
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) { providers = providers.map { if (it.id == provider.id) provider else it } }
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey }
    }
    private fun connected(vararg ids: String) = EndpointModelCatalog.ProbeResult.Connected(ids.map { KnownModel(it, it, "", "") })

    private val box = Provider(id = "box", name = "box", endpoint = "http://192.168.1.5:8000/v1/chat/completions", model = "m", requiresAPIKey = true)
    private val other = Provider(id = "other", name = "other", endpoint = "http://192.168.1.7:8000/v1/chat/completions", model = "m2", requiresAPIKey = true)

    // 11. The edit form offers no saved-address suggestions (the maintainer's decision, 2026-12-22)

    /**
     * Picking another setup's saved address in an edit left two setups on one address, and the save wrote this form's key over
     * that setup's. An edit names its address by hand.
     */
    @Test fun theEditFormOffersNoSavedAddresses() {
        val edit = AddEditProviderModel(Mode.Edit(box)).apply { store = Store(listOf(box, other)); loadInitialValues() }
        edit.endpointEdited("192.168.1")
        assertEquals(emptyList<AddEditProviderModel.EndpointSuggestion>(), edit.endpointSuggestions)
        // adding still offers them
        val add = AddEditProviderModel(Mode.Add, startsCustom = true, customStart = CustomStart.COMPUTER).apply { store = Store(listOf(box, other)); loadInitialValues() }
        add.endpointEdited("192.168.1")
        assertEquals(listOf("192.168.1.5:8000/v1/chat/completions", "192.168.1.7:8000/v1/chat/completions"), add.endpointSuggestions.map { it.hostPath })
    }

    // 8. The mask on a short key

    /** Ten characters of a 20-character key were half of it. First 6 and last 4 only from 24; the last 4 from 16; fewer shows none. */
    @Test fun aShortKeyShowsLessOfItself() {
        assertEquals("sk-9f2…c81a", KeyMask.masked("sk-9f2TESTtestTESTtestc81a".also { assertEquals(26, it.length) }))
        assertEquals("sk-9f2…c81a", KeyMask.masked("sk-9f2TESTtestTESTtec81a".also { assertEquals(24, it.length) }))
        assertEquals("…c81a", KeyMask.masked("sk-9f2TESTtestTESTtc81a".also { assertEquals(23, it.length) }))
        assertEquals("…c81a", KeyMask.masked("sk-9f2TESTtec81a".also { assertEquals(16, it.length) }))
        assertEquals("••••••••", KeyMask.masked("sk-9f2TESTtc81a".also { assertEquals(15, it.length) }))
        assertEquals("•••", KeyMask.masked("abc")); assertEquals("", KeyMask.masked(""))
    }

    // 12. The chip's name before any list is saved

    /**
     * An autodetect save records no list, so the chip fell back to the id's tail ("glm-5.3-flash") while the key form had just
     * called the same model "glm 5.3 flash". With no saved name a known provider's model reads on the chip as on its key form.
     */
    @Test fun withNoSavedListTheChipNamesAKnownProvidersModelAsItsKeyFormDoes() {
        val store = LiveCatalogStore(tmp.newFolder())
        for (preset in Provider.presets.filter { it.model.isNotEmpty() && it.defaultModelRule !is ModelDefaultRule.Fixed }) {
            val form = AddEditProviderModel(Mode.Add, initialPreset = preset).apply { loadInitialValues() }
            assertEquals(preset.name, form.startingModelName, WhereProviderPresentation.chipLabel(preset.copy(id = "saved-" + preset.id), store))
        }
        assertEquals("deepseek v4.1 flash 1214", WhereProviderPresentation.chipLabel(Provider.nearAI, store))
        // a computer's model keeps its id: "qwen3-coder:30b" is what its owner typed to pull it
        val home = Provider(id = "h", name = "ollama", endpoint = "http://192.168.1.5:11434/v1/chat/completions", model = "qwen3-coder:30b", requiresAPIKey = false)
        assertEquals("qwen3-coder:30b", WhereProviderPresentation.chipLabel(home, store))
        // a fixed answer is named by its provider, and a phone model by the catalogue, as before
        assertEquals(WhereProviderPresentation.modelLabel(Provider.braveAnswers), WhereProviderPresentation.chipLabel(Provider.braveAnswers, store))
        val phone = Provider.local(LocalModelCatalog.all[0])
        assertEquals(WhereProviderPresentation.modelLabel(phone), WhereProviderPresentation.chipLabel(phone, store))
    }

    // 4. The full form's key sentence

    /** Each state the sentence depends on, on a saved setup's edit: at rest, a key missing, one unchecked, one refused, one edited since. */
    @Test fun theFullFormsKeySentenceFollowsWhatTheRowsAboveSay() = runBlocking {
        val store = Store(listOf(box)).also { it.keys[box.id] = "saved-box-key" }
        var answer: EndpointModelCatalog.ProbeResult = EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)
        val f = AddEditProviderModel(Mode.Edit(box)).apply {
            this.store = store; loadInitialValues()
            probeCatalog = HostKeyWire(emptyMap()).catalog.copy(liveCatalog = { _, _, _, _ -> answer })
        }
        val stored = "encrypted by the Android keystore. sent only to 192.168.1.5."
        val nothing = "nothing was saved. this key was sent only to 192.168.1.5."
        assertEquals(stored, f.fullFormKeyFooter)
        f.probe(userInitiated = true); assertTrue(f.keyRefused)
        assertEquals("refused by \"fetch models\"", nothing, f.fullFormKeyFooter)
        answer = connected("m"); f.probe(userInitiated = true)
        assertEquals(stored, f.fullFormKeyFooter)
        f.apiKey = "another-key-0123456789"
        assertFalse(f.saveChecked()); assertTrue(f.couldNotCheckKey)
        assertEquals("couldn't be checked", nothing, f.fullFormKeyFooter)
        f.apiKey = "another-key-0123456789-fixed"
        assertEquals("an edited key is a new one", stored, f.fullFormKeyFooter)
        f.apiKey = ""; assertFalse(f.save())
        assertNull("the line on the field says a key is missing", f.fullFormKeyFooter)
    }

    // 6. A form that was left

    /** Back, or a route change, while the save's check is out: the host tells the form, and the answer saves nothing. Shown again, it saves as ever. */
    @Test fun aFormThatWasLeftSavesNothingOnALateAnswer() = runBlocking {
        val store = Store(); lateinit var f: AddEditProviderModel
        var leaves = true
        f = AddEditProviderModel(Mode.Add, initialKey = "fw-key-0123456789", initialPreset = Provider.fireworks).apply {
            this.store = store; loadInitialValues()
            probeCatalog = HostKeyWire(emptyMap()).catalog.copy(checkModels = { _, _, _ -> if (leaves) f.leave(); connected("m") })
        }
        assertFalse(f.saveChecked())
        assertTrue(store.providers.isEmpty()); assertTrue(store.keys.isEmpty()); assertNull(store.currentProviderID)
        assertEquals("nothing is left spinning", AddEditProviderModel.ConnState.Idle, f.conn)
        assertFalse("nor by another tap while it is gone", f.saveChecked()); assertFalse(f.saveWithoutChecking())
        leaves = false; f.returned()
        assertTrue(f.saveChecked()); assertEquals(1, store.providers.size)
    }

    /** A probe out when the form is left fills nothing in. */
    @Test fun aFormThatWasLeftDropsItsProbesAnswer() = runBlocking {
        lateinit var f: AddEditProviderModel
        f = AddEditProviderModel(Mode.Add, startsCustom = true, customStart = CustomStart.CLOUD_KEY).apply {
            store = Store(); loadInitialValues()
            probeCatalog = HostKeyWire(emptyMap()).catalog.listing { _, _, _ -> f.leave(); connected("m") }
        }
        f.endpointEdited("api.example.com/v1"); f.probe(userInitiated = true)
        assertEquals(AddEditProviderModel.ConnState.Idle, f.conn); assertTrue(f.fetchedModels.isEmpty()); assertEquals("", f.model)
    }

    // Already right; pinned here

    /** 3. An edit that moves the address takes its saved key along, and the new server is asked about it. Offline, nothing is saved: the form asks. */
    @Test fun anEditedAddressIsNotSavedWithItsKeyWhileTheNewServerCannotBeAsked() = runBlocking {
        val store = Store(listOf(box)).also { it.keys[box.id] = "saved-box-key" }
        val f = AddEditProviderModel(Mode.Edit(box)).apply { this.store = store; probeCatalog = HostKeyWire(emptyMap()).catalog; loadInitialValues() }
        assertEquals("saved-box-key", f.apiKey)
        f.endpointEdited("192.168.1.9:8000/v1")
        assertFalse(f.saveChecked())
        assertTrue(f.couldNotCheckKey)
        assertEquals("the setup still points at the old server", box.endpoint, store.providers.single().endpoint)
        assertEquals("saved-box-key", store.keys[box.id])
        assertEquals("nothing was saved. this key was sent only to 192.168.1.9.", f.keyFooter)
    }

    /** 5. A saved address with no port is picked whole: no engine port is added to it, and the save lands on the same address. */
    @Test fun aSavedAddressWithoutAPortIsPickedAsItWasSaved() {
        val named = Provider(id = "n", name = "attic", endpoint = "http://attic.local/v1/chat/completions", model = "m", requiresAPIKey = false)
        val proxied = Provider(id = "p", name = "proxy", endpoint = "https://llm.example.net/v1/chat/completions", model = "m", requiresAPIKey = false)
        for (saved in listOf(named, proxied)) {
            val f = AddEditProviderModel(Mode.Add, startsCustom = true, customStart = CustomStart.COMPUTER).apply { store = Store(listOf(named, proxied)); loadInitialValues() }
            f.endpointEdited(saved.endpoint.substringAfter("://").take(5))
            f.applySuggestion(f.endpointSuggestions.single())
            assertNull(saved.name, f.filledPort)
            assertEquals(saved.name, saved.endpoint, f.savedEndpoint)
            f.pickEngine(ComputerEngine.LM_STUDIO)
            assertEquals("${saved.name}: a pick adds no port to a whole address", saved.endpoint, f.savedEndpoint)
        }
    }
}
