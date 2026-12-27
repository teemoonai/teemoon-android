// protects: an AMD SEV-SNP enclave near.ai lists for a model counts as checked only under AMD's signature, bound to the
// sealed key, this list's nonce, the compose it serves and the launch it names; without AMD's answer it blocks (the
// maintainer's report 2026-12-17: DeepSeek-V4.1-Flash-1214 is served from SEV-SNP guests).
// Fixtures: QuotelessEnclaveTest's captures and SnpVerifierTest's AMD collateral. iOS port pending (1.2.2).
package ai.teemoon.confidential

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnpListedEnclaveTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val c = LiveDsv41.snpAbliterated
    private val clean = ModelCandidates.Result.Clean
    private fun bad(w: ModelCandidates.Why) = ModelCandidates.Result.Mismatch(w)

    private suspend fun listed(capture: LiveDsv41.Capture = c, body: ByteArray = capture.body, kds: CollateralHttpClient = KdsFixtures()) =
        ModelCandidates.enclaves(body, capture.nonce, capture.key, AttestationService.snpAnswers(body, TestSdk(kds, AmdFixtures.CAPTURED_AT).amd, AmdFixtures.CAPTURED_AT))!!
    private fun body(entries: List<JsonObject>) = JsonObject(mapOf("model_attestations" to JsonArray(entries))).toString().toByteArray()
    private fun edit(entry: JsonObject, field: String, value: String) = JsonObject(entry + (field to JsonPrimitive(value)))
    private fun editInfo(entry: JsonObject, field: String, value: String) = JsonObject(entry + ("info" to JsonObject(entry.getValue("info").jsonObject + (field to JsonPrimitive(value)))))

    /**
     * Both 1214 models as near.ai serves them today, as the fetch runs them with AMD's check wired (rule A, the maintainer's decision
     * 2026-12-17: match near.ai's inference SDK). Every report is genuine and every binding holds (SnpVerifierTest runs each step); the
     * signed launch says `key_provider: "kms"` and names no `key_provider_id`. That passes, with a stated limit: nothing signed says
     * which key service gave the guest its key.
     */
    @Test fun todaysCaptured1214FleetVerifiesWithNoKeyServiceNamed() = runTest {
        for (capture in listOf(LiveDsv41.snpAbliterated, LiveDsv41.snpBase)) {
            val sdk = TestSdk(KdsFixtures(), AmdFixtures.CAPTURED_AT)
            val l = ModelCandidates.enclaves(capture.body, capture.nonce, capture.key, AttestationService.snpAnswers(capture.body, sdk.amd, AmdFixtures.CAPTURED_AT))!!
            assertEquals(capture.model, List(4) { clean }, l.enclaves.map { it.result })
            assertTrue(l.enclaves.all { it.snp is SnpAuth.Verified && it.quoteHex.isNullOrEmpty() && it.keyProviderID == null })
            assertEquals(capture.list.map { it.getValue("info").jsonObject.getValue("instance_id").jsonPrimitive.content }, l.enclaves.map { it.instanceID })
            assertEquals("one instance is counted once: four stay four", 4, ModelCandidates.instances(l.enclaves).size)
            assertTrue(l.enclaves.all { it.osImageHash == "c85866a6d545383b7dfd3d8b87196b441a6db420074e7d63ba67bf1b8025785b" })
            // AMD was asked for the CRL and the chain once, and for each chip's key once
            assertEquals(6, sdk.answers.asked.size)
            assertEquals(4, sdk.answers.count("SPL="))
            val record = AttestationRecord.preview.copy(modelCandidates = l, gpuNodeReport = SendGateRuleTest().dstackReport(l.enclaves[0].instanceID))
            assertFalse(record.candidatesBroken)
            assertEquals(null, record.candidatesReason)
        }
    }

    /** The gate reads an SNP enclave's hardware slot as it reads a TDX one's; a boot record matches only for an entry that is clean. */
    @Test fun anSnpEnclavesDcapSlotAndScopeRepeatTheFetchsVerdict() = runTest {
        val l = listed()
        val record = AttestationRecord.preview.copy(modelCandidates = l)
        val dcap = DcapService(intelDown()).check(record)
        assertTrue("${dcap.listed}", dcap.listed.all { it is DcapOutcome.SnpVerified })
        assertEquals(c.key.toHex() + c.nonce, (dcap.listed[0] as DcapOutcome.SnpVerified).reportDataHex)
        // clean under AMD's signature: a boot record that matches, and no compose manager is soft, as on TDX
        val scopes = ModelCandidates.trustScopes(l, dcap.verification)
        assertTrue(scopes.all { it.bootLogReplay == BootLogReplay.Matches && it.severity != NearTrustScope.Severity.HARD })
        // the same entries, were one check to fail: no boot record is read as matching, a hard break in the scope too
        val asFailed = ModelCandidates.trustScopes(ModelCandidates.Listed(l.enclaves.map { it.copy(result = bad(ModelCandidates.Why.NONCE)) }, l.nonce), dcap.verification)
        assertTrue(asFailed.all { it.bootLogReplay == BootLogReplay.Absent && it.deployLogBinding == DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG) })
    }

    /**
     * Rule A's consistency half, on the list (the maintainer's decision 2026-12-17): if any entry for the key names a key service, every
     * entry must name the same one. Partial presence and differing ids block, as on TDX; a list mixing TDX and SNP entries fails closed.
     */
    @Test fun aKeyServiceNamedOnSomeEntriesOrDifferingOrAMixedListBlocks() {
        val differs = bad(ModelCandidates.Why.KEY_PROVIDER_DIFFERS)
        fun snp(id: String?) = ModelCandidates.Enclave("i$id", "c", "a", id, null, clean, snp = SnpProofStandIn.VERIFIED)
        fun results(vararg e: ModelCandidates.Enclave) = ModelCandidates.sameKeyService(e.toList()).map { it.result }
        // none names one (today), or all name the same one: nothing to hold against any entry
        assertEquals(List(3) { clean }, results(snp(null), snp(null), snp(null)))
        assertEquals(List(3) { clean }, results(snp("aa"), snp("aa"), snp("aa")))
        // partial presence, either way round
        assertEquals(listOf(clean, clean, differs), results(snp("aa"), snp("aa"), snp(null)))
        assertEquals(listOf(clean, differs, differs), results(snp(null), snp("aa"), snp("aa")))
        // two ids
        assertEquals(listOf(clean, differs, clean), results(snp("aa"), snp("bb"), snp("aa")))
        // a TDX entry beside SNP entries: nothing shows their key services compare, so it never passes, even with no id on either
        val tdx = ModelCandidates.Enclave("t", "c", "a", null, null, clean, quoteHex = "04")
        assertEquals(listOf(clean, differs), results(snp(null), tdx))
        assertEquals(listOf(clean, differs, differs), results(tdx, snp(null), snp("aa")))
        assertEquals(listOf(clean, differs), results(tdx.copy(keyProviderID = "aa"), snp("aa")))
        // a TDX list is compared as it always was
        assertEquals(listOf(clean, clean), results(tdx, tdx.copy(instanceID = "u")))
        assertEquals(listOf(clean, differs), results(tdx.copy(keyProviderID = "aa", mrKMS = "01"), tdx.copy(keyProviderID = "aa", mrKMS = "02")))
    }

    /**
     * Which line each list case reads (iOS's mapping, the reference; the maintainer's wording 2026-12-17). Display only: every case blocks.
     * Every entry naming a key service with the ids differing, and a TDX list, read "different key services"; a key service named on only
     * some entries, and a list mixing Intel TDX and AMD entries, read "don't agree".
     */
    @Test fun eachKeyServiceListCaseReadsItsLine() {
        val some = "near.ai's hardware reports don't agree on which key service gave this enclave its key."
        val plain = "near.ai's enclaves for this model name different key services for the same key."
        var n = 0
        fun snp(id: String?) = ModelCandidates.Enclave("s${n++}", "c", "a", id, null, clean, snp = SnpProofStandIn.VERIFIED)
        fun tdx(id: String? = null, kms: String? = null) = ModelCandidates.Enclave("t${n++}", "c", "a", id, kms, clean, quoteHex = "04")
        fun line(vararg e: ModelCandidates.Enclave) =
            AttestationRecord.preview.copy(modelCandidates = ModelCandidates.Listed(ModelCandidates.sameKeyService(e.toList()))).also { assertTrue(it.candidatesBroken) }.candidatesReason
        assertEquals(plain, line(snp("aa"), snp("bb"), snp("aa")))
        assertEquals(plain, line(snp("bb"), snp("aa"), snp("aa")))
        assertEquals(some, line(snp("aa"), snp("aa"), snp(null)))
        assertEquals(some, line(snp(null), snp("aa"), snp("aa")))
        // two names beside one naming none: "different key services" (kit sendgate 0.9.13 snp.keyService two-names-and-one-unnamed; it read "don't agree" here before)
        assertEquals(plain, line(snp("aa"), snp("bb"), snp(null)))
        // mixed lists, whatever each names
        assertEquals(some, line(snp(null), tdx()))
        assertEquals(some, line(tdx(), snp(null), snp("aa")))
        assertEquals(some, line(tdx("aa"), snp("aa")))
        // a TDX list reads as it always has
        assertEquals(plain, line(tdx("aa", "01"), tdx("aa", "02")))
        assertEquals(plain, line(tdx("aa", "01"), tdx(null, null)))
    }

    /** No answer from AMD is not a pass and not "send anyway": nothing in an SNP report is authenticated without it. */
    @Test fun withoutAmdsAnswerEveryEntryBlocks() = runTest {
        for (status in listOf(-1, 503)) {
            val l = listed(kds = { url -> throw CollateralHttpException(status, "kdsintf.amd.com", url) })
            assertEquals(List(4) { bad(ModelCandidates.Why.HARDWARE_UNREACHABLE) }, l.enclaves.map { it.result })
            assertTrue(l.enclaves.all { it.snp is SnpAuth.Unreachable })
            val record = AttestationRecord.preview.copy(modelCandidates = l)
            assertEquals("teemoon couldn't reach AMD to check the hardware.", record.candidatesReason)
            val s = SendGateRuleTest().also { it.offline() }.baselineSession(record)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
            assertTrue(s.degradeIsHardFailure)
        }
        // an entry the fetch has no answer for gets the same
        assertEquals(List(4) { bad(ModelCandidates.Why.HARDWARE_UNREACHABLE) }, ModelCandidates.enclaves(c.body, c.nonce, c.key, emptyMap())!!.enclaves.map { it.result })
        // an SNP entry whose boot record isn't established reads as none: a hard break in its scope too
        val unverified = ModelCandidates.enclaves(c.body, c.nonce, c.key, emptyMap())!!
        assertTrue(ModelCandidates.trustScopes(unverified, RecordDcapVerification()).all { it.bootLogReplay == BootLogReplay.Absent && it.severity == NearTrustScope.Severity.HARD })
    }

    /**
     * With no AMD check wired (the app wires one: SnpSwitchedOnTest), an SNP report is not read. The 1214 captures as served block as
     * entries with no TDX quote, under that line, and the fetch asks nobody.
     */
    @Test fun withNoCheckWiredAnSnpEnclaveIsNotReadAndStaysBlocked() = runTest {
        assertEquals(null, AttestationService.snpAnswers(c.body, null, 0))
        for (l in listOf(ModelCandidates.enclaves(c.body, c.nonce, c.key)!!, AttestationService.adoptCandidates(c.body, c.nonce, c.key)!!)) {
            assertEquals(List(4) { bad(ModelCandidates.Why.NO_QUOTE) }, l.enclaves.map { it.result })
            assertTrue(l.enclaves.all { it.snp == null && it.instanceID.isEmpty() })
            val record = AttestationRecord.preview.copy(modelCandidates = l)
            assertEquals("an enclave near.ai lists for this model gave no Intel TDX quote, so teemoon can't verify it.", record.candidatesReason)
            val s = SendGateRuleTest().also { it.offline() }.baselineSession(record)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        }
    }

    @Test fun eachBindingIsItsOwnMismatch() = runTest {
        val e = c.list
        suspend fun first(entry: JsonObject, nonce: String = c.nonce, key: ByteArray = c.key): ModelCandidates.Result {
            val b = body(listOf(entry))
            return ModelCandidates.enclaves(b, nonce, key, AttestationService.snpAnswers(b, TestSdk(KdsFixtures(), AmdFixtures.CAPTURED_AT).amd, AmdFixtures.CAPTURED_AT))!!.enclaves[0].result
        }
        assertEquals("every binding holds", clean, first(e[0]))
        // a replayed list: genuine reports, another session's nonce
        assertEquals(bad(ModelCandidates.Why.NONCE), first(e[0], nonce = LiveDsv41.snpBase.nonce))
        // the report binds another key than the one the entry names and the send seals to
        val other = LiveDsv41.snpBase.key
        assertEquals(bad(ModelCandidates.Why.KEY_NOT_IN_QUOTE), first(edit(e[0], "signing_public_key", other.toHex()), key = other))
        assertEquals(bad(ModelCandidates.Why.KEY_DIFFERS), first(e[0], key = other))
        // another compose than the one HOST_DATA commits to
        val info = e[0].getValue("info").jsonObject; val tcb = info.getValue("tcb_info").jsonObject
        val otherCompose = JsonObject(e[0] + ("info" to JsonObject(info + ("tcb_info" to JsonObject(tcb + ("app_compose" to JsonPrimitive(tcb.getValue("app_compose").jsonPrimitive.content + " ")))))))
        assertEquals(bad(ModelCandidates.Why.MR_CONFIG), first(otherCompose))
        // unsigned fields naming an instance, an OS image or an app the hardware didn't sign
        assertEquals(bad(ModelCandidates.Why.BOOT_LOG), first(editInfo(e[0], "instance_id", "ee046ebdc9b812a579bc214f5639efcc66781f09")))
        assertEquals(bad(ModelCandidates.Why.BOOT_LOG), first(editInfo(e[0], "os_image_hash", "3bb7d262416f47db06855d7b7cf7d380538747206014b3c0adcddfef9b7c4ef2")))
        assertEquals(bad(ModelCandidates.Why.BOOT_LOG), first(editInfo(e[0], "app_id", "2c0a0c96cb6dbd659bf1446e2f3fce58172ff91b")))
        // an advertised report_data that isn't the report's
        assertEquals(bad(ModelCandidates.Why.QUOTE_POLICY), first(edit(e[0], "report_data", "00".repeat(64))))
        // a report AMD didn't sign: one changed byte of the measurement
        val hex = e[0].getValue("dstack_attestation").jsonPrimitive.content
        val at = (4 + 0x90) * 2
        val forged = hex.substring(0, at) + (if (hex[at] == '0') '1' else '0') + hex.substring(at + 1)
        assertEquals(bad(ModelCandidates.Why.QUOTE_INVALID), first(edit(e[0], "dstack_attestation", forged)))
        assertEquals(bad(ModelCandidates.Why.QUOTE_INVALID), first(edit(e[0], "dstack_attestation", "zz")))
        // a TDX quote beside the SNP report is read as the TDX quote it claims to be, never skipped for the report
        assertEquals(bad(ModelCandidates.Why.QUOTE_INVALID), first(edit(e[0], "intel_quote", "00")))
    }
}
