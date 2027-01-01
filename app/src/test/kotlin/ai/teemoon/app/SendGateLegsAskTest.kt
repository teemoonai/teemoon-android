package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.SendGateLegs
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.confidential.checkFailure
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** protects: the question on screen has a button that sends only where the iPhone's has one: the shared table (sendgate-legs.json) through the snapshot the screen draws. */
class SendGateLegsAskTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }
    @After fun down() = NearAIModelCatalog.resetTierCache()

    private val place = AttestationRecord.preview.let { Provider.nearAI.copy(id = it.providerID, model = it.model ?: Provider.nearAI.model) }

    @Test fun aSendIsOfferedOnlyWhereTheTableOffersOne() {
        val wrong = SendGateLegs.rows.mapNotNull { row ->
            val s = SendGateLegs.session(row); if (s.sendPolicy == TrustSendPolicy.ALLOW) return@mapNotNull if (row.gate == "allow") null else "${row.name}: allowed"
            val offered = trustSnapshot(s, place).sendChoices.any { it is E2EESendChoice.SendAnyway || it == E2EESendChoice.SendSealedUnconfirmed }
            if (offered == row.offersSend) null else "${row.name}: offers a send: $offered, not ${row.offersSend}"
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** protects: a held message says "verification failed" only of evidence (2026-12-24). */
    @Test fun aHeldMessageSaysFailedOnlyOfEvidence() {
        for (row in SendGateLegs.rows) {
            val s = SendGateLegs.session(row)
            val said = refusalAfterPrepare(s.sendPolicy, acceptedDegrade = false, verdictsPending = false, framing = s.blockFraming)
            assertEquals(row.name, row.gate == "allow", said == null)
            assertEquals("${row.name}: $said", row.evidence, said?.contains("verification failed") == true)
        }
        assertEquals("the list or the read node didn't answer, or near.ai refused the key: a block with no framing", SendRefusalCopy.COULDNT_CHECK, refusalAfterPrepare(TrustSendPolicy.BLOCK, acceptedDegrade = false, verdictsPending = false))
    }

    /** protects: the title, the question and the trust page name the refusal, never the service that was busy beside it. */
    @Test fun theRefusalIsNamedOnEverySurface() {
        for (pair in SendGateLegs.together) {
            val s = SendGateLegs.session(pair.refused, pair.other); val t = trustSnapshot(s, place); val cause = s.checkFailure()!!
            assertTrue("${pair.name}: ${t.alertTitle}", "check failed" in t.alertTitle && t.chip.label == t.alertTitle)
            assertTrue("${pair.name}: ${t.alertMessage}", t.alertMessage.startsWith(cause.line)); 
            // the page's words for the same check, which can say more than its kind does: what the probe refused, not "certificate" (TrustPageErrors.said)
            assertEquals(pair.name, cause.check, t.failure!!.check); assertTrue("${pair.name}: ${t.verdict.heroSubtitle}", t.verdict.heroSubtitle == "sending is blocked. ${t.failure.plain}")
            assertTrue(pair.name, t.sendChoices.none { it is E2EESendChoice.SendAnyway || it == E2EESendChoice.SendSealedUnconfirmed })
        }
    }
}
