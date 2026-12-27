package ai.teemoon.nearai

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class ComposeManagerTest {
    private val reports = AttestationVerifierTest()

    @Test fun theResultSaysWhetherComposeManagerEvidenceWasChecked() = runBlocking<Unit> {
        val expected = listOf(
            "model-ok" to ComposeManagerEvidence.NOT_PROVIDED, "manager-ok" to ComposeManagerEvidence.VERIFIED,
            "manager-on-a-gateway-report-is-not-verified" to ComposeManagerEvidence.NOT_CHECKED,
            "collateral-without-manager-collateral-skips-the-manager" to ComposeManagerEvidence.NOT_CHECKED,
            "collateral-manager-verified" to ComposeManagerEvidence.VERIFIED,
        )
        for ((id, evidence) in expected) {
            val v = assertNotNull(reports.run(reports.named(id)).verified, id)
            assertEquals(evidence, v.deployment.composeManagerEvidence, id)
            assertEquals(evidence == ComposeManagerEvidence.VERIFIED, v.deployment.composeManager != null, id)
            assertEquals(evidence != ComposeManagerEvidence.NOT_PROVIDED, v.report.composeManagerAttestation != null, id)
        }
        val unchecked = reports.named("collateral-without-manager-collateral-skips-the-manager")
        val refused = reports.run(JsonObject(unchecked + ("deployment_verifier" to JsonPrimitive("reject-unchecked-manager"))))
        assertTrue((refused.error as? NearAIException)?.code == ErrorCode.PROVENANCE_VERIFICATION_FAILED && refused.verified == null, "${refused.error}")
        assertEquals(listOf("not_provided", "not_checked", "verified"), listOf(ComposeManagerEvidence.NOT_PROVIDED, ComposeManagerEvidence.NOT_CHECKED, ComposeManagerEvidence.VERIFIED).map { it.value })
    }

    @Test fun anEmptyMeasurementOfTheComposeManagerIsNullInTheResult() = runBlocking<Unit> {
        val v = reports.run(reports.named("manager-boot-mr-kms-empty-on-both")).verified!!
        assertNull(v.deployment.composeManager!!.runtimeMeasurements.mrKms)
        assertEquals("0x", v.deployment.runtimeMeasurements.mrKms)
    }
}
