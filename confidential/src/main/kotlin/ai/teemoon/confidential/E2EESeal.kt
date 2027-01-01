// android leads (docs/SDK_ADOPTION.md, step 7, 2026-12-22); iOS port pending (1.2.2). Until 1.2.1 the seal and the openers were teemoon's
// own (teemoon/Confidential/E2EEPeer.swift, E2EEV4.swift); that code is now the tests' independent reading of the format (testFixtures,
// ReferenceE2EE.kt), and near.ai's shared SDK seals and opens every message.
//
// near.ai E2EE v4: the whole request body in one padded envelope sealed to the model's attested key, bound to the reply key, the path, the
// model and the stream flag; the reply keyed from that request's shared secret and bound to its nonce, complete only at its authenticated end.
package ai.teemoon.confidential

import ai.near.inference.E2eeModelKey
import ai.near.inference.ModelResponseContext
import ai.near.inference.VerifiedAttestation
import ai.near.inference.HttpHeaders
import ai.near.inference.ErrorCode
import ai.near.inference.NearAIException
import ai.near.inference.PreparedE2eeChatRequest
import ai.near.inference.SigningAlgorithm
import ai.near.inference.TransportRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

enum class NearEncryption(val signingAlgorithm: SigningAlgorithm, val signatureName: String) {
    POST_QUANTUM(SigningAlgorithm.ML_DSA_65, "ml-dsa-65"),
    TODAY(SigningAlgorithm.ED25519, "ed25519");

    companion object {
        fun of(algorithm: SigningAlgorithm?): NearEncryption? = entries.firstOrNull { it.signingAlgorithm == algorithm }
    }
}

class NearSealedKey private constructor(val encryption: NearEncryption, val id: String) {
    override fun equals(other: Any?) = other is NearSealedKey && encryption == other.encryption && id == other.id
    override fun hashCode() = 31 * encryption.hashCode() + id.hashCode()
    override fun toString() = "NearSealedKey($encryption, ${id.take(16)})"

    companion object {
        fun named(encryption: NearEncryption, id: String) = NearSealedKey(encryption, id.lowercase().removePrefix("0x"))
        fun today(ed25519: ByteArray) = named(NearEncryption.TODAY, ed25519.toHex())

        internal fun of(verified: VerifiedAttestation): NearSealedKey? {
            val key = try { verified.e2eeModelKey() } catch (_: NearAIException) { return null }
            return when (NearEncryption.of(key.signingAlgorithm)) {
                NearEncryption.POST_QUANTUM -> verified.modelKeyId?.let { named(NearEncryption.POST_QUANTUM, it) }
                NearEncryption.TODAY -> named(NearEncryption.TODAY, key.publicKey)
                null -> null
            }
        }
    }
}

val ReportCheck.sealedKey: NearSealedKey? get() = verified?.let(NearSealedKey::of)

class E2EEPeer private constructor(private val key: E2eeModelKey?, val sealedKey: NearSealedKey, internal val report: VerifiedAttestation?) {
    fun seal(url: String, body: ByteArray): SealedChat {
        val key = key?.takeIf { NearEncryption.of(it.signingAlgorithm) == sealedKey.encryption } ?: throw E2EEError.EncryptionFailed
        val prepared = try { PreparedE2eeChatRequest.prepareV4(TransportRequest("POST", url, HttpHeaders(), body), key) } catch (_: NearAIException) { throw E2EEError.EncryptionFailed }
        return SealedChat(prepared).also { it.sealedTo = this }
    }

    companion object {
        fun of(attestation: AttestationRecord, skippingStale: Set<NearSealedKey> = emptySet()): E2EEPeer? {
            val carried = attestation.sealedKey ?: return null
            if (carried.encryption == NearEncryption.TODAY && !attestation.modelKeyUsable) return null
            val check = attestation.modelCheck ?: return E2EEPeer(null, carried, null).takeIf { carried !in skippingStale }
            val machines = listOf(carried to check) + attestation.modelCandidates?.enclaves.orEmpty()
                .filter { it.result == ModelCandidates.Result.Clean }.mapNotNull { e -> e.sealedKey?.let { k -> e.check?.let { k to it } } }
            return machines.firstNotNullOfOrNull { (named, check) -> if (named in skippingStale || named.encryption != carried.encryption) null else of(check, named) }
        }

        internal fun of(check: ReportCheck, named: NearSealedKey): E2EEPeer? {
            val verified = check.verified?.takeIf { NearSealedKey.of(it) == named } ?: return null
            return try { E2EEPeer(verified.e2eeModelKey(), named, verified) } catch (_: NearAIException) { null }
        }

        fun of(key: E2eeModelKey): E2EEPeer? = NearEncryption.of(key.signingAlgorithm)?.let { E2EEPeer(key, NearSealedKey.named(it, key.publicKey), null) }

        // external: a low-order X25519 point gives a shared secret anyone knows, so no request is sealed to one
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

class SealedReceipt internal constructor(internal val report: VerifiedAttestation, internal val context: ModelResponseContext)

class StaleKeys {
    private var noted: Pair<Any, Set<NearSealedKey>>? = null

    private fun mark(record: AttestationRecord): Any = record.fetchedAt to record.modelNonce

    @Synchronized private fun on(record: AttestationRecord): Set<NearSealedKey> = noted?.takeIf { it.first == mark(record) }?.second.orEmpty()

    @Synchronized fun note(key: NearSealedKey, record: AttestationRecord) { noted = mark(record) to (on(record) + key) }

    fun holdsAny(record: AttestationRecord): Boolean = on(record).isNotEmpty()

    fun holdsEveryKeyOf(record: AttestationRecord): Boolean = on(record).let { it.isNotEmpty() && E2EEPeer.of(record) != null && E2EEPeer.of(record, it) == null }

    fun current(peer: E2EEPeer, record: AttestationRecord): E2EEPeer? = on(record).let { if (peer.sealedKey in it) E2EEPeer.of(record, it) else peer }
}

object StaleModelKey {
    // external: near.ai answers so before it takes a message sealed to a key its machine no longer holds
    fun says(status: Int, errorBody: String?): Boolean {
        val code = runCatching { ((Json.parseToJsonElement(errorBody.orEmpty()) as? JsonObject)?.get("error") as? JsonObject)?.get("code") as? JsonPrimitive }
            .getOrNull()?.takeIf { it.isString }?.content
        return (status == 409 && code == "stale_model_key") || (status in setOf(429, 503) && code == "ephemeral_replica_unavailable")
    }
}

/** One sealed request and the only thing that opens its reply. Serves one request. */
class SealedChat internal constructor(private val prepared: PreparedE2eeChatRequest) {
    internal val responseContext: ModelResponseContext? get() = prepared.responseContext
    var sealedTo: E2EEPeer? = null
        internal set
    val receipt: SealedReceipt? get() = sealedTo?.report?.let { report -> responseContext?.let { SealedReceipt(report, it) } }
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
     * Final wording (iOS): 1.1.1's label · value style. A change is a new go.
     * It rides as a second line of the expert chain's encryption target, after a sealed send only.
     */
    fun expertLine(version: String?): String? = version?.let { "encryption · near.ai E2EE v$it" }

    fun version(sentWith: Map<String, String>?): String? = sentWith?.entries?.firstOrNull { it.key.equals("X-Encryption-Version", ignoreCase = true) }?.value
}
