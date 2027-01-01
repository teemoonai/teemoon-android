// NVIDIA beside a report's own checks, in near.ai's own shape (docs/SDK_ADOPTION.md, section 15.3): the SDK is handed the report without its GPU evidence,
// and what it checked of that evidence is teemoon's ([GpuBeside]). That NVIDIA's answer is waited for, asked about and never sealed over is the session's:
// SendAfterWaitTest, NearCheckTest, ListedGpuEvidenceTest. iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.near.inference.AttestationDecoding
import ai.near.inference.AttestationReport
import ai.near.inference.ClientBinding
import ai.near.inference.DeploymentProvenance
import ai.near.inference.ErrorCode
import ai.near.inference.GpuEvidence
import ai.near.inference.HttpTransport
import ai.near.inference.MeasuredDeployment
import ai.near.inference.NearAIException
import ai.near.inference.SdkEnvironment
import ai.near.inference.SigningAlgorithm
import ai.near.inference.SigningIdentity
import ai.near.inference.TransportRequest
import ai.near.inference.VerifiedAttestation
import ai.near.inference.json.GoJson
import ai.near.inference.verifier.RuntimeMeasurements
import ai.near.inference.verifier.TcbStatus
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class GpuBesideTest {
    init { TestEngine.install() }

    private val nonce = NearKit.list.nonce
    private val other = "6b".repeat(32)
    /** The recorded list's first enclave, with [payload] as its GPU evidence. */
    private fun report(payload: String?): AttestationReport = AttestationDecoding.decode(GoJson.read(JsonObject((NearKit.list.list[0] - "nvidia_payload") + mapOf("encryption_public_key" to JsonPrimitive("ab")) +
        if (payload == null) emptyMap() else mapOf("nvidia_payload" to JsonPrimitive(payload))).toString().toByteArray()), model = true)

    /** [report]'s check as the app makes it, and what anybody was asked over the network, NVIDIA among them. */
    private suspend fun check(report: AttestationReport): Pair<ReportCheck, List<String>> {
        val asked = Collections.synchronizedList(ArrayList<String>())
        val network = object : HttpTransport {
            override suspend fun stream(request: TransportRequest) = error("nothing here streams")
            override suspend fun send(request: TransportRequest): Nothing { asked += request.url; throw java.io.IOException("offline") }
        }
        return NearKit.reports(env = { SdkEnvironment(network) }).check(report, ClientBinding(nonce)) to asked
    }

    // protects: "never a verdict about a GPU nobody checked": the report verifies and gives its key while NVIDIA was not asked, and the SDK says so
    @Test fun aReportsKeyIsThereWithoutNvidiaAndNothingVouchesForItsGpu() = runBlocking {
        for (payload in listOf("""{"nonce":"$nonce","evidence":"a"}""", """{"nonce":"0x${nonce.uppercase()}","evidence":"a"}""", """{"evidence":["nonce",{"nonce":"$other"}],"arch":"nonce","nonce":"$nonce"}""", null)) {
            val (check, asked) = check(report(payload))
            val verified = check.verified ?: throw AssertionError("$payload: $check")
            assertEquals(GpuEvidence.NOT_PROVIDED, verified.gpuEvidence); assertNull("the evidence is not read off the SDK's result", verified.report.nvidiaPayload)
            assertEquals(NearKit.list.key.toHex(), verified.signingPublicKey)
            assertEquals("the SDK asks NVIDIA nothing", emptyList<String>(), asked)
        }
    }

    // protects: a replay. Evidence for another nonce, or for none that can be read, gives no report and no key, whichever spelling of the name a reader takes
    @Test fun evidenceForAnotherNonceGivesNoReportAndAsksNobody() = runBlocking {
        val replays = listOf("""{"nonce":"$other","evidence":"a"}""", """{"nonce":"$nonce","NONCE":"$other"}""", """{"Nonce":"$other","nonce":"$nonce"}""", """{"nonce":"$nonce","Nonce":5}""",
            """{"nonce":"$other","nonce":"$other"}""", """{"nonce":"$other","nonce":"$nonce"}""", """{"nonce":"$nonce","nonce":"$other"}""", """{"nonce":"$nonce","nonce":"$nonce"}""",
            """{"nonce":"$nonce","NONCE":"$nonce"}""", """{"nonce":"$other","n\u006fnce" : "$nonce"}""", "not json", "", "{}", "[]", "null", """{"nonce":5}""", """{"nonce":""}""", """{"nonce":"0x"}""", """{"nonce":"${nonce.dropLast(2)}"}""", """{"nonce":"0x0x$nonce"}""")
        for (payload in replays) {
            val (check, asked) = check(report(payload))
            assertNull(payload, check.verified); assertEquals(payload, ErrorCode.BINDING_NONCE_MISMATCH, check.code)
            assertEquals(payload, NearSdk.Outcome.HARD, check.outcome); assertEquals(payload, ModelCandidates.Why.NONCE, check.why)
            assertEquals(emptyList<String>(), asked)
        }
    }

    /** Whatever the SDK says of a GPU it was not shown is refused, and blocks: "verified" first of all. */
    @Test fun aResultThatVouchesForTheGpuIsRefused() {
        fun says(gpu: GpuEvidence?) = VerifiedAttestation.verified(null, AttestationReport(), SigningIdentity(SigningAlgorithm.ED25519, "00"), TcbStatus.UP_TO_DATE, emptyList(),
            MeasuredDeployment.of(null, "", RuntimeMeasurements()), DeploymentProvenance.NOT_CHECKED, gpu, null, null, "", "", false)
        GpuBeside.requireNotVouchedFor(says(GpuEvidence.NOT_PROVIDED))
        for (gpu in listOf(GpuEvidence.VERIFIED, GpuEvidence("nonce_bound"), null)) {
            val e = runCatching { GpuBeside.requireNotVouchedFor(says(gpu)) }.exceptionOrNull()
            assertTrue("$gpu: $e", e is NearAIException && NearSdk.outcome(e, NearSdk.Leg.LISTED) in setOf(NearSdk.Outcome.HARD, NearSdk.Outcome.CANT))
        }
    }

    /** The copy without the evidence is the same report in everything else: a field the SDK adds one day would be lost without a word. */
    @Test fun theCopyLeavesOutTheEvidenceAndNothingElse() {
        val whole = report("""{"nonce":"$nonce"}"""); val copy = GpuBeside.without(whole); assertEquals("ab", copy.encryptionPublicKey)
        val getters = AttestationReport::class.java.methods.filter { it.name.startsWith("get") && it.parameterCount == 0 && it.name != "getClass" }
        assertEquals("a field the SDK added: carry it over in GpuBeside.without", 16, getters.size)
        for (g in getters) if (g.name == "getNvidiaPayload") assertNull(g.invoke(copy)) else assertEquals(g.name, g.invoke(whole), g.invoke(copy))
        assertTrue("the fixture fills most of them", getters.count { val v = it.invoke(whole); v != null && v.toString().isNotEmpty() } > 9)
    }
}
