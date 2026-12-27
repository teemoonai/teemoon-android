package ai.teemoon.nearai

import ai.teemoon.sigstore.TrustedRootKeeper
import ai.teemoon.sigstore.TrustedRootStore
import kotlin.time.Duration.Companion.seconds

/** Keeps public data between launches. Nothing it returns is trusted without its signatures. */
public interface SigstoreRootStore {
    /** Unique to this store in the process, such as its file's path. */
    public val name: String

    public suspend fun load(): ByteArray?

    public suspend fun save(state: ByteArray)
}

/** Asks Sigstore for its current keys at most once a week, when a build proof is about to be checked. Make one per process. */
public class SigstoreRootUpdates(store: SigstoreRootStore, transport: HttpTransport) {
    @get:JvmSynthetic
    internal val keeper: TrustedRootKeeper

    init {
        val download = SigstoreRootDownload(transport)
        val kept = object : TrustedRootStore {
            override val name: String get() = store.name
            override suspend fun load(): ByteArray? = store.load()
            override suspend fun save(state: ByteArray) = store.save(state)
        }
        keeper = TrustedRootKeeper({ url, limit -> download.contents(url, limit) }, kept)
    }
}

/** Fetches one file from Sigstore's repository. No other host and no redirect is accepted. */
public class SigstoreRootDownload(private val transport: HttpTransport) {
    public suspend fun contents(url: String, limit: Int): ByteArray? {
        if (!url.startsWith("https://$HOST/") || url.any { it in "?#@\\" }) throw NearAIException(ErrorCode.API_INVALID_INPUT, mapOf("field" to "url"))
        val response = transport.send(TransportRequest("GET", url, HEADERS, timeout = 15.seconds, maxResponseBytes = limit, purpose = RequestPurpose.PROVENANCE))
        val status = response.status
        if (status == 404) return null
        if (status != 200) throw NearAIException(ErrorCode.API_HTTP_STATUS, mapOf("status" to status), isRetryable = status == 429 || status >= 500)
        val body = response.body
        if (body.size > limit) throw NearAIException(ErrorCode.API_BODY_TOO_LARGE)
        return body
    }

    public companion object {
        public const val HOST: String = "tuf-repo-cdn.sigstore.dev"

        @get:JvmSynthetic
        internal val HEADERS: HttpHeaders = HttpHeaders.of("User-Agent" to "tuf", "Accept" to "*/*", "Accept-Language" to "*", "Accept-Encoding" to "identity")
    }
}

/** Which trusted root a build proof was checked under. */
public enum class SigstoreRootSource(
    public val code: String,
) {
    GIVEN("given"),

    BUILT_IN("built_in"),

    UPDATED("updated"),
}
