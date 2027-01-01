package ai.teemoon.confidential

import ai.near.inference.ModelResponseContext
import ai.near.inference.PostQuantumBinding
import ai.near.inference.SigningAlgorithm
import ai.near.inference.SigningIdentity
import ai.near.inference.verifier.TcbStatus
import ai.near.inference.VerifiedAttestation
import ai.near.inference.AttestationReport
import ai.near.inference.DeploymentProvenance
import ai.near.inference.GpuEvidence
import ai.near.inference.MeasuredDeployment
import ai.near.inference.verifier.RuntimeMeasurements
import ai.teemoon.confidential.ResponseVerification.UnverifiedReason
import org.bouncycastle.crypto.generators.MLDSAKeyPairGenerator
import org.bouncycastle.crypto.params.MLDSAKeyGenerationParameters
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.signers.MLDSASigner
import org.bouncycastle.pqc.crypto.xwing.XWingKeyGenerationParameters
import org.bouncycastle.pqc.crypto.xwing.XWingKeyPairGenerator
import org.bouncycastle.pqc.crypto.xwing.XWingPublicKeyParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.security.SecureRandom

class PostQuantumReplySignatureTest {
    init { TestEngine.install() }

    private companion object {
        const val MODEL = "z-ai/glm"
        const val PATH = "/v1/chat/completions"
        const val REPLY = "data: {}\n\ndata: [DONE]\n\n"
    }

    private class Machine {
        private val pair = MLDSAKeyPairGenerator().apply { init(MLDSAKeyGenerationParameters(SecureRandom(), MLDSAParameters.ml_dsa_65)) }.generateKeyPair()
        private val xwing = (XWingKeyPairGenerator().apply { init(XWingKeyGenerationParameters(SecureRandom())) }.generateKeyPair().public as XWingPublicKeyParameters).encoded
        val key: ByteArray = (pair.public as MLDSAPublicKeyParameters).encoded
        val pin = PostQuantumBinding.model(SigningAlgorithm.ML_DSA_65, MODEL, xwing, key)!!.pin
        val address = PostQuantumBinding.address(key)
        val sealedKey = NearSealedKey.named(NearEncryption.POST_QUANTUM, pin.toHex())
        val report = VerifiedAttestation.verified(null, AttestationReport(), SigningIdentity(SigningAlgorithm.ML_DSA_65, address), TcbStatus.UP_TO_DATE, emptyList(),
            MeasuredDeployment.of(null, "", RuntimeMeasurements()), DeploymentProvenance.NOT_CHECKED, GpuEvidence.NOT_PROVIDED, key.toHex(), null, MODEL, "", false, pin.toHex())
        fun sign(text: String): String = MLDSASigner().run { init(true, pair.private); text.toByteArray().let { update(it, 0, it.size) }; generateSignature().toHex() }
    }

    private val machine = Machine()
    private val other = Machine()
    private val body = """{"model":"$MODEL","stream":true,"encrypted_request":"sealed"}""".toByteArray()
    private val nonce = ByteArray(16) { 5 }
    private val record = SignatureVerdictTest.record().copy(sealedKey = machine.sealedKey)

    private fun receiptText(reply: String, request: ByteArray = body) = PostQuantumBinding.modelReceiptText(SigningAlgorithm.ML_DSA_65, machine.key, machine.pin, nonce, PATH, MODEL, true,
        request, MessageDigest.getInstance("SHA-512").digest(reply.toByteArray()))
    private fun signed(text: String, by: Machine = machine, algorithm: String = "ml-dsa-65") = TEEMessageSignature(text = text, signature = by.sign(text), signingAddress = by.address, signingAlgo = algorithm, signatureKind = "provider_tee")
    private fun verdict(signature: TEEMessageSignature, reply: String = REPLY) =
        TEESignatureVerifier.evaluate(signature, record, SignedExchange(listOf(body), reply, SealedReceipt(machine.report, ModelResponseContext(PATH, nonce))))
    private fun cause(signature: TEEMessageSignature) = SignatureHold.cause(verdict(signature))

    // protects: on a post-quantum chat a model's signature over another reply or question, or by another machine, is a wrong one and never just missing
    @Test fun onlyTheSealedMachinesPostQuantumSignatureVerifies() {
        assertTrue(verdict(signed(receiptText(REPLY))) is ResponseVerification.Verified)
        assertEquals(SignatureHold.Cause.WRONG_SIGNER, cause(signed(receiptText(REPLY), by = other)))
        for (algorithm in listOf("ed25519", "ecdsa")) assertEquals(SignatureHold.Cause.WRONG_SIGNER, cause(signed(receiptText(REPLY), algorithm = algorithm)))
        assertEquals(SignatureHold.Cause.REPLY_DIFFERS, cause(signed(receiptText("other"))))
        assertEquals(SignatureHold.Cause.BAD_SIGNATURE, cause(signed(receiptText(REPLY, request = "{}".toByteArray()))))
        assertEquals(SignatureHold.Cause.BAD_SIGNATURE, cause(signed(receiptText(REPLY)).copy(signature = other.sign("x"))))
        val plain = ": keep-alive\n\n$REPLY"
        assertEquals(ResponseVerification.Unverified(UnverifiedReason.SignatureUnavailable), verdict(signed(receiptText(REPLY)), plain))
    }

    // protects: a post-quantum signature whose signed text teemoon can't read counts as missing and holds no model
    @Test fun aSignedTextOfAnotherLayoutIsUnreadableAndNotWrong() {
        val known = receiptText(REPLY)
        for (text in listOf("no receipt", "", "{}", "[]", known.replace("receipt-v1", "receipt-v2"), known.dropLast(1) + ",\"more\"]", "{\"receipt\":$known}", known.dropLast(1))) {
            val v = verdict(signed(text))
            assertTrue("$text: $v", (v as? ResponseVerification.Unverified)?.reason is UnverifiedReason.Unreadable)
            assertEquals(text, null, SignatureHold.cause(v))
        }
        assertEquals(null, cause(signed("no receipt", algorithm = "slh-dsa")))
    }
}
