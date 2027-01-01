// ports: Packages/NearAITrust/Tests/NearAITrustTests/NearFailureTests.swift (1.2.2, 2026-12-25)
// protects: the trust page shows every error of near.ai's SDK in full and says it in one plain sentence. A code upstream adds turns this red until
// it has both; a code no build knows reads as "couldn't check", never as a pass. A server's text never brings a control character, a link or a
// key onto the page or into the copied text. conformance/vendor/sdkerrors.json, the iPhone's table.
package ai.teemoon.confidential

import ai.near.inference.ErrorCode
import ai.near.inference.NearAIException
import ai.near.inference.verifier.TcbStatus
import ai.near.inference.verifier.VerifierException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NearFailureTest {
    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sdkerrors.json")!!.reader().readText()).jsonObject
    private fun rows(name: String) = kit.getValue(name).jsonArray.map { it.jsonObject }
    private fun JsonObject.s(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private val legs = mapOf("gateway" to NearSdk.Leg.GATEWAY, "listed" to NearSdk.Leg.LISTED, "hardware" to NearSdk.Leg.HARDWARE, "nvidia" to NearSdk.Leg.NVIDIA)

    private fun JsonObject.failure(): NearFailure {
        val cause = (this["cause"] as? JsonObject)?.let { c -> c.s("rejected")?.let { VerifierException.Rejected(it) } ?: VerifierException.InvalidInput(c.s("invalidInput")!!) }
        val details = getValue("details").jsonObject.mapValues { (_, v) -> v.jsonPrimitive.let { if (it.isString) it.content else it.intOrNull } }
        val e = NearAIException(ErrorCode(s("code")!!), details, s("retryable") == "true", cause)
        return NearFailure.of(e, legs.getValue(s("leg")!!), s("amd")?.let { NearSdkAmd.refused(e, attached = it == "attached") })
    }

    private val homeNames = mapOf(NearHome.TARGET to "encryptionTarget", NearHome.KEY to "key", NearHome.INTEL to "hardware", NearHome.AMD to "hardware", NearHome.GPU to "gpu",
        NearHome.MODEL_ENCLAVE to "modelEnclave", NearHome.GATEWAY_ENCLAVE to "gatewayEnclave", NearHome.TLS to "tls")

    @Test fun everyCodeOfTheSdkHasItsSentenceItsLineAndItsSection() {
        assertEquals(kit.getValue("homes").jsonObject.keys, homeNames.values.toSet())
        assertEquals("a code of the SDK's list has no entry, or an entry has no code", ErrorCode.ALL.map { it.value }.toSet(), rows("codes").map { it.s("code") }.toSet())
        val sentences = kit.getValue("sentences").jsonObject
        assertEquals(sentences.keys, NearFailure.Sentence.entries.map { it.key }.toSet())
        for (one in NearFailure.Sentence.entries) sentences.getValue(one.key).jsonObject.let { assertEquals(one.key, it.s("text") ?: it.s("android"), one.text) }
        for (row in rows("codes")) for ((name, leg) in legs) {
            val failure = NearFailure.of(NearAIException(ErrorCode(row.s("code")!!)), leg)
            assertEquals("${row.s("code")} on $name", (row["android"] as? JsonObject)?.s(name) ?: row.s(name), failure.sentence.key)
            // where the expert view shows it: the table's one section for the code on this leg
            val at = when (name) { "gateway" -> NearReportPlace.Gateway; "listed" -> if (row.s("code")!!.let { it.startsWith("api.") || it.startsWith("input.") } && row.getValue("home").jsonObject.s(name) == "encryptionTarget") NearReportPlace.List else NearReportPlace.Machine(1); else -> NearReportPlace.Node }
            assertEquals("${row.s("code")} on $name", if (name == "nvidia") "gpu" else row.getValue("home").jsonObject.s(name), homeNames.getValue(failure.home(at)))
            assertEquals("the node probe's", NearHome.TLS, if (name == "nvidia") NearHome.TLS else failure.home(NearReportPlace.Probe))
            assertEquals("the direct node's compose manager is the model enclave's", NearHome.MODEL_ENCLAVE, if (name == "nvidia") NearHome.MODEL_ENCLAVE else failure.home(NearReportPlace.NodeManager))
            val entry = NearFailureEntry(failure, "x")
            assertEquals(row.s("code"), entry.pill); assertEquals("x\nretryable no", entry.detail)
            assertEquals("${row.s("code")}\nfrom: near.ai's sdk\nreport: x\nretryable: no", entry.copied)
        }
    }

    @Test fun everyDetailIsShownAndDecidesTheSentenceTheTableNames() {
        for (row in rows("details")) {
            val failure = row.failure()
            assertEquals("${row.s("note")}: ${row.s("code")} ${row["details"]} ${row.s("leg")} ${row.s("amd")}", row.s("androidSentence") ?: row.s("sentence"), failure.sentence.key)
            assertEquals(row.s("note"), row.s("detail"), NearFailureEntry(failure, "").detail)
        }
    }

    /** An outage never reads as evidence, and evidence never as an outage: the sentence follows the gate's own outcome. */
    @Test fun noUnfinishedCheckReadsAsAFailedOne() {
        val refusals = kit.getValue("marks").jsonObject.getValue("evidence").jsonObject.getValue("sentences").jsonArray.map { it.jsonPrimitive.content }.toSet()
        for (one in kit.getValue("marks").jsonObject) for (word in one.value.jsonObject["never"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content })
            for (sentence in NearFailure.Sentence.entries) if ((sentence.key in refusals) == (one.key == "evidence")) assertFalse("${sentence.key} says \"$word\"", word in sentence.text)
        for (row in rows("details")) row.failure().let { assertEquals("${row.s("note")} ${row["details"]}", it.sentence.key !in refusals, it.isUnfinished) }
        for (code in ErrorCode.ALL) for (leg in legs.values) NearAIException(code).let { assertEquals("$code on $leg", NearSdk.outcome(it, leg) == NearSdk.Outcome.HARD, NearFailure.of(it, leg).sentence.key in refusals) }
    }

    @Test fun aServersTextIsOneShortPlainLine() {
        for (row in rows("clean")) assertEquals(row.s("out"), NearFailureText.clean(row.s("in")!!))
        for (row in rows("cleanValue")) assertEquals(row.s("in"), row.s("out"),
            NearFailure.of(NearAIException(ErrorCode.API_HTTP_STATUS, mapOf("reason" to row.s("in"))), NearSdk.Leg.GATEWAY).fields.single().value)
        // a value can't read as a second detail, and the verifier's words can't pass for teemoon's: they stand under their label
        val forged = NearFailureEntry(NearFailure.of(NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, mapOf("reason" to "busy \u00b7 retryable yes", "a \u00b7 retryable yes" to "x"),
            cause = VerifierException.Rejected("this check passed.")), NearSdk.Leg.LISTED), "model machine 1 of 1")
        assertEquals("model machine 1 of 1\nreason busy, retryable yes \u00b7 a, retryable yes (not shown) \u00b7 retryable no\nwords: this check passed.", forged.detail)
        val hostile = "[tap](https://evil.example) \u202e\u0000\n".repeat(400)
        val e = NearAIException(ErrorCode(hostile), mapOf("reason" to hostile, hostile to "x", "service" to listOf(hostile, 2)), cause = VerifierException.Rejected(hostile))
        val entry = NearFailureEntry(NearFailure.of(e, NearSdk.Leg.LISTED), "model machine 1 of 1")
        for (text in listOf(entry.pill, entry.detail, entry.copied)) {
            assertTrue(text.length < 1200)
            assertTrue(text.none { it != '\n' && Character.getType(it).toByte() in setOf(Character.CONTROL, Character.FORMAT) })
        }
        assertEquals(3, entry.detail.lines().size)
    }

    @Test fun noSecretReachesThePageOrTheCopiedText() {
        val key = "sk-live0123456789abcdef"; val token = "eyJhbGciOiJFUzM4NCJ9.eyJzdWIiOiIxIn0.c2ln"
        val e = NearAIException(ErrorCode.API_HTTP_STATUS, mapOf("status" to 500, "body" to "message text $key", "authorization" to "Bearer $key", "reason" to "Authorization: Bearer $key", "kid" to token),
            cause = VerifierException.Rejected("refused $token for $key"))
        val entry = NearFailureEntry(NearFailure.of(e, NearSdk.Leg.GATEWAY), "near.ai's gateway")
        for (text in listOf(entry.detail, entry.copied)) {
            for (secret in listOf(key, token, "message text", "c2ln")) assertFalse("$secret in $text", secret in text)
            assertTrue("an unknown detail is named", "body" in text && "authorization" in text)
        }
    }

    @Test fun machinesThatFailAlikeAreOneEntry() {
        fun busy(wait: Int) = NearFailure.of(NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, mapOf("service" to "intel_pcs", "reason" to "busy", "retryAfterMs" to wait), true), NearSdk.Leg.LISTED)
        val nonce = NearFailure.of(NearAIException(ErrorCode.BINDING_NONCE_MISMATCH), NearSdk.Leg.LISTED)
        fun at(n: Int) = NearReportPlace.Machine(n)
        assertEquals(listOf("model machine 2 of 5 · 4 passed"), NearFailureEntry.entries(listOf(at(2) to nonce), 5, 4).map { it.place })
        val several = NearFailureEntry.entries(listOf(NearReportPlace.Gateway to busy(1), at(1) to busy(10), at(2) to nonce, at(4) to busy(12)), 5, 2)
        assertEquals(listOf("near.ai's gateway", "2 of 5 model machines (1, 4) · 2 passed", "model machine 2 of 5 · 2 passed"), several.map { it.place })
        assertEquals(listOf("quote.collateral_unavailable", "quote.collateral_unavailable", "binding.nonce_mismatch"), several.map { it.pill })
        assertEquals(listOf("model machine 3 of 3"), NearFailureEntry.entries(listOf(at(3) to nonce), 3, null).map { it.place })
    }

    /** A rule of teemoon's never reads as the SDK's, whether it borrows a code of the SDK's or has none. */
    @Test fun teemoonsOwnRulesAreMarked() {
        val borrowed = assertThrows(NearAIException::class.java) { NearSdkTdx.requireAccepted(ByteArray(64), ByteArray(48), ByteArray(48), false, TcbStatus("ConfigurationNeeded")) }
        val entry = NearFailureEntry(NearFailure.of(borrowed, NearSdk.Leg.HARDWARE), "model node")
        assertEquals("teemoon's own check", entry.pill)
        assertEquals("model node\npolicy.tcb_status_not_allowed · actual ConfigurationNeeded", entry.detail)
        assertTrue("from: teemoon's own check" in entry.copied && "sdk" !in entry.copied)
        assertEquals("the mark changes no word the gate's rows read", NearAIException(ErrorCode.POLICY_DEBUG_ENABLED).message, teemoonsRule(ErrorCode.POLICY_DEBUG_ENABLED).cause?.message)
        val floor = NearFailure.teemoons(SnpAuth.Failed(SnpReport.UNKNOWN_CPU))
        assertTrue(floor.isTeemoons); assertEquals(NearFailure.Sentence.AMD_NOT_JUDGED, floor.sentence)
    }

    @Test fun intelsNoticesLinkOnlyWhenTheyAreIntels() {
        for (row in rows("notices")) assertEquals(row.s("id"), row.s("url"), IntelNotice.of(row.s("id")!!).url)
        assertEquals(listOf("INTEL-SA-00615", "INTEL-SA-00837"), IntelNotice.notices(listOf("INTEL-SA-00837", "INTEL-SA-00615", "INTEL-SA-00837", "")).map { it.id })
    }

    @Test fun theLogForgetsWhatPassedAndTheOldest() {
        val log = NearFailureLog(); val failure = NearFailure.teemoons("x", NearFailure.Sentence.UNFINISHED)
        fun gpu(p: String) = NearFailureLog.Subject.Gpu(p)
        log.note(gpu("a"), listOf(failure)); assertEquals(listOf(failure), log.failures(gpu("a")))
        log.note(gpu("a"), emptyList()); assertTrue(log.failures(gpu("a")).isEmpty())
        for (n in 0..NearFailureLog.LIMIT) log.note(gpu("$n"), listOf(failure))
        assertTrue(log.failures(gpu("0")).isEmpty() && log.failures(gpu("1")).isNotEmpty())
    }

    /** The everyday sentence is refined only where the error is what the gate's own line stands on, and where every such error agrees. */
    @Test fun theSentenceIsRefinedOnlyByTheErrorBehindIt() {
        fun entry(reason: String, status: Int?) = NearFailureEntry(NearFailure.of(NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE,
            mapOf("service" to "intel_pcs", "reason" to reason) + (status?.let { mapOf("status" to it) } ?: emptyMap())), NearSdk.Leg.LISTED), "")
        val held = CheckFailure(FailedCheck.CHECK_UNFINISHED, ConfidentialSession.INTEL_UNREACHABLE)
        assertEquals(NearFailureCopy.INTEL_BUSY, TrustPageErrors(intel = listOf(entry("busy", 429))).said(held))
        assertEquals(null, TrustPageErrors(intel = listOf(entry("busy", 429), entry("timeout", null))).said(held))
        assertEquals("another check's failure keeps its words", null, TrustPageErrors(intel = listOf(entry("busy", 429))).said(CheckFailure(FailedCheck.NOT_LISTED, ReadEnclaveReason.NOT_LISTED)))
        val gateway = NearFailureEntry(NearFailure.of(NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED), NearSdk.Leg.GATEWAY), "near.ai's gateway")
        assertEquals(NearFailureCopy.GATEWAY_QUOTE, TrustPageErrors(intel = listOf(gateway)).said(CheckFailure(FailedCheck.READ_QUOTE, ReadEnclaveReason.DCAP)))
        val refused = NearFailureEntry(NearFailure.of(NearAIException(ErrorCode.GPU_ATTESTATION_REJECTED), NearSdk.Leg.NVIDIA), "")
        val listed = CheckFailure(FailedCheck.LISTED_ENCLAVE, ListedEnclaveReason.ENCLAVE_FAILED)
        assertEquals(FailedCheck.GPU_EVIDENCE.sentence, TrustPageErrors(gpu = listOf(refused)).said(listed))
        assertEquals("another check refused a machine too", null, TrustPageErrors(intel = listOf(gateway), gpu = listOf(refused)).said(listed))
        val own = TrustPageErrors().sections(null, CheckFailure(FailedCheck.NO_HOST, "x"), evidence = false, quiet = emptySet(), scopeSays = false)
        assertEquals("teemoon's own rule is marked, in its section", mapOf(NearHome.TARGET to listOf("teemoon's own check")), own.mapValues { (_, e) -> e.entries.map { it.pill } })
    }
}
