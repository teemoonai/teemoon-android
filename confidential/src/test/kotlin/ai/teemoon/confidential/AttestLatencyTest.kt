//  (the maintainer 2026-12-12: near.ai verification took 5-10 s before a shared photo could go), then the SDK move
// (docs/SDK_ADOPTION.md, section 3.1, 2026-12-22): what a check starts when. iOS port pending (1.2.2).
package ai.teemoon.confidential

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** Records which requests have been asked, and lets one wait for another. Thread-safe: the record fetch runs off the test's thread. */
class AttestAsked {
    private val marks: MutableList<String> = Collections.synchronizedList(ArrayList())
    fun note(mark: String) { marks.add(mark) }
    fun count(mark: String): Int = synchronized(marks) { marks.count { it == mark } }
    private fun has(mark: String): Boolean = synchronized(marks) { mark in marks }
    /** True when [mark] was asked within [ms] (virtual time under runTest, wall time on a real dispatcher). */
    suspend fun waitFor(mark: String, ms: Long = 2_000): Boolean {
        var waited = 0L
        while (!has(mark) && waited < ms) { delay(10); waited += 10 }
        return has(mark)
    }
}

class AttestLatencyTest {
    init { TestEngine.install() }

    // protects: "verifying is faster" (docs/SDK_ADOPTION.md 3.1): the list is not asked after the gateway, nor after a key
    @Test fun theListIsAskedAtOnceBesideTheGatewaysReport() = runBlocking {
        val asked = AttestAsked()
        val near = NearKit.Near { ask, _ ->
            asked.note(ask.leg)
            assertTrue("the other request was not out yet", asked.waitFor(if (ask.leg == "list") "gateway" else "list"))
            NearKit.answers(ask)
        }
        val record = withTimeout(20_000) { NearKit.fetch(near) }
        assertEquals(1, asked.count("list")); assertEquals(1, asked.count("gateway"))
        assertNotNull(record.modelEd25519PubKey)
    }

    // protects: NVIDIA starts the moment the list lands (the maintainer's call 2026-12-22): before the entries' own checks and the gateway have ended
    @Test fun nvidiasEvidenceIsAnnouncedWhenTheListLands() = runBlocking {
        val announced = CompletableDeferred<Pair<List<String>, String>>()
        val near = NearKit.Near { ask, _ -> if (ask.leg == "gateway") announced.await(); NearKit.answers(ask) }
        val record = withTimeout(20_000) { withContext(FetchLinks({ payloads, nonce -> announced.complete(payloads to nonce) })) {
            NearKit.fetch(near, NearKit.reports { quote -> announced.await(); NearKit.intel(quote) }) } }
        val (payloads, nonce) = announced.await()
        assertEquals(record.modelCandidates!!.enclaves.map { it.nvidiaPayload }, payloads)
        assertEquals(record.modelCandidates.nonce, nonce)
    }

    // protects: NVIDIA is asked from teemoon's reading of the answer, before the SDK has made its own (3 s of a list in a debug build,
    // 2026-12-23): an answer the SDK goes on to refuse was announced all the same, and still gives no list
    @Test fun nvidiasEvidenceIsAnnouncedBeforeTheSdkHasReadTheList() = runBlocking {
        val announced = ArrayList<String>()
        val near = NearKit.Near { ask, _ -> if (ask.leg != "list") NearKit.answers(ask) else 200 to NearKit.listBody { l -> l[0] = kotlinx.serialization.json.JsonObject(l[0] - "signing_address") } }
        val got = NearKit.reports().list(NearKit.GATEWAY, NearKit.MODEL, "sk", near.transport(VerifyLeg.EnclaveList, null), onList = { p, n -> announced += p; assertEquals(NearKit.list.nonce, n) }) { null }
        assertTrue("$got", got is NearReports.Listed.None)
        assertEquals(NearKit.list.list.size, announced.size)
    }

