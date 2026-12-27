// ports: teemoonTests/KeyAddScreensTests.swift @ iOS port pending (1.3)
//
//  picks A1 + A2 (provider search, custom last, the no-match state), B1 + B3 (a paste chip that reads only the
// string it is handed; a rejected key's checklist and "check again"), C1 + C2 + C3 (one "add a key" field: the
// provider comes from the prefix only, sk- and BSA ask, and the shipped trust line names the destination).
// No request leaves the test: the save check runs on a fake wire, and the guess makes none.
package ai.teemoon.providers

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudProviderSearchTest {
    private val offered = Provider.presets
    private fun rows(q: String, o: List<Provider> = offered) = CloudProviderSearch.rows(o, q)

    @Test fun anEmptySearchListsEveryOfferedPresetThenCustomLast() {
        assertEquals(offered.map { CloudProviderSearch.Row.Preset(it) } + CloudProviderSearch.Row.Custom, rows(""))
        assertFalse(CloudProviderSearch.isNoMatch(offered, ""))
    }

    @Test fun theSearchMatchesNamesCaseInsensitivelyAndCustomStaysLast() {
        assertEquals(listOf(CloudProviderSearch.Row.Preset(Provider.openRouter), CloudProviderSearch.Row.Custom), rows("Router"))
        assertEquals(listOf(CloudProviderSearch.Row.Preset(Provider.braveAnswers), CloudProviderSearch.Row.Custom), rows(" brave "))
    }

    @Test fun xaiFindsGrok() {
        assertEquals(listOf(CloudProviderSearch.Row.Preset(Provider.grok), CloudProviderSearch.Row.Custom), rows("xai"))
    }

    @Test fun aSearchWithNoMatchSaysSoAndStillOffersCustom() {
        assertEquals(listOf(CloudProviderSearch.Row.Custom), rows("mistral"))
        assertTrue(CloudProviderSearch.isNoMatch(offered, "mistral"))
        assertEquals("nothing called “mistral” here. any server that speaks the openai api can be added as custom.", KeyAddCopy.noMatch("mistral"))
    }

    @Test fun aPresetThatAlreadyHasAKeyIsNotFoundBySearch() {
        assertEquals(listOf(CloudProviderSearch.Row.Custom), rows("grok", offered.filter { it.id != Provider.grok.id }))
    }
}

