package ai.teemoon.nearai

import ai.teemoon.nearai.verifier.VerifierEngine
import ai.teemoon.nearai.verifier.VerifierLimits
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What the SDK touches outside its own memory: network, clock, caches and limits. */
public class SdkEnvironment
@SdkClockApi
@JvmOverloads
constructor(
    public val transport: HttpTransport = UrlConnectionTransport(),
    @property:SdkClockApi public val clock: SdkClock,
    public val timeouts: SdkTimeouts = SdkTimeouts(),
    public val caches: VerifiedCaches = VerifiedCaches.shared,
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
        timeouts: SdkTimeouts = SdkTimeouts(),
        caches: VerifiedCaches = VerifiedCaches.shared,
        verifierLimits: VerifierLimits = VerifierLimits.MOBILE,
        verifierEngine: VerifierEngine? = null,
        sigstoreRootUpdates: SigstoreRootUpdates? = null,
    ) : this(transport, SdkClock.system, timeouts, caches, verifierLimits, verifierEngine, sigstoreRootUpdates)

    public companion object {
        @JvmStatic
        public val default: SdkEnvironment get() = SdkEnvironment()
    }
}

/** Time limits by kind of request. */
public class SdkTimeouts @JvmOverloads constructor(
    public val attestation: Duration = 30.seconds,
    public val session: Duration = 60.seconds,
    public val amdKds: Duration = 15.seconds,
    public val intelPcs: Duration = 15.seconds,
    public val nvidia: Duration = 20.seconds,
    public val goldenMeasurements: Duration = 20.seconds,
    public val provenance: Duration = 30.seconds,
)

/** Hosts the SDK contacts with nothing else configured. */
public object NearAIHosts {
    public const val CLOUD_API: String = "https://cloud-api.near.ai/v1"
    public const val AMD_KDS: String = "https://kdsintf.amd.com"
    public const val INTEL_PCS: String = "https://api.trustedservices.intel.com"
    public const val INTEL_CERTIFICATES: String = "https://certificates.trustedservices.intel.com"
    public const val NVIDIA_NRAS: String = "https://nras.attestation.nvidia.com"
    public const val GITHUB: String = "https://github.com"
    public const val GITHUB_RAW: String = "https://raw.githubusercontent.com"

    public const val GITHUB_API: String = "https://api.github.com"

    @JvmField public val ALL: List<String> = listOf(CLOUD_API, AMD_KDS, INTEL_PCS, INTEL_CERTIFICATES, NVIDIA_NRAS, GITHUB, GITHUB_RAW, GITHUB_API)

    @JvmStatic
    public fun hostNames(): List<String> = ALL.map { java.net.URI(it).host }
}
