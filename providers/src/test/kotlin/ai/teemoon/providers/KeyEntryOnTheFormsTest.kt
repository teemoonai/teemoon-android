// protects: a key goes only to its own provider, at each place one is entered: a provider's form and the card at send take their one key out of a text or
// nothing (2026-12-27: `OPENROUTER_API_KEY=… XAI_API_KEY=…` pasted in one provider's form was saved, and both keys went to it).
package ai.teemoon.providers

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyEntryOnTheFormsTest {
    private val two = "OPENROUTER_API_KEY=${HostKeyWire.OR1} XAI_API_KEY=${HostKeyWire.XAI}"
    private class Setups(vararg had: Provider, val keys: HashMap<String, String> = HashMap()) : AddEditProviderModel.Store {
        override var providers = had.toList(); override var currentProviderID: String? = null
        override fun credential(provider: Provider) = keys[provider.id].orEmpty()
        override fun credential(endpoint: String) = providers.firstOrNull { it.endpoint == endpoint }?.let { keys[it.id] }
        override fun addProvider(provider: Provider): String { providers += provider; return provider.id }
        override fun updateProvider(provider: Provider) { providers = providers.map { if (it.id == provider.id) provider else it } }
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey } }
    private val wire = HostKeyWire(HostKeyWire.allWork + ("integrate.api.nvidia.com" to 200))
    private fun form(p: Provider, s: Setups) = AddEditProviderModel(AddEditProviderModel.Mode.Add, initialPreset = p).also { it.store = s; it.probeCatalog = wire.catalog; it.loadInitialValues() }

    @Test fun twoKeysInAProvidersFormAreNeitherFilledNorSentNorSaved() = runBlocking {
        for (p in listOf(Provider.nvidia, Provider.fireworks)) for (how in listOf("chip", "keyboard", "typed")) {
            val s = Setups(); val f = form(p, s)
            when (how) { "chip" -> f.paste(two); "keyboard" -> f.enterKey(two); else -> for (n in 1..two.length) f.enterKey(two.take(n)) }
            if (how != "typed") assertEquals("$how: filled", "", f.apiKey)
            if (f.apiKey.isNotEmpty()) f.probe(userInitiated = true); assertFalse("${p.name}, $how", f.saveChecked()); assertFalse(f.save()); assertFalse(f.saveWithoutChecking()); if (how == "typed") assertNull(f.startingModelDoor())
            assertTrue("${p.name}, $how: saved", s.providers.isEmpty() && s.keys.isEmpty()); assertTrue("${p.name}, $how: sent ${wire.asked}", wire.asked.isEmpty()) }
    }

    @Test fun theOneKeyIsTakenOutOfItsText() = runBlocking {
        for (how in listOf("chip", "keyboard", "typed")) { val s = Setups(); val f = form(Provider.openRouter, s); val text = "export OPENROUTER_API_KEY=\"${HostKeyWire.OR1}\""
            when (how) { "chip" -> f.paste(text); "keyboard" -> f.enterKey(text); else -> for (n in 1..text.length) f.enterKey(text.take(n)) }
            assertTrue(how, f.saveChecked()); assertEquals(how, listOf(HostKeyWire.OR1), s.keys.values.toList()); assertEquals("$how: the name was sent along", setOf(HostKeyWire.OR1), wire.asked.map { it.key }.toSet()) }
        val f = form(Provider.grok, Setups()); f.paste(two); assertEquals("this provider's, of two", HostKeyWire.XAI, f.apiKey)
    }

    @Test fun aRefusalSaysWhatTheAppHasWordsForAndKeepsTheField() {
        val f = form(Provider.grok, Setups()); f.paste(HostKeyWire.XAI); f.paste(HostKeyWire.FW)
        assertEquals(HostKeyWire.XAI, f.apiKey); assertEquals("looks like a key for fireworks", f.keyRefusal?.line)
        f.paste(HostKeyWire.XAI + "\n" + HostKeyWire.XAI.replace("TEST", "ELSE")); assertEquals(KeyEntry.Why.SEVERAL, f.keyRefusal?.why); assertNull("no words for it yet", f.keyRefusal?.line)
        f.enterKey(f.apiKey + "1"); assertNull(f.keyRefusal)
    }

    /** A setup keeps the key it has when only its label changes, whatever the detector thinks of it; at another provider's address it is looked at again. */
    @Test fun aSavedKeyStaysAtItsOwnAddressOnly() = runBlocking {
        val mine = Provider.fireworks.copy(id = "mine"); val s = Setups(mine, keys = hashMapOf("mine" to HostKeyWire.NEAR))
        fun edit() = AddEditProviderModel(AddEditProviderModel.Mode.Edit(mine)).also { it.store = s; it.probeCatalog = wire.catalog; it.loadInitialValues() }
        assertTrue(edit().also { it.name = "work" }.save()); assertEquals("work", s.providers.single().name)
        assertFalse(edit().also { it.endpointHost = EndpointScheme.split(Provider.grok.endpoint).second }.save()); assertEquals(mine.endpoint, s.providers.single().endpoint)
        s.keys["mine"] = two; assertFalse("a stored text that is not one key", edit().save())
    }

    @Test fun aServerOfTheUsersOwnTakesOneWord() = runBlocking {
        val s = Setups(); val f = AddEditProviderModel(AddEditProviderModel.Mode.Add, startsCustom = true, customStart = AddEditProviderModel.CustomStart.CLOUD_KEY).also { it.store = s; it.probeCatalog = HostKeyWire(mapOf("llm.example.org" to 200)).catalog; it.loadInitialValues() }
        f.endpointEdited("llm.example.org/v1"); f.name = "x"; f.model = "m"; f.paste("MY_TOKEN=user:pass/word=="); assertEquals("user:pass/word==", f.apiKey); f.paste(two); assertEquals("user:pass/word==", f.apiKey)
        assertTrue(f.saveChecked()); assertEquals("user:pass/word==", s.keys.values.single())
    }

    @Test fun theCardAtSendTakesItsProvidersOneKey() = runBlocking {
        for (p in listOf(Provider.nvidia, Provider.fireworks)) { val store = KeyFixModelTest.Store(p.id); val m = KeyFixModel(KeyFixModel.Kind.REJECTED, p, wire.catalog)
            m.paste(two); assertEquals("", m.key); assertEquals(1, m.rejections); m.key = two; assertFalse(p.name, m.save(store)); assertTrue(store.keys.isEmpty()) }
        assertTrue("sent: ${wire.asked}", wire.asked.isEmpty())
        val store = KeyFixModelTest.Store(); val m = KeyFixModel(KeyFixModel.Kind.REJECTED, Provider.fireworks, wire.catalog); m.enter("FIREWORKS_API_KEY='${HostKeyWire.FW}'\nPORT=80"); assertEquals(HostKeyWire.FW, m.key)
        assertTrue(m.save(store)); assertEquals(HostKeyWire.FW, store.keys.values.single())
    }
}
