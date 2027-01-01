package ai.near.inference

import ai.near.inference.*
import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Hex
import ai.near.inference.receipts.*
import java.security.MessageDigest
import kotlin.test.*
import kotlinx.serialization.json.*

class ReceiptsTest {
    private val vectors = TestFiles.json("test-fixtures/response-signatures.json").jsonObject
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun identity(o: JsonObject) = SigningIdentity(SigningAlgorithm.fromWireName(o.text("signingAlgo"))!!, o.text("signingAddress"))

    private fun CompletionSignature.with(
        kind: String = this.kind.value, signedText: String = this.signedText, signature: String = this.signature, signer: SigningIdentity = this.signer,
    ) = CompletionSignature.of(kind, signedText, signature, signer)

    @Test fun signaturesBindExactBytesAndKind() {
        val request = vectors.text("request").toByteArray()
        val response = vectors.text("response").toByteArray()
        val signatures = vectors.getValue("signatures").jsonArray.map { it.jsonObject }
        assertEquals(listOf("gateway/ed25519", "provider_tee/ed25519", "gateway/ecdsa", "provider_tee/ecdsa"), signatures.map { it.text("kind") + "/" + it.getValue("signer").jsonObject.text("signingAlgo") })
        for (s in signatures) {
            val sig = CompletionSignature.of(s.text("kind"), s.text("signedText"), s.text("signature"), identity(s.getValue("signer").jsonObject))
            val algo = sig.signer.signingAlgorithm
            val evidence = VerifiedAttestation.forTest(sig.signer)
            val verify: (ByteArray, ByteArray, CompletionSignature, VerifiedAttestation) -> Unit =
                if (sig.kind.value == "provider_tee") ::verifyModelResponse else ::verifyGatewayResponse
            verify(request, response, sig, evidence)
            val normalized = sig.with(
                signer = SigningIdentity(algo, "0X" + sig.signer.signingAddress.removePrefix("0x").uppercase()),
                signature = "0X" + sig.signature.uppercase(),
            )
            verify(request, response, normalized, evidence)
            if (sig.kind.value == "provider_tee") {
                val invalid = vectors.getValue("invalidModelRequests").jsonArray
                assertEquals(6, invalid.size)
                for (case in invalid) {
                    val c = case.jsonObject
                    val e = assertCode(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH) { verify(c.text("request").toByteArray(), response, sig, evidence) }
                    assertEquals(mapOf("source" to "request_model", "reason" to c.text("reason")), e.details, c.text("request"))
                }
            }
            val signerCases = vectors.getValue("signerCases").jsonArray
            assertEquals(6, signerCases.size)
            for (case in signerCases) {
                val c = case.jsonObject
                val replacement = identity(c.getValue(algo.wireName).jsonObject)
                when (c.text("target")) {
                    "receipt" -> assertCode(ErrorCode(c.text("code"))) { verify(request, response, sig.with(signer = replacement), evidence) }
                    "attestation" -> assertCode(ErrorCode(c.text("code"))) { verify(request, response, sig, VerifiedAttestation.forTest(replacement)) }
                    else -> error("unknown signer target")
                }
            }
            if (algo == SigningAlgorithm.ECDSA) {
                val raw = Hex.decode(sig.signature)!!
                val original = raw[64].toInt() and 255
                val variants = vectors.getValue("ecdsaRecoveryBytes").jsonArray
                assertEquals(15, variants.size)
                for (variant in variants) {
                    val v = variant.jsonObject
                    val changed = sig.with(signature = Hex.encode(raw.copyOf().also { it[64] = v.getValue("value").jsonPrimitive.int.toByte() }))
                    val equivalent = v.getValue("equivalentTo").takeUnless { it is JsonNull }?.jsonPrimitive?.int
                    if (equivalent == original) verify(request, response, changed, evidence)
                    else assertCode(ErrorCode.SIGNATURE_INVALID) { verify(request, response, changed, evidence) }
                }
            }
            assertCode(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH) { verify(request, response + ' '.code.toByte(), sig, evidence) }
            assertCode(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH) { verify(request + ' '.code.toByte(), response, sig, evidence) }
            assertCode(ErrorCode.SIGNATURE_KIND_MISMATCH) { verify(request, response, sig.with(kind = if (sig.kind.value == "gateway") "provider_tee" else "gateway"), evidence) }
            assertCode(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH) { verify(request, response, sig.with(signedText = sig.signedText + "x"), evidence) }
            val malformed = assertCode(ErrorCode.SIGNATURE_FORMAT_INVALID) { verify(request, response, sig.with(signature = "gg"), evidence) }
            assertEquals(mapOf("field" to "signature", "reason" to "invalid_hex"), malformed.details)
            val short = assertCode(ErrorCode.SIGNATURE_FORMAT_INVALID) { verify(request, response, sig.with(signature = "00"), evidence) }
            assertEquals(
                mapOf("field" to "signature", "reason" to "wrong_length", "expectedBytes" to (if (algo == SigningAlgorithm.ECDSA) 65 else 64), "actualBytes" to 1),
                short.details,
            )
            val raw = Hex.decode(sig.signature)!!
            for (i in 0 until 64) {
                val flipped = sig.with(signature = Hex.encode(raw.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }))
                assertCode(ErrorCode.SIGNATURE_INVALID) { verify(request, response, flipped, evidence) }
            }
        }
    }

    @Test fun checksRunInUpstreamsOrder() {
        val s = vectors.getValue("signatures").jsonArray[0].jsonObject
        val sig = CompletionSignature.of(s.text("kind"), s.text("signedText"), s.text("signature"), identity(s.getValue("signer").jsonObject))
        val request = vectors.text("request").toByteArray()
        val response = vectors.text("response").toByteArray()
        val other = VerifiedAttestation.forTest(SigningIdentity(SigningAlgorithm.ED25519, "11".repeat(32)))
        val everythingWrong = CompletionSignature.of("provider_tee", "x", "gg", SigningIdentity(SigningAlgorithm.ED25519, "gg"))
        assertCode(ErrorCode.SIGNATURE_KIND_MISMATCH) { verifyGatewayResponse(request, response, everythingWrong, other) }
        assertCode(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH) { verifyGatewayResponse(request, response, sig.with(signedText = "x", signature = "gg"), other) }
        val address = assertCode(ErrorCode.SIGNATURE_FORMAT_INVALID) {
            verifyGatewayResponse(request, response, sig.with(signature = "gg", signer = SigningIdentity(SigningAlgorithm.ED25519, "gg")), other)
        }
        assertEquals("signer.signingAddress", address.details["field"])
        assertCode(ErrorCode.SIGNATURE_INVALID) { verifyGatewayResponse(request, response, sig.with(signature = "00".repeat(64)), other) }
        assertCode(ErrorCode.SIGNATURE_SIGNER_MISMATCH) { verifyGatewayResponse(request, response, sig, other) }
        val model = vectors.getValue("signatures").jsonArray[1].jsonObject
        val modelSig = CompletionSignature.of(model.text("kind"), model.text("signedText"), model.text("signature"), identity(model.getValue("signer").jsonObject))
        assertCode(ErrorCode.SIGNATURE_KIND_MISMATCH) { verifyGatewayResponse(request, response, modelSig, VerifiedAttestation.forTest(modelSig.signer)) }
        assertCode(ErrorCode.SIGNATURE_KIND_MISMATCH) { verifyModelResponse(request, response, sig, VerifiedAttestation.forTest(sig.signer)) }
    }

    @Test fun theModelIsReadAsGoReadsIt() {
        val s = vectors.getValue("signatures").jsonArray[1].jsonObject
        val sig = CompletionSignature.of(s.text("kind"), s.text("signedText"), s.text("signature"), identity(s.getValue("signer").jsonObject))
        val evidence = VerifiedAttestation.forTest(sig.signer)
        val response = vectors.text("response").toByteArray()
        fun reason(request: ByteArray) = assertCode(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH) { verifyModelResponse(request, response, sig, evidence) }.details["reason"]
        assertEquals("missing_model", reason("null".toByteArray()))
        assertEquals("missing_model", reason("""{"model":null}""".toByteArray()))
        assertEquals("missing_model", reason("""{"model":["canonical-model"]}""".toByteArray()))
        assertEquals("missing_model", reason("\"canonical-model\"".toByteArray()))
        assertEquals("invalid_json", reason("""{"model":"canonical-model"} x""".toByteArray()))
        assertEquals("invalid_json", reason("".toByteArray()))
        assertEquals(null, reason("""{"model":"canonical-model","model":"other"}""".toByteArray()))
        assertEquals(null, reason("""{"model": "canonical-model"}""".toByteArray()))
        assertEquals(null, reason("""{"model":"other","model":"canonical-model"}""".toByteArray()))
    }
}

