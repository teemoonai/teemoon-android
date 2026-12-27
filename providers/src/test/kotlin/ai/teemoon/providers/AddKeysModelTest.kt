// ports: teemoonTests/AddKeysModelTests.swift @ iOS port pending (1.3)
//
//  D1 + D2, "add several keys". One box takes any paste (KeyPaste); the found keys are shown in full (the maintainer
// 2026-12-15: "we can show the keys since we are running local") and the raw paste never again. Each key is checked
// only with its own provider, with the shipped save check (SaveKeyProbe: near.ai's attestation report, openrouter's
// /auth/key, grok and fireworks /models; nvidia, brave answers and the web-search key not checked). A provider that
// already has a key asks before replacing it. Nothing is saved until save.
package ai.teemoon.providers

import ai.teemoon.providers.AddKeysModel.Check
import ai.teemoon.providers.HostKeyWire.Companion.BSA
import ai.teemoon.providers.HostKeyWire.Companion.FW
import ai.teemoon.providers.HostKeyWire.Companion.NEAR
import ai.teemoon.providers.HostKeyWire.Companion.NV
import ai.teemoon.providers.HostKeyWire.Companion.OR1
import ai.teemoon.providers.HostKeyWire.Companion.OR2
import ai.teemoon.providers.HostKeyWire.Companion.XAI
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AddKeysModelTest {
    class Store : AddKeysModel.Store {
        val keys = LinkedHashMap<String, String>()   // preset endpoint → key
        override fun credential(endpoint: String) = keys[endpoint]
        override fun connect(preset: Provider, apiKey: String) { keys[preset.endpoint] = apiKey }
    }

    class Web { var saved = ""; var writes = 0 }

    private fun model(wire: HostKeyWire, web: Web = Web(), store: Store = Store()) = AddKeysModel(wire.catalog).also {
        it.store = store
        it.webSearchKey = { web.saved }
        it.saveWebSearchKey = { k -> web.saved = k; web.writes += 1 }
    }

    private fun AddKeysModel.row(key: String) = rows.first { it.found.key == key }

    @Test fun aPasteBecomesTheFoundListAndTheIgnoredCount() {
        val m = model(HostKeyWire(HostKeyWire.allWork))
        m.paste("HOME=/Users/someone\nGITHUB_TOKEN=ghp_EXAMPLEexampleEXAMPLEexample012345\nOPENROUTER_API_KEY=$OR1\nXAI_API_KEY=$XAI\n")
        // github's token is named, not held, not checked and not saved
        assertEquals(listOf("" to "github", OR1 to "openrouter", XAI to "grok"), m.rows.map { it.found.key to it.title })
        assertEquals(1, m.ignoredLines)
        assertEquals("ignored 1 other line", m.ignoredLine)
        assertFalse(m.rows.toString().contains("ghp_"))
    }

    @Test fun eachKeyIsCheckedOnlyWithItsOwnProvider() = runBlocking {
        val wire = HostKeyWire(HostKeyWire.allWork); val store = Store()
        val m = model(wire, store = store)
        m.paste("$OR1\n$XAI\n$FW\n$NV\nBRAVE_SEARCH_API_KEY=$BSA\n")
        m.checkAll()
        assertEquals("nvidia and the web-search key are not checked", 3, wire.asked.size)
        assertTrue(HostKeyWire.Asked("openrouter.ai", "/api/v1/auth/key", OR1) in wire.asked)
        assertTrue(HostKeyWire.Asked("api.x.ai", "/v1/models", XAI) in wire.asked)
        assertTrue(HostKeyWire.Asked("api.fireworks.ai", "/inference/v1/models", FW) in wire.asked)
        assertEquals(Check.Works, m.row(OR1).check)
        assertEquals(Check.NotCheckedFor(AddKeysModel.NotChecked.NVIDIA), m.row(NV).check)
        assertEquals(Check.NotCheckedFor(AddKeysModel.NotChecked.WEB_SEARCH), m.row(BSA).check)
        assertTrue("nothing is saved until save", store.keys.isEmpty())
    }

    /**
     * iOS reads a 402 as `works`. Android's key form saves a 402 with the out-of-credit warning, so the row says
     * that and still saves: a real key, messages fail until credit is added.
     */
    @Test fun theShippedVerdictsMapToRows() = runBlocking {
        val wire = HostKeyWire(mapOf("openrouter.ai" to 401, "api.x.ai" to 400, "api.fireworks.ai" to 402))
        val m = model(wire)
        m.paste("$OR1 $XAI $FW")
        m.checkAll()
        assertEquals(Check.Rejected, m.row(OR1).check)
        assertEquals(Check.Rejected, m.row(XAI).check)
        assertEquals(Check.NoCredit, m.row(FW).check)
        assertEquals(1, m.saveCount)
        assertEquals("one error signal per batch, never one per key", 1, m.rejections)
    }

    @Test fun offlineSaysCouldNotCheckAndStillSaves() = runBlocking {
        val m = model(HostKeyWire(emptyMap()))
        m.paste(FW)
        m.checkAll()
        assertEquals(Check.CouldNotCheck, m.row(FW).check)
        assertEquals("couldn't check this key with fireworks. you can still save it.", KeyAddCopy.couldNotCheck(m.row(FW).placeName!!)); assertTrue("and it is so", m.canSave && m.saveCount == 1)
        assertEquals(1, m.saveCount)
    }

    @Test fun askingRowsWaitForAnAnswerThenCheckWithThatProviderOnly() = runBlocking {
        val wire = HostKeyWire(HostKeyWire.allWork)
        val m = model(wire)
        m.paste("$NEAR\n$BSA\n")
        m.checkAll()
        assertTrue("no guess is tried against providers", wire.asked.isEmpty())
        assertEquals(0, m.saveCount)
        m.answer(m.row(NEAR).id, KeyChoice.Service(KeyService.NEAR_AI))
        assertEquals(1, wire.asked.size)
        assertEquals("cloud-api.near.ai", wire.asked[0].host)
        assertEquals("/v1/attestation/report", wire.asked[0].path)
        m.answer(m.row(BSA).id, KeyChoice.Service(KeyService.BRAVE_ANSWERS))
        assertEquals(Check.NotCheckedFor(AddKeysModel.NotChecked.BRAVE_ANSWERS), m.row(BSA).check)
        assertEquals(1, wire.asked.size)
        assertEquals(2, m.saveCount)
    }

    /**
     * protects: "both saves the key in both places" (the maintainer's call, 2026-12-22): brave's search and answers keys look alike. Each
     * place keeps its own saved key unless its replacing was said yes to, and a second key for one of them asks which.
     */
    @Test fun aBraveKeyForBothIsSavedInBothPlaces() = runBlocking {
        val wire = HostKeyWire(HostKeyWire.allWork); val web = Web(); val store = Store()
        val m = model(wire, web, store)
        m.paste(BSA)
        assertEquals(listOf(KeyChoice.Service(KeyService.BRAVE_SEARCH), KeyChoice.Service(KeyService.BRAVE_ANSWERS), KeyChoice.BothBrave), m.rows[0].choices)
        assertEquals("a question, never a guess", null, m.rows[0].preselected); assertEquals(0, m.saveCount)
        m.answer(0, KeyChoice.BothBrave)
        assertEquals("brave web search and brave answers", m.rows[0].title)
        assertEquals("one key", 1, m.saveCount); assertEquals(1, m.checkAndSave())
        assertEquals(BSA, web.saved); assertEquals(mapOf(Provider.braveAnswers.endpoint to BSA), store.keys); assertTrue(wire.asked.isEmpty())
        m.paste(BSA); m.answer(0, KeyChoice.BothBrave); assertEquals(Check.AlreadySaved, m.rows[0].check)

        // web search has another key: kept unless told to replace, and the answers place is saved either way
        web.saved = "BSAoldoldoldoldold0001"; store.keys.clear()
        m.paste(BSA); m.answer(0, KeyChoice.BothBrave)
        assertEquals("replace your brave web search key …0001 with …789a?", m.replaceQuestion(m.rows[0]))
        m.decideReplace(0, false); assertEquals(1, m.checkAndSave())
        assertEquals("BSAoldoldoldoldold0001", web.saved); assertEquals(BSA, store.keys[Provider.braveAnswers.endpoint])

        // a second key for the answers place: only the picked one goes there
        web.saved = ""; store.keys.clear(); val other = "BSATESTtestTESTtest0123456789b"
        m.paste("$BSA\nBRAVE_ANSWERS_API_KEY=$other\n"); m.answer(0, KeyChoice.BothBrave)
        assertTrue(m.rows.all(m::needsPick)); m.pick(1); assertTrue(m.isPicked(m.rows[1])); assertFalse(m.isPicked(m.rows[0]))
        assertEquals(2, m.checkAndSave()); assertEquals(BSA, web.saved); assertEquals(other, store.keys[Provider.braveAnswers.endpoint])
    }

    /** protects: a "both" key with one place still waiting for the pick saves nothing yet, and is not counted: it saved its other place, and the page closed over the question (2026-12-27). */
    @Test fun aBothKeyWaitsWholeForThePick() = runBlocking {
        val web = Web(); val store = Store(); val m = model(HostKeyWire(HostKeyWire.allWork), web, store); val other = "BSATESTtestTESTtest0123456789b"
        m.paste("$BSA\nBRAVE_ANSWERS_API_KEY=$other\nXAI_API_KEY=$XAI\n"); m.answer(0, KeyChoice.BothBrave); m.checkAll()
        assertTrue(m.needsPick(m.rows[0])); assertEquals("only grok's", listOf("grok"), m.rowsToSave.map { it.title }); assertEquals(1, m.saveCount)
        assertEquals("only the place in question", listOf("brave answers takes one key — pick the one to save", "brave answers takes one key — pick the one to save", null), m.rows.map(m::pickLine))
        assertEquals(1, m.checkAndSave()); assertEquals("", web.saved); assertEquals(setOf(Provider.grok.endpoint), store.keys.keys)
        m.pick(0); assertEquals(1, m.checkAndSave()); assertEquals(BSA, web.saved); assertEquals(BSA, store.keys[Provider.braveAnswers.endpoint])
    }

    /** protects: a yes to replacing one saved key is no yes to another that comes up later: the question is asked again (2026-12-27). */
    @Test fun aReplaceAnswerHoldsOnlyForTheLinesItWasGivenTo() = runBlocking {
        val web = Web(); val store = Store(); val m = model(HostKeyWire(HostKeyWire.allWork), web, store); val answers = Provider.braveAnswers.endpoint; web.saved = "BSAoldoldoldoldold0001"
        m.paste(BSA); m.answer(0, KeyChoice.BothBrave); m.decideReplace(0, true); assertEquals(true, m.replaceAnswer(m.rows[0])); assertEquals(1, m.saveCount)
        store.keys[answers] = "BSAoldoldoldoldold0002"   // while the page is up
        assertEquals("replace your brave web search key …0001 with …789a?\nreplace your brave answers key …0002 with …789a?", m.replaceQuestion(m.rows[0]))
        assertEquals("asked again", null, m.replaceAnswer(m.rows[0])); assertEquals(0, m.saveCount); assertEquals(0, m.checkAndSave())
        assertEquals("BSAoldoldoldoldold0001" to "BSAoldoldoldoldold0002", web.saved to store.keys[answers])
        m.decideReplace(0, true); assertEquals(1, m.checkAndSave()); assertEquals(BSA, web.saved); assertEquals(BSA, store.keys[answers])
    }

    @Test fun anotherServerIsNotSavedHere() = runBlocking {
        val m = model(HostKeyWire(HostKeyWire.allWork))
        m.paste(NEAR)
        m.answer(m.rows[0].id, KeyChoice.OtherCompatible)
        assertEquals(Check.NotHere, m.rows[0].check)
        assertEquals(0, m.saveCount)
    }

    @Test fun mismatchedAndUnknownRowsAreNeverCheckedOrSaved() = runBlocking {
        val wire = HostKeyWire(HostKeyWire.allWork)
        val m = model(wire)
        m.paste("FIREWORKS_API_KEY=$XAI\nabcdef0123456789abcdef0123456789\n")
        m.checkAll()
        assertTrue(wire.asked.isEmpty())
        assertEquals(listOf(Check.Mismatch, Check.Unknown), m.rows.map { it.check })
        assertEquals(0, m.saveCount)
    }

    @Test fun twoKeysForOneProviderSaveOnlyThePickedOne() = runBlocking {
        val store = Store()
        val m = model(HostKeyWire(HostKeyWire.allWork), store = store)
        m.paste("$OR1\n$OR2\n")
        m.checkAll()
        assertTrue(m.rows.all { m.needsPick(it) })
        assertEquals(0, m.saveCount)
        m.pick(m.row(OR2).id)
        assertEquals(1, m.saveCount)
        assertEquals(1, m.checkAndSave())
        assertEquals(OR2, store.keys[Provider.openRouter.endpoint])
    }

    @Test fun aProviderWithAKeyAsksBeforeReplacing() = runBlocking {
        val store = Store().also { it.keys[Provider.openRouter.endpoint] = OR2 }
        val m = model(HostKeyWire(HostKeyWire.allWork), store = store)
        m.paste(OR1)
        m.checkAll()
        val r = m.rows.first()
        assertEquals("replace your openrouter key …0000 with …e8f9?", m.replaceQuestion(r))
        assertEquals("unanswered keeps the saved one", 0, m.saveCount)
        m.decideReplace(r.id, replace = false)
        assertEquals(0, m.saveCount)
        m.decideReplace(r.id, replace = true)
        assertEquals(1, m.saveCount)
        assertEquals(1, m.checkAndSave())
        assertEquals(OR1, store.keys[Provider.openRouter.endpoint])
        assertEquals(1, store.keys.size)
    }

    @Test fun theSameKeyAlreadySavedIsNotOfferedAgain() = runBlocking {
        val wire = HostKeyWire(HostKeyWire.allWork)
        val store = Store().also { it.keys[Provider.openRouter.endpoint] = OR1 }
        val m = model(wire, store = store)
        m.paste(OR1)
        m.checkAll()
        assertEquals(Check.AlreadySaved, m.rows.first().check)
        assertTrue(wire.asked.isEmpty())
        assertEquals(0, m.saveCount)
    }

    @Test fun saveWritesEachProviderAndTheWebSearchKey() = runBlocking {
        val web = Web(); val store = Store()
        val m = model(HostKeyWire(HostKeyWire.allWork), web, store)
        m.paste("OPENROUTER_API_KEY=$OR1\nNVIDIA_API_KEY=$NV\nBRAVE_SEARCH_API_KEY=$BSA\n")
        m.checkAll()
        assertEquals(3, m.saveCount)
        assertEquals("save 3 keys", KeyAddCopy.saveN(m.saveCount))
        assertEquals(3, m.checkAndSave())
        assertEquals(OR1, store.keys[Provider.openRouter.endpoint])
        assertEquals(NV, store.keys[Provider.nvidia.endpoint])
        assertEquals(BSA, web.saved)
        assertEquals(1, web.writes)
    }

    @Test fun aRejectedKeyIsNeverSaved() = runBlocking {
        val store = Store()
        val m = model(HostKeyWire(mapOf("openrouter.ai" to 401)), store = store)
        m.paste(OR1)
        m.checkAll()
        assertEquals(0, m.checkAndSave())
        assertTrue(store.keys.isEmpty())
    }

    @Test fun saveWaitsForChecksInFlight() = runBlocking {
        val m = model(HostKeyWire(HostKeyWire.allWork))
        m.paste(OR1)
        assertTrue(m.rows.first().check == Check.Idle || m.rows.first().check == Check.Checking)
        assertFalse(m.canSave)
        m.checkAll()
        assertTrue(m.canSave)
    }

    /** MOTION 1e: ONE success when every check from the paste has finished; a check after a new paste is dropped. */
    @Test fun theStepsSuccessComesOncePerPaste() = runBlocking {
        val m = model(HostKeyWire(HostKeyWire.allWork))
        m.paste("$OR1\n$XAI\n")
        m.checkAll()
        assertEquals(1, m.checksFinished)
        m.checkAll()
        assertEquals("nothing left to check is not a second success", 1, m.checksFinished)
        m.paste(FW)
        m.checkAll()
        assertEquals(2, m.checksFinished)
        assertEquals(0, m.rejections)
    }

    /** MOTION 1f: one TalkBack sentence for the whole paste. */
    @Test fun theAnnouncementNamesEveryRowAndTheIgnoredLines() {
        val m = model(HostKeyWire(HostKeyWire.allWork))
        m.paste("OPENROUTER_API_KEY=$OR1\nXAI_API_KEY=$XAI\nBRAVE_SEARCH_API_KEY=$BSA\n$NV\nPATH=/usr/bin\n")
        assertEquals("found 4 keys: openrouter, grok, brave web search, nvidia. ignored 1 other line.", m.announcement)
        m.paste("$NEAR\n$BSA\nabcdef0123456789abcdef0123456789\n")
        assertEquals("found 3 keys: an sk- key, a brave key, an unrecognised key.", m.announcement)
        m.paste("")
        assertEquals("found no keys.", m.announcement)
    }
}
