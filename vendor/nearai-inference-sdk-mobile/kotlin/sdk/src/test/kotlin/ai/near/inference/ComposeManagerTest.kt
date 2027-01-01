package ai.near.inference

import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class ComposeManagerTest {
    private val reports = AttestationVerifierTest()

    @Test fun aManagerIsInTheResultOnlyWhenItsEvidenceWasChecked() = runBlocking<Unit> {
        val expected = listOf(
            Triple("model-ok", false, false), Triple("manager-ok", true, true),
            Triple("manager-on-a-gateway-report-is-not-verified", true, false),
            Triple("collateral-without-manager-collateral-skips-the-manager", true, false),
            Triple("collateral-manager-verified", true, true),
        )
        for ((id, provided, verified) in expected) {
            val v = assertNotNull(reports.run(reports.named(id)).verified, id)
            assertEquals(verified, v.deployment.composeManager != null, id)
            assertEquals(provided, v.report.composeManagerAttestation != null, id)
        }
        val unchecked = reports.named("collateral-without-manager-collateral-skips-the-manager")
        val refused = reports.run(JsonObject(unchecked + ("deployment_verifier" to JsonPrimitive("reject-unchecked-manager"))))
        assertTrue((refused.error as? NearAIException)?.code == ErrorCode.PROVENANCE_VERIFICATION_FAILED && refused.verified == null, "${refused.error}")
    }

    @Test fun anEmptyMeasurementOfTheComposeManagerIsNullInTheResult() = runBlocking<Unit> {
        val v = reports.run(reports.named("manager-boot-mr-kms-empty-on-both")).verified!!
        assertNull(v.deployment.composeManager!!.runtimeMeasurements.mrKms)
        assertEquals("0x", v.deployment.runtimeMeasurements.mrKms)
    }
}
