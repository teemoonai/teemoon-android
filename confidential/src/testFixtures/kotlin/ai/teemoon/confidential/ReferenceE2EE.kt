// TEST CODE. teemoon's own reading of near.ai's E2EE v3 and v4, shipped until 1.2.1 and the tests' alone since near.ai's shared SDK seals and
// opens (docs/SDK_ADOPTION.md, step 7, 2026-12-22): it keeps the conformance kit's byte suites running until the kit retires them (Q5), and
// stands in for the model's enclave, so a message the SDK seals is opened by code that shares nothing with it.
// ports: teemoon/Confidential/E2EEPeer.swift (iOS v1.3.0; E2EEPeer, E2EEError, E2EEEnvelope, Ed25519ToX25519, Fe)
//        teemoon/Confidential/E2EEStreamCodec.swift (iOS v1.2.1)
//        (iOS feat/e2ee-v3, not yet on iOS main; spec teemoon-ios docs/E2EE_V3.md and kit conformance/e2ee-v3.json 1.0.0 at 1d049468)
//
// near.ai E2EE v3 on top of XChaChaPoly (teemoon-ios docs/E2EE_V3.md (iOS, not in its public tree)). Requests bind each field to its label and the reply
// key (E2EEV3.kt); replies use the same envelope with empty AAD.
//   1. Ephemeral X25519 ECDH → shared secret
//   2. HKDF-SHA256(shared, info: "ed25519_encryption") → 32-byte key
//   3. XChaCha20-Poly1305 (see XChaChaPoly.kt), AAD = the v3 field AAD for a request field, empty for a reply
//   4. Wire format: ephemeral_pub (32) || nonce (24) || ciphertext+tag
//
// Ed25519→X25519 conversion (Ed25519ToX25519 + Fe) uses GF(2^255-19)
// arithmetic ported from TweetNaCl (public domain); the conformance kit's
// crypto class cross-checks both directions against CryptoKit.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.bouncycastle.math.ec.rfc7748.X25519
import org.bouncycastle.math.ec.rfc8032.Ed25519
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.nio.ByteBuffer

/** What this reading of the format refuses with; the app's own errors are E2EESeal.kt's. */
sealed class ReferenceE2EEError(message: String) : Exception(message) {
    object InvalidHex : ReferenceE2EEError("Invalid hex string")
    object InvalidUTF8 : ReferenceE2EEError("Decrypted data is not valid UTF-8")
    object InvalidKeyLength : ReferenceE2EEError("Invalid key length (expected 32 bytes)")
    object DecryptionFailed : ReferenceE2EEError("Decryption failed")
    object LowOrderPublicKey : ReferenceE2EEError("Model public key converts to a low-order point")
    object EncryptionFailed : ReferenceE2EEError("Encryption failed")
    object MissingRequestAAD : ReferenceE2EEError("A request field had no v3 binding")
    class MalformedReply(val path: String) : ReferenceE2EEError("The encrypted answer is malformed at $path")
}

// MARK: - E2EE peer

