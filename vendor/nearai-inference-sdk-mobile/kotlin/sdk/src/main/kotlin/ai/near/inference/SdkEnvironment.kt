package ai.near.inference

import ai.near.inference.verifier.VerifierEngine
import ai.near.inference.verifier.VerifierLimits
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What the SDK touches outside its own memory: network and limits. */
public class SdkEnvironment internal constructor(
    public val transport: HttpTransport = UrlConnectionTransport(),
    @property:SdkClockApi public val clock: SdkClock,
    internal val timeouts: SdkTimeouts = SdkTimeouts(),
    internal val caches: VerifiedCaches,
    /** Bounds on every module call. */
    public val verifierLimits: VerifierLimits = VerifierLimits.MOBILE,
    /** Runs the pinned modules. On Android take `AndroidVerifierEngine.create(context)`. */
    public val verifierEngine: VerifierEngine? = null,
    /** Asks Sigstore for its current keys at most once a week, when a build proof is about to be checked. Make one per process. */
    public val sigstoreRootUpdates: SigstoreRootUpdates? = null,
) {
    @JvmOverloads
    public constructor(
        transport: HttpTransport = UrlConnectionTransport(),
        verifierLimits: VerifierLimits = VerifierLimits.MOBILE,
        verifierEngine: VerifierEngine? = null,
        sigstoreRootUpdates: SigstoreRootUpdates? = null,
    ) : this(transport, SdkClock.system, SdkTimeouts(), VerifiedCaches.shared, verifierLimits, verifierEngine, sigstoreRootUpdates)

    /** Under a clock of its own, with caches of its own. */
    @SdkClockApi
    @JvmOverloads
    public constructor(
        transport: HttpTransport = UrlConnectionTransport(),
        clock: SdkClock,
        verifierLimits: VerifierLimits = VerifierLimits.MOBILE,
        verifierEngine: VerifierEngine? = null,
        sigstoreRootUpdates: SigstoreRootUpdates? = null,
    ) : this(transport, clock, SdkTimeouts(), VerifiedCaches(clock), verifierLimits, verifierEngine, sigstoreRootUpdates)

    public companion object {
        @JvmStatic
        public val default: SdkEnvironment get() = SdkEnvironment()
    }
}

/** Time limits by kind of request. */
internal class SdkTimeouts(
    val attestation: Duration = 30.seconds,
    val session: Duration = 60.seconds,
    val amdKds: Duration = 15.seconds,
    val intelPcs: Duration = 15.seconds,
    val nvidia: Duration = 20.seconds,
    val provenance: Duration = 30.seconds,
    /** How long a call to a model waits for the reply to begin, and then for each next piece of it. */
    val inference: Duration = 120.seconds,
)

/** The services used when the caller names none. */
internal object ServiceHosts {
    const val CLOUD_API = "https://cloud-api.near.ai/v1"
    const val AMD_KDS = "https://kdsintf.amd.com"
    const val INTEL_PCS = "https://api.trustedservices.intel.com"
    const val INTEL_CERTIFICATES = "https://certificates.trustedservices.intel.com"
    const val NVIDIA_NRAS = "https://nras.attestation.nvidia.com"
    const val GITHUB_API = "https://api.github.com"

    fun hostNames(): List<String> =
        listOf(CLOUD_API, AMD_KDS, INTEL_PCS, INTEL_CERTIFICATES, NVIDIA_NRAS, GITHUB_API).map { java.net.URI(it).host }
}
