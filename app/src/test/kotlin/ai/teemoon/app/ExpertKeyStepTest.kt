package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.NearEncryption
import ai.teemoon.confidential.NearSealedKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpertKeyStepTest {
    private fun keyStep(record: AttestationRecord) = AttestationState.OK.let { state ->
        TrustChain.expert(record, state, AttestationSummary(record, state, true, null, null, null, 0, 0, false), null, "m").single { it.id == "target" }
    }

    // protects: the expert key step names both halves of the post-quantum key and X-Wing; today's key keeps its own name
    @Test fun theExpertKeyStepNamesThePostQuantumKeysTwoParts() {
        val step = keyStep(AttestationRecord.preview.copy(sealedKey = NearSealedKey.named(NearEncryption.POST_QUANTUM, "03" + "5c".repeat(64))))
        assertEquals("m's key digest · X25519\u00A0+\u00A0ML\u2011KEM\u2011768", step.title)
        assertTrue(step.detail, "messages are end-to-end encrypted to this machine's own key, with post-quantum encryption (X-Wing). teemoon checks every machine near.ai lists." in step.detail)
        assertEquals("x-wing:035c5c5c5c5c…", step.value)
        assertEquals("m's public key · Ed25519", keyStep(AttestationRecord.preview).title)
    }
}