/** The client's key material paired with one model's public identity — everything needed to encrypt requests to, and decrypt responses from, a specific attested model. */
class ReferencePeer private constructor(
    /** Client Ed25519 seed (public key goes in X-Client-Pub-Key). */
    private val signingSeed: ByteArray,
    /** Client X25519 private key derived from the Ed25519 seed (used to decrypt responses). */
    val agreementPrivateKey: ByteArray,
    /** Model's X25519 public key (converted from Ed25519). */
    val modelX25519PubKey: ByteArray,
    /** Model's Ed25519 public key hex for the X-Model-Pub-Key header. */
    val modelPubKeyHex: String,
) {
    /** Ed25519 public key hex for the X-Client-Pub-Key header. */
    val clientPubKeyHex: String = ByteArray(32).also { Ed25519.generatePublicKey(signingSeed, 0, it, 0) }.toHex()
    /** The client's X25519 public key — what the model encrypts responses to. */
    val agreementPublicKey: ByteArray get() = Ed25519ToX25519.x25519PublicKey(agreementPrivateKey)

    constructor(modelEd25519PubKey: ByteArray) : this(
        signingSeed = ByteArray(32).also { SecureRandom().nextBytes(it) },
        modelEd25519PubKey = modelEd25519PubKey)

    /** TEST SEAM: a fixed reply key (the kit's); production never passes it. */
    internal constructor(signingSeed: ByteArray, modelEd25519PubKey: ByteArray) : this(
        signingSeed, Ed25519ToX25519.privateKey(signingSeed), Ed25519ToX25519.publicKey(modelEd25519PubKey), modelEd25519PubKey.toHex())

    companion object {
        /**
         * Whether a peer could be made for [modelEd25519PubKey] — the constructor's own conversion of the model's key —
         * without drawing a client key. What a read of "could this send be sealed" asks; only a send makes a peer.
         */
        fun keyUsable(modelEd25519PubKey: ByteArray): Boolean = runCatching { Ed25519ToX25519.publicKey(modelEd25519PubKey) }.isSuccess
        /** TEST SEAM: a peer around a raw X25519 model key, BYPASSING the conversion guard, so the exploit suite can pin the layer below it. */
        fun bypassingConversion(modelX25519Key: ByteArray, modelPubKeyHex: String): ReferencePeer {
            val seed = ByteArray(32).also { SecureRandom().nextBytes(it) }
            return ReferencePeer(seed, Ed25519ToX25519.privateKey(seed), modelX25519Key, modelPubKeyHex)
        }
    }

    /** The v3 request AAD over this peer's reply key: the key in X-Client-Pub-Key. */
    val requestAAD: E2EERequestAAD = E2EERequestAAD(E2EESuite.ED25519, clientPubKeyHex.hexToBytes())

    /** HTTP headers for E2EE requests. The version is always [E2EEV3.VERSION]: never compute it from a server answer. */
    val headers: Map<String, String>
        get() = mapOf("X-Signing-Algo" to "ed25519", "X-Client-Pub-Key" to clientPubKeyHex, "X-Model-Pub-Key" to modelPubKeyHex,
            "X-Encryption-Version" to E2EEV3.VERSION, "X-Encrypt-All-Fields" to "true", "X-No-Aliasing" to "true")

    /** Seals one request field for the model under its v3 label. Returns hex-encoded wire format. */
    fun encrypt(plaintext: String, field: E2EEFieldLabel): String =
        E2EEEnvelope.sealRequestField(plaintext.toByteArray(Charsets.UTF_8), modelX25519PubKey, requestAAD.field(field)).toHex()

    /** Decrypts one reply field (empty AAD). Strictness lives in [E2EEReplyOpener]. */
    fun decrypt(hex: String): String {
        val data = hex.hexToBytesOrNull() ?: throw ReferenceE2EEError.InvalidHex
        val decrypted = E2EEEnvelope.open(data, agreementPrivateKey)
        return try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(decrypted)).toString() } catch (_: Exception) { throw ReferenceE2EEError.InvalidUTF8 }
    }

    /**
     * Seals every request field the v3 table names (teemoon-ios docs/E2EE_V3.md (iOS, not in its public tree)), each under its own label. A protected field of a type with no
     * sealed form throws [ReferenceE2EEError.EncryptionFailed]: never send it in the clear. "" and null go as they are.
     *
     * `tools[].function.parameters` is a JSON schema, not a string: it is serialized and sealed whole (key-by-key would leave its
     * shape readable), with sorted keys so the ciphertext is not gratuitously different per request for an identical schema. A
     * message `content` that is an array of parts is sealed the same way. Sealing the whole `parameters` whatever its type, the
     * reasoning, audio and legacy function-call fields, and the refusal of a wrong-typed protected field are new in v3.
     *
     * A body that does not parse, or has no `messages` array of objects, is returned UNCHANGED — the stream codec turns that into a
     * hard failure (nothing sealed, nothing sent). [sealing] is the kit's test seam; production never passes it.
     */
    fun encryptRequestBody(body: ByteArray, sealing: FieldSeal? = null): ByteArray {
        val root = runCatching { Json.parseToJsonElement(String(body, Charsets.UTF_8)) as? JsonObject }.getOrNull() ?: return body
        val messages = root["messages"] as? JsonArray ?: return body
        if (messages.any { it !is JsonObject }) return body

        fun seal(text: String, label: E2EEFieldLabel, pointer: String): JsonPrimitive {
            val fixed = sealing?.invoke(pointer)
            return JsonPrimitive(E2EEEnvelope.sealRequestField(text.toByteArray(Charsets.UTF_8), modelX25519PubKey, requestAAD.field(label), fixed?.first, fixed?.second).toHex())
        }
        fun sealJSON(value: JsonElement, label: E2EEFieldLabel, pointer: String) =
            seal(Json.encodeToString(JsonElement.serializer(), sortedKeys(value)), label, pointer)
        /** A string field: absent, null and "" stay; any other type is refused. */
        fun sealString(o: MutableMap<String, JsonElement>, key: String, label: E2EEFieldLabel, path: String) {
            when (val v = o[key]) {
                null, JsonNull -> Unit
                is JsonPrimitive -> if (v.isString) { if (v.content.isNotEmpty()) o[key] = seal(v.content, label, "$path/$key") } else throw ReferenceE2EEError.EncryptionFailed
                else -> throw ReferenceE2EEError.EncryptionFailed
            }
        }
        fun objectField(o: JsonObject, key: String): JsonObject? = when (val v = o[key]) {
            null, JsonNull -> null
            is JsonObject -> v
            else -> throw ReferenceE2EEError.EncryptionFailed
        }
        fun sealFunction(fn: JsonObject, name: E2EEFieldLabel, arguments: E2EEFieldLabel?, path: String): JsonObject {
            val f = fn.toMutableMap()
            sealString(f, "name", name, path)
            if (arguments != null) sealString(f, "arguments", arguments, path)
            return JsonObject(f)
        }

        val out = root.toMutableMap()
        out["messages"] = JsonArray(messages.mapIndexed { i, msgEl ->
            val msg = msgEl as JsonObject
            val path = "/messages/$i"
            val m = msg.toMutableMap()
            // `content` is a string, or — an image message — an ARRAY of parts, sealed as its JSON encrypted whole, as near's SDK does
            // (inference-sdk 4bb1de0, js/src/core/e2ee-chat.ts:271-273). Anything else can't be sealed: FAIL CLOSED, the request is not sent.
            when (val content = msg["content"]) {
                null, JsonNull -> Unit
                is JsonArray -> m["content"] = sealJSON(content, E2EEFieldLabel.MESSAGES_CONTENT, "$path/content")
                is JsonPrimitive -> if (content.isString) { if (content.content.isNotEmpty()) m["content"] = seal(content.content, E2EEFieldLabel.MESSAGES_CONTENT, "$path/content") } else throw ReferenceE2EEError.EncryptionFailed
                is JsonObject -> throw ReferenceE2EEError.EncryptionFailed
            }
            sealString(m, "reasoning_content", E2EEFieldLabel.MESSAGES_REASONING_CONTENT, path)
            sealString(m, "reasoning", E2EEFieldLabel.MESSAGES_REASONING, path)
            sealString(m, "name", E2EEFieldLabel.MESSAGES_NAME, path)
            sealString(m, "refusal", E2EEFieldLabel.MESSAGES_REFUSAL, path)
            objectField(msg, "audio")?.let { audio ->
                val a = audio.toMutableMap()
                sealString(a, "data", E2EEFieldLabel.MESSAGES_AUDIO_DATA, "$path/audio")
                m["audio"] = JsonObject(a)
            }
            when (val calls = msg["tool_calls"]) {
                null, JsonNull -> Unit
                is JsonArray -> m["tool_calls"] = JsonArray(calls.mapIndexed { j, raw ->
                    val call = raw as? JsonObject ?: throw ReferenceE2EEError.EncryptionFailed
                    objectField(call, "function")?.let { fn ->
                        JsonObject(call + ("function" to sealFunction(fn, E2EEFieldLabel.TOOL_CALL_NAME, E2EEFieldLabel.TOOL_CALL_ARGUMENTS, "$path/tool_calls/$j/function")))
                    } ?: call
                })
                else -> throw ReferenceE2EEError.EncryptionFailed
            }
            objectField(msg, "function_call")?.let { fn ->
                m["function_call"] = sealFunction(fn, E2EEFieldLabel.MESSAGE_FUNCTION_CALL_NAME, E2EEFieldLabel.MESSAGE_FUNCTION_CALL_ARGUMENTS, "$path/function_call")
            }
            JsonObject(m)
        })

        // Tool definitions: name, description, and the parameters schema serialized whole.
        when (val tools = root["tools"]) {
            null, JsonNull -> Unit
            is JsonArray -> out["tools"] = JsonArray(tools.mapIndexed { i, raw ->
                val tool = raw as? JsonObject ?: throw ReferenceE2EEError.EncryptionFailed
                objectField(tool, "function")?.let { fnObj ->
                    val path = "/tools/$i/function"
                    val fn = fnObj.toMutableMap()
                    sealString(fn, "name", E2EEFieldLabel.TOOL_NAME, path)
                    sealString(fn, "description", E2EEFieldLabel.TOOL_DESCRIPTION, path)
                    fn["parameters"]?.takeIf { it !is JsonNull }?.let { fn["parameters"] = sealJSON(it, E2EEFieldLabel.TOOL_PARAMETERS, "$path/parameters") }
                    JsonObject(tool + ("function" to JsonObject(fn)))
                } ?: tool
            })
            else -> throw ReferenceE2EEError.EncryptionFailed
        }

        // A named choice (an object); "auto"/"none" strings stay as they are.
        (root["tool_choice"] as? JsonObject)?.let { choice ->
            objectField(choice, "function")?.let { fn ->
                out["tool_choice"] = JsonObject(choice + ("function" to sealFunction(fn, E2EEFieldLabel.TOOL_CHOICE_NAME, null, "/tool_choice/function")))
            }
        }
        // The legacy named function choice: its name only.
        (root["function_call"] as? JsonObject)?.let { fn ->
            out["function_call"] = sealFunction(fn, E2EEFieldLabel.FUNCTION_CALL_NAME, null, "/function_call")
        }
        return Json.encodeToString(JsonElement.serializer(), JsonObject(out)).toByteArray(Charsets.UTF_8)
    }

    private fun sortedKeys(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.keys.sorted().associateWith { sortedKeys(e.getValue(it)) })
        is JsonArray -> JsonArray(e.map { sortedKeys(it) })
        else -> e
    }
}