class KeyFieldPasteAndChecklistTest {
    private class Store : AddEditProviderModel.Store {
        override var providers: List<Provider> = emptyList()
        override var currentProviderID: String? = null
        val keys = HashMap<String, String>()
        override fun credential(provider: Provider) = keys[provider.id] ?: ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) { providers = providers.map { if (it.id == provider.id) provider else it } }
        override fun removeProvider(provider: Provider) { providers = providers.filterNot { it.id == provider.id } }
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey }
    }

    private class Sequenced(statuses: List<Int>) {
        private val left = ArrayDeque(statuses)
        val wire = HostKeyWireSeq { if (left.size > 1) left.removeFirst() else left.first() }
    }

    private fun form(preset: Provider, catalog: EndpointProbe.Catalog) =
        AddEditProviderModel(AddEditProviderModel.Mode.Add, initialPreset = preset).apply {
            store = Store(); probeCatalog = catalog; loadInitialValues()
            if (model.isBlank()) model = "some-model"
        }

    @Test fun pasteTakesOnlyTheStringItIsHandedTrimmed() {
        val f = form(Provider.fireworks, HostKeyWire(emptyMap()).catalog)
        f.keyFieldError = "old"
        f.paste("  fw_TESTtestTESTtest0123456789ab\n")
        assertEquals("fw_TESTtestTESTtest0123456789ab", f.apiKey)
        assertNull(f.keyFieldError)
    }

    @Test fun anEmptyClipboardLeavesTheFieldAlone() {
        val f = form(Provider.fireworks, HostKeyWire(emptyMap()).catalog)
        f.apiKey = "typed"
        f.paste(null)
        f.paste(" \n")
        assertEquals("typed", f.apiKey)
    }

    @Test fun aRejectedKeyShowsTheChecklistAndCheckAgainAsksOnceMore() = runBlocking {
        val seq = Sequenced(listOf(401, 200))
        val f = form(Provider.fireworks, seq.wire.catalog)
        f.apiKey = "fw_TESTtestTESTtest0123456789ab"
        assertFalse(f.showsRejectedChecklist)
        assertEquals(AddEditProviderModel.SaveButton.SAVE, f.saveButton)
        assertFalse(f.saveChecked())
        assertTrue(f.showsRejectedChecklist)
        assertEquals(1, f.keyRejections)
        assertEquals(4, KeyAddCopy.REJECTED_CHECKLIST.size)
        assertEquals("fireworks rejected this key", KeyAddCopy.rejectedTitle(f.consoleDisplayName.lowercase()))
        // The account was topped up, not the key changed: "check again" sends the same key to the same provider.
        assertTrue(f.saveChecked())
        assertFalse(f.showsRejectedChecklist)
        assertEquals(AddEditProviderModel.SaveButton.SAVED, f.saveButton)
        assertEquals(2, seq.wire.asked.size)
        assertEquals(setOf("api.fireworks.ai"), seq.wire.asked.map { it.host }.toSet())
    }

    @Test fun typingAFixHidesTheChecklist() = runBlocking {
        val f = form(Provider.fireworks, Sequenced(listOf(401)).wire.catalog)
        f.apiKey = "fw_bad0000000000000000"
        f.saveChecked()
        assertTrue(f.showsRejectedChecklist)
        f.apiKey = "fw_good000000000000000"
        assertFalse(f.showsRejectedChecklist)
    }
}

/** A /models wire whose status comes from [next] per ask (KeyAddScreensTests' SequencedKeyWire). */
class HostKeyWireSeq(private val next: () -> Int) {
    val asked = ArrayList<HostKeyWire.Asked>()
    val catalog = HostKeyWire(emptyMap()).catalog.copy(
        checkModels = { base, key, _ ->
            val u = java.net.URI("$base/models")
            asked += HostKeyWire.Asked(u.host, u.path, key)
            when (next()) {
                in 200..299 -> EndpointModelCatalog.ProbeResult.Connected(emptyList())
                else -> EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)
            }
        })
}

class AddKeyEntryTest {
    private val openRouterKey = HostKeyWire.OR1
    private fun entry(key: String) = AddKeyEntry().also { it.key = key }

    @Test fun anOpenRouterKeyLooksLikeOpenRouterAndTheTrustLineNamesItsHost() {
        val e = entry(openRouterKey)
        assertEquals(AddKeyEntry.State.LooksLike(KeyService.OPEN_ROUTER), e.state)
        assertEquals("looks like a key for openrouter", KeyAddCopy.looksLike(KeyService.OPEN_ROUTER.displayName))
        assertEquals(AddKeyEntry.Choice.Service(KeyService.OPEN_ROUTER), e.destination)
        assertEquals("encrypted by the Android keystore. sent only to openrouter.ai.", e.trustLine)
    }

    @Test fun theTrustLineIsTheShippedFooterVerbatim() {
        val form = AddEditProviderModel(AddEditProviderModel.Mode.Add, initialPreset = Provider.openRouter).apply { loadInitialValues() }
        assertEquals("encrypted by the Android keystore. sent only to openrouter.ai.", KeyTrustLine.text("OpenRouter.ai"))
        assertEquals("one line on every form", KeyTrustLine.text("openrouter.ai"), form.fullFormKeyFooter)
        assertEquals(form.fullFormKeyFooter, form.keyFooter)
    }

