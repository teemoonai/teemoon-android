// ports: teemoonTests/AttestLatencyTests.swift (iOS v1.2.1; backlog #52: CollateralParallelTests, CandidateListHeadStartTests)
//
// Backlog #52 (the maintainer 2026-12-12): near.ai verification took 5-10 s before a shared photo could go, because a record
// older than 10 minutes was only refetched by the send itself, and the gate's legs ran one after another. These pin
// that the same checks start earlier and overlap; the gate's decisions stay pinned by SendGateRuleTest (every
// sendgate.json vector) and the formal model (iOS TLA+ MAPPING.md "Head starts").
package ai.teemoon.confidential

import java.io.IOException
import java.net.URI
import java.util.Collections
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Records which requests have been asked, and lets one wait for another. Thread-safe: the record fetch runs on VerifyWork. */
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

// MARK: - (c) Intel's collateral requests run at once, and once per FMSPC

class CollateralParallelTest {
    private val rawQuote = KitFixtures.quoteHex.hexToBytes()

    /** The kit's answers; the TCB request waits until the QE identity and PCK CRL were asked. */
    private class HoldsTcb(val ok: KitFixtures.StubHttp, val asked: AttestAsked) : CollateralHttpClient {
        override suspend fun get(url: String): Pair<ByteArray, Map<String, String>> {
            val mark = when { "/tcb?" in url -> "tcb"; "/qe/identity" in url -> "qe"; "/pckcrl?" in url -> "pckcrl"; else -> "root" }
            asked.note(mark)
            if (mark == "tcb") {
                val qe = asked.waitFor("qe")
                val pckCrl = asked.waitFor("pckcrl")
                asked.note(if (qe && pckCrl) "overlapped" else "serial")
            }
            return ok.get(url)
        }
    }

    @Test fun theFourRequestsOverlapAndStillAssemble() = runTest {
        val asked = AttestAsked()
        val fields = IntelPcsCollateralProvider(HoldsTcb(KitFixtures.StubHttp(), asked)).collateralFields(rawQuote)
        assertEquals(1, asked.count("overlapped"))
        // the same bytes dcap-qvl verified on iOS (CollateralTest pins them field for field; the engine itself runs on device)
        for ((k, v) in KitFixtures.assembledFields) assertEquals(k, v, fields[k])
    }

    /** Two quotes of one FMSPC asking at once (a record's DCAP and its trust scope) cost Intel one set of requests. */
    @Test fun concurrentAsksShareOneFetch() = runTest {
        val asked = AttestAsked()
        val provider = IntelPcsCollateralProvider(HoldsTcb(KitFixtures.StubHttp(), asked))
        val a = async { provider.collateralJson(rawQuote) }
        val b = async { provider.collateralJson(rawQuote) }
        assertEquals(String(a.await()), String(b.await()))
        assertEquals(1, asked.count("tcb"))
        assertEquals("the root CRL reads the one QE identity answer", 1, asked.count("qe"))
        assertEquals(1, asked.count("pckcrl"))
    }

    /** One caller cancelled while another waits on the same fetch: the waiter still gets its collateral (no verdict left pending). */
    @Test fun aCancelledAskerDoesNotCancelTheSharedFetch() = runTest {
        val asked = AttestAsked()
        val provider = IntelPcsCollateralProvider(HoldsTcb(KitFixtures.StubHttp(), asked))
        val a = async { provider.collateralJson(rawQuote) }
        val b = async { provider.collateralJson(rawQuote) }
        delay(5); a.cancel()
        assertTrue(b.await().isNotEmpty())
        assertEquals(1, asked.count("tcb"))
    }

    /** When two requests fail, the error is the one the serial fetch threw (the TCB info's), so the class is the same. */
    @Test fun twoFailuresKeepTheSerialError() = runTest {
        val ok = KitFixtures.StubHttp()
        val provider = IntelPcsCollateralProvider(CollateralHttpClient { url ->
            if ("/qe/identity" in url) throw CollateralHttpException(503, URI(url).host, URI(url).path)
            if ("/tcb?" in url) { delay(100); throw CollateralHttpException(404, URI(url).host, URI(url).path) }   // answers last, but is read first
            ok.get(url)
        })
        try {
            provider.collateralJson(rawQuote)
            fail("collateral assembled from two failed requests")
        } catch (e: CollateralHttpException) {
            assertTrue(e.path, e.path.endsWith("/tcb"))
            assertFalse("a TCB 404 is evidence: the gate blocks, as with the serial fetch", DcapVerifier.couldntCheck(e))
        }
    }

    /** A failed fetch is not cached: the next ask goes to Intel again (as the serial fetch did). */
    @Test fun aFailedFetchIsAskedAgain() = runTest {
        var down = true
        val ok = KitFixtures.StubHttp()
        val provider = IntelPcsCollateralProvider(CollateralHttpClient { url -> if (down) throw CollateralHttpException(503, URI(url).host, URI(url).path) else ok.get(url) })
        try { provider.collateralJson(rawQuote); fail("assembled while Intel was down") } catch (_: CollateralHttpException) {}
        down = false
        assertTrue(provider.collateralJson(rawQuote).isNotEmpty())
    }
}

// MARK: - (d) the enclave list is asked the moment the model key arrives

class CandidateListHeadStartTest {
    private val nearAI = "https://cloud-api.near.ai/v1"
    private val model = "zai-org/GLM-5.1-FP8"
    private val keyHex = "ab".repeat(32)

    private fun listBody(entries: Int) =
        """{"model_attestations":[${(0 until entries).joinToString(",") { """{"model_name":"$model","signing_public_key":"$keyHex"}""" }}]}""".toByteArray()

    /** The gateway's own report waits until the list was asked: serial code asked the list only after it. */
    private fun holdsGateway(asked: AttestAsked, listStatus: Int = 200): AttestationHttp = { url, headers ->
        when {
            headers["x-no-aliasing"] == "true" -> { asked.note("list"); listStatus to (if (listStatus == 200) listBody(1) else ByteArray(0)) }
            "signing_algo=ed25519" in url -> { asked.note("model"); 200 to """{"model_name":"$model","signing_public_key":"$keyHex"}""".toByteArray() }
            "signing_algo=ecdsa" in url -> {
                asked.note("gateway")
                asked.note(if (asked.waitFor("list")) "overlapped" else "serial")
                200 to """{"gateway_attestation":{"intel_quote":"","signing_address":"0xgateway"}}""".toByteArray()
            }
            else -> throw IOException("no route for $url")
        }
    }

    @Test fun theListIsAskedBeforeTheGatewayAnswers() = runBlocking {
        val asked = AttestAsked()
        val record = withTimeout(10_000) { AttestationService.fetch(nearAI, "sk", model, "id", http = holdsGateway(asked), directBase = { null }) }
        assertEquals(1, asked.count("overlapped"))
        assertEquals(1, asked.count("list"))
        assertNotNull(record.modelEd25519PubKey)
        assertEquals("adopted under the same rule", record.modelCandidates == null, record.modelCandidatesListFailed)
    }

    /** The list's 401, asked with a key, is near.ai rejecting the key, as when it was asked after the gateway (1.1.2). */
    @Test fun theListsRejectionStillCountsWhenItsListIsAdopted() = runBlocking {
        val record = withTimeout(10_000) { AttestationService.fetch(nearAI, "sk", model, "id", http = holdsGateway(AttestAsked(), listStatus = 401), directBase = { null }) }
        assertTrue(record.keyRejected)
        assertTrue(record.modelCandidatesListFailed)
    }
}
