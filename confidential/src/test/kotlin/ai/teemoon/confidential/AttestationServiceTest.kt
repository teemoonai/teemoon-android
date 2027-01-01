// ports: teemoonTests/GPUNodeRoutingTests.swift (iOS v1.3.2; 9), teemoonTests/DirectHostDerivationTests.swift (iOS v1.2.1; 3),
//        teemoonTests/HTTPSeamTests.swift (iOS v1.3.2; "Attestation fetch is offline-testable"; the Brave and provider-key suites are :inference/:providers),
//        teemoonTests/GuestOSProvenanceTests.swift (iOS v1.3.2; the three os_image_hash wire-shape tests)
//        + android-only fetch-path tests over the http seam (ProductLiveEndpointTests / E2EELiveSmokeTests are live-only)
package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttestationServiceTest {
    private val modelOSHash = "9b69bb1698bacbb6985409a2c272bcb892e09cdcea63d5399c6768b67d3ff677"
    private val gatewayBody = """{"gateway_attestation":{"intel_quote":"","signing_address":"0xabc","info":{"compose_hash":"hash-compose","os_image_hash":"hash-os","tcb_info":{"mrtd":"hash-mrtd","app_compose":"services: {}"}}}}"""
    private fun modelBody(name: String = "zai-org/GLM-5.1-FP8", key: String = "40".repeat(32)) = """{"model_name":"$name","signing_public_key":"$key","info":{"os_image_hash":"$modelOSHash"}}"""

    /** A stub that answers by URL prefix; records every call. */
    private class Stub(private val answers: (url: String) -> Pair<Int, String>?) {
        val calls = ArrayList<String>()
        val http: AttestationHttp = { url, _ -> calls.add(url); (answers(url) ?: throw IOException("no route for $url")).let { it.first to it.second.toByteArray() } }
    }
    private val noDirectory: suspend (String) -> String? = { null }

    // MARK: - GPUNodeRouting

    @Test fun routingRule() {
        val f = AttestationService::gpuReportServesExpectedModel
        assertFalse(f("z-ai/glm-5.2", "zai-org/GLM-5.1-FP8", "glm-5-1.completions.near.ai", "glm-5-2.completions.near.ai"))   // the live misroute
        assertTrue(f("zai-org/GLM-5.1-FP8", "zai-org/GLM-5.1-FP8", "glm-5-1.completions.near.ai", "glm-5-1.completions.near.ai"))
        assertTrue(f("ZAI-ORG/glm-5.1-fp8", "zai-org/GLM-5.1-FP8", "glm-5-1.completions.near.ai", null))
        assertTrue(f("z-ai/glm-5.2", "zai-org/GLM-5.2-FP8", "glm-5-2.completions.near.ai", "glm-5-2.completions.near.ai"))   // directory alias on the same host
        assertFalse(f("z-ai/glm-5.2", "zai-org/GLM-5.1-FP8", "glm-5-1.completions.near.ai", "glm-5-2.completions.near.ai"))
        // THE hole: a fallback host's own model must not authenticate itself.
        assertFalse(f("zai-org/GLM-5.1-FP8", "zai-org/GLM-5.2-FP8", "glm-5-2.completions.near.ai", "glm-5-1.completions.near.ai"))
        assertFalse(f("someone/other-model", "zai-org/GLM-5.1-FP8", "glm-5-1.completions.near.ai", null))
        assertTrue(f(null, "zai-org/GLM-5.1-FP8", "glm-5-1.completions.near.ai", null))
        assertTrue(f("z-ai/glm-5.2", "", "glm-5-2.completions.near.ai", "glm-5-2.completions.near.ai"))
    }

    /** GPU node: a misrouted node is rejected and the retry re-rolls; the signing address falls back to report_data when the field is absent. */
    @Test fun gpuNode_misrouteIsRejectedThenAcceptedOnRetry() = runTest {
        var gpuCalls = 0
        val actions = """{"actions":[{"action":"compose_up","file":"prod/A.yaml","commit":"c1","file_sha256":"s1","timestamp":"2026-07-12T00:00:00Z"},{"action":"compose_up","file":"prod/B.yaml","commit":"c2","tag":"v1","file_sha256":"s2","timestamp":"2026-07-16T00:00:00Z"}]}"""
        val stub = Stub { url -> when {
            url.contains("signing_algo=ecdsa") && url.startsWith("https://cloud-api") -> 200 to gatewayBody
            url.contains("signing_algo=ed25519") -> 200 to modelBody()
            url.startsWith("https://glm-5-1.completions.near.ai") -> { gpuCalls++
                if (gpuCalls == 1) 200 to """{"model_name":"z-ai/glm-5.2","signing_address":"0xwrong"}"""
                else 200 to """{"model_name":"zai-org/GLM-5.1-FP8","signing_address":"0xgpu","nvidia_payload":"{\"arch\":\"HOPPER\"}","info":{"compose_hash":"gpu-hash","tcb_info":{"app_compose":"services: {}"}},"compose_manager_attestation":$actions}""" }
            else -> null
        } }
        val hosts: suspend (String) -> String? = { m -> if (m.contains("5.2")) "https://glm-5-2.completions.near.ai/v1" else "https://glm-5-1.completions.near.ai/v1" }
        val record = AttestationService.fetch("https://cloud-api.near.ai/v1", "k", "zai-org/GLM-5.1-FP8", "id", gpuNodeUrl = "https://glm-5-1.completions.near.ai/v1", http = stub.http, directBase = hosts)
        assertEquals(2, gpuCalls)
        assertEquals("0xgpu", record.gpuSigningAddress); assertEquals("HOPPER", record.gpuArch); assertEquals("gpu-hash", record.gpuNodeComposeHash)
        assertEquals("s2", record.modelFileHash); assertEquals("prod/B.yaml", record.modelComposePath); assertEquals("v1", record.modelComposeTag)
        assertEquals("2026-07-16T00:00:00Z", record.modelDeployedAt); assertEquals("2026-07-12T00:00:00Z", record.modelPreviouslyDeployedAt)
        assertEquals("config deployed 2026-07-16 · previous 2026-07-12 · per the signed action log", record.deploymentCaption)
    }

    @Test fun teeContext_derivesThePeerOnlyFromAUsableKey() {
        val provider = Provider.nearAI
        val model = E2EETestSupport.Model()
        val rec = AttestationRecord.preview.copy(sealedKey = NearSealedKey.today(model.edPub))
        val ctx = TeeContext.from(provider, "k", rec)!!
        assertNotNull(ctx.e2eePeer); assertEquals(provider.model, ctx.model); assertEquals(provider.openAIBaseUrl, ctx.baseUrl)
        assertNull(TeeContext.from(provider, "k", rec.copy(sealedKey = NearSealedKey.today(ByteArray(32))))!!.e2eePeer)   // low-order → no peer, fail closed
        assertNull(TeeContext.from(provider, "k", rec.copy(sealedKey = null))!!.e2eePeer)
    }
}
