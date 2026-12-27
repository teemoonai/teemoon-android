package ai.teemoon.nearai

import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Every request goes through this. A custom transport is part of the trust boundary: it must verify TLS, follow no redirect and
 * enforce the pin.
 */
public interface HttpTransport {
    public suspend fun send(request: TransportRequest): TransportResponse
    public suspend fun stream(request: TransportRequest): TransportStreamingResponse
}

public enum class RequestPurpose(public val wireName: String) {
    ATTESTATION("attestation"),
    SIGNATURE("signature"),
    INFERENCE("inference"),
    OHTTP_RELAY("ohttpRelay"),
    INTEL_PCS("intelPCS"),
    AMD_KDS("amdKDS"),
    NVIDIA_NRAS("nvidiaNRAS"),
    GOLDEN_MEASUREMENTS("goldenMeasurements"),

    PROVENANCE("provenance"),
}

public class HttpHeaders(fields: List<Pair<String, String>> = emptyList()) : Iterable<Pair<String, String>> {
    private val fields: List<Pair<String, String>> = fields.toList()

    public operator fun get(name: String): String? = fields.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    public fun values(name: String): List<String> = fields.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }

    public fun with(name: String, value: String): HttpHeaders = HttpHeaders(without(name).fields + (name to value))

    public fun adding(name: String, value: String): HttpHeaders = HttpHeaders(fields + (name to value))

    public fun without(name: String): HttpHeaders = HttpHeaders(fields.filterNot { it.first.equals(name, ignoreCase = true) })

    public val size: Int get() = fields.size

    override fun iterator(): Iterator<Pair<String, String>> = fields.iterator()

    override fun equals(other: Any?): Boolean = other is HttpHeaders && fields == other.fields
    override fun hashCode(): Int = fields.hashCode()
    override fun toString(): String = "HttpHeaders(${fields.map { it.first }})"

    public companion object {
        @JvmStatic public fun of(vararg fields: Pair<String, String>): HttpHeaders = HttpHeaders(fields.toList())
    }
}

public class TransportRequest @JvmOverloads constructor(
    public val method: String,
    public val url: String,
    public val headers: HttpHeaders = HttpHeaders(),
    body: ByteArray? = null,
    public val timeout: Duration = 30.seconds,
    /** Reading stops past this with `api.body_too_large`. */
    public val maxResponseBytes: Int = 16 shl 20,
    pinnedSpkiSha256: ByteArray? = null,
    public val purpose: RequestPurpose,
) {
    private val bodyBytes = body?.copyOf()
    private val pin = pinnedSpkiSha256?.copyOf()

    public val body: ByteArray? get() = bodyBytes?.copyOf()

    /** SHA-256 of the SubjectPublicKeyInfo that the server's certificate must carry. */
    public val pinnedSpkiSha256: ByteArray? get() = pin?.copyOf()

    init {
        require(maxResponseBytes >= 0) { "maxResponseBytes must not be negative" }
        require(pin == null || pin.size == 32) { "an SPKI pin is 32 bytes of SHA-256" }
    }

    public fun copy(
        method: String = this.method,
        url: String = this.url,
        headers: HttpHeaders = this.headers,
        body: ByteArray? = this.bodyBytes,
        timeout: Duration = this.timeout,
        maxResponseBytes: Int = this.maxResponseBytes,
        pinnedSpkiSha256: ByteArray? = this.pin,
        purpose: RequestPurpose = this.purpose,
    ): TransportRequest = TransportRequest(method, url, headers, body, timeout, maxResponseBytes, pinnedSpkiSha256, purpose)

    override fun toString(): String = "TransportRequest($method $url, purpose=$purpose, pinned=${pin != null})"
}

public class TransportResponse @JvmOverloads constructor(
    public val status: Int,
    public val headers: HttpHeaders = HttpHeaders(),
    body: ByteArray = ByteArray(0),
    peerSpkiSha256: ByteArray? = null,
) {
    private val bodyBytes = body.copyOf()
    private val peer = peerSpkiSha256?.copyOf()

    public val body: ByteArray get() = bodyBytes.copyOf()

    /** The key observed on this connection. Never copy the pin here. */
    public val peerSpkiSha256: ByteArray? get() = peer?.copyOf()

    override fun toString(): String = "TransportResponse($status, ${bodyBytes.size} bytes)"
}

/** Close it when its body is not read to the end. */
public class TransportStreamingResponse @JvmOverloads constructor(
    public val status: Int,
    public val headers: HttpHeaders,
    public val body: Flow<ByteArray>,
    peerSpkiSha256: ByteArray?,
    onClose: () -> Unit = {},
) : AutoCloseable {
    private val peer = peerSpkiSha256?.copyOf()
    public val peerSpkiSha256: ByteArray? get() = peer?.copyOf()

    private val closer = java.util.concurrent.atomic.AtomicReference(onClose)

    override fun close() {
        closer.getAndSet(null)?.invoke()
    }
}