/**
 * Thin wrapper around [ReferencePeer] for the request path. Replies are opened by [E2EEReplyOpener].
 */
class E2EEStreamCodec(val peer: ReferencePeer) {
    val headers: Map<String, String> get() = peer.headers
    /** Null when encryption left the body unchanged — callers never send E2EE headers alongside a plaintext body. */
    fun encryptedBodyIfChanged(body: ByteArray): ByteArray? {
        val encrypted = peer.encryptRequestBody(body)
        return if (encrypted.contentEquals(body)) null else encrypted
    }
}

// MARK: - E2EE envelope (wire format)

/** The near.ai wire envelope: ephemeral-key hybrid encryption around XChaChaPoly. `ephemeral_pub (32) || nonce (24) || ciphertext+tag`. */
object E2EEEnvelope {
    private const val HKDF_INFO = "ed25519_encryption"

    /**
     * No AAD: the reply side's envelope (tests seal model replies with it). Never use it for a request field: a request field goes
     * through [sealRequestField], which refuses to seal without the v3 field AAD.
     */
    fun seal(plaintext: ByteArray, recipientPubKey: ByteArray): ByteArray = seal(plaintext, recipientPubKey, ByteArray(0), null, null)

    /**
     * One v3 request field. [aad] must be a v3 field AAD (domain ‖ suite ‖ reply key ‖ 0x00 ‖ a label); anything else — empty, the
     * request prefix alone, another domain — throws before anything is sealed. [ephemeral] and [nonce] are the kit's test seam.
     */
    fun sealRequestField(plaintext: ByteArray, recipient: ByteArray, aad: ByteArray, ephemeral: ByteArray? = null, nonce: ByteArray? = null): ByteArray {
        if (!isV3FieldAAD(aad)) throw ReferenceE2EEError.MissingRequestAAD
        return seal(plaintext, recipient, aad, ephemeral, nonce)
    }

