// Ways a sound reply could read as a mismatch. A wrong signature is to hold the next message, so a false one would block a sound chat.
// Each has its other half: a real mismatch still reads as one.
package ai.teemoon.confidential

import ai.teemoon.confidential.ResponseVerification.UnverifiedReason
import ai.near.inference.AttestationClient
import ai.near.inference.AttestationReport
import ai.near.inference.ClientBinding
import ai.near.inference.HttpHeaders
import ai.near.inference.SdkEnvironment
import ai.near.inference.SigningAlgorithm
import ai.near.inference.SigningIdentity
import ai.near.inference.crypto.Entropy
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundReplyNotWrongTest {
    init { TestEngine.install() }

    private val before = AttestationService.reports
    @After fun restore() { AttestationService.reports = before }

    private val capture = SignatureVerdictTest.model()
    private val address = capture.sig.getValue("signing_address")
    private val other = "0x" + "11".repeat(20)
    private fun reason(v: ResponseVerification) = (v as? ResponseVerification.Unverified)?.reason
    private fun signature(fields: Map<String, String>) =
        Json.decodeFromString(TEEMessageSignature.serializer(), JsonObject(fields.mapValues { JsonPrimitive(it.value) }).toString())

    // MARK: the gateway signs and there is no verified gateway report ("send anyway")

    private val gatewayDoc = Json.parseToJsonElement(javaClass.getResourceAsStream("/fixtures/nearai_gateway_signed_response.json")!!.reader().readText()) as JsonObject
    private fun text(o: JsonObject, k: String) = (o.getValue(k) as JsonPrimitive).content
    private val gatewayExchange = SignedExchange(listOf(text(gatewayDoc, "body_json").toByteArray()), text(gatewayDoc, "response_text"))
    private val gatewaySig = signature((gatewayDoc.getValue("sig_ecdsa") as JsonObject).mapValues { (it.value as JsonPrimitive).content })
    private val modelKey = ByteArray(32) { 7 }

    @Test fun aGatewaySignatureWithNoGatewayReportIsNotAMismatch() {
        val none = SignatureVerdictTest.record(modelKey = modelKey)
        val v = TEESignatureVerifier.evaluate(gatewaySig, none, gatewayExchange, signersOf(none))
        assertTrue("$v", reason(v) is UnverifiedReason.SignerUnattested)
    }

    @Test fun aGatewaySignatureWhileTheGatewayReportCouldNotBeCheckedIsNotAMismatch() {
        val record = SignatureVerdictTest.record(gateway = text(gatewayDoc, "gateway_ecdsa_address"), modelKey = modelKey)
            .copy(gatewayCheck = ReportCheck(null, NearSdk.Outcome.CANT, DcapOutcome.OtherCheckFailed("not checked")))
        val v = TEESignatureVerifier.evaluate(gatewaySig, record, gatewayExchange, ReceiptSigners.of(record))
        assertTrue("$v", reason(v) is UnverifiedReason.SignerUnattested)
    }

    @Test fun aGatewaySignatureAgainstARefusedGatewayReportStaysAMismatch() {
        val record = SignatureVerdictTest.record(gateway = text(gatewayDoc, "gateway_ecdsa_address"), modelKey = modelKey)
            .copy(gatewayCheck = ReportCheck(null, NearSdk.Outcome.HARD, DcapOutcome.OtherCheckFailed("refused")))
        val v = TEESignatureVerifier.evaluate(gatewaySig, record, gatewayExchange, ReceiptSigners.of(record))
        assertTrue("$v", reason(v) is UnverifiedReason.SignatureMismatch)
    }

    // MARK: the machines' ECDSA list

    /** near.ai's ECDSA list: [addresses] by how often it was asked; a machine in [unchecked] has a report that can't be checked now. */
    private inner class Fleet(addresses: (asked: Int) -> List<String>, val unchecked: Set<String> = emptySet()) {
        var asked = 0
        val near = NearKit.Near { ask, _ -> if ("signing_algo=ecdsa" in ask.url && "model=" in ask.url) {
            val named = addresses(asked++)
            200 to NearKit.listBody { l -> val entry = l.first(); l.clear(); named.forEach { a -> l.add(JsonObject(entry + ("signing_address" to JsonPrimitive(a)) + ("signing_algo" to JsonPrimitive("ecdsa")))) } }
        } else NearKit.answers(ask) }
        val env = { SdkEnvironment(near.transport(VerifyLeg.EnclaveList, null)) }
        val reports = NearReports(env, client = { leg, key, base, e -> AttestationClient.withEntropy(key, base, HttpHeaders(), e,
            Entropy { (if (leg == NearSdk.Leg.GATEWAY) NearKit.gateway.nonce else NearKit.list.nonce).hexToBytes() }) }, verifier = { e ->
            val real = NearKit.Verifier(e, NearKit::intel)
            object : ReportVerifier by real {
                override suspend fun model(report: AttestationReport, binding: ClientBinding): VerifiedReport {
                    if (report.signer!!.signingAlgorithm == SigningAlgorithm.ED25519) return real.model(report, binding)
                    if (report.signer.signingAddress.lowercase() in unchecked.map { it.lowercase() }) throw NearKit.intelUnreachable()
                    return VerifiedReport(verifiedReport(report.signer, report), NearKit.signed(report))
                }
            } })
        fun context() = runBlocking { TeeContext(NearKit.GATEWAY, NearKit.MODEL, "sk", NearKit.fetch(near, reports), null, null) }
        fun verify(context: TeeContext, sig: Map<String, String> = capture.sig): ResponseVerification = runBlocking {
            AttestationService.reports = reports
            TEESignatureVerifier.verify("chatcmpl-1", context.attestation, capture.exchange,
                { _, algo -> if (algo == "ed25519") 200 to JsonObject(sig.mapValues { JsonPrimitive(it.value) }).toString().toByteArray() else 404 to ByteArray(0) },
                sleepMs = {}, context = context)
        }
    }

    @Test fun aMachineWhoseReportCouldNotBeCheckedIsNotAMismatch() {
        val fleet = Fleet({ listOf(other, address) }, unchecked = setOf(address))
        val v = fleet.verify(fleet.context())
        assertTrue("$v", reason(v) is UnverifiedReason.SignerUnattested)
    }

    @Test fun aKeyNoMachineNamesStaysAMismatchWhileAnotherIsUnchecked() {
        val fleet = Fleet({ listOf(other, "0x" + "22".repeat(20)) }, unchecked = setOf("0x" + "22".repeat(20)))
        val v = fleet.verify(fleet.context())
        assertTrue("$v", reason(v) is UnverifiedReason.SignatureMismatch)
    }

    @Test fun aMachineThatJoinedAfterTheSignersWereAskedForIsAskedAgain() {
        val fleet = Fleet({ asked -> if (asked == 0) listOf(other) else listOf(other, address) })
        val context = fleet.context()
        runBlocking { fleet.reports.ecdsaSigners(context) }
        assertEquals(ResponseVerification.Verified(address.lowercase()), fleet.verify(context))
        assertEquals(2, fleet.asked)
    }

    @Test fun aKeyNoListNamesStaysAMismatchAfterAskingAgain() {
        val fleet = Fleet({ listOf(other) })
        val context = fleet.context()
        runBlocking { fleet.reports.ecdsaSigners(context) }
        val v = fleet.verify(context)
        assertTrue("$v", reason(v) is UnverifiedReason.SignatureMismatch)
        assertEquals("asked once more, not for ever", 2, fleet.asked)
    }

    // MARK: near.ai names the model differently in the signed text

    private val secret = Ed25519PrivateKeyParameters(ByteArray(32) { 9 }, 0)
    private val public = secret.generatePublicKey().encoded
    private val exchange = SignedExchange(listOf("""{"model":"z-ai/glm","messages":[]}""".toByteArray()), "data: x\n\n")
    private val record = SignatureVerdictTest.record(modelKey = public)

    private fun signed(name: String, over: String? = null): TEEMessageSignature {
        fun sha(b: ByteArray) = ContentBinding.sha256Hex(b)
        val text = "$name:${sha(exchange.requestBodyCandidates.single())}:${sha(exchange.responseText.toByteArray())}"
        val s = Ed25519Signer().apply { init(true, secret); val b = (over ?: text).toByteArray(); update(b, 0, b.size) }.generateSignature()
        return signature(mapOf("text" to text, "signature" to s.toHex(), "signing_address" to public.toHex(), "signing_algo" to "ed25519", "signature_kind" to "provider_tee"))
    }

    private fun evaluate(sig: TEEMessageSignature) = TEESignatureVerifier.evaluate(sig, record, exchange, signersOf(record))

    @Test fun theSameRequestAndReplySignedUnderAnotherSpellingOfTheModelIsNotAMismatch() {
        assertTrue("the control: the exact name verifies", evaluate(signed("z-ai/glm")) is ResponseVerification.Verified)
        for (name in listOf("Z-AI/GLM", "z-ai/glm-0520", "vendor/z-ai:glm"))
            assertEquals(name, ResponseVerification.Unverified(UnverifiedReason.SignatureUnavailable), evaluate(signed(name)))
    }

    @Test fun anotherModelNameWithASignatureThatDoesNotCheckStaysAMismatch() {
        val v = evaluate(signed("z-ai/glm-0520", over = "something else"))
        assertTrue("$v", reason(v) is UnverifiedReason.ContentMismatch)
    }

    // MARK: a kind, algorithm or text layout teemoon does not know is unreadable; the known ones stay wrong when they do not fit

    private fun TEEMessageSignature.but(text: String = this.text, signature: String = this.signature, algo: String = signingAlgo, kind: String? = signatureKind) =
        copy(text = text, signature = signature, signingAlgo = algo, signatureKind = kind)

    @Test fun anUnknownKindAlgorithmOrLayoutIsUnreadable() {
        val sound = signed("z-ai/glm")
        val unreadable = listOf(sound.but(kind = "enclave_v2"), sound.but(algo = "ml-dsa"), sound.but(text = "v2|${sound.text.replace(':', '|')}"),
            sound.but(text = "{}"), sound.but(text = ""), sound.but(text = "v2:${sound.text}:more"), sound.but(algo = "ml-dsa", text = "x:y", kind = "new"))
        for (sig in unreadable) assertEquals("$sig", ResponseVerification.Unverified(UnverifiedReason.Unreadable("api.invalid_response")), evaluate(sig))
    }

    @Test fun aKnownFormThatDoesNotFitStaysWrong() {
        val sound = signed("z-ai/glm"); val hash = "0".repeat(64); val (model, request, response) = sound.text.split(':')
        for (sig in listOf(sound.but(signature = "00".repeat(64)), sound.but(signature = "00"), sound.but(signature = "gg")))
            assertTrue("$sig", reason(evaluate(sig)) is UnverifiedReason.SignatureMismatch)
        for (text in listOf("$model:$hash:$response", "$model:$request:$hash", "$request:$hash", "$model:$request:none"))
            assertTrue(text, reason(evaluate(sound.but(text = text))) is UnverifiedReason.ContentMismatch)
    }

    @Test fun aModelNameWithColonsIsAKnownLayout() {
        val named = SignedExchange(listOf("""{"model":"vendor:z:free"}""".toByteArray()), "said")
        val text = SignedText.expected(TEEMessageSignature.Kind.PROVIDER_TEE, named).single()
        assertTrue(SignedText.knownLayout(text.dropLast(64) + "0".repeat(64), named))
        assertTrue(!SignedText.knownLayout("v2:$text", named))
    }
}
