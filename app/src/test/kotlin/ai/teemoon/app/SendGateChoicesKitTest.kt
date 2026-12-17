// ports: teemoonTests/SendGateRuleTests.swift (iOS v1.2.1; the vectors' `choices`, kit sendgate 0.9.3 askChoicesRule: checked against the ask the
// composer shows). iOS reads ChatViewModel.e2eeAsk; Android's is TrustSnapshot.sendChoices, which is E2EEAsk's choices (trustSnapshot).
// The two vectors that carry `choices` build the record fetch() leaves when the model leg gave no key (iOS keyAbsent).
// ports: teemoonTests/SendGateRuleTests.swift (iOS v1.2.1; kit 0.9.5 outage/read-node-unreached: the direct GPU-node leg gave no report beside a
// loaded list; iOS ModelCandidatesTests.aReadNodeThatNeverAnsweredIsARetryNotUnlisted's ask lines, through the ask the composer shows)
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.ModelCandidates
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SendGateChoicesKitTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject

    /** The kit's choice ids. */
    private fun id(c: E2EESendChoice) = when (c) {
        E2EESendChoice.RetryVerification -> "retryVerification"
        is E2EESendChoice.SendAnyway -> "sendAnyway"
        E2EESendChoice.DontSend -> "dontSend"
        E2EESendChoice.SendSealedUnconfirmed -> "sendSealedUnconfirmed"
        E2EESendChoice.Wait -> "wait"
        E2EESendChoice.FixKey -> "fixKey"
    }

    @Test fun everyVectorsChoicesAreTheAsksButtonsInOrder() {
        val withChoices = kit.getValue("vectors").jsonArray.map { it.jsonObject }.filter { "choices" in it }
        assertTrue("the kit's two 0.9.3 vectors and 0.9.5's read-node-unreached", withChoices.size >= 3)
        val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")
        for (v in withChoices) {
            val name = v.getValue("name").jsonPrimitive.content
            val change = v.getValue("change").jsonObject.mapValues { it.value.jsonPrimitive.content }
            val unreached = change == mapOf("readInstance" to "unreached")
            check(unreached || change.keys.all { it == "modelKey" || it == "modelName" }) { "$name: change $change needs its builder here" }
            val p0 = AttestationRecord.preview
            // 0.9.5: the model key verified, near.ai's list loaded (every entry clean), and no report from the direct GPU-node leg
            val record = if (unreached) p0.copy(modelCandidates = ModelCandidates.Listed(List(3) { i ->
                    ModelCandidates.Enclave("i$i".toByteArray().joinToString("") { "%02x".format(it) }, "c$i", "a", null, null, ModelCandidates.Result.Clean) }),
                modelCandidatesListFailed = false, gpuNodeReport = null, gpuIntelQuote = null, fetchedAt = java.time.Instant.now())
            else p0.copy(modelOSImageHash = null, modelEd25519PubKey = null, modelQuoteVerification = null, modelIntelQuote = null,
                modelCandidates = null, modelCandidatesListFailed = false, fetchedAt = java.time.Instant.now())
            val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
            val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true),
                sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
            s.attestation = record; s.lastRequestUsedE2EE = true
            s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate, listed = if (unreached) List(3) { upToDate } else emptyList())
            s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
            val t = trustSnapshot(s, p)
            assertEquals("$name: the alert", v.getValue("alert").jsonPrimitive.content, "unavailable")
            assertEquals("end-to-end encryption unavailable", t.alertTitle)
            if (unreached) {
                assertEquals("$name: nothing is sent", TrustSendPolicy.BLOCK, s.sendPolicy)
                assertEquals("$name: never the tamper block", false, s.degradeIsHardFailure)
                assertEquals(name, E2EESendChoice.UNAVAILABLE_MESSAGE, t.alertMessage)
                assertEquals(name, v.getValue("reasonLine").jsonPrimitive.content, s.e2eeDegradedReason)
            }
            assertEquals(name, v.getValue("choices").jsonArray.map { it.jsonPrimitive.content }, t.sendChoices.map(::id))
        }
    }
}