    fun isV3FieldAAD(aad: ByteArray): Boolean {
        val domain = E2EEV3.DOMAIN.size
        if (aad.size <= domain || !aad.copyOfRange(0, domain).contentEquals(E2EEV3.DOMAIN)) return false
        val keyLength = when (aad[domain].toInt()) { E2EESuite.ED25519.id -> 32; E2EESuite.ECDSA.id -> 65; else -> return false }
        val separator = domain + 1 + keyLength
        return aad.size > separator + 1 && aad[separator] == 0.toByte()
    }

    private fun seal(plaintext: ByteArray, recipientPubKey: ByteArray, aad: ByteArray, ephemeralSecret: ByteArray?, nonce: ByteArray?): ByteArray {
        if (recipientPubKey.size != 32) throw ReferenceE2EEError.InvalidKeyLength
        val ephemeral = ephemeralSecret ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
        val ephemeralPub = Ed25519ToX25519.x25519PublicKey(ephemeral)
        val shared = ByteArray(32)
        // A low-order recipient yields an all-zero secret: fail closed, nothing touches the wire.
        if (!X25519.calculateAgreement(ephemeral, 0, recipientPubKey, 0, shared, 0)) throw ReferenceE2EEError.EncryptionFailed
        val key = deriveKey(shared)
        // XChaChaPoly.seal draws its nonce from the CSPRNG and throws on RNG failure — a predictable nonce is unrepresentable.
        val box = XChaChaPoly.seal(plaintext, key, nonce?.let { XChaChaPoly.Nonce.of(it) }, aad)
        return ephemeralPub + box.combined
    }

