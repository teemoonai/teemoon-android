@file:JvmName("InferenceClients")

package ai.teemoon.nearai.android

import ai.teemoon.nearai.AttestationClient
import ai.teemoon.nearai.DeploymentPolicy
import ai.teemoon.nearai.DeploymentVerifier
import ai.teemoon.nearai.E2eeKeyMode
import ai.teemoon.nearai.E2eeVersion
import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.HttpTransport
import ai.teemoon.nearai.InferenceClient
import ai.teemoon.nearai.SdkEnvironment
import ai.teemoon.nearai.SdkTimeouts
import ai.teemoon.nearai.SigningAlgorithm
import ai.teemoon.nearai.SigstoreRootUpdates
import ai.teemoon.nearai.UrlConnectionTransport
import ai.teemoon.nearai.VerifiedCaches
import ai.teemoon.nearai.verifier.TcbStatus
import ai.teemoon.nearai.verifier.VerifierLimits
import ai.teemoon.nearai.verifier.android.AndroidVerifierEngine
import android.content.Context
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/** The SDK's client with the verifier engine included. */
@JvmName("create")
@JvmOverloads
public fun InferenceClient(
    context: Context,
    apiKey: String?,
    e2ee: Boolean = false,
    baseUrl: String = AttestationClient.DEFAULT_BASE_URL,
    headers: HttpHeaders = HttpHeaders(),
    maxRetries: Int = 0,
    e2eeVersion: E2eeVersion = E2eeVersion.V4,
    modelKeyMode: E2eeKeyMode? = null,
    ohttp: Boolean = false,
    signingAlgorithm: SigningAlgorithm = SigningAlgorithm.ED25519,
    tlsBinding: Boolean = true,
    attestationTtl: Duration = 1.hours,
    responseTtl: Duration = 1.hours,
    acceptedTcbStatuses: List<TcbStatus>? = null,
    gatewayAcceptedTcbStatuses: List<TcbStatus>? = null,
    requireGpuEvidence: Boolean = false,
    deploymentPolicy: DeploymentPolicy? = null,
    modelDeploymentVerifier: DeploymentVerifier? = null,
    gatewayDeploymentVerifier: DeploymentVerifier? = null,
    transport: HttpTransport = UrlConnectionTransport(),
    timeouts: SdkTimeouts = SdkTimeouts(),
    verifierLimits: VerifierLimits = VerifierLimits.MOBILE,
): InferenceClient = InferenceClient(
    apiKey = apiKey,
    e2ee = e2ee,
    baseUrl = baseUrl,
    headers = headers,
    maxRetries = maxRetries,
    e2eeVersion = e2eeVersion,
    modelKeyMode = modelKeyMode,
    ohttp = ohttp,
    signingAlgorithm = signingAlgorithm,
    tlsBinding = tlsBinding,
    attestationTtl = attestationTtl,
    responseTtl = responseTtl,
    acceptedTcbStatuses = acceptedTcbStatuses,
    gatewayAcceptedTcbStatuses = gatewayAcceptedTcbStatuses,
    requireGpuEvidence = requireGpuEvidence,
    deploymentPolicy = deploymentPolicy,
    modelDeploymentVerifier = modelDeploymentVerifier,
    gatewayDeploymentVerifier = gatewayDeploymentVerifier,
    environment = SdkEnvironment(
        context, transport = transport, timeouts = timeouts, verifierLimits = verifierLimits,
    ),
)

/** The SDK's environment with the verifier engine included. */
@JvmName("createEnvironment")
@JvmOverloads
public fun SdkEnvironment(
    context: Context,
    transport: HttpTransport = UrlConnectionTransport(),
    timeouts: SdkTimeouts = SdkTimeouts(),
    caches: VerifiedCaches = VerifiedCaches.shared,
    verifierLimits: VerifierLimits = VerifierLimits.MOBILE,
    sigstoreRootUpdates: SigstoreRootUpdates? = null,
): SdkEnvironment = SdkEnvironment(
    transport = transport,
    timeouts = timeouts,
    caches = caches,
    verifierLimits = verifierLimits,
    verifierEngine = AndroidVerifierEngine.create(context.applicationContext),
    sigstoreRootUpdates = sigstoreRootUpdates,
)
