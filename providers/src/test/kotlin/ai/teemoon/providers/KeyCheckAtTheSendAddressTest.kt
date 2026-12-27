// protects: "connected" means the key was right (the security review of the send path, 2026-12-23; iOS port pending (1.2.2)). A server whose
// model list is open to anyone says nothing about a key, so a typed key is tried at the address messages go to: a 401, or a 400, 403 or
// 422 whose body names the key as wrong, refuses it; any other 403 is "couldn't check"; everything else leaves the list's answer.
package ai.teemoon.providers

import ai.teemoon.providers.AddEditProviderModel.ConnState
import ai.teemoon.providers.AddEditProviderModel.CustomStart
import ai.teemoon.providers.AddEditProviderModel.Mode
import ai.teemoon.providers.EndpointModelCatalog.FailureKind
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyCheckAtTheSendAddressTest {
    private class Store : AddEditProviderModel.Store {
        override var providers: List<Provider> = emptyList()
        override var currentProviderID: String? = null
        val keys = HashMap<String, String>()
        override fun credential(provider: Provider) = keys[provider.id] ?: ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) {}
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey }
    }

    private val rows = EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("m1", "m1", "", "")))
    private val namesTheKey = """{"error":{"message":"Incorrect API key provided: bad","code":"invalid_api_key"}}"""
    private val namesTheModel = """{"error":{"message":"you must provide a model parameter","type":"invalid_request_error"}}"""

    /** What the send address says to `{}`: a status and a body, or no answer. */
    private data class Says(val status: Int?, val body: String = "{}")
    private inner class Box(var says: Says, val kind: LocalServerKind = LocalServerKind.UNKNOWN, var list: EndpointModelCatalog.ProbeResult = rows) {
        val posts = ArrayList<Pair<String, Map<String, String>>>()
        val catalog = HostKeyWire(emptyMap()).catalog.copy(
            detectKind = { kind }, listOllama = { list }, listLMStudio = { list }, liveCatalog = { _, _, _, _ -> list }, checkModels = { _, _, _ -> list },
            askServer = { _, _, known, header -> ServerApi.Answer(known ?: Provider.WireFormat.OPENAI_CHAT, header, list) },
            checkWireKey = { url, headers -> posts += url to headers; (says.status ?: throw IOException("no answer")) to says.body.toByteArray() })
        fun form(address: String, start: CustomStart, key: String = "bad") = AddEditProviderModel(Mode.Add, startsCustom = true, customStart = start).apply {
            store = Store(); probeCatalog = catalog; loadInitialValues(); endpointEdited(address); if (key.isNotEmpty()) enterKey(key); name = "x"; model = "m1" }
    }
    private val AddEditProviderModel.saved get() = (store as Store).providers

    private val refuses get() = listOf(Says(401), Says(400, namesTheKey), Says(403, namesTheKey), Says(422, namesTheKey))
    private val unsure get() = listOf(Says(403), Says(403, namesTheModel), Says(403, "<html>forbidden</html>"))
    private val leaves get() = listOf(Says(200), Says(400), Says(400, namesTheModel), Says(422, namesTheModel), Says(404), Says(429), Says(500, namesTheKey), Says(307), Says(null))

    private fun holds(address: String, start: CustomStart, kind: LocalServerKind = LocalServerKind.UNKNOWN) = runBlocking {
        for (connectFirst in listOf(true, false)) {
            for (says in refuses) Box(says, kind).let { box ->
                val f = box.form(address, start)
                if (connectFirst) { f.probe(userInitiated = true); assertEquals("$says: connect", ConnState.Failed(FailureKind.UNAUTHORIZED), f.conn) }
                assertFalse("$says: a wrong key was saved", f.saveChecked()); assertTrue("$says", f.saved.isEmpty() && f.keyRefused)
                assertFalse("$says: saved unchecked", f.saveWithoutChecking())
                assertTrue("$says: ${box.posts}", box.posts.isNotEmpty() && box.posts.all { it == "${f.savedEndpoint}" to mapOf("Authorization" to "Bearer bad") })
            }
            for (says in unsure) Box(says, kind).let { box ->
                val f = box.form(address, start)
                if (connectFirst) { f.probe(userInitiated = true); assertFalse("$says: said connected", f.conn == ConnState.Connected); assertTrue("$says: connect", f.couldNotCheckKey && f.canSaveUnchecked) }
                assertFalse("$says: saved as checked", f.saveChecked()); assertTrue(f.couldNotCheckKey); assertFalse("$says: said connected", f.conn == ConnState.Connected)
                assertTrue("$says: save without checking", f.saveWithoutChecking()); assertEquals("bad", (f.store as Store).keys.values.single())
            }
            for (says in leaves) Box(says, kind).let { box ->
                val f = box.form(address, start)
                if (connectFirst) { f.probe(userInitiated = true); assertEquals("$says: connect", ConnState.Connected, f.conn); assertFalse(f.couldNotCheckKey) }
                assertTrue("$says: the list's answer stands", f.saveChecked()); assertEquals(1, f.saved.size)
            }
        }
    }

    @Test fun aCustomServersKeyIsCheckedWhereMessagesGo() = holds("api.example.com/v1", CustomStart.CLOUD_KEY)

    /**
     * A computer at home, ollama and LM Studio included: their lists carry no key at all, so any typed one read as connected, and a program
     * known by name was saved with no check. The LAN and the tailnet alike.
     */
    @Test fun aHomeServersTypedKeyIsCheckedWhereMessagesGo() {
        for (kind in LocalServerKind.entries) for (address in listOf("192.168.1.20:8000/v1", "box.tailnet-name.ts.net/v1")) holds(address, CustomStart.COMPUTER, kind)
    }

    /** With no key typed nothing is asked that was not asked before, whatever the send address would say. */
    @Test fun aHomeServerWithNoKeyIsAskedNothingMore() = runBlocking {
        for (kind in LocalServerKind.entries) Box(Says(401), kind).let { box ->
            val f = box.form("192.168.1.20:8000/v1", CustomStart.COMPUTER, key = "")
            f.probe(userInitiated = true); assertEquals("$kind", ConnState.Connected, f.conn)
            assertTrue("$kind", f.saveChecked()); assertEquals("$kind", emptyList<Any>(), box.posts)
        }
    }

    /**
     * A key this address refused is not saved because the address says nothing the next time: not by a save, not by "connect" and then a
     * save, not by "save without checking". The send address saying it takes the key, another key, or another address, ends that.
     */
    @Test fun aRefusedKeyIsNotSavedWhenTheAddressFallsSilent() = runBlocking {
        val down = EndpointModelCatalog.ProbeResult.Failed(FailureKind.NOTHING_LISTENING)
        for ((address, start, kind) in listOf(Triple("api.example.com/v1", CustomStart.CLOUD_KEY, LocalServerKind.UNKNOWN), Triple("192.168.1.20:8000/v1", CustomStart.COMPUTER, LocalServerKind.UNKNOWN),
            Triple("192.168.1.20:11434/v1", CustomStart.COMPUTER, LocalServerKind.OLLAMA), Triple("192.168.1.20:1234/v1", CustomStart.COMPUTER, LocalServerKind.LM_STUDIO)))
            for (silence in listOf<(Box) -> Unit>({ it.says = Says(null) }, { it.says = Says(503) }, { it.says = Says(403) }, { it.says = Says(null); it.list = down })) for (connects in listOf(true, false)) {
                val box = Box(Says(401), kind); val f = box.form(address, start); val what = "$address $kind ${box.says} connects=$connects"
                f.probe(userInitiated = true); assertTrue(what, f.keyRefused)
                silence(box)
                if (connects) { f.probe(userInitiated = true); assertFalse("$what: said connected", f.conn == ConnState.Connected) }
                assertFalse("$what: saved", f.saveChecked()); assertFalse("$what: saved unchecked", f.saveWithoutChecking()); assertTrue(what, f.saved.isEmpty())
                // the same key typed again is the same key; another one is not
                f.enterKey("other"); f.enterKey("bad"); assertFalse(what, f.saveChecked() || f.saveWithoutChecking())
                f.enterKey("other"); assertTrue("$what: another key", f.saveChecked() || f.saveWithoutChecking()); assertEquals("other", (f.store as Store).keys.values.single())
            }
        val box = Box(Says(401)); val f = box.form("192.168.1.20:8000/v1", CustomStart.COMPUTER)
        assertFalse(f.saveChecked()); box.says = Says(400); assertTrue("the server takes it now", f.saveChecked())
        // the send-time card, for a server that is not at home
        val wire = Box(Says(401)); val card = KeyFixModel(KeyFixModel.Kind.REJECTED, Provider(id = "p", name = "gateway", endpoint = "https://api.example.com/v1/chat/completions", model = "m1"), wire.catalog).also { it.key = "bad" }
        val kept = ArrayList<String>()
        val cards = object : KeyFixModel.Store { override fun setCredential(apiKey: String, providerID: String) { kept += apiKey }; override val currentProviderID: String? = null; override fun stands(provider: Provider) = true; override fun activeKeyChanged() {} }
        assertFalse(card.save(cards))
        for (silence in listOf(Says(null) to rows, Says(403) to rows, Says(null) to down)) { wire.says = silence.first; wire.list = silence.second; assertFalse("$silence", card.save(cards)); assertTrue(card.rejected) }
        assertEquals(emptyList<String>(), kept)
        card.key = "other"; assertTrue(card.save(cards)); assertEquals(listOf("other"), kept)
    }

    /** The other doors to the same check: the send-time key card and "autodetect keys", whose open list never vouched for a key. */
    @Test fun theKeyCardAndAutodetectReadTheSameAnswer() = runBlocking {
        val place = Provider(id = "p", name = "gateway", endpoint = "https://api.example.com/v1/chat/completions", model = "m1")
        suspend fun check(says: Says) = SaveKeyProbe.check(place, "bad", Box(says).catalog)
        for (says in refuses) assertEquals("$says", AddEditProviderModel.SaveKeyCheck.REJECTED, check(says))
        for (says in unsure) assertEquals("$says", AddEditProviderModel.SaveKeyCheck.UNCHECKED, check(says))
        for (says in leaves) assertEquals("$says", AddEditProviderModel.SaveKeyCheck.ACCEPTED, check(says))
        for ((says, said) in refuses.map { it to AddKeysModel.Check.Rejected } + unsure.map { it to AddKeysModel.Check.CouldNotCheck } + leaves.map { it to AddKeysModel.Check.CouldNotCheck }) {
            val m = AddKeysModel(Box(says).catalog); m.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) {} }
            m.paste("HF_TOKEN=TESTtest01abcdef0123456789\n"); m.checkAll()
            assertEquals("$says", said, m.rows.single().check)
        }
    }

    /** The body reader is the model list's own: one rule for "this body says the key is wrong". */
    @Test fun theBodyIsReadAsTheModelListsIs() {
        for (body in listOf(namesTheKey, namesTheModel, "{}", "")) assertEquals(body, EndpointModelCatalog.failureKind(400, body.toByteArray()) == FailureKind.UNAUTHORIZED,
            runBlocking { SaveKeyProbe.wireKeyCheck("https://api.example.com/v1", Provider.WireFormat.OPENAI_CHAT, "bad", null, Box(Says(400, body)).catalog) } == AddEditProviderModel.SaveKeyCheck.REJECTED)
    }
}