    // protects: a first check with no saved directory asks near.ai's gateway at once; only the node's own report waits for its host
    @Test fun aFetchThatDoesntKnowTheNodesHostYetWaitsForItWithTheNodeAlone() = runBlocking {
        val asked = AttestAsked(); val host = CompletableDeferred<String?>()
        val near = NearKit.Near { ask, _ -> asked.note(ask.leg); NearKit.answers(ask) }
        val job = async(Dispatchers.Default) { withContext(FetchLinks({ _, _ -> }, nodeHost = { host.await() })) { NearKit.fetch(near) } }
        assertTrue(asked.waitFor("gateway", 10_000) && asked.waitFor("list", 10_000)); delay(200)
        assertEquals("the node was asked with no host", 0, asked.count("node")); assertTrue("the record was made without the node's leg", !job.isCompleted)
        host.complete(NearKit.NODE)
        withTimeout(20_000) { job.await() }
        assertEquals(1, asked.count("node"))
    }

    // protects: the node's own SEV-SNP report is checked beside the list, not after every other check has ended (AMD can take seconds)
    @Test fun theNodesOwnAmdReportIsCheckedAsItLands() = runBlocking {
        val asked = AttestAsked()
        val node = Live20261222.answer(20).json
        val near = NearKit.Near { ask, _ -> if (ask.leg == "node") 200 to kotlinx.serialization.json.JsonObject(node + ("model_name" to kotlinx.serialization.json.JsonPrimitive(NearKit.MODEL))).toString().toByteArray()
            else { if (ask.leg == "list") assertTrue("AMD was not asked while the list was out", asked.waitFor("amd", 10_000)); NearKit.answers(ask) } }
        val record = withTimeout(30_000) { AttestationService.fetch(NearKit.GATEWAY, "", NearKit.MODEL, "id", NearKit.NODE, http = near.http, directBase = { NearKit.NODE }, reports = NearKit.reports(), transport = near.transport,
            snp = { _, _ -> asked.note("amd"); SnpAuth.Unreachable("offline") }) }
        assertEquals("asked once", 1, asked.count("amd"))
        assertTrue("the leg's outcome is the record's", record.gpuSnp != null && !record.gpuSnp.clean && record.snpLegBroken)
    }

    // protects: the record waits for every listed report's own check (broken variant sdk_sendWhileAmdWaits): one that hangs holds it
    @Test fun oneReportsCheckHoldsTheRecordAndNotTheOthers() = runBlocking {
        val slow = NearKit.list.list[1]["intel_quote"].let { (it as kotlinx.serialization.json.JsonPrimitive).content }
        val release = CompletableDeferred<Unit>(); val checked = AttestAsked()
        val job = async(Dispatchers.Default) { NearKit.fetch(NearKit.Near(), NearKit.reports { quote -> if (quote == slow) release.await(); NearKit.intel(quote).also { checked.note("checked") } }) }
        while (checked.count("checked") < 3) delay(10)   // the gateway's and the two others, managers aside
        delay(200)
        assertTrue("the record was made with a listed report unchecked", !job.isCompleted)
        release.complete(Unit)
        val record = withTimeout(20_000) { job.await() }
        assertTrue(record.modelCandidates!!.enclaves.all { it.result == ModelCandidates.Result.Clean && it.check!!.verified != null })
    }

    // protects: "a gateway that doesn't answer never holds more than its own budget" and the list's own limit (LIST_MS)
    @Test fun aListThatNeverComesEndsAtItsLimit() = runTest {
        val reports = NearKit.reports()
        val near = NearKit.Near { _, _ -> awaitCancellation() }
        val started = testScheduler.currentTime
        val got = withTimeoutOrNull(AttestationService.LIST_MS) { reports.list(NearKit.GATEWAY, NearKit.MODEL, "sk", near.transport(VerifyLeg.EnclaveList, null)) { null } }
        assertEquals(null, got)
        assertEquals("each attempt is bounded whole", 2, near.count("list"))
        assertEquals(AttestationService.LIST_MS, testScheduler.currentTime - started)
    }
}
