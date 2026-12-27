package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Ed25519
import ai.teemoon.nearai.crypto.Entropy
import ai.teemoon.nearai.crypto.Hex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import org.bouncycastle.math.ec.rfc8032.Ed25519 as BcEd25519

class OhttpKeyConfigTest {
    private val seed = ByteArray(32) { (it + 1).toByte() }
    private val public = Ed25519.publicKey(seed)
    private fun sign(message: ByteArray) = ByteArray(64).also { BcEd25519.sign(seed, 0, message, 0, message.size, it, 0) }
    private val config = "config".toByteArray()
    private val attestation = OhttpAttestation(SigningAlgorithm.ED25519, Hex.encode(public), Hex.encode(config), Hex.encode(sign(config)))
    private val signer = SigningIdentity(SigningAlgorithm.ED25519, attestation.signingKey)

    private fun OhttpAttestation.with(
        algo: SigningAlgorithm? = signingAlgorithm, key: String = signingKey, config: String = keyConfig, signature: String = this.signature,
    ) = OhttpAttestation(algo, key, config, signature)

    @Test fun ohttpAttestation() {
        assertContentEquals(config, verifyOhttpKeyConfig(attestation, signer))
        assertContentEquals(config, verifyOhttpKeyConfig(attestation.with(key = "0X" + attestation.signingKey.uppercase()), signer))
        assertCode(ErrorCode.OHTTP_SIGNATURE_INVALID) { verifyOhttpKeyConfig(attestation.with(config = "0000"), signer) }
        assertCode(ErrorCode.OHTTP_SIGNATURE_INVALID) { verifyOhttpKeyConfig(attestation.with(signature = "00".repeat(64)), signer) }
        assertCode(ErrorCode.OHTTP_SIGNER_MISMATCH) { verifyOhttpKeyConfig(attestation, SigningIdentity(SigningAlgorithm.ED25519, "22".repeat(32))) }
        assertCode(ErrorCode.OHTTP_SIGNER_MISMATCH) { verifyOhttpKeyConfig(attestation.with(algo = SigningAlgorithm.ECDSA), signer) }
        assertCode(ErrorCode.OHTTP_SIGNER_MISMATCH) { verifyOhttpKeyConfig(attestation.with(algo = null), signer) }
        assertCode(ErrorCode.OHTTP_SIGNER_MISMATCH) { verifyOhttpKeyConfig(attestation, SigningIdentity(SigningAlgorithm.ECDSA, attestation.signingKey)) }
        assertCode(ErrorCode.OHTTP_SIGNER_MISMATCH) { verifyOhttpKeyConfig(attestation.with(key = ""), SigningIdentity(SigningAlgorithm.ED25519, "")) }
        assertCode(ErrorCode.OHTTP_SIGNER_MISMATCH) { verifyOhttpKeyConfig(attestation.with(key = "zz"), SigningIdentity(SigningAlgorithm.ED25519, "zz")) }
        assertCode(ErrorCode.INPUT_INVALID) { verifyOhttpKeyConfig(attestation.with(key = "aa"), SigningIdentity(SigningAlgorithm.ED25519, "aa")) }
        for (bad in listOf("", "zz", "00", "00".repeat(63), "00".repeat(65), attestation.signature + "00")) {
            assertCode(ErrorCode.OHTTP_SIGNATURE_INVALID) { verifyOhttpKeyConfig(attestation.with(signature = bad), signer) }
        }
        for (bad in listOf("", "zz", "0")) assertCode(ErrorCode.OHTTP_SIGNATURE_INVALID) { verifyOhttpKeyConfig(attestation.with(config = bad), signer) }
        val otherSeed = ByteArray(32) { 9 }
        val forged = ByteArray(64).also { BcEd25519.sign(otherSeed, 0, config, 0, config.size, it, 0) }
        assertCode(ErrorCode.OHTTP_SIGNATURE_INVALID) { verifyOhttpKeyConfig(attestation.with(signature = Hex.encode(forged)), signer) }
    }

    private object NoTransport : HttpTransport {
        override suspend fun send(request: TransportRequest): TransportResponse = error("no request expected")
        override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("no request expected")
    }

    private fun transport(config: ByteArray, url: String) = OhttpTransport.withEntropy(config, url, NoTransport, emptyList(), Entropy.system)

    @Test fun keyConfigurationShape() {
        val key = ByteArray(32) { 7 }
        val good = byteArrayOf(1, 0, 32) + key + byteArrayOf(0, 4, 0, 1, 0, 1)
        assertEquals("https://gateway.test/ohttp", transport(good, "https://gateway.test/v1").relayUrl)
        transport(byteArrayOf(1, 0, 32) + key + byteArrayOf(0, 8, 0, 1, 0, 3, 0, 1, 0, 1), "https://gateway.test")
        val bad = listOf(
            ByteArray(0), good.copyOf(40),
            good.copyOf().also { it[1] = 1 },
            good.copyOf().also { it[2] = 16 },
            byteArrayOf(1, 0, 32) + key + byteArrayOf(0, 0),
            byteArrayOf(1, 0, 32) + key + byteArrayOf(0, 3, 0, 1, 0),
            good + 0,
            byteArrayOf(1, 0, 32) + key + byteArrayOf(0, 8, 0, 1, 0, 1),
            byteArrayOf(1, 0, 32) + key + byteArrayOf(0, 4, 0, 1, 0, 2),
            byteArrayOf(1, 0, 32) + key + byteArrayOf(0, 4, 0, 2, 0, 1),
            byteArrayOf(1, 0, 32) + key + byteArrayOf(0, 8, 0, 0, 1, 0, 1, 0, 0, 0),
        )
        for (config in bad) assertCode(ErrorCode.OHTTP_KEY_CONFIG_INVALID) { transport(config, "https://gateway.test") }
        for (url in listOf("", "gateway.test", "ftp://gateway.test", "https://", "https://user@gateway.test", "https://user:pw@gateway.test", "/v1", "https:///v1")) {
            assertCode(ErrorCode.API_INVALID_INPUT) { transport(good, url) }
        }
    }
}