class AppSeamsTest {
    private fun JsonObject.text(name: String): String? = get(name)?.jsonPrimitive?.content

    @Test fun theNewResultTypesHaveNoPublicConstructor() {
        for (type in listOf(QuoteVerificationResult::class.java, SnpReportVerificationResult::class.java)) {
            assertTrue(type.constructors.none { !it.isSynthetic }, "${type.simpleName} has a public constructor")
            assertTrue(type.declaredMethods.none { java.lang.reflect.Modifier.isPublic(it.modifiers) && it.name == "copy" }, "${type.simpleName} can be copied with changes")
        }
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun answer(check: () -> Unit): Pair<String, Map<String, Any?>>? = try {
        check()
        null
    } catch (e: NearAIException) {
        e.code.value to e.details
    }

    @Test fun aReceiptCheckedFromDigestsAnswersAsFromBytes() {
        val vectors = TestFiles.json("test-fixtures/response-signatures.json").jsonObject
        val request = vectors.text("request")!!.toByteArray()
        val response = vectors.text("response")!!.toByteArray()
        val model = "fixture-model".takeIf { String(request).contains("\"model\":\"fixture-model\"") }
            ?: Regex("\"model\"\\s*:\\s*\"([^\"]+)\"").find(String(request))!!.groupValues[1]
        fun identity(o: JsonObject) = SigningIdentity(SigningAlgorithm.fromWireName(o.text("signingAlgo")!!)!!, o.text("signingAddress")!!)
        var compared = 0
        for (s in vectors.getValue("signatures").jsonArray.map { it.jsonObject }) {
            val signer = identity(s.getValue("signer").jsonObject)
            val good = CompletionSignature.of(s.text("kind")!!, s.text("signedText")!!, s.text("signature")!!, signer)
            val others = vectors.getValue("signerCases").jsonArray.map { identity(it.jsonObject.getValue(signer.signingAlgorithm.wireName).jsonObject) }
            val receipts = listOf(
                good,
                CompletionSignature.of(if (good.kind.value == "gateway") "provider_tee" else "gateway", good.signedText, good.signature, signer),
                CompletionSignature.of(good.kind.value, good.signedText + " ", good.signature, signer),
                CompletionSignature.of(good.kind.value, good.signedText, good.signature.dropLast(2), signer),
                CompletionSignature.of(good.kind.value, good.signedText, good.signature.dropLast(2) + "zz", signer),
                CompletionSignature.of(good.kind.value, good.signedText, "00".repeat(good.signature.removePrefix("0x").length / 2), signer),
            ) + others.map { CompletionSignature.of(good.kind.value, good.signedText, good.signature, it) }
            val attestations = listOf(VerifiedAttestation.forTest(signer)) + others.map { VerifiedAttestation.forTest(it) }
            val bodies = listOf(request to response, request + 0x20 to response, request to response + 0x0a, ByteArray(0) to ByteArray(0))
            for (receipt in receipts) for (attestation in attestations) for ((req, res) in bodies) {
                if (req.isEmpty()) continue
                val label = "${good.kind.value}/${signer.signingAlgorithm.wireName} #$compared"
                assertEquals(
                    answer { attestation.verifyModelResponse(req, res, receipt) },
                    answer { attestation.verifyModelResponseDigests(model, sha256(req), sha256(res), receipt) }, "model, $label",
                )
                assertEquals(
                    answer { attestation.verifyGatewayResponse(req, res, receipt) },
                    answer { attestation.verifyGatewayResponseDigests(sha256(req), sha256(res), receipt) }, "gateway, $label",
                )
                compared++
            }
            val attestation = attestations[0]
            if (good.kind.value == "provider_tee") {
                assertNull(answer { attestation.verifyModelResponseDigests(model, sha256(request), sha256(response), good) })
                assertEquals("signature.payload_mismatch", answer { attestation.verifyModelResponseDigests("$model-2", sha256(request), sha256(response), good) }?.first)
                assertEquals(
                    "signature.payload_mismatch" to mapOf("source" to "request_model", "reason" to "missing_model"),
                    answer { attestation.verifyModelResponseDigests("", sha256(request), sha256(response), good) },
                )
                assertEquals("signature.payload_mismatch", answer { attestation.verifyModelResponseDigests(model, sha256(response), sha256(request), good) }?.first)
            } else {
                assertNull(answer { attestation.verifyGatewayResponseDigests(sha256(request), sha256(response), good) })
                assertEquals("signature.payload_mismatch", answer { attestation.verifyGatewayResponseDigests(sha256(response), sha256(request), good) }?.first)
            }
        }
        assertEquals(4 * 12 * 7 * 3, compared)
    }

    @Test fun aDigestIsExactly32BytesOrInputInvalid() {
        val vectors = TestFiles.json("test-fixtures/response-signatures.json").jsonObject
        val request = vectors.text("request")!!.toByteArray()
        val response = vectors.text("response")!!.toByteArray()
        val good = sha256(request)
        for (s in vectors.getValue("signatures").jsonArray.map { it.jsonObject }) {
            val o = s.getValue("signer").jsonObject
            val signer = SigningIdentity(SigningAlgorithm.fromWireName(o.text("signingAlgo")!!)!!, o.text("signingAddress")!!)
            val receipt = CompletionSignature.of(s.text("kind")!!, s.text("signedText")!!, s.text("signature")!!, signer)
            val attestation = VerifiedAttestation.forTest(signer)
            for (size in listOf(0, 1, 20, 31, 33, 48, 64)) {
                val wrong = ByteArray(size) { 7 }
                for (kind in listOf(receipt, CompletionSignature.of("other", "", "", signer))) {
                    val checks = listOf<Pair<String, () -> Unit>>(
                        "requestSha256" to { attestation.verifyModelResponseDigests("m", wrong, good, kind) },
                        "responseSha256" to { attestation.verifyModelResponseDigests("", good, wrong, kind) },
                        "requestSha256" to { attestation.verifyGatewayResponseDigests(wrong, good, kind) },
                        "responseSha256" to { attestation.verifyGatewayResponseDigests(good, wrong, kind) },
                        "requestSha256" to { attestation.verifyGatewayResponseDigests(wrong, wrong, kind) },
                    )
                    for ((field, check) in checks) {
                        assertEquals(
                            "input.invalid" to mapOf("field" to field, "reason" to "wrong_length", "expectedBytes" to 32, "actualBytes" to size),
                            answer(check), "$size bytes, $field",
                        )
                    }
                }
            }
            assertEquals("input.invalid", answer { attestation.verifyGatewayResponseDigests(Hex.encode(good).toByteArray(), sha256(response), receipt) }?.first)
            assertEquals("input.invalid", answer { attestation.verifyGatewayResponseDigests(request, response, receipt) }?.first)
        }
        assertContentEquals(Bytes.sha256(request), good)
    }
}
