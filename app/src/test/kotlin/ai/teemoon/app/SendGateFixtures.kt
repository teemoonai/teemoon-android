package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.DcapVerifier
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule

internal object SendGateFixtures {
    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")
    /** The kit's baseline (fully verified), then [change]. */
    fun snapshot(change: (ConfidentialSession) -> Unit): TrustSnapshot {
        val record = AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now()).copy(nvidiaPayload = "{}")
        val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        s.attestation = record; s.lastRequestUsedE2EE = true
        s.imageProvenance = ai.teemoon.confidential.ManifestProvenance.AllVerified(listOf(ai.teemoon.confidential.ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
        s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
        change(s)
        return trustSnapshot(s, p)
    }
    val nvidiaOutage: (ConfidentialSession) -> Unit = { it.gpuAttestation = NrasVerification.Inconclusive("NRAS unreachable") }
    /** Rule 7 (1.2.0): the gateway leg gave no TLS evidence, so the chat would go unpinned: the soft ask. */
    val gatewayNone: (ConfidentialSession) -> Unit = { it.attestation = it.attestation!!.copy(gatewayTLS = null) }
    /** Intel PCS unreachable, as DcapVerifier reports a collateral fetch that failed. */
    val intelOutage: (ConfidentialSession) -> Unit = { it.dcapVerification = RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", ""),
        model = DcapVerifier.collateralUnavailable(java.io.IOException("pcs unreachable"))) }
}
