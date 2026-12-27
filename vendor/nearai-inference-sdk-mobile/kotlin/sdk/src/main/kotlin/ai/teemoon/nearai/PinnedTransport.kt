// Ported from nearai/inference-sdk go/api.go NewPinnedTransport (MIT, Copyright (c) 2026 NEAR AI).
package ai.teemoon.nearai

import java.security.MessageDigest

/** Sets an SPKI pin on every request and checks the reported peer again. */
public class PinnedTransport(private val base: HttpTransport, spkiSha256: ByteArray) : HttpTransport {
    private val pin = spkiSha256.copyOf()

    init {
        if (pin.size != 32) throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "spkiSha256")
    }

    public constructor(base: HttpTransport, spkiFingerprint: String) : this(
        base, AttestationDecoding.hexSize(spkiFingerprint, 32) ?: throw NearAIException.detail(ErrorCode.INPUT_INVALID, "field", "spkiFingerprint"),
    )

    override suspend fun send(request: TransportRequest): TransportResponse {
        val response = base.send(pinned(request))
        check(response.peerSpkiSha256)
        return response
    }

    override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
        val response = base.stream(pinned(request))
        check(response.peerSpkiSha256)
        return response
    }

    private fun pinned(request: TransportRequest): TransportRequest {
        if (!request.url.startsWith("https://", ignoreCase = true)) {
            throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "pinnedSpkiSha256")
        }
        return request.copy(pinnedSpkiSha256 = pin)
    }

    private fun check(peer: ByteArray?) {
        if (peer == null || !MessageDigest.isEqual(peer, pin)) throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH)
    }
}
