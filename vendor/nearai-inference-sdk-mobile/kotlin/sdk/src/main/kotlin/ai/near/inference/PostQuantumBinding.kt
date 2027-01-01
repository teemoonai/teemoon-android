// Ported from nearai/inference-sdk go/pq_model.go, go/pq_gateway.go and go/pq_e2ee_v4.go, with the compact JSON of rs/src/pq
// (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Hex
import ai.near.inference.crypto.MlDsa
import ai.near.inference.crypto.XWingHpke
import java.io.ByteArrayOutputStream

internal val SigningAlgorithm.mlDsa: MlDsa?
    get() = when (this) {
        SigningAlgorithm.ML_DSA_65 -> MlDsa.ML_DSA_65
        SigningAlgorithm.ML_DSA_87 -> MlDsa.ML_DSA_87
        SigningAlgorithm.ED25519, SigningAlgorithm.ECDSA -> null
    }

private val MlDsa.suiteId: Byte get() = if (this == MlDsa.ML_DSA_65) 3 else 4

/** How an ML-DSA quote binds its keys, and what an ML-DSA signer signs. */
internal object PostQuantumBinding {
    const val PIN_SIZE = 65

    private val NUL = byteArrayOf(0)

    fun address(publicKey: ByteArray): String = Hex.encode(Bytes.sha512(publicKey))

    /** The two model keys as the quote covers them, and the pin that routes a request to them. */
    class ModelKeys(val data: ByteArray, val pin: ByteArray)

    fun model(algorithm: SigningAlgorithm, model: String, encryption: ByteArray, signing: ByteArray): ModelKeys? {
        val suite = algorithm.mlDsa ?: return null
        val name = model.toByteArray(Charsets.UTF_8)
        if (encryption.size != XWingHpke.PUBLIC_KEY_SIZE || signing.size != suite.publicKeySize || name.isEmpty()) return null
        val length = ByteArray(4) { (name.size ushr (8 * (3 - it))).toByte() }
        val data = Bytes.concat(ascii("nearai-ephemeral-xwing-${algorithm.wireName}-model-key-v1"), NUL, encryption, signing, length, name)
        return ModelKeys(data, byteArrayOf(suite.suiteId) + Bytes.sha512(ascii("nearai-e2ee-bundle-v1"), NUL, data))
    }

    /** The pin, if the quote's report data commits to these keys, this model and this nonce. A model quote binds no TLS key. */
    fun modelPin(
        algorithm: SigningAlgorithm, model: String, encryption: ByteArray, signing: ByteArray, nonce: ByteArray, reportData: ByteArray,
        tls: ByteArray? = null,
    ): ByteArray? {
        if (nonce.size != 32) return null
        val keys = model(algorithm, model, encryption, signing) ?: return null
        val expected = Bytes.sha512(keys.data, tls?.let { byteArrayOf(1) + it } ?: NUL, nonce)
        return if (expected.contentEquals(reportData)) keys.pin else null
    }

    fun gatewayReportData(algorithm: SigningAlgorithm, signing: ByteArray, spki: ByteArray?, nonce: ByteArray): ByteArray =
        Bytes.sha512(
            ascii("nearai-gateway-key-v1"), NUL, ascii(algorithm.wireName), NUL, signing, spki?.let { byteArrayOf(1) + it } ?: NUL, nonce,
        )

    /** An array of strings and booleans as serde_json and JSON.stringify write it. */
    fun json(vararg values: Any): ByteArray {
        val out = ByteArrayOutputStream()
        out.write('['.code)
        values.forEachIndexed { index, value ->
            if (index > 0) out.write(','.code)
            if (value is Boolean) {
                out.write(ascii(value.toString()))
                return@forEachIndexed
            }
            out.write('"'.code)
            for (byte in (value as String).toByteArray(Charsets.UTF_8)) {
                when (val c = byte.toInt() and 255) {
                    '"'.code, '\\'.code -> { out.write('\\'.code); out.write(c) }
                    0x08 -> out.write(ascii("\\b"))
                    0x09 -> out.write(ascii("\\t"))
                    0x0a -> out.write(ascii("\\n"))
                    0x0c -> out.write(ascii("\\f"))
                    0x0d -> out.write(ascii("\\r"))
                    in 0 until 0x20 -> out.write(ascii("\\u00" + Hex.encode(byteArrayOf(byte))))
                    else -> out.write(c)
                }
            }
            out.write('"'.code)
        }
        out.write(']'.code)
        return out.toByteArray()
    }

    fun modelReceiptText(
        algorithm: SigningAlgorithm, signing: ByteArray, pin: ByteArray, requestId: ByteArray, endpoint: String, model: String, stream: Boolean,
        request: ByteArray, responseSha512: ByteArray,
    ): String = String(
        json(
            "nearai-e2ee-receipt-v1", algorithm.wireName, address(signing), Hex.encode(pin.copyOfRange(1, pin.size)), Hex.encode(requestId), endpoint,
            model, stream, "success", Hex.encode(Bytes.sha512(request)), Hex.encode(responseSha512),
        ),
        Charsets.UTF_8,
    )

    fun gatewayReceiptText(algorithm: SigningAlgorithm, address: String, id: String, request: ByteArray, response: ByteArray): String = String(
        json(
            "nearai-gateway-receipt-v1", algorithm.wireName, address, id, Hex.encode(Bytes.sha256(request)), Hex.encode(Bytes.sha256(response)),
        ),
        Charsets.UTF_8,
    )

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)
}
