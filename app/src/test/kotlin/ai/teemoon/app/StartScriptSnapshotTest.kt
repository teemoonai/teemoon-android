// The expert screen's "known code" cards beside near.ai's start script (the maintainer's call, 2026-12-23; iOS port pending (1.2.2)): the plain
// row under the images the manifest names, above the seam, on the model's card and on the gateway's, dark and light, at 100% and at 200%.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.EnclaveGrouping
import ai.teemoon.confidential.ImageRef
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.ModelLayerVerification
import ai.teemoon.confidential.TdxMeasurements
import ai.teemoon.confidential.TdxVerificationResult
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.NightMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.security.MessageDigest

internal object StartScriptFixtures {
    private val d = "a".repeat(64)
    private fun manifest(script: String) = "{\"runner\":\"docker-compose\",\"docker_compose_file\":\"services:\\n  a:\\n    image: nearaidev/compose-manager@sha256:$d\\n\",\"allowed_envs\":[\"HF_TOKEN\"],\"pre_launch_script\":\"$script\"}"
    private fun quote(manifest: String) = TdxVerificationResult(TdxMeasurements.stub(ByteArray(64),
        byteArrayOf(1) + MessageDigest.getInstance("SHA-256").digest(manifest.toByteArray()) + ByteArray(15)), true, true, null)
    /** The preview record on machines whose manifests carry [script]. */
    fun record(script: String): AttestationRecord = manifest(script).let { m -> AttestationRecord.preview.copy(composeManifest = m, quoteVerification = quote(m), gpuNodeComposeManifest = m, gpuQuoteVerification = quote(m)) }
    val images = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/compose-manager", d, hosts = listOf("model")), ImageRef("nearaidev/cloud-api", "b".repeat(64), hosts = listOf("gateway"))), emptyList())
    const val INNER = "services:\n  proxy:\n    image: nearaidev/vllm-proxy-rs:v1\n    environment:\n      - OHTTP_ENABLED=true\n"
    fun groups(script: String) = EnclaveGrouping(record(script), images, INNER, ModelLayerVerification.VERIFIED, AuditIndex(fixedIndex = null)).groups()
}

class StartScriptSnapshotTest {
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 411, screenHeight = 1500, density = Density.MEDIUM)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = phone, useDeviceResolution = true)
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private fun shoot(name: String, light: Boolean, scale: Float) {
        paparazzi.unsafeUpdateConfig(phone.copy(fontScale = scale, screenHeight = if (scale > 1f) 4300 else 1600, nightMode = if (light) NightMode.NOTNIGHT else NightMode.NIGHT), theme = paparazziTheme(light))
        paparazzi.snapshot(name) { TeemoonTheme(dark = !light) { Surface { Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StartScriptFixtures.groups("echo hi").forEach { EnclaveGroupView(it, TrustRung.EXPERT, AuditIndex(fixedIndex = null)) }
        } } } }
    }
    @Test fun dark() = shoot("dark_100", light = false, scale = 1f)
    @Test fun light() = shoot("light_100", light = true, scale = 1f)
    @Test fun darkLargest() = shoot("dark_200", light = false, scale = 2f)
    @Test fun lightLargest() = shoot("light_200", light = true, scale = 2f)
}

/** The words above the cards: the section's line and the expert chain's step speak of the build and the images, not of everything that runs. */
class StartScriptWordsTest {
    private fun chain(script: String): Pair<String?, ChainNode> = screen(script).let { (intro, shown) -> intro to shown.expertNodes.first { it.id == "source" } }

    private fun screen(script: String): Pair<String?, TrustSnapshot> {
        val r = StartScriptFixtures.record(script)
        val p = Provider.nearAI.copy(id = r.providerID, model = r.model ?: Provider.nearAI.model)
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true, now = { r.fetchedAt }),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())).also { it.attestation = r; it.imageProvenance = StartScriptFixtures.images }
        val sum = AttestationSummary(attestation = r, state = AttestationState.OK, timedOut = false, provider = p, lastRequestUsedE2EE = true, lastE2EEFailReason = null, verifiedResponseCount = 0,
            mismatchedResponseCount = 0, gatewayTrustResponseCount = 0, attestationFetchFailed = false, imageProvenance = StartScriptFixtures.images)
        return ExpertSections.make(s, sum, "glm", "near.ai").knownCodeIntro to trustSnapshot(s, p, audit = AuditIndex(fixedIndex = null))
    }

    /** The everyday chain is handed the script too: its line about the build speaks of the listed programs, and no status, colour or gate moves. */
    @Test fun theEverydayChainSpeaksOfTheListedProgramsBesideAScript() {
        val with = screen("echo hi").second; val without = screen(" ").second
        fun build(s: TrustSnapshot) = s.verdict.everydayClaims.first { it.id == "identity" }.detail
        assertEquals(ai.teemoon.confidential.RunningCodeDraftCopy.CLAIM_WITH_SCRIPT, build(with))
        assertEquals(ai.teemoon.confidential.RunningCodeDraftCopy.CLAIM, build(without))
        assertEquals(without.verdict.everydayClaims.map { it.copy(detail = "") }, with.verdict.everydayClaims.map { it.copy(detail = "") })
        assertEquals(listOf(without.heroTone, without.chip, without.isPaused, without.verdict.sendPolicy), listOf(with.heroTone, with.chip, with.isPaused, with.verdict.sendPolicy))
    }

    @Test fun besideAScriptOnlyTheBuildAndTheImagesAreClaimed() {
        val (intro, node) = chain("echo hi"); val (introBefore, before) = chain(" ")
        assertEquals("this enclave reports glm's pinned, published build.", introBefore)
        assertEquals("the listed images are glm's pinned, published build.", intro)
        assertEquals("near.ai's code matches its public builds", before.title)
        assertEquals("near.ai's listed images match their public builds", node.title)
        assertEquals("each near.ai image this model runs matches its published build.", before.detail.lines().first())
        assertEquals("each near.ai image the launch files name matches its published build.", node.detail.lines().first())
        assertEquals("the same evidence and the same green", before.detail.lines().drop(1) to before.status, node.detail.lines().drop(1) to node.status)
    }
}
