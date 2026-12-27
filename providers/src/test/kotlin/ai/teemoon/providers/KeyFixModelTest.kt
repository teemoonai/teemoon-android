// ports: teemoonTests/KeyFixTests.swift @ iOS port pending (1.3)
// ports: teemoonTests/ModelStarsTests.swift @ iOS port pending (1.3)
//
//  F1 + F2. A key the provider rejects at send (401/403) gets a fix-it card in the transcript under the unsent
// message: key field, key page, "save and send". No key saved at all: the same card as a panel over the
// composer (it replaces the "no api key" alert and the jump to the key form), plus "send with something else".
// The message is kept; the card saves the key through the shipped save check and the chat resends.
// And E2: the browser's star IS the shipped equipped set.
package ai.teemoon.providers

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyFixModelTest {
    private val fireworks = Provider.fireworks

    class Store(override val currentProviderID: String? = Provider.fireworks.id) : KeyFixModel.Store {
        val keys = HashMap<String, String>()
        var reattests = 0
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey }
        override fun activeKeyChanged() { reattests += 1 }
        var moved = false
        override fun stands(provider: Provider) = !moved
    }

    private fun kind(status: Int?, fromProvider: Boolean = true, provider: Provider? = fireworks, hasKey: Boolean = true) =
        KeyFixModel.kind(failed = true, fromProvider = fromProvider, httpStatus = status, provider = provider, hasKey = hasKey)

    /** protects: a key goes only to the address it was typed for. The setup was moved in its form while the check ran: the key was stored under the new address. */
    @Test fun aKeyIsNotStoredForASetupThatMovedMeanwhile() = kotlinx.coroutines.runBlocking {
        val store = Store(); val m = KeyFixModel(KeyFixModel.Kind.REJECTED, fireworks, HostKeyWire(HostKeyWire.allWork).catalog)
        m.key = "fw_key_0123456789"; store.moved = true
        assertFalse(m.save(store)); assertTrue(store.keys.isEmpty())
        store.moved = false
        assertTrue(m.save(store)); assertEquals("fw_key_0123456789", store.keys[fireworks.id])
    }

    @Test fun aRejectedSavedKeyIsTheRejectedCard() {
        assertEquals(KeyFixModel.Kind.REJECTED, kind(401))
        assertEquals(KeyFixModel.Kind.REJECTED, kind(403))
    }

    @Test fun otherFailuresAreNotAKeyFix() {
        assertNull("402 is credit", kind(402))
        assertNull(kind(500))
        assertNull(kind(null))
        assertNull("web search's key is its own screen's", kind(401, fromProvider = false))
        assertNull(KeyFixModel.kind(failed = false, fromProvider = true, httpStatus = 401, provider = fireworks, hasKey = true))
        val home = Provider(id = "home", name = "home", endpoint = "http://192.168.1.20:11434/v1/chat/completions", model = "gemma")
        assertNull("a computer's key is not a cloud key", kind(401, provider = home))
    }

    @Test fun aRefusedKeylessSendIsTheMissingCard() {
        assertEquals(KeyFixModel.Kind.MISSING, kind(null, hasKey = false))
    }

    @Test fun theCardsSayWhatHappened() {
        val rejected = KeyFixModel(KeyFixModel.Kind.REJECTED, fireworks, HostKeyWire(emptyMap()).catalog)
        assertEquals("fireworks rejected your saved key", rejected.title)
        assertEquals("your message got no reply. paste a working key and teemoon sends it again.", rejected.body)
        assertFalse(rejected.offersSomethingElse)
        val missing = KeyFixModel(KeyFixModel.Kind.MISSING, fireworks, HostKeyWire(emptyMap()).catalog)
        assertEquals("no key saved for fireworks", missing.title)
        assertEquals("your message is kept. add a key and teemoon sends it.", missing.body)
        assertTrue(missing.offersSomethingElse)
        assertEquals(fireworks.consoleURL, missing.keyPage)
        assertEquals("get fireworks api key", missing.keyPageLabel)
        assertEquals(KeyTrustLine.text("api.fireworks.ai"), missing.trustLine)
        assertEquals("encrypted by the Android keystore. sent only to api.fireworks.ai.", missing.trustLine)
    }

    @Test fun aWorkingKeyIsSavedOnceCheckedWithThisProviderOnly() = runBlocking {
        val wire = HostKeyWire(mapOf("api.fireworks.ai" to 200)); val store = Store()
        val model = KeyFixModel(KeyFixModel.Kind.REJECTED, fireworks, wire.catalog)
        model.key = "  fw_NEWtestTESTtest0123456789ab\n"
        assertTrue(model.save(store))
        assertEquals("fw_NEWtestTESTtest0123456789ab", store.keys[fireworks.id])
        assertEquals(listOf(HostKeyWire.Asked("api.fireworks.ai", "/inference/v1/models", "fw_NEWtestTESTtest0123456789ab")), wire.asked)
        assertEquals("the active setup asks again with the new key", 1, store.reattests)
        assertEquals(1, model.saves)
    }

    @Test fun aRejectedKeyIsNotSavedAndTheCardSaysSo() = runBlocking {
        val store = Store().also { it.keys[fireworks.id] = "fw_OLDtestTESTtest0123456789ab" }
        val model = KeyFixModel(KeyFixModel.Kind.REJECTED, fireworks, HostKeyWire(mapOf("api.fireworks.ai" to 401)).catalog)
        model.key = "fw_BADtestTESTtest0123456789ab"
        assertFalse(model.save(store))
        assertTrue(model.rejected)
        assertEquals(1, model.rejections)
        assertEquals("fireworks rejected this key", model.rejectedLine)
        assertEquals("fw_OLDtestTESTtest0123456789ab", store.keys[fireworks.id])
        model.key = "fw_NEXTtestTESTtest0123456789a"
        assertFalse("typing is the fix", model.rejected)
    }

    @Test fun offlineSavesAsTyped() = runBlocking {
        val store = Store()
        val model = KeyFixModel(KeyFixModel.Kind.MISSING, fireworks, HostKeyWire(emptyMap()).catalog)
        model.key = "fw_NEWtestTESTtest0123456789ab"
        assertTrue(model.save(store))
        assertEquals("fw_NEWtestTESTtest0123456789ab", store.keys[fireworks.id])
    }

    /** protects: a tap that did nothing says so: the keystore refused the key, which stays in the field for the next tap (2026-12-27). */
    @Test fun aKeystoreThatRefusesIsSaid() = runBlocking {
        var refuses = true; val kept = Store()
        val store = object : KeyFixModel.Store by kept { override fun setCredential(apiKey: String, providerID: String) { if (refuses) throw KeystoreException.SaveFailed(IllegalStateException("x")) else kept.setCredential(apiKey, providerID) } }
        val m = KeyFixModel(KeyFixModel.Kind.REJECTED, fireworks, HostKeyWire(HostKeyWire.allWork).catalog); m.enter(HostKeyWire.FW)
        assertFalse(m.save(store)); assertTrue(m.notStored); assertEquals(HostKeyWire.FW, m.key); assertEquals(0, m.saves)
        m.dismissNotStored(); refuses = false; assertTrue(m.save(store)); assertFalse(m.notStored); assertEquals(HostKeyWire.FW, kept.keys.values.single())
    }

    @Test fun anEmptyFieldSendsNothing() = runBlocking {
        val wire = HostKeyWire(mapOf("api.fireworks.ai" to 200))
        val model = KeyFixModel(KeyFixModel.Kind.MISSING, fireworks, wire.catalog)
        model.key = "   "
        assertFalse(model.canSave)
        assertFalse(model.save(Store()))
        assertTrue(wire.asked.isEmpty())
    }

    @Test fun braveAnswersAndNvidiaAreSavedUncheckedAsTheirFormSavesThem() = runBlocking {
        for (p in listOf(Provider.braveAnswers, Provider.nvidia)) {
            val wire = HostKeyWire(mapOf("api.search.brave.com" to 401, "integrate.api.nvidia.com" to 401))
            val model = KeyFixModel(KeyFixModel.Kind.MISSING, p, wire.catalog)
            model.key = if (p == Provider.nvidia) "nvapi-TEST_test-0123456789abcdefghijklmnop" else "BSATESTtestTESTtest0123456789a"
            assertTrue(p.name, model.save(Store(currentProviderID = null)))
            assertTrue("${p.name}: no check can say this key is wrong", wire.asked.isEmpty())
        }
    }
}