    /** [aad] empty for a reply; a request field opens only under its own v3 field AAD. */
    fun open(wireFormat: ByteArray, privateKey: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        if (wireFormat.size < 32 + 24 + 16) throw ReferenceE2EEError.DecryptionFailed
        val ephPub = wireFormat.copyOfRange(0, 32)
        val box = XChaChaPoly.SealedBox.fromCombined(wireFormat.copyOfRange(32, wireFormat.size))
        val shared = ByteArray(32)
        if (!X25519.calculateAgreement(privateKey, 0, ephPub, 0, shared, 0)) throw ReferenceE2EEError.DecryptionFailed
        return try { XChaChaPoly.open(box, deriveKey(shared), aad) } catch (_: Exception) { throw ReferenceE2EEError.DecryptionFailed }
    }

    /** HKDF-SHA256(shared, salt: empty, info: "ed25519_encryption") → 32 bytes. */
    fun deriveKey(shared: ByteArray): ByteArray = Hkdf.sha256(shared, salt = ByteArray(0), info = HKDF_INFO.toByteArray(), length = 32)
}

/** RFC 5869 HKDF over HMAC-SHA256. */
object Hkdf {
    fun sha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArray(length); var t = ByteArray(0); var pos = 0; var i = 1
        while (pos < length) {
            t = hmac(prk, t + info + byteArrayOf(i.toByte()))
            val n = minOf(t.size, length - pos); t.copyInto(out, pos, 0, n); pos += n; i++
        }
        return out
    }
    private fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").also { it.init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
}

// MARK: - Ed25519 → X25519 key conversion

object Ed25519ToX25519 {
    /** Converts an Ed25519 seed to an X25519 private key via SHA-512 + clamping (RFC 8032 §5.1.5 scalar derivation). */
    fun privateKey(seed: ByteArray): ByteArray {
        val h = MessageDigest.getInstance("SHA-512").digest(seed).copyOf(32)
        h[0] = (h[0].toInt() and 248).toByte(); h[31] = (h[31].toInt() and 127).toByte(); h[31] = (h[31].toInt() or 64).toByte()
        return h
    }

    /** The X25519 public key for a private scalar. */
    fun x25519PublicKey(privateKey: ByteArray): ByteArray = ByteArray(32).also { X25519.generatePublicKey(privateKey, 0, it, 0) }