    @Test fun eachDefinitePrefixGuessesOneService() {
        for ((key, service, host) in listOf(
            Triple("xai-TESTxTESTxTEST0123456789", KeyService.GROK, "api.x.ai"),
            Triple("nvapi-TEST0123456789abcdef", KeyService.NVIDIA, "integrate.api.nvidia.com"),
            Triple("fw_TESTtestTESTtest0123456789ab", KeyService.FIREWORKS, "api.fireworks.ai"),
        )) {
            val e = entry(key)
            assertEquals(AddKeyEntry.State.LooksLike(service), e.state)
            assertEquals(host, e.destinationHost)
        }
    }

    @Test fun aBareSkKeyAsksAndNamesNoDestinationUntilAnswered() {
        val e = entry(HostKeyWire.NEAR)
        assertEquals(AddKeyEntry.State.AskSK, e.state)
        assertNull(e.destination)
        assertNull(e.trustLine)
        e.choose(AddKeyEntry.Choice.Service(KeyService.NEAR_AI))
        assertEquals(AddKeyEntry.State.Chosen(AddKeyEntry.Choice.Service(KeyService.NEAR_AI)), e.state)
        assertEquals("cloud-api.near.ai", e.destinationHost)
        e.choose(AddKeyEntry.Choice.OtherCompatible)
        assertEquals(AddKeyEntry.Choice.OtherCompatible, e.destination)
        assertNull("no host is known until its address is typed on the next screen", e.trustLine)
    }

    @Test fun aBSAKeyAsksWhichBraveKey() {
        val e = entry(HostKeyWire.BSA)
        assertEquals(AddKeyEntry.State.AskBrave, e.state)
        e.choose(AddKeyEntry.Choice.Service(KeyService.BRAVE_SEARCH))
        assertEquals("api.search.brave.com", e.destinationHost)
        e.choose(AddKeyEntry.Choice.Service(KeyService.BRAVE_ANSWERS))
        assertEquals("api.search.brave.com", e.destinationHost)
        assertEquals(AddKeyEntry.Choice.Service(KeyService.BRAVE_ANSWERS), e.destination)
    }

    @Test fun changeOverridesTheGuessAndANewKeyDropsTheChange() {
        val e = entry(openRouterKey)
        e.choose(AddKeyEntry.Choice.OtherCompatible)   // a definite prefix changes only to a typed endpoint (review M1)
        assertEquals(AddKeyEntry.State.Chosen(AddKeyEntry.Choice.OtherCompatible), e.state)
        e.key = "xai-TESTxTESTxTEST0123456789"
        assertEquals(AddKeyEntry.State.LooksLike(KeyService.GROK), e.state)
    }

    @Test fun anUnknownKeyIsSentToTheList() {
        val e = entry("abcdef0123456789abcdef0123456789")
        assertEquals(AddKeyEntry.State.Unrecognised, e.state)
        assertNull(e.destination)
        e.key = "   "
        assertEquals(AddKeyEntry.State.Empty, e.state)
    }

    /** MOTION 2: the selection tick fires when the guess changes, not per keystroke. */
    @Test fun theGuessIdentityChangesOnlyWithTheGuess() {
        val e = AddKeyEntry()
        assertNull(e.guessIdentity)
        e.key = "sk-or-v1-0a1b2c3d"
        val first = e.guessIdentity
        assertEquals("looks:openrouter", first)
        e.key = "sk-or-v1-0a1b2c3d4e5f"
        assertEquals(first, e.guessIdentity)
        e.choose(AddKeyEntry.Choice.OtherCompatible)
        assertEquals("chosen:other", e.guessIdentity)
    }

    @Test fun theKeyFormOpensWithTheKeyFromAddAKey() {
        val form = AddEditProviderModel(AddEditProviderModel.Mode.Add, initialKey = openRouterKey, initialPreset = Provider.openRouter)
        form.loadInitialValues()
        assertEquals(openRouterKey, form.apiKey)
        val custom = AddEditProviderModel(AddEditProviderModel.Mode.Add, initialKey = HostKeyWire.NEAR, startsCustom = true,
            customStart = AddEditProviderModel.CustomStart.CLOUD_KEY)
        custom.loadInitialValues()
        assertEquals(HostKeyWire.NEAR, custom.apiKey)
    }
}