class ModelStarsTest {
    private val provider = Provider(id = "fw-setup", name = "fireworks", endpoint = "https://api.fireworks.ai/inference/v1", model = "glm-5")
        .equipping("kimi-k2").equipping("glm-5")

    @Test fun aRowIsStarredWhenItsModelIsEquipped() {
        assertTrue(ModelStars.isStarred("glm-5", provider))
        assertTrue(ModelStars.isStarred("kimi-k2", provider))
        assertFalse(ModelStars.isStarred("qwen3", provider))
    }

    @Test fun starringAddsWithoutSwitchingTheModelInUse() {
        val starred = ModelStars.toggled("qwen3", provider)
        assertTrue("qwen3" in starred.equipped)
        assertEquals("glm-5", starred.model)
    }

    @Test fun unstarringRemovesAnotherModel() {
        val unstarred = ModelStars.toggled("kimi-k2", provider)
        assertFalse("kimi-k2" in unstarred.equipped)
        assertEquals("glm-5", unstarred.model)
    }

    @Test fun theModelInUseStaysStarred() {
        assertFalse(ModelStars.canToggle("glm-5", provider))
        assertEquals(provider, ModelStars.toggled("glm-5", provider))
        assertEquals("the model in use stays starred", KeyAddCopy.IN_USE_STAYS)
    }

    @Test fun onlyStarringTicks() {
        assertTrue(ModelStars.ticks(wasStarred = false, isStarred = true))
        assertFalse(ModelStars.ticks(wasStarred = true, isStarred = false))
    }

    @Test fun theHooksWriteThroughTheStoreAndReadItBack() {
        var providers = listOf(provider)
        val hooks = ModelStars.hooks(provider.id, { providers }, { p -> providers = providers.map { if (it.id == p.id) p else it } })
        assertFalse(hooks.isStarred("qwen3"))
        hooks.toggle("qwen3")
        assertTrue(hooks.isStarred("qwen3"))
        assertEquals("glm-5", providers.first().model)
        hooks.toggle("qwen3")
        assertFalse(hooks.isStarred("qwen3"))
        assertFalse(hooks.canToggle("glm-5"))
        assertEquals("star the models you want to switch between.", KeyAddCopy.STAR_NOTE)
    }
}
