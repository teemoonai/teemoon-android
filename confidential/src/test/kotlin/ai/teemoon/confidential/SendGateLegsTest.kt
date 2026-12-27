package ai.teemoon.confidential

import ai.teemoon.providers.NearAIModelCatalog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * protects: both apps answer a check that could not be made alike, so that Android never offers "send anyway" where the iPhone refuses (2026-12-24). The table is the iPhone's
 * conformance/sendgate-legs.json, and it runs the same rows. The question itself is SendGateLegsAskTest's, in the app.
 */
class SendGateLegsTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = ai.teemoon.providers.EndpointDirectory(fetch = { null }) }
    @After fun down() = NearAIModelCatalog.resetTierCache()

    @Test fun everyRowGivesItsGate() {
        assertEquals(80, SendGateLegs.rows.size)
        val wrong = SendGateLegs.rows.mapNotNull { row ->
            val s = SendGateLegs.session(row)
            val gate = when (s.sendPolicy) { TrustSendPolicy.ALLOW -> "allow"; TrustSendPolicy.CONFIRM -> "confirm"; TrustSendPolicy.BLOCK -> "block" }
            val evidence = s.blockFraming == BlockFraming.FAILED
            // "send anyway", said to whatever it asks, opens nothing that blocks
            s.rememberConfirmation(pending = false); s.rememberConfirmation(pending = true)
            val opened = gate == "block" && s.sendPolicyAfterConfirmations != TrustSendPolicy.BLOCK
            if (gate == row.gate && evidence == row.evidence && !opened) null else "${row.name}: $gate, evidence $evidence${if (opened) ", opened by send anyway" else ""}; the table: ${row.gate}, evidence ${row.evidence}"
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** protects: a check that was refused is what the block names, on every surface, never a service that was busy at the same time (the model host's certificate failed, AMD busy: 2026-12-24). */
    @Test fun aRefusalBesideAnUnfinishedCheckIsNamed() {
        assertEquals(108, SendGateLegs.together.size)
        val wrong = SendGateLegs.together.mapNotNull { pair ->
            val alone = SendGateLegs.session(pair.refused).checkFailure(); val s = SendGateLegs.session(pair.refused, pair.other); val said = s.checkFailure()
            if (s.sendPolicy == TrustSendPolicy.BLOCK && s.blockFraming == BlockFraming.FAILED && said != null && said.isEvidence && said == alone) null
            else "${pair.name}: ${s.sendPolicy} ${s.blockFraming} names $said, alone $alone"
        }
        assertEquals("", wrong.joinToString("\n"))
    }
}
