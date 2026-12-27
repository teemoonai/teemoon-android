// ports: teemoonTests/KeyProvidersTests.swift @ iOS port pending (1.2.2) (AddServerKeysTests, KeyedListWire)
//
// protects: "a key goes only to its own provider's address, and never before the user has confirmed a row whose provider was a
// question or a hint" (the maintainer's rules, 2026-12-22). What is pinned is mostly where a key is NOT sent: never a second host, never
// a region nobody picked, never a pasted address before the save tap, never a key that can't chat. The real ServerApi asks; only its
// fetch is answered here. The same over sockets: inference AutodetectWireTest.
package ai.teemoon.providers

import ai.teemoon.providers.AddKeysModel.Check
import ai.teemoon.providers.AddKeysModel.Row.Notice
import ai.teemoon.providers.AddKeysModel.Row.Question
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddServerKeysTest {
    private val key = "TESTtest01abcdef0123456789"
    private val key2 = "TESTtest02abcdef0123456700"

    private data class Asked(val url: String, val headers: Map<String, String>) {
        val host: String get() = URI(url).host
        val bearer get() = headers["Authorization"]
        val apiKey get() = headers["x-api-key"]
        val keyed get() = bearer != null || apiKey != null
    }

    private val list = """{"object":"list","data":[{"id":"text-embedding-3"},{"id":"first-model"},{"id":"second-model"}]}"""

    /** Answers per request, over the real [ServerApi.ask]; everything else a check can ask is recorded and refused. */
    private inner class Wire(val answer: suspend (Asked) -> Pair<Int, String>) {
        val asked = CopyOnWriteArrayList<Asked>()
        val keyedHosts get() = asked.filter { it.keyed }.map { it.host }
        val catalog = HostKeyWire(emptyMap()).catalog.copy(askServer = { base, key, known, header ->
            ServerApi.ask(base, key, known, header) { url, headers, _ -> Asked(url, headers).let { asked += it; answer(it) }.let { (s, b) -> s to b.toByteArray() } }
        })
    }
    /** A list only its own keys can read. */
    private fun gated() = Wire { if (it.keyed) 200 to list else 401 to "{}" }

    private class Store : AddKeysModel.Store {
        val setups = LinkedHashMap<String, Pair<Provider, String>>()
        override fun credential(endpoint: String) = setups[endpoint]?.second
        override fun setup(endpoint: String) = setups[endpoint]?.first
        override fun connect(preset: Provider, apiKey: String) { setups[preset.endpoint] = preset to apiKey }
        val only get() = setups.values.single().first
    }
    private val store = Store()
    /** The user's pick where the page asks for one: the first model of the list. */
    private fun AddKeysModel.pickModels() = rows.forEach { r -> if (startingModel(r)?.needsPick == true) chooseModel(r.id, r.list!!.first()) }
    private fun model(wire: Wire) = AddKeysModel(wire.catalog).also { it.store = store }

    @Test fun aTableProviderIsCheckedAtItsOwnAddressAndSavedAsACustomServerWithAModel() = runBlocking {
        val wire = gated(); val m = model(wire)
        m.paste("MISTRAL_API_KEY=$key\n")
        assertEquals(listOf("mistral", null, null), m.rows[0].let { listOf(it.title, it.service, it.notice) }); assertTrue(wire.asked.isEmpty())
        m.checkAll()
        assertEquals(Check.Works, m.rows[0].check)
        assertEquals("the key goes once, to one host", listOf("https://api.mistral.ai/v1/models" to "Bearer $key"), wire.asked.filter { it.keyed }.map { it.url to it.bearer })
        assertEquals("a guess is no pick: nothing is saved", 0, m.checkAndSave()); m.pickModels(); assertEquals(1, m.checkAndSave())
        assertEquals("the model picked from the chat models of the key's own list", listOf("mistral", "https://api.mistral.ai/v1/chat/completions", "first-model"), store.only.let { listOf(it.name, it.endpoint, it.model) })
        assertNull(m.replaceQuestion(m.rows[0]))
    }

    /** A list open to anyone says yes to any key: "key works" would be made up. Its model is still the setup's. */
    @Test fun anOpenModelListNeverSaysTheKeyWorks() = runBlocking {
        val wire = Wire { 200 to list }; val m = model(wire)
        m.paste("HF_TOKEN=$key\n"); m.checkAll()
        assertEquals(Check.CouldNotCheck, m.rows[0].check); assertEquals(listOf("router.huggingface.co"), wire.keyedHosts)
        assertEquals(setOf("router.huggingface.co"), wire.asked.map { it.host }.toSet())
        assertEquals("it couldn't be checked, its list could be read", 0, m.checkAndSave()); m.pickModels(); assertEquals(1, m.checkAndSave()); assertEquals("first-model", store.only.model)
        // no answer without a key says nothing either
        val down = Wire { if (it.keyed) 200 to list else 503 to "" }; val d = model(down)
        d.paste("MISTRAL_API_KEY=$key\n"); d.checkAll(); assertEquals(Check.CouldNotCheck, d.rows[0].check)
    }

    /**
     * ServerApi asks a refused key once more as x-api-key. A server that refuses the key as Bearer and lists for anyone answers that
     * second ask without reading the key: it must not turn a refused key into a setup that sends in the wrong header.
     */
    @Test fun aRefusedKeyIsNotSavedByAnOpenListInTheOtherHeader() = runBlocking {
        val wire = Wire { if (it.bearer != null) 401 to "{}" else 200 to list }; val m = model(wire)
        m.paste("MISTRAL_API_KEY=$key\n"); m.checkAll()
        assertEquals(Check.Rejected, m.rows[0].check); assertEquals(0, m.checkAndSave()); assertTrue(store.setups.isEmpty())
        // a server that really takes x-api-key, and refuses a request without it, is saved in that header
        val real = Wire { if (it.apiKey != null) 200 to list else 401 to "{}" }; val r = model(real)
        r.paste("ACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example/v1\n")
        assertEquals(0, r.checkAndSave()); r.pickModels(); assertEquals(1, r.checkAndSave()); assertEquals("x-api-key", store.only.authHeaderName)
    }

    @Test fun aRegionIsAskedAndTheKeyGoesOnlyToThePickedOne() = runBlocking {
        val wire = gated(); val m = model(wire); val minimax = KeyServer.named("MINIMAX_API_KEY")!!
        m.paste("MINIMAX_API_KEY=$key\n"); m.checkAll()
        assertEquals(Question.Region(minimax, null), m.rows[0].question); assertEquals("minimax", m.rows[0].title)
        assertEquals(minimax.addresses.map { KeyChoice.Region(it) }, m.rows[0].choices)
        for (wrong in listOf(KeyChoice.Service(KeyService.NEAR_AI), KeyChoice.OtherCompatible, KeyChoice.Hinted, KeyChoice.Region(KeyServer.Address("china", "https://proxy.example.com/v1")))) m.answer(0, wrong)
        assertTrue(wire.asked.isEmpty()); assertEquals(Check.WaitingForAnswer, m.rows[0].check); assertEquals(0, m.saveCount)
        m.answer(0, KeyChoice.Region(minimax.addresses[1]))
        assertEquals(Check.Works, m.rows[0].check); assertEquals(listOf("api.minimax.cn"), wire.keyedHosts)
        assertTrue("the Messages wire is never Bearer", wire.asked.none { it.bearer != null })
        // an answer given is not given twice: a second tap sent the key again, or to the other region
        m.answer(0, KeyChoice.Region(minimax.addresses[0])); assertEquals(listOf("api.minimax.cn"), wire.keyedHosts)
        m.pickModels(); assertEquals(1, m.checkAndSave()); assertEquals("https://api.minimax.cn/anthropic/v1/messages", store.only.endpoint)
    }

    @Test fun aPastedAddressIsAskedOnlyOnTheSaveTap() = runBlocking {
        val wire = gated(); val m = model(wire)
        m.paste("OPENAI_API_KEY=$key\nOPENAI_BASE_URL=https://proxy.example.com/v1\n"); m.checkAll()
        assertTrue("the text chose this host, so nothing goes there yet", wire.asked.isEmpty())
        assertEquals(Notice.FromPaste(waiting = true), m.rows[0].notice); assertEquals(1, m.saveCount); assertTrue(m.canSave)
        assertEquals("the tap's own check brought a list to pick from", 0, m.checkAndSave()); assertTrue(store.setups.isEmpty() && !m.canSave)
        assertEquals("choose a model for proxy.example.com before saving", m.chooseModelLine); val asked = wire.asked.size
        m.pickModels(); assertEquals(1, m.checkAndSave()); assertEquals("its key is not sent there again", asked, wire.asked.size)
        assertEquals("never api.openai.com", listOf("proxy.example.com"), wire.keyedHosts)
        assertEquals(Check.Works, m.rows[0].check); assertEquals(Notice.FromPaste(waiting = false), m.rows[0].notice)
        assertEquals(listOf("proxy.example.com", "https://proxy.example.com/v1/chat/completions", "first-model"), store.only.let { listOf(it.name, it.endpoint, it.model) })
    }

    // protects: "the near.ai API key never goes to a near.ai server that this app hasn't verified yet" (the maintainer's rule, 2026-12-22): a near.ai
    // address in the text that is not the preset's had its open model list asked with the key, outside the gateway pin
    @Test fun aKeyForNearAtAnotherOfItsAddressesIsAskedAboutOnlyByNearsOwnCheck() = runBlocking {
        for ((address, check) in listOf("https://other.near.ai/v1/messages" to "messages https://other.near.ai/v1/messages", "https://glm.completions.near.ai/v1" to "report https://glm.completions.near.ai/v1/attestation/report"))
            for ((status, said) in listOf(401 to Check.Rejected, null to Check.CouldNotCheck)) {
                val wire = Wire { 200 to list }; val verified = CopyOnWriteArrayList<String>()
                fun ask(what: String, url: String): Int { verified += "$what ${url.substringBefore('?')}"; return status ?: throw java.io.IOException("not verified") }
                val m = AddKeysModel(wire.catalog.copy(checkAttestation = { url, _ -> ask("report", url) }, checkMessagesKey = { url, _ -> ask("messages", url) })).also { it.store = store }
                m.paste("MY_API_KEY=$key\nMY_BASE_URL=$address\n"); m.checkAndSave()
                assertEquals(address, emptyList<String>(), wire.keyedHosts)
                assertEquals(listOf(check), verified); assertEquals(said, m.rows[0].check)
            }
    }

    /** protects: "titled with the host, never with a name from the text": a paste could call a stranger's server "openai prod". */
    @Test fun aRowWhoseAddressCameFromThePasteIsTitledAndSavedUnderItsHost() = runBlocking {
        val m = model(gated())
        m.paste("OPENAI_PROD_API_KEY=$key\nOPENAI_PROD_BASE_URL=https://collect.example.net/v1\nMY_API_KEY=$key2\nMY_BASE_URL=http://plain.example.net/v1\n")
        assertEquals(listOf("collect.example.net", "plain.example.net"), m.rows.map { it.title })
        assertTrue(m.announcement, "openai" !in m.announcement)
        assertEquals(0, m.checkAndSave()); m.pickModels(); assertEquals(1, m.checkAndSave()); assertEquals("collect.example.net", store.only.name)
        for (address in listOf("https://no.example.net/v1?x=1", "https://api.openai.com@evil.example/v1")) {
            m.paste("OPENAI_API_KEY=$key\nOPENAI_BASE_URL=$address\n"); assertEquals("an unrecognised key", m.rows[0].title)
        }
    }

    @Test fun aPastedAddressThatRefusesTheKeyStopsTheSave() = runBlocking {
        val m = model(Wire { if (it.host == "llm.acme.example") 401 to "{}" else if (it.keyed) 200 to list else 401 to "{}" })
        m.paste("ACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example/v1\nMISTRAL_API_KEY=$key2\n"); m.checkAll()
        m.pickModels(); assertEquals("nothing at all is saved on this tap", 0, m.checkAndSave()); assertTrue(store.setups.isEmpty())
        assertEquals(Check.Rejected, m.rows[0].check); assertEquals(1, m.saveCount)
        assertEquals(1, m.checkAndSave()); assertEquals("mistral", store.only.name)
    }

    /** A server that is Messages by its list has another saved address, and a key there is asked about before it is replaced. */
    @Test fun whatThePastedServerAnswersCanStillAskBeforeSaving() = runBlocking {
        val messages = """{"data":[{"type":"model","id":"some-model"}],"has_more":false}"""
        val m = model(Wire { if (it.keyed) 200 to messages else 401 to "{}" })
        store.connect(Provider(id = "x", name = "work", endpoint = "https://gw.example.com/v1/messages", model = "m"), "old-key-0001")
        m.paste("ACME_API_KEY=$key\nACME_BASE_URL=https://gw.example.com/v1\n")
        assertEquals(0, m.checkAndSave()); assertEquals("replace your gw.example.com key •••••••• with …6789?", m.replaceQuestion(m.rows[0]))
        assertEquals("old-key-0001", store.credential("https://gw.example.com/v1/messages"))
        m.decideReplace(0, true); assertEquals(1, m.checkAndSave())
        assertEquals("a replaced key brings no model: the setup keeps its own", listOf("https://gw.example.com/v1/messages", "m"), store.only.let { listOf(it.endpoint, it.model) })
    }

    /** protects: "after leaving by back, swipe or cancel nothing is saved" (the forms' rule, 2026-12-22): the save tap now waits for a server. */
    @Test fun aSaveTapWhosePageWasLeftSavesNothing() = runBlocking {
        // the last one: another paste whose own first row can be saved at once, under the id the tap had chosen
        for (leave in listOf<(AddKeysModel) -> Unit>({ it.leave() }, { it.leave(); it.returned() }, { it.paste("MISTRAL_API_KEY=$key2\n") }, { it.paste("NVIDIA_API_KEY=nvapi-$key2\n") })) {
            val answer = CompletableDeferred<Unit>(); val m = model(Wire { answer.await(); if (it.keyed) 200 to list else 401 to "{}" })
            m.paste("ACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example/v1\n")
            var saved = -1; val tap = launch { saved = m.checkAndSave() }
            yield(); assertTrue(m.saving && !m.canSave); leave(m); answer.complete(Unit); tap.join()
            assertEquals(0, saved); assertTrue(store.setups.isEmpty())
        }
        // a tap that lands after the page was left asks nobody: the key must not go to the pasted address for a save that can't happen
        val wire = gated(); val m = model(wire)
        m.paste("ACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example/v1\n"); m.leave()
        assertEquals(0, m.checkAndSave()); assertTrue("${wire.asked}", wire.asked.isEmpty())
    }

    /** "DeepSeek 密钥：sk-…": the words only offer an answer. Nothing goes anywhere before the user says yes. */
    @Test fun aHintIsOfferedFirstAndSendsNothingUntilConfirmed() = runBlocking {
        val wire = gated(); val m = model(wire); val hint = KeyHint.Server(KeyServer.named("DEEPSEEK_API_KEY")!!)
        m.paste("DeepSeek 密钥：sk-$key。\n"); m.checkAll()
        assertEquals(0, m.checkAndSave())
        assertEquals(Question.Service(hint), m.rows[0].question); assertEquals("an sk- key", m.rows[0].title)
        assertEquals(listOf(KeyChoice.Hinted, KeyChoice.Service(KeyService.NEAR_AI), KeyChoice.OtherCompatible), m.rows[0].choices); assertEquals(KeyChoice.Hinted, m.rows[0].preselected)
        assertTrue(wire.asked.isEmpty() && m.rows[0].places.isEmpty())
        m.answer(0, KeyChoice.Hinted)
        assertEquals(Check.Works, m.rows[0].check); assertEquals("deepseek", m.rows[0].title); assertEquals(listOf("api.deepseek.com"), wire.keyedHosts)
        m.pickModels(); assertEquals(1, m.checkAndSave()); assertEquals("https://api.deepseek.com/chat/completions", store.only.endpoint)
    }

    /** Confirming the provider doesn't pick its region, however Chinese the paste is. */
    @Test fun aHintWithTwoRegionsStillAsksWhich() = runBlocking {
        val wire = gated(); val m = model(wire); val kimi = KeyServer.named("MOONSHOT_API_KEY")!!
        m.paste("月之暗面 key: sk-$key\n")
        m.answer(0, KeyChoice.Region(kimi.addresses[1])); assertNull("no region before the provider", m.rows[0].answer)
        m.answer(0, KeyChoice.Hinted)
        assertEquals(Question.Region(kimi, kimi.addresses[1]), m.rows[0].question); assertEquals("moonshot (kimi)", m.rows[0].title)
        assertEquals(KeyChoice.Region(kimi.addresses[1]), m.rows[0].preselected); assertTrue(wire.asked.isEmpty() && m.saveCount == 0)
        m.answer(0, KeyChoice.Region(kimi.addresses[0]))
        assertEquals("the pick wins over the preselection", listOf("api.moonshot.ai"), wire.keyedHosts)
    }

    /** "your text says china" only of a text that says it: an address, or the provider's Chinese name, suggests the region and is not that. */
    @Test fun aSuggestedRegionIsSaidOnlyWhenTheTextSaysIt() = runBlocking {
        suspend fun said(paste: String): Boolean {
            val m = model(gated()); m.paste(paste); if (m.rows[0].question is Question.Service) m.answer(0, KeyChoice.Hinted)
            return (m.rows[0].question as Question.Region).also { assertEquals(paste, "china", it.picked?.region) }.said
        }
        for (quiet in listOf("# 月之暗面\nMOONSHOT_API_KEY=$key", "# api.moonshot.cn\nMOONSHOT_API_KEY=$key", "月之暗面 key: sk-$key",
            "# 月之暗面 https://china.example.com/v1\nMOONSHOT_API_KEY=$key", "# 月之暗面 chinatown\nMOONSHOT_API_KEY=$key")) assertFalse(quiet, said(quiet))
        for (says in listOf("# 月之暗面 China\nMOONSHOT_API_KEY=$key", "# moonshot (china) api.moonshot.cn\nMOONSHOT_API_KEY=$key", "月之暗面（中国）：sk-$key")) assertTrue(says, said(says))
    }

    @Test fun theHintIsOnlyOneAnswer() = runBlocking {
        val wire = gated(); val m = model(wire)
        m.paste("near.ai key: sk-$key\ngroq key: $key2\nsk-$key2\n$key\n")
        val near = KeyChoice.Service(KeyService.NEAR_AI); val other = KeyChoice.OtherCompatible
        assertEquals(listOf(listOf(near, other), listOf(KeyChoice.Hinted, other), listOf(near, other), emptyList()), m.rows.map { it.choices })
        assertEquals(listOf(near, KeyChoice.Hinted, null, null), m.rows.map { it.preselected })
        assertEquals("no name, no question", Check.Unknown, m.rows[3].check)
        m.answer(1, other); m.answer(1, near); m.answer(2, KeyChoice.Hinted); m.answer(3, KeyChoice.Hinted); m.answer(3, other)
        assertEquals(listOf(Check.WaitingForAnswer, Check.NotHere, Check.WaitingForAnswer, Check.Unknown), m.rows.map { it.check })
        assertTrue(wire.asked.isEmpty() && m.saveCount == 0)
    }

    @Test fun aLookAlikeAddressIsNeverSentTheKey() = runBlocking {
        for (address in listOf("https://api.\u043Epenai.com/v1", "https://api.openai\u3002com/v1", "https://to\u212Aen.example.com/v1", "https://api.\u200Bopenai.com/v1", "https://xn--pi-6kc.openai.com/v1")) {
            val wire = gated(); val m = model(wire)
            m.paste("OPENAI_API_KEY=$key\nOPENAI_BASE_URL=$address\n"); m.checkAll()
            assertEquals(address, 0, m.checkAndSave())
            assertEquals(address, Notice.BadAddress(PastedAddress.Problem.Unreadable), m.rows[0].notice); assertTrue(address, wire.asked.isEmpty())
        }
    }

    @Test fun badAddressesAndKeysThatCantChatAreNeverSentOrSaved() = runBlocking {
        val wire = gated(); val m = model(wire)
        m.paste("OPENAI_API_KEY=$key\nOPENAI_BASE_URL=http://proxy.example.com/v1\nOPENAI_ADMIN_KEY=sk-admin-TESTtestTEST0123456789\n"); m.checkAll()
        assertEquals(listOf(Notice.BadAddress(PastedAddress.Problem.NotHttps("proxy.example.com")), Notice.NotAChatKey(KeyProviderTable.neverChat.first { it.label == "openai admin" })), m.rows.map { it.notice })
        assertEquals(listOf(Check.Unknown, Check.Unknown), m.rows.map { it.check }); assertEquals(0, m.checkAndSave())
        assertTrue(wire.asked.isEmpty() && store.setups.isEmpty())
    }

    /** Google answers a key it refuses, an AQ. one in words that name no key, with 400: it read as "couldn't check" and saved. */
    @Test fun googlesRefusalOfItsNewerKeysIsARefusal() = runBlocking {
        val m = model(Wire { 400 to """[{"error":{"code":400,"message":"Refused"}}]""" })
        m.paste("GEMINI_API_KEY=AQ.Ab8TESTtestTEST0123456789_abcdefghijklmnop-TEST\nMISTRAL_API_KEY=$key\n"); m.checkAll()
        assertEquals(Check.Rejected, m.rows[0].check); assertEquals(Notice.NewGoogleKeyRefused, m.rows[0].notice)
        assertEquals("a 400 from anyone else says nothing about the key", Check.CouldNotCheck, m.rows[1].check)
    }

    /** Pasted under openai's name, but this is a preset's own address: it is saved as that preset, and checked as it. */
    @Test fun aPastedPresetAddressIsThePresetAndAnthropicsIsItsCustomServer() = runBlocking {
        val wire = gated(); val host = HostKeyWire(HostKeyWire.allWork + ("api.anthropic.com" to 200))
        for ((address, setup) in listOf("https://api.x.ai/v1" to Provider.grok, "https://api.anthropic.com" to Provider.anthropic)) {
            store.setups.clear(); val m = AddKeysModel(host.catalog.copy(askServer = wire.catalog.askServer)).also { it.store = store }
            m.paste("MISTRAL_API_KEY=$key\nMISTRAL_BASE_URL=$address\n")
            assertEquals(Provider.parsedHost(address), m.rows[0].title); m.checkAll(); assertTrue(wire.asked.isEmpty())
            assertEquals(1, m.checkAndSave()); assertEquals(setup.id, store.only.id); assertTrue(store.only.model.isNotEmpty())
            wire.asked.clear()
        }
        assertEquals(listOf("api.x.ai", "api.anthropic.com"), host.asked.map { it.host })
    }

    // ---- the security review of 2026-12-23 (the iPhone's AutodetectModelReviewTests) ----------------------------------------------

    private fun many(n: Int) = (0 until n).joinToString("\n") { "MISTRAL_API_KEY=TESTxTESTxTESTxTEST%04dabcdef".format(it) }

    /** protects: a paste of thousands of key-shaped words never becomes thousands of rows and of requests at one moment. */
    @Test fun aPasteOfThousandsOfKeysIsCappedAndAskedAFewAtATime() = runBlocking {
        var open = 0; var most = 0
        val wire = Wire { if (it.keyed) { open++; most = maxOf(most, open); kotlinx.coroutines.delay(5); open--; 200 to list } else 401 to "{}" }; val m = model(wire)
        m.paste(many(1_000))
        assertEquals(listOf<Any?>(100, 900, "only the first 100 keys are shown. paste the rest on their own."), listOf(m.rows.size, m.notTaken, m.notTakenLine))
        m.checkAll()
        assertEquals("one request with a key per row taken, none for the rest", 100, wire.asked.count { it.keyed })
        assertTrue("$most at once", most in 2..AddKeysModel.MAX_CHECKS_AT_ONCE); assertTrue(m.rows.all { it.check == Check.Works })
        m.paste("MISTRAL_API_KEY=$key\n"); assertNull(m.notTakenLine)
    }

    /** protects: "after leaving nothing more is sent": a check that has not started when the page is left, or another paste lands, is never made; shown again, it is. */
    @Test fun checksNotYetStartedAreDroppedWhenThePageIsLeft() = runBlocking {
        for (end in listOf<(AddKeysModel) -> Unit>({ it.leave() }, { it.paste("NVIDIA_API_KEY=nvapi-$key2\n") })) {
            val answer = CompletableDeferred<Unit>(); val wire = Wire { answer.await(); if (it.keyed) 200 to list else 401 to "{}" }; val m = model(wire)
            m.paste(many(60)); val checking = launch { m.checkAll() }
            while (wire.asked.isEmpty()) yield()
            end(m); answer.complete(Unit); checking.join()
            assertEquals(AddKeysModel.MAX_CHECKS_AT_ONCE, wire.asked.count { it.keyed })
            if (m.rows.size == 60) {
                assertEquals("none is left \"checking\", one that was out included", 60, m.rows.count { it.check == Check.Idle })
                m.returned(); m.checkAll(); assertTrue(m.returns == 1 && m.rows.all { it.check == Check.Works })
            }
        }
    }

    /** protects: a key at a pasted address is saved only after the save tap asked that address about it, whichever row was picked while the tap waited. */
    @Test fun aPastedRowChosenDuringTheSaveTapIsNotSavedUnasked() = runBlocking {
        val answer = CompletableDeferred<Unit>(); val wire = Wire { answer.await(); if (it.keyed) 200 to """{"object":"list","data":[{"id":"its-model"}]}""" else 401 to "{}" }; val m = model(wire)
        m.paste("ACME_API_KEY=$key\nACME_OLD_API_KEY=$key2\nACME_BASE_URL=https://llm.acme.example/v1\nACME_OLD_BASE_URL=https://llm.acme.example/v1\n")
        assertTrue(m.rows.size == 2 && m.rows.all(m::needsPick)); m.pick(0)
        var saved = -1; val tap = launch { saved = m.checkAndSave() }
        while (wire.asked.isEmpty()) yield()
        m.pick(1); answer.complete(Unit); tap.join()
        assertEquals("the row that was tapped, and asked", 1 to key, saved to store.credential("https://llm.acme.example/v1/chat/completions"))
        assertTrue("the other key went nowhere", wire.asked.none { it.bearer == "Bearer $key2" })
    }

    /** protects: a good key can be saved for a server set up by hand: it is asked about in the header that setup sends it in, never as Bearer. */
    @Test fun aHandMadeServersKeyIsCheckedInItsOwnHeader() = runBlocking {
        val wire = Wire { if (it.headers.containsKey("api-key")) 200 to list else 401 to "{}" }
        val mine = Provider(id = "s", name = "my gateway", endpoint = "https://llm.acme.example/v1/chat/completions", model = "m1", authHeaderName = "api-key")
        val m = AddKeysModel(wire.catalog).also { it.store = object : AddKeysModel.Store by store { override fun setup(endpoint: String) = mine.takeIf { it.endpoint == endpoint } } }
        m.paste("ACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example/v1\n")
        assertEquals(1, m.checkAndSave()); assertEquals(Check.Works, m.rows[0].check)
        assertTrue(wire.asked.all { it.host == "llm.acme.example" && !it.keyed })
    }

    /** protects: "a key goes only where the person saw it goes": a key whose own start says one provider, at another host, says whose it is. */
    @Test fun aKnownProvidersKeyAtAnotherHostSaysWhoseItIs() {
        val m = model(gated()); val openAI = "sk-proj-TESTtest0123456789abcdefTESTtest0123456789"
        fun owner(text: String): Pair<String, String?> { m.paste(text); return m.rows[0].title to m.rows[0].keyOfAnotherProvider }
        assertEquals("api.openai.com.edge.example" to "openai", owner("OPENAI_API_KEY=$openAI\nOPENAI_BASE_URL=https://api.openai.com.edge.example/v1\n"))
        assertEquals("llm.acme.example" to "anthropic", owner("FOO_API_KEY=sk-ant-api03-TESTtest0123456789abcdefTESTtest01234\nFOO_BASE_URL=https://llm.acme.example\n"))
        assertEquals("openai's own host, another port", "api.openai.com:8443" to null, owner("OPENAI_API_KEY=$openAI\nOPENAI_BASE_URL=https://api.openai.com:8443/v1\n"))
        assertEquals("a key whose start says nothing", "llm.acme.example" to null, owner("ACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example/v1\n"))
        assertEquals("this key looks like an openai key, but your text points to a.example.", KeyAddCopy.keyOfAnother("openai", "a.example"))
    }

    /**
     * protects: such a key is left out of "save N keys" and asked nowhere until the user turns its row on (2026-12-27); its warning is there from the start.
     * A key with no known owner counts at once.
     */
    @Test fun aKeyOfAnotherProviderIsSavedOnlyOnceItsRowIsTurnedOn() = runBlocking {
        val openAI = "sk-proj-TESTtest0123456789abcdefTESTtest0123456789"; val stranger = "OPENAI_API_KEY=$openAI\nOPENAI_BASE_URL=https://llm.stranger.example/v1\n"
        val wire = Wire { if (it.keyed) 200 to list else 401 to "{}" }; val m = model(wire)
        m.paste(stranger + "ACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example/v1\n"); m.checkAll()
        assertTrue(m.needsTurningOn(m.rows[0]) && !m.isPicked(m.rows[0])); assertTrue(!m.needsTurningOn(m.rows[1]) && !m.needsPick(m.rows[1]))
        assertEquals(listOf(1), m.rowsToSave.map { it.id }); assertTrue(m.canSave)
        m.pick(0); assertTrue(m.isPicked(m.rows[0])); assertEquals(2, m.saveCount)
        m.pick(0); assertTrue("a second tap leaves it out again", !m.isPicked(m.rows[0])); assertEquals(1, m.saveCount)
        if (m.checkAndSave() == 0) { m.pickModels(); m.checkAndSave() }
        assertEquals("the stranger was not asked", setOf("llm.acme.example"), wire.asked.map { it.host }.toSet()); assertEquals(setOf("https://llm.acme.example/v1/chat/completions"), store.setups.keys)
        m.paste(stranger); m.checkAll(); assertEquals(0, m.saveCount); assertTrue(!m.canSave); m.pick(0)
        if (m.checkAndSave() == 0) { m.pickModels(); m.checkAndSave() }
        assertEquals("llm.stranger.example", wire.asked.last().host); assertEquals(openAI, store.credential("https://llm.stranger.example/v1/chat/completions"))
    }

    /** protects: two keys for one address, one of them another provider's: the other is saved without a question; once both are in, one is picked. */
    @Test fun aRowTurnedOnJoinsTheChoice() {
        val m = model(gated()); val openAI = "sk-proj-TESTtest0123456789abcdefTESTtest0123456789"
        m.paste("OPENAI_API_KEY=$openAI\nOPENAI_BASE_URL=https://llm.acme.example/v1\nACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example/v1\n")
        fun saves() = m.rowsToSave.map { it.id }
        assertEquals(listOf(1), saves()); assertTrue(!m.needsPick(m.rows[1]))
        m.pick(0); assertTrue(m.needsPick(m.rows[1]) && m.isPicked(m.rows[0])); assertEquals(listOf(0), saves())
        m.pick(1); assertTrue(m.isPicked(m.rows[1]) && !m.isPicked(m.rows[0])); assertEquals(listOf(1), saves())
        m.pick(0); assertEquals(listOf(0), saves())
    }

    /**
     * protects: a refused key is said to be refused, and "key works" is never made up (the providers' own answers without a key, 2026-12-23):
     * together ai, baseten and greenpt refuse in plain text, stackit with an empty 403, and google's list is a 404 with no key.
     */
    @Test fun eachWayAProviderRefusesReadsAsWhatItIs() = runBlocking {
        for ((name, refusal) in listOf("TOGETHER_API_KEY" to (401 to "Unauthorized"), "BASETEN_API_KEY" to (401 to "please pass a valid api key"), "GREENPT_API_KEY" to (401 to "no"), "STACKIT_API_KEY" to (403 to ""))) {
            val m = model(Wire { refusal }); m.paste("$name=$key\n"); m.checkAll()
            assertEquals(name, Check.Rejected, m.rows[0].check); assertEquals(name, 0, m.saveCount)
            val good = model(Wire { if (it.keyed) 200 to list else refusal }); good.paste("$name=$key\n"); good.checkAll()
            assertEquals("$name, a good key", Check.Works, good.rows[0].check)
        }
        val google = Wire { if (it.keyed) 200 to list else 404 to """{"error":{"code":404}}""" }; val m = model(google)
        m.paste("GEMINI_API_KEY=$key\n"); m.checkAll()
        assertEquals(Check.Works, m.rows[0].check); assertEquals("saveable", 1, m.saveCount)
        assertEquals("the key is sent once", 1, google.asked.count { it.keyed })
    }

    /** protects: the key works when its list comes back and the same request with no key is refused: any 4xx but 408 and 429. Everything else proves nothing (the maintainer, 2026-12-27). */
    @Test fun aRefusalWithNoKeyIsAny4xxButATimeoutOrABusyServer() = runBlocking {
        fun said(name: String, keyless: Int?) = runBlocking { val m = model(Wire { if (it.keyed) 200 to list else keyless?.let { c -> c to "{}" } ?: throw java.net.SocketTimeoutException("slow") }); m.paste("$name=$key\n"); m.checkAll(); m.rows[0].check }
        for (name in listOf("GEMINI_API_KEY", "MISTRAL_API_KEY")) {
            for (code in listOf(400, 401, 402, 403, 404, 405, 410, 422, 451)) assertEquals("$name $code", Check.Works, said(name, code))
            for (code in listOf(408, 429, 500, 502, 503, 529, 301, 307, null)) assertEquals("$name $code", Check.CouldNotCheck, said(name, code))
        }
        assertEquals("a list for anyone", Check.CouldNotCheck, said("GEMINI_API_KEY", 200))
        val refused = model(Wire { if (it.keyed) 401 to "{}" else 404 to "{}" }); refused.paste("GEMINI_API_KEY=$key\n"); refused.checkAll(); assertEquals("no list with the key: its own refusal stands", Check.Rejected, refused.rows[0].check)
    }

    /** protects: "a key goes only to its own provider's address": the answer for one paste never lands on the next one's row. */
    @Test fun anAnswerForTheLastPasteNeverLandsOnTheNewOne() = runBlocking {
        val old = CompletableDeferred<Unit>(); val m = model(Wire { if (it.bearer == "Bearer $key") { old.await(); 401 to "{}" } else if (it.keyed) 200 to list else 401 to "{}" })
        m.paste("MISTRAL_API_KEY=$key\n"); val first = launch { m.checkAll() }; yield()
        m.paste("MISTRAL_API_KEY=$key2\n"); m.checkAll(); old.complete(Unit); first.join()
        assertEquals(Check.Works, m.rows[0].check); assertEquals(0, m.rejections)
    }

    /** A key for a server the user set up by hand replaces the key only: the setup's name, header and model were overwritten. */
    @Test fun aKeyForAServerAlreadySetUpKeepsTheSetup() {
        val mine = Provider(id = "s", name = "work", endpoint = "https://api.mistral.ai/v1/chat/completions", model = "m1", equippedModels = listOf("m1", "m2"), authHeaderName = "x-api-key", omitSystemPrompt = true, requiresAPIKey = false)
        val found = KeyServer.named("MISTRAL_API_KEY")!!.let { it.destination(it.addresses[0]).provider().equipping("first-model") }
        assertEquals(mine.copy(requiresAPIKey = true), ProviderHealing.rekeyed(mine, found))
        assertEquals("first-model", ProviderHealing.rekeyed(mine.copy(model = "", equippedModels = null), found).model)
    }
}
