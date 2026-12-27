// near-send-gate-rule (the maintainer 2026-11-06): the composer's question over a fully verified record with one outage — NVIDIA
// unreachable, or Intel's collateral unreachable — at 100% (320 dp) and 200% (412 dp). The alert is the trust snapshot's
// own title, message and choices, as ChatScreen draws it.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.DcapVerifier
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.compose.material3.Surface
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Before
import org.junit.Rule
import org.junit.Test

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

@androidx.compose.runtime.Composable
private fun Alert(t: TrustSnapshot, light: Boolean = false) =
    TeemoonTheme(dark = !light) { Surface { AlertFor(AlertSpec(t.alertTitle, t.alertMessage, t.sendChoices.map { it.label to {} }, onDismiss = {},
        destructive = t.sendChoices.filter { it.isDestructive }.map { it.label }.toSet())) } }

abstract class SendGateAlertLooks(private val light: Boolean, private val lightScale: Float?) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(DeviceConfig.PIXEL_5.copy(screenWidth = 320, screenHeight = 800, density = com.android.resources.Density.MEDIUM), light, lightScale), useDeviceResolution = lightScale != null, theme = paparazziTheme(light))
    // the model's tier is known, as after any launch: until 2026-12-25 it was only because an earlier test of the process had recorded one, and run first these drew "still checking"
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN)) }

    @Test fun sendGate_nvidiaOutage() = run { val t = SendGateFixtures.snapshot(SendGateFixtures.nvidiaOutage); paparazzi.snapshot { Alert(t, light) } }
    @Test fun sendGate_intelOutage() = run { val t = SendGateFixtures.snapshot(SendGateFixtures.intelOutage); paparazzi.snapshot { Alert(t, light) } }
    /** Rule 7 (1.2.0): "couldn't check near.ai's gateway" · [send anyway | don't send]. */
    @Test fun sendGate_gatewayUnchecked() = run { val t = SendGateFixtures.snapshot(SendGateFixtures.gatewayNone); paparazzi.snapshot { Alert(t, light) } }

    /** trust-caption-sealed: the chat title over an NVIDIA outage — "encrypted · hardware not confirmed", the closed lock in orange. */
    @Test fun sendGate_nvidiaOutage_chatCaption() = run {
        val t = SendGateFixtures.snapshot(SendGateFixtures.nvidiaOutage)
        paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { ChatScreen(focusOnEmpty = false, vm = ChatViewModel(provider = { null }), title = "near.ai", trust = t, hasProvider = true, whereLocality = ai.teemoon.providers.WhereLocality.CLOUD) } } }
    }

    /** trust-unchecked-glyph: the hardware card over an Intel outage — the orange "couldn't check" mark, not the red ✕. */
    @Test fun sendGate_intelOutage_hardware() = run {
        val t = SendGateFixtures.snapshot(SendGateFixtures.intelOutage)
        paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(20.dp)) {
            EvidenceCard("genuine hardware", t.expert.hardwareSubtitle) { t.expert.hardware.forEach { EvidenceRowView(it) } } } } } }
    }
}

class SendGateAlertSnapshotTest : SendGateAlertLooks(light = false, lightScale = null)
