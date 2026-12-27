// protects: Anthropic's address bare, with /v1 and with /v1/messages is one place (the maintainer, 2026-12-26): a key added for one spelling
// lands on the setup saved under another, which keeps sending where it sent, and no stored key is lost or moved.
package ai.teemoon.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OneMessagesPlaceTest {
    private val spellings = listOf("https://api.anthropic.com", "https://api.anthropic.com/", "https://api.anthropic.com/v1", "https://api.anthropic.com/v1/", "https://api.anthropic.com/v1/messages", "https://API.anthropic.com/v1/messages/")
    @get:Rule val tmp = TemporaryFolder()

    @Test fun aKeyAutodetectedForOneSpellingLandsOnTheSetupSavedUnderAnother() {
        for (old in spellings) for (new in spellings) {
            val mine = Provider("mine", "work", old, "claude-mine", authHeaderName = "x-own"); var setups = listOf(mine)
            val dir = tmp.newFolder(); val keys = Keystore(dir, InMemoryAesCipher()); val credentials = ProviderCredentials(keys, { setups })
            credentials.setCredential("old-key", "mine")
            assertEquals("$old, asked about as $new", "old-key", credentials.savedAtPlace(new))
            // as the page saves it (AppState.addKeysStore)
            val incoming = Provider("fresh", "anthropic", new, "claude-mine")
            val id = credentials.setupAtPlace(new)!!.let { ProviderHealing.rekeyed(it, incoming) }.also { r -> setups = setups.map { if (it.id == r.id) r else it } }.id
            assertEquals("$old + $new", listOf("mine"), setups.map { it.id }); assertEquals("mine", id)
            assertEquals("the same address as before", mine.chatCompletionsUrl, setups.single().chatCompletionsUrl); assertEquals(listOf("claude-mine"), setups.single().equipped)
            assertEquals("only its key is new", mine, setups.single())
            credentials.setCredential("new-key", id)
            assertEquals("one key, where it was", 1, dir.listFiles()!!.size); assertEquals("new-key", keys.load(ProviderAccounts.keyAccount(old)!!)); assertEquals("new-key", credentials.credential(setups.single()))
        }
    }

    /** protects: a setup with no key never goes out, or lists, with the key of another one because the two are spelled alike (2026-12-26). */
    @Test fun aSetupWithNoKeyNeverReadsAnothersKey() {
        val bare = Provider("bare", "a", spellings[2], "m"); val full = Provider("full", "b", spellings[4], "m"); val setups = listOf(bare, full)
        val credentials = ProviderCredentials(Keystore(tmp.newFolder(), InMemoryAesCipher()), { setups }); credentials.setCredential("bs-key", "full")
        assertEquals("", credentials.credential(bare)); assertEquals("", credentials.browseCredential(bare)); assertEquals(null, credentials.credential(bare.endpoint)); assertEquals(false, credentials.hasCredential(bare))
        assertEquals("only the page's question looks across", "bs-key", credentials.savedAtPlace(bare.endpoint))
    }

    /** protects: the key form adding the place under another spelling changes nothing of the setup that is there: name, model, header, key (2026-12-26). */
    @Test fun theKeyFormNeverReplacesASetupSpelledAnotherWay() {
        val mine = Provider("mine", "work", "https://api.anthropic.com/v1", "claude-mine", authHeaderName = "x-own")
        val added = ProviderHealing.addProvider(listOf(mine), Provider("form", "anthropic", Provider.anthropic.endpoint, "claude-new"), "mine")
        assertEquals(mine, added.providers.first()); assertEquals("a setup of its own, with a key of its own", "form", added.id); assertEquals(2, added.providers.size)
        val credentials = ProviderCredentials(Keystore(tmp.newFolder(), InMemoryAesCipher()), { added.providers }); credentials.setCredential("mine-key", "mine"); credentials.setCredential("form-key", "form")
        assertEquals("mine-key", credentials.credential(mine))
    }

    @Test fun launchMergesNothingAndEverySpellingIsMatchedAsAnthropic() {
        assertEquals("what is stored under two spellings stays two setups: launch merges and deletes nothing here", 2,
            ProviderHealing.mergeDuplicateEndpoints(listOf(Provider("a", "a", spellings[0], "m"), Provider("b", "b", spellings[4], "m")), "a") { true }.providers.size)
        assertEquals("matched as anthropic, however it is spelled", setOf(Provider.anthropic.id), spellings.map { Provider("x", "x", it, "m").matchingPreset?.id }.toSet())
    }

    @Test fun nothingElseIsOnePlace() {
        val apart = listOf("https://api.anthropic.com/v1/messages", "http://api.anthropic.com/v1/messages", "https://api.anthropic.com.evil.example/v1/messages", "https://proxy.example/v1", "https://proxy.example/v1/messages", "https://proxy.example/v2/messages",
            "https://cloud-api.near.ai/v1/chat/completions", "https://cloud-api.near.ai/v1/messages", "https://api.anthropic.com/v1/chat/completions", "https://evil.example/api.anthropic.com")
        assertEquals(apart.size, apart.map(ProviderAccounts::placeKey).toSet().size); assertEquals(apart.size, apart.map(Provider::presetMatchKey).toSet().size)
        // the Keystore's own accounts did not move
        for (s in spellings) assertEquals("endpoint:" + s.lowercase().trimEnd('/'), ProviderAccounts.keyAccount(s))
        assertNotEquals(ProviderAccounts.keyAccount(spellings[0]), ProviderAccounts.keyAccount(spellings[4]))
    }

    /** protects: no "ready now" row titled by the provider beside its model's: a model id is what a row is for. */
    @Test fun aBlankModelIdIsNoReadyRow() {
        val p = Provider.anthropic.copy(model = "claude", equippedModels = listOf("", "claude"))
        assertEquals(listOf("claude"), WhereReadyRows.rows(listOf(p)).map { it.modelID }); assertEquals(emptyList<Equipped>(), WhereReadyRows.rows(listOf(Provider.anthropic.copy(equippedModels = listOf("")))))
    }

    /** protects: the key the replace question names is the one replaced; of two spellings of a place, the setup with a key. */
    @Test fun theSetupAskedAboutIsTheOneReplaced() {
        val bare = Provider("bare", "a", Provider.anthropic.endpoint, "m"); val full = Provider("full", "b", "https://api.anthropic.com/v1", "m"); val setups = listOf(bare, full)
        val credentials = ProviderCredentials(Keystore(tmp.newFolder(), InMemoryAesCipher()), { setups })
        assertEquals("no key anywhere: the one spelled the same", bare, credentials.setupAtPlace(bare.endpoint)); assertEquals(null, credentials.savedAtPlace(bare.endpoint))
        credentials.setCredential("full-key", "full"); assertEquals(full, credentials.setupAtPlace(bare.endpoint)); assertEquals("full-key", credentials.savedAtPlace(bare.endpoint))
        credentials.setCredential("bare-key", "bare"); assertEquals(bare, credentials.setupAtPlace(bare.endpoint)); assertEquals("bare-key", credentials.savedAtPlace(bare.endpoint))
    }

    /** protects: autodetect replacing a key changes the key only, at the app's own places too, and the model if one was picked. */
    @Test fun aReplacedKeyKeepsEveryExistingSetup() {
        for (p in Provider.known) {
            val mine = p.copy(id = "mine", name = "work", model = "of-mine", equippedModels = listOf("of-mine"), authHeaderName = "x-own", maxMessages = 7, omitSystemPrompt = true)
            assertEquals(p.name, mine.copy(requiresAPIKey = true), ProviderHealing.rekeyed(mine, p))
            val picked = ProviderHealing.rekeyed(mine, p.withModel("picked"), pickedModel = true)
            assertEquals(p.name, listOf("work", "picked", "x-own", 7), listOf(picked.name, picked.model, picked.authHeaderName, picked.maxMessages))
        }
    }
}
