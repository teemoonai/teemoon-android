package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.bouncycastle.math.ec.rfc8032.Ed25519
import java.security.SecureRandom

object E2EETestSupport {
    fun seed() = ByteArray(32).also { SecureRandom().nextBytes(it) }
    /** A model keypair: Ed25519 seed → its public key and its X25519 private half. */
    class Model { val seed = seed(); val edPub = ByteArray(32).also { Ed25519.generatePublicKey(seed, 0, it, 0) }; val xPriv = Ed25519ToX25519.privateKey(seed) }
    fun x25519Key() = seed().let { Ed25519ToX25519.privateKey(it) }
    /** [aad] is the request field's v3 AAD (`peer.requestAAD.field(label)`); empty opens a reply. */
    fun open(hex: String, priv: ByteArray, aad: ByteArray = ByteArray(0)) = String(E2EEEnvelope.open(hex.hexToBytes(), priv, aad), Charsets.UTF_8)
    fun json(body: JsonObject) = Json.encodeToString(JsonObject.serializer(), body).toByteArray()
    fun parse(bytes: ByteArray) = Json.parseToJsonElement(String(bytes)).jsonObject
}
