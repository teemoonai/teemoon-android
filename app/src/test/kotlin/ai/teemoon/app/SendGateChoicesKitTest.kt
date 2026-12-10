// ports: teemoonTests/SendGateRuleTests.swift (iOS v1.2.0; the vectors' `choices`, kit sendgate 0.9.3 askChoicesRule: checked against the ask the
// composer shows). iOS reads ChatViewModel.e2eeAsk; Android's is TrustSnapshot.sendChoices, which is E2EEAsk's choices (trustSnapshot).
// The two vectors that carry `choices` build the record fetch() leaves when the model leg gave no key (iOS keyAbsent).
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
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
        assertTrue("the kit's two 0.9.3 vectors", withChoices.size >= 2)
        val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")
        for (v in withChoices) {
            val name = v.getValue("name").jsonPrimitive.content
            val change = v.getValue("change").jsonObject.mapValues { it.value.jsonPrimitive.content }
            check(change.keys.all { it == "modelKey" || it == "modelName" }) { "$name: change $change needs its builder here" }
            val p0 = AttestationRecord.preview
            val record = p0.copy(modelOSImageHash = null, modelEd25519PubKey = null, modelQuoteVerification = null, modelIntelQuote = null,
                modelCandidates = null, modelCandidatesListFailed = false, fetchedAt = java.time.Instant.now())
            val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
            val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true),
                sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
            s.attestation = record; s.lastRequestUsedE2EE = true
            s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
            s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
            val t = trustSnapshot(s, p)
            assertEquals("$name: the alert", v.getValue("alert").jsonPrimitive.content, "unavailable")
            assertEquals("end-to-end encryption unavailable", t.alertTitle)
            assertEquals(name, v.getValue("choices").jsonArray.map { it.jsonPrimitive.content }, t.sendChoices.map(::id))
        }
    }
}
