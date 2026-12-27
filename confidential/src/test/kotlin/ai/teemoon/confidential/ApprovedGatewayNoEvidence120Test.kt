// ports: teemoon/Confidential/GatewayTLS.swift (GatewayNoEvidence) (iOS v1.3.0; iOS release/1.1.1; in 1.2.0 per iOS's 1.2.0 spec)
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Rule 7's final wording: approved by the maintainer 2026-11-18T18:43:59Z on the review page (card gateway-no-evidence-ask, v2 body), recorded in
 * the planning notes ("DECISIONS the maintainer (review page): gateway-no-evidence-ask APPROVED 2026-11-18T18:43:59Z (v2 body)"); iOS
 * 645fc032 carries the same three strings. Relayed for 1.2.0 by review on 2026-11-29. The choices are the existing "send anyway" / "don't send".
 */
class ApprovedGatewayNoEvidence120Test {
    @Test fun ruleSevenLines() {
        assertEquals("teemoon couldn't check near.ai's gateway.", GatewayNoEvidence.REASON_LINE)
        assertEquals("couldn't check near.ai's gateway", GatewayNoEvidence.TITLE)
        assertEquals("your message would still be sealed to the model's enclave key, but teemoon couldn't get near.ai's gateway proof, so the connection carrying it isn't locked to near.ai's gateway.",
            GatewayNoEvidence.MESSAGE)
    }
}
