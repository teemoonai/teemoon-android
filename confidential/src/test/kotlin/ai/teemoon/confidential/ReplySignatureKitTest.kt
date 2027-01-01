// The shared cases of when a reply's signature is wrong and when it only says nothing: conformance/vendor/replysignature.json,
// kept in teemoon-ios.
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ReplySignatureKitTest {
    init { TestEngine.install() }

    private val before = AttestationService.reports
    @After fun restore() { AttestationService.reports = before }

    private fun resource(name: String) = Json.parseToJsonElement(javaClass.getResourceAsStream(name)!!.reader().readText()).jsonObject
    private val kit = resource("/replysignature.json")
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content
    private fun rows(k: String) = kit.getValue(k).jsonArray.map { it.jsonObject }
    private fun sha(text: String) = ContentBinding.sha256Hex(text.toByteArray())

    /** Every row of [part] whose [got] is not what the kit says, named. */
    private fun check(part: String, key: String, got: (JsonObject) -> String) = assertEquals("", rows(part).mapNotNull { c ->
        val found = got(c); if (found == c.s(key)) null else "${c.s("name")}: $found, not ${c.s(key)}" }.joinToString("\n"))

    private fun outcome(v: ResponseVerification) = when (v) {
        is ResponseVerification.Verified -> "verified"
        is ResponseVerification.Unverified -> when (v.reason) {
            is UnverifiedReason.GatewayTrustOnly -> "gatewayTrustOnly"
            is UnverifiedReason.SignerUnattested -> "signerUnattested"
            is UnverifiedReason.SignatureMismatch, is UnverifiedReason.ContentMismatch -> "mismatch"
            UnverifiedReason.SignatureUnavailable, is UnverifiedReason.Unreadable -> "unavailable"
            is UnverifiedReason.FetchFailed -> "fetchFailed"
        }
    }

    private fun report(how: String?) = when (how) {
        "uncheckable" -> ReportCheck(null, NearSdk.Outcome.CANT, DcapOutcome.OtherCheckFailed("not checked"))
        "refused" -> ReportCheck(null, NearSdk.Outcome.HARD, DcapOutcome.OtherCheckFailed("refused"))
        else -> null
    }

    @Test fun plainLines() = check("plainLines", "plain") { SignedText.hasPlainLine(it.s("stream")!!).toString() }

    @Test fun theModelsOwnKey() {
        val secret = Ed25519PrivateKeyParameters(ByteArray(32) { 9 }, 0); val public = secret.generatePublicKey().encoded
        val body = kit.s("body")!!; val reply = kit.s("reply")!!
        check("modelKey", "outcome") { c ->
            val text = c.s("signedText")!!.replace("{request}", sha(body)).replace("{response}", sha(reply))
                .replace("{REQUEST}", sha(body).uppercase()).replace("{RESPONSE}", sha(reply).uppercase()).replace("{other}", sha("other"))
            val genuine = Ed25519Signer().apply { init(true, secret); val b = text.toByteArray(); update(b, 0, b.size) }.generateSignature().toHex()
            val signature = when (c.s("signature")) { "forged" -> "00".repeat(64); "malformed" -> "zz".repeat(64); "short" -> "00"; else -> genuine }
            val sig = TEEMessageSignature(text, signature, public.toHex(), c.s("algorithm") ?: "ed25519", c.s("kind") ?: "provider_tee")
            val how = c.s("report")
            val record = SignatureVerdictTest.record(modelKey = public).copy(modelCheck = report(how))
            val signers = if (how == null) signersOf(record) else ReceiptSigners.of(record)
            outcome(TEESignatureVerifier.evaluate(sig, record, SignedExchange(listOf(body.toByteArray()), c.s("received") ?: reply), signers))
        }
    }

    @Test fun theGatewaysKey() {
        val doc = resource("/fixtures/nearai_gateway_signed_response.json")
        val fields = doc.getValue("sig_ecdsa").jsonObject
        val sig = Json.decodeFromString(TEEMessageSignature.serializer(), fields.toString())
        val exchange = SignedExchange(listOf(doc.s("body_json")!!.toByteArray()), doc.s("response_text")!!)
        check("gateway", "outcome") { c ->
            val how = c.s("report")!!
            val record = SignatureVerdictTest.record(gateway = doc.s("gateway_ecdsa_address").takeIf { how != "none" }, modelKey = ByteArray(32) { 7 }).copy(gatewayCheck = report(how))
            val signers = if (how == "verified") signersOf(record) else ReceiptSigners.of(record)
            outcome(TEESignatureVerifier.evaluate(sig, record, exchange, signers))
        }
    }

    @Test fun layouts() = check("layouts", "known") { c ->
        val body = c.s("body")!!
        val text = c.s("signedText")!!.replace("{request}", sha(body)).replace("{response}", sha("reply")).replace("{other}", sha("other"))
        SignedText.knownLayout(text, SignedExchange(listOf(body.toByteArray()), "reply")).toString()
    }

    @Test fun theListOfSigners() {
        val capture = SignatureVerdictTest.model()
        val addresses = mapOf("signer" to capture.sig.getValue("signing_address"), "another" to "0x" + "11".repeat(20), "third" to "0x" + "22".repeat(20))
        fun names(a: JsonObject, k: String) = (a[k] as? JsonArray).orEmpty().map { addresses.getValue(it.jsonPrimitive.content) }
        val got = rows("signerList").mapNotNull { c ->
            val answers = c.getValue("answers").jsonArray.map { it.jsonObject }
            var asks = 0; var answer = answers.first()
            val near = NearKit.Near { ask, _ -> if ("signing_algo=ecdsa" in ask.url && "model=" in ask.url) {
                answer = answers[minOf(asks++, answers.lastIndex)]
                val named = names(answer, "listed") + names(answer, "unchecked")
                200 to NearKit.listBody { l -> val entry = l.first(); l.clear(); named.forEach { a -> l.add(JsonObject(entry + ("signing_address" to JsonPrimitive(a)) + ("signing_algo" to JsonPrimitive("ecdsa")))) } }
            } else NearKit.answers(ask) }
            val reports = NearReports({ SdkEnvironment(near.transport(VerifyLeg.EnclaveList, null)) }, client = { leg, key, base, e ->
                AttestationClient.withEntropy(key, base, HttpHeaders(), e, Entropy { (if (leg == NearSdk.Leg.GATEWAY) NearKit.gateway.nonce else NearKit.list.nonce).hexToBytes() }) }, verifier = { e ->
                val real = NearKit.Verifier(e, NearKit::intel)
                object : ReportVerifier by real {
                    override suspend fun model(report: AttestationReport, binding: ClientBinding): VerifiedReport {
                        if (report.signer!!.signingAlgorithm == SigningAlgorithm.ED25519) return real.model(report, binding)
                        if (names(answer, "unchecked").any { it.equals(report.signer.signingAddress, ignoreCase = true) }) throw NearKit.intelUnreachable()
                        return VerifiedReport(verifiedReport(report.signer, report), NearKit.signed(report))
                    }
                } })
            val verdict = runBlocking {
                val context = TeeContext(NearKit.GATEWAY, NearKit.MODEL, "sk", NearKit.fetch(near, reports), null, null)
                AttestationService.reports = reports
                TEESignatureVerifier.verify("chatcmpl-1", context.attestation, capture.exchange,
                    { _, algo -> if (algo == "ed25519") 200 to JsonObject(capture.sig.mapValues { JsonPrimitive(it.value) }).toString().toByteArray() else 404 to ByteArray(0) },
                    sleepMs = {}, context = context)
            }
            val found = "${outcome(verdict)}, asked $asks"; val want = "${c.s("outcome")}, asked ${c.s("asks")}"
            if (found == want) null else "${c.s("name")}: $found; kit: $want"
        }
        assertEquals("", got.joinToString("\n"))
    }
}
