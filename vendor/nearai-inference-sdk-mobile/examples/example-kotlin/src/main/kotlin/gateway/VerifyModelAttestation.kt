// Fetches a model's reports and the collateral they need, then passes both to the SDK for verification.
package ai.teemoon.nearai.examples.gateway

import ai.teemoon.nearai.AmdSnpCollateralParams
import ai.teemoon.nearai.AttestationClient
import ai.teemoon.nearai.AttestationReport
import ai.teemoon.nearai.AttestationVerifier
import ai.teemoon.nearai.CpuCollateral
import ai.teemoon.nearai.CpuCollateralParams
import ai.teemoon.nearai.GpuCollateral
import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.IntelCollateralParams
import ai.teemoon.nearai.IntelPcsResponse
import ai.teemoon.nearai.IntelTdxCollateral
import ai.teemoon.nearai.JsonNode
import ai.teemoon.nearai.ModelCollateral
import ai.teemoon.nearai.ModelCollateralParams
import ai.teemoon.nearai.RequestPurpose
import ai.teemoon.nearai.SdkTimeouts
import ai.teemoon.nearai.SigningAlgorithm
import ai.teemoon.nearai.TransportRequest
import ai.teemoon.nearai.TransportResponse
import ai.teemoon.nearai.UrlConnectionTransport
import ai.teemoon.nearai.android.SdkEnvironment
import ai.teemoon.nearai.examples.utils.Terminal
import ai.teemoon.nearai.examples.utils.baseUrl
import ai.teemoon.nearai.examples.utils.model
import ai.teemoon.nearai.verifier.SnpCollateral
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.time.Duration.Companion.seconds

// Follows no redirects.
private val http = UrlConnectionTransport()

suspend fun Terminal.verifyModelAttestation() {
    val model = model(default = "z-ai/glm-5.3-flash")
    val environment = SdkEnvironment(
        context,
        transport = http,
        timeouts = SdkTimeouts(attestation = 45.seconds),
    )
    val client = AttestationClient(baseUrl = baseUrl(default = "https://cloud-api.near.ai/v1/"), environment = environment)
    val verifier = AttestationVerifier(environment)

    val fetched = client.fetchModelAttestations(model, signingAlgorithm = SigningAlgorithm.ED25519)
    check(fetched.attestations.isNotEmpty()) { "No attestation returned for $model" }
    for (report in fetched.attestations) {
        val verified = verifier.verifyModelAttestation(
            report,
            fetched.clientBinding,
            collateral = fetchCollateral(report, verifier.modelCollateralParams(report)),
        )
        println(
            "$model: TCB ${verified.tcbStatus}, GPU ${verified.gpuEvidence ?: "none"}, " +
                "Compose Manager verified: ${verified.deployment.composeManager != null}",
        )
    }
}

private suspend fun fetchCollateral(report: AttestationReport, params: ModelCollateralParams) = ModelCollateral(
    cpu = when (val cpu = params.cpu) {
        is CpuCollateralParams.Intel -> CpuCollateral.Intel(intelCollateral(cpu.params))
        is CpuCollateralParams.Amd -> CpuCollateral.Amd(amdCollateral(cpu.params))
    },
    gpu = report.nvidiaPayload?.let { nvidiaCollateral(it) },
    composeManager = params.composeManager?.let { intelCollateral(it) },
)

private suspend fun fetch(url: String, purpose: RequestPurpose, json: String? = null): TransportResponse {
    val response = http.send(
        TransportRequest(
            method = if (json == null) "GET" else "POST",
            url = url,
            headers = if (json == null) HttpHeaders() else HttpHeaders.of("Content-Type" to "application/json"),
            body = json?.encodeToByteArray(),
            timeout = 45.seconds,
            purpose = purpose,
        ),
    )
    check(response.status == 200) { "${response.status} $url" }
    return response
}

private suspend fun amdCollateral(params: AmdSnpCollateralParams): SnpCollateral = coroutineScope {
    suspend fun get(path: String) = fetch("https://kdsintf.amd.com$path", RequestPurpose.AMD_KDS).body

    val crl = get(params.crlPath)
    val vcek = params.vcekPath?.let { async { get(it) } }
    val chain = params.chainPath?.let { async { get(it) } }
    SnpCollateral(crl, vcek?.await(), chain?.await())
}

private suspend fun intelCollateral(params: IntelCollateralParams): IntelTdxCollateral = coroutineScope {
    suspend fun pcs(path: String): IntelPcsResponse {
        val response = fetch("https://api.trustedservices.intel.com$path", RequestPurpose.INTEL_PCS)
        return IntelPcsResponse(response.body, response.headers)
    }

    val pckCrl = async { pcs("/sgx/certification/v4/pckcrl?ca=${params.ca}&encoding=der") }
    val tcbInfo = async { pcs("/tdx/certification/v4/tcb?fmspc=${params.fmspc}") }
    val qeIdentity = async { pcs("/tdx/certification/v4/qe/identity?update=standard") }
    val rootCaCrl = async {
        fetch("https://certificates.trustedservices.intel.com/IntelSGXRootCA.der", RequestPurpose.INTEL_PCS).body
    }
    IntelTdxCollateral(pckCrl.await(), tcbInfo.await(), qeIdentity.await(), rootCaCrl.await())
}

private suspend fun nvidiaCollateral(payload: String): GpuCollateral = coroutineScope {
    val base = "https://nras.attestation.nvidia.com"
    val verdict = async { fetch("$base/v3/attest/gpu", RequestPurpose.NVIDIA_NRAS, json = payload) }
    val keys = async { fetch("$base/.well-known/jwks.json", RequestPurpose.NVIDIA_NRAS) }
    val entry = JsonNode.parse(verdict.await().body)[0]
    val jwt = entry?.get(1)?.stringValue
    check(entry?.get(0)?.stringValue == "JWT" && jwt != null) { "NRAS response is missing its overall JWT" }
    GpuCollateral(payload, jwt, keys.await().body)
}
