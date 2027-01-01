@file:JvmName("InferenceClients")

package ai.near.inference.android

import ai.near.inference.AttestationClient
import ai.near.inference.DeploymentPolicy
import ai.near.inference.DeploymentVerifier
import ai.near.inference.E2eeKeyMode
import ai.near.inference.E2eeVersion
import ai.near.inference.HttpHeaders
import ai.near.inference.HttpTransport
import ai.near.inference.InferenceClient
import ai.near.inference.SdkEnvironment
import ai.near.inference.SigningAlgorithm
import ai.near.inference.SigstoreRootUpdates
import ai.near.inference.UrlConnectionTransport
import ai.near.inference.verifier.TcbStatus
import ai.near.inference.verifier.VerifierLimits
import ai.near.inference.verifier.android.AndroidVerifierEngine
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
        context, transport = transport, verifierLimits = verifierLimits,
    ),
)

/** The SDK's environment with the verifier engine included. */
@JvmName("createEnvironment")
@JvmOverloads
public fun SdkEnvironment(
    context: Context,
    transport: HttpTransport = UrlConnectionTransport(),
    verifierLimits: VerifierLimits = VerifierLimits.MOBILE,
    sigstoreRootUpdates: SigstoreRootUpdates? = null,
): SdkEnvironment = SdkEnvironment(
    transport = transport,
    verifierLimits = verifierLimits,
    verifierEngine = AndroidVerifierEngine.create(context.applicationContext),
    sigstoreRootUpdates = sigstoreRootUpdates,
)
