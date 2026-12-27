// Test support (#137): a stand-in for near.ai's verify_deployment, for SEV-SNP evidence no AMD chip signed.
//
// The production SnpProof carries claims only near.ai's verifier can make (the SDK's HardwareClaims has no public constructor), so a
// test that rebuilds a report (another key service in its launch document, another nonce) or names a leg's verdict by hand cannot
// hold one. This stands in for it, bound the same way: it answers for [attestationHex] only, and measures the launch with teemoon's
// own reading (SnpLaunch.verify). Nothing in the app builds one; production proofs come from NearSdkSnp.proof alone.
package ai.teemoon.confidential

class SnpProofStandIn(override val attestationHex: String) : SnpProof {
    override fun deployment(attestationHex: String, appCompose: String): SnpDeployment {
        if (attestationHex != this.attestationHex) throw SnpException(NearSdkSnp.MISPAIRED)
        val evidence = SnpEvidence.decode(attestationHex)
        val launch = SnpLaunch.verify(evidence, appCompose)
        return SnpDeployment(launch.composeHash, evidence.report.measurement.toHex(), null)
    }

    override fun equals(other: Any?) = other is SnpProofStandIn && other.attestationHex == attestationHex
    override fun hashCode() = attestationHex.hashCode()

    companion object {
        /** A verdict named by hand, for a test that reads only that a report verified (display, key-service rows): bound to no attestation. */
        val VERIFIED: SnpAuth.Verified = SnpAuth.Verified(SnpProofStandIn(""))
    }
}
