package ai.teemoon.app

import ai.teemoon.confidential.CollateralHttpClient
import ai.teemoon.confidential.ModelCandidates
import ai.teemoon.confidential.SnpAuth
import ai.teemoon.confidential.SnpEvidence
import ai.teemoon.confidential.hardwareAt
import ai.teemoon.confidential.hexToBytes
import ai.teemoon.confidential.toHex
import ai.teemoon.confidential.DocumentService
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AMD SEV-SNP checked by near.ai's snp-tdx-verifier.wasm on Android's runtime: in Jetpack JavaScriptEngine, the engine
 * AppState installs, as the app ships it. The JVM suite runs the same captures (SnpVerifierTest, SnpGluePairingTest);
 * this is where they are proved on ART. Inputs: the confidential JVM suite's fixtures, in the test APK's assets (the 1214 list of
 * 2026-12-17 and AMD KDS's answers of the same day), served to the app's own AMD check (near.ai's shared SDK) by a stub that never leaves the device.
 */
@RunWith(AndroidJUnit4::class)
class NearSdkSnpDeviceTest {
    // the engine on the phone, as AppState installs it: JavaScriptEngine in WebView's sandbox process
    init {
        if (ai.teemoon.confidential.NearSdkVerifiers.engine == null) ai.teemoon.confidential.NearSdkVerifiers.engine =
            ai.near.inference.verifier.android.AndroidVerifierEngine.create(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext)
    }

    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private fun bytes(path: String) = assets.open(path).use { it.readBytes() }
    private val body = bytes("fixtures/nearai-trust/nearai_live_dsv41_1214_abliterated_20261217.json")
    private val entries = Json.parseToJsonElement(String(body)).jsonObject.getValue("model_attestations").jsonArray.map { it.jsonObject }
    private val nonce = "1875d954dcbf751e1a10d6a10308aec5547659d876dbdcd7c3a4324e88047aa2"
    private val capturedAt = 1_797_498_480L

    private val kds = CollateralHttpClient { url ->
        when (val path = url.removePrefix(DocumentService.AMD_KDS)) {
            "/vcek/v1/Turin/crl" -> bytes("fixtures/amd-snp/kds_turin_crl_20261217.der")
            "/vcek/v1/Turin/cert_chain" -> bytes("fixtures/amd-snp/kds_turin_cert_chain_20261217.pem")
            else -> bytes("fixtures/amd-snp/kds_turin_vcek_${path.removePrefix("/vcek/v1/Turin/").substringBefore('?')}.der")
        } to emptyMap()
    }

    @Test fun everyCapturedGuestVerifiesAndTheListIsClean() = runBlocking {
        val amd = hardwareAt(kds, capturedAt).amd
        val answers = entries.map { it.getValue("dstack_attestation").jsonPrimitive.content }.associateWith { amd.check(SnpEvidence.decode(it), capturedAt) }
        assertEquals(4, answers.size)
        assertTrue("$answers", answers.values.all { it is SnpAuth.Verified })
        val key = entries[0].getValue("signing_public_key").jsonPrimitive.content.hexToBytes()
        val listed = ModelCandidates.enclaves(body, nonce, key, answers)!!.enclaves
        assertTrue("${listed.map { it.result }}", listed.all { it.result == ModelCandidates.Result.Clean })
    }

    @Test fun aReportAmdDidNotSignFails() = runBlocking {
        val hex = entries[0].getValue("dstack_attestation").jsonPrimitive.content
        val envelope = hex.hexToBytes().also { it[4 + 0x50] = (it[4 + 0x50].toInt() xor 1).toByte() }   // a report_data byte, under the signature
        val outcome = hardwareAt(kds, capturedAt).amd.check(SnpEvidence.decode(envelope.toHex()), capturedAt)
        assertTrue("$outcome", outcome is SnpAuth.Failed && outcome.reason.startsWith("invalid SNP report signature"))
    }
}