    /**
     * Converts an Ed25519 public key to X25519 via the birational map
     * u = (1+y)/(1-y) mod p (RFC 7748 §4.1).
     *
     * Small-order / degenerate results are REJECTED here, explicitly. ECDH
     * against any of these yields an all-zero or attacker-fixed shared secret;
     * a peer must fail to EXIST rather than fail to seal. `pack()` reduces mod
     * p, so only the canonical encodings below can ever appear.
     */
    fun publicKey(edPub: ByteArray): ByteArray {
        if (edPub.size != 32) throw ReferenceE2EEError.InvalidKeyLength
        val bytes = edPub.copyOf(); bytes[31] = (bytes[31].toInt() and 0x7f).toByte()   // clear sign bit → y coordinate
        val y = Fe.unpack(bytes)
        val u = Fe.pack(Fe.mul(Fe.add(Fe.one, y), Fe.invert(Fe.sub(Fe.one, y))))
        if (u.toHex() in lowOrderUHex) throw ReferenceE2EEError.LowOrderPublicKey
        return u
    }

    /** Canonical low-order X25519 u-coordinates (libsodium's blocklist, canonical-encoding subset): u = 0, u = 1, the two order-8 points, and p − 1 (order 2). */
    private val lowOrderUHex = setOf(
        "0000000000000000000000000000000000000000000000000000000000000000",
        "0100000000000000000000000000000000000000000000000000000000000000",
        "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
        "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157",
        "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
    )
}

/** Minimal GF(2^255-19) arithmetic for the public-key conversion. Ported from TweetNaCl's 16×Int64-limb representation (public domain). */
internal object Fe {
    val one: LongArray get() = LongArray(16).also { it[0] = 1 }

    fun unpack(n: ByteArray): LongArray {
        val o = LongArray(16)
        for (i in 0 until 16) o[i] = (n[2 * i].toLong() and 0xff) or ((n[2 * i + 1].toLong() and 0xff) shl 8)
        o[15] = o[15] and 0x7fff
        return o
    }

    fun pack(n: LongArray): ByteArray {
        val t = n.copyOf()
        carry(t); carry(t); carry(t)
        repeat(2) {
            val m = LongArray(16)
            m[0] = t[0] - 0xffed
            for (i in 1 until 15) { m[i] = t[i] - 0xffff - ((m[i - 1] shr 16) and 1); m[i - 1] = m[i - 1] and 0xffff }
            m[15] = t[15] - 0x7fff - ((m[14] shr 16) and 1)
            val b = (m[15] shr 16) and 1
            m[14] = m[14] and 0xffff
            for (i in 0 until 16) t[i] = t[i] * b + m[i] * (1 - b)
        }
        val o = ByteArray(32)
        for (i in 0 until 16) { o[2 * i] = t[i].toByte(); o[2 * i + 1] = (t[i] shr 8).toByte() }
        return o
    }

    fun add(a: LongArray, b: LongArray) = LongArray(16) { a[it] + b[it] }
    fun sub(a: LongArray, b: LongArray) = LongArray(16) { a[it] - b[it] }

    fun mul(a: LongArray, b: LongArray): LongArray {
        val t = LongArray(31)
        for (i in 0 until 16) for (j in 0 until 16) t[i + j] += a[i] * b[j]
        for (i in 30 downTo 16) t[i - 16] += 38 * t[i]
        val o = t.copyOf(16)
        carry(o); carry(o)
        return o
    }

    /** a^(p-2) mod p via square-and-multiply. p-2 = 2^255-21, bits 2 and 4 are zero. */
    fun invert(a: LongArray): LongArray {
        var c = a
        for (i in 253 downTo 0) { c = mul(c, c); if (i != 2 && i != 4) c = mul(c, a) }
        return c
    }

    private fun carry(o: LongArray) {
        for (i in 0 until 16) {
            o[i] += 1L shl 16
            val c = o[i] shr 16
            o[i] -= c shl 16
            if (i < 15) o[i + 1] += c - 1 else o[0] += 38 * (c - 1)
        }
    }
}
