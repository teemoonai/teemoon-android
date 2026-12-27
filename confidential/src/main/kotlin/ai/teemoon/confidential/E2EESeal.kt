// android leads (docs/SDK_ADOPTION.md, step 7, 2026-12-22); iOS port pending (1.2.2). Until 1.2.1 the seal and the openers were teemoon's
// own (teemoon/Confidential/E2EEPeer.swift, E2EEV4.swift); that code is now the tests' independent reading of the format (testFixtures,
// ReferenceE2EE.kt), and near.ai's shared SDK seals and opens every message.
//
// near.ai E2EE v4: the whole request body in one padded envelope sealed to the model's attested key, bound to the reply key, the path, the
// model and the stream flag; the reply keyed from that request's shared secret and bound to its nonce, complete only at its authenticated end.
package ai.teemoon.confidential

import ai.teemoon.nearai.E2eeModelKey
import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.PreparedE2eeChatRequest
import ai.teemoon.nearai.RequestPurpose
import ai.teemoon.nearai.SigningAlgorithm
import ai.teemoon.nearai.TransportRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import org.bouncycastle.math.ec.rfc7748.X25519
import java.math.BigInteger

sealed class E2EEError(message: String) : Exception(message) {
    /** A reply that didn't open: the turn fails and nothing of it is shown past what was already authenticated. */
    object DecryptionFailed : E2EEError("Decryption failed")
    /** The model's enclave said, authenticated, that it stopped before the reply's end: every chunk before it opened. */
    object Aborted : E2EEError("The model stopped before the end of its reply")
    /** A request that promised sealing could not be encrypted. Fail-closed: thrown BEFORE anything touches the wire; plaintext is never sent as a fallback under an E2EE promise. */
    object EncryptionFailed : E2EEError("Encryption failed — the request was not sent")
}

/**
 * The model a request is sealed to: the key of a report that verified. The SDK's [E2eeModelKey] has no public constructor and comes only
 * from a `VerifiedAttestation`, so nothing here can seal to a key no check vouched for: not a saved one, not one read off the wire.
 * [key] null is a record with a key and no verified report behind it (a preview, a test's): it counts as a peer for what the screens and
 * the gate read, as before, and refuses to seal.
 */
class E2EEPeer private constructor(private val key: E2eeModelKey?, val modelPubKeyHex: String) {
    /**
     * [body], a chat completions request to [url], sealed as v4 with a fresh client key and nonce. Its model must be the attested id (near.ai
     * refuses an alias under v4). Throws [E2EEError.EncryptionFailed], and then nothing may be sent.
     */
    fun seal(url: String, body: ByteArray): SealedChat {
        val key = key ?: throw E2EEError.EncryptionFailed
        val prepared = try { PreparedE2eeChatRequest.prepareV4(TransportRequest("POST", url, HttpHeaders(), body, purpose = RequestPurpose.INFERENCE), key) } catch (_: NearAIException) { throw E2EEError.EncryptionFailed }
        return SealedChat(prepared)
    }

    companion object {
        /** The peer of [attestation]: the key its chosen report verified with, held to be the one the record names. Null: nothing to seal to. */
        fun of(attestation: AttestationRecord): E2EEPeer? {
            val key = attestation.modelEd25519PubKey?.takeIf(::keyUsable) ?: return null
            val check = attestation.modelCheck ?: return E2EEPeer(null, key.toHex())
            val verified = check.verified?.let { v -> try { v.e2eeModelKey() } catch (_: NearAIException) { null } } ?: return null
            return if (verified.signingAlgorithm == SigningAlgorithm.ED25519 && verified.publicKey.lowercase() == key.toHex()) of(verified) else null
        }

        fun of(key: E2eeModelKey): E2EEPeer = E2EEPeer(key, key.publicKey.lowercase())

        /**
         * Whether a request can be sealed to [modelEd25519PubKey]: 32 bytes whose X25519 form, u = (1 + y) / (1 - y), is not of low order. A
         * low-order one would give a secret anyone knows, so no peer exists for it and no send is possible under the E2EE promise. A read of
         * "could this send be sealed" asks this and draws no client key; the SDK checks the point again when it seals.
         */
        fun keyUsable(modelEd25519PubKey: ByteArray): Boolean {
            if (modelEd25519PubKey.size != 32) return false
            val y = BigInteger(1, modelEd25519PubKey.reversedArray()).clearBit(255).mod(P)
            if (y == BigInteger.ONE) return false
            val u = ((BigInteger.ONE + y) * (BigInteger.ONE - y).modInverse(P)).mod(P).toByteArray().reversedArray().copyOf(32)
            return X25519.calculateAgreement(ByteArray(32) { 1 }, 0, u, 0, ByteArray(32), 0)
        }
        private val P = BigInteger.ONE.shiftLeft(255) - BigInteger.valueOf(19)
    }
}

/** One sealed request and the only thing that opens its reply. Serves one request. */
class SealedChat internal constructor(private val prepared: PreparedE2eeChatRequest) {
    /** The bytes to send, and what a receipt is over. */
    val body: ByteArray = prepared.request.body ?: throw E2EEError.EncryptionFailed
    /** What goes beside the caller's own headers: the version, the two keys, no aliasing. */
    val headers: Map<String, String> = prepared.request.headers.associate { it.first to it.second }

    /**
     * The plaintext events of a streamed reply, one record at a time as each one authenticates. [wire] is the body as it arrives and is read
     * in the collector's coroutine. Throws [E2EEError.DecryptionFailed] for anything that isn't the whole reply to this request: a plaintext
     * chunk, a frame out of order or of another request, an end that never came; [E2EEError.Aborted] for an authenticated abort.
     */
    fun open(wire: Flow<ByteArray>): Flow<ByteArray> = prepared.decryptSse(wire).catch { e ->
        throw if (e !is NearAIException) e else if (e.code == ErrorCode.API_STREAM_ABORTED) E2EEError.Aborted else E2EEError.DecryptionFailed }

    /** A reply that is not a stream. Every request teemoon seals asks for one, so the SDK refuses it. */
    fun openJson(wire: ByteArray): ByteArray = try { prepared.decryptJson(wire) } catch (_: NearAIException) { throw E2EEError.DecryptionFailed }
}

/** The version a sealed request carried, read from the header that went out, and the expert view's line for it (teemoon-ios docs/E2EE_V3.md "The expert view"). */
object E2EEVersionCopy {
    /**
     * Final wording (the maintainer, 2026-11-29; iOS): 1.1.1's label · value style. A change is a new go.
     * It rides as a second line of the expert chain's encryption target, after a sealed send only.
     */
    fun expertLine(version: String?): String? = version?.let { "encryption · near.ai E2EE v$it" }

    fun version(sentWith: Map<String, String>?): String? = sentWith?.entries?.firstOrNull { it.key.equals("X-Encryption-Version", ignoreCase = true) }?.value
}
