// Kit sendgate 0.9.13 `snp` (iOS's cut for 1.2.2; iOS port pending (1.2.2)): the SEV-SNP rows, first proposed as 0.9.8 in their own file and
// moved under one key of sendgate.json. Android's rules were written before the rows existed (docs/SNP_RULES.md); this holds them to the
// rows a pure rule can be held to, and says which rows are not driven from the kit.
//
// protects: one SEV-SNP rule on both platforms (1.2.2)
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SnpKitTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject
    private val snp = kit.getValue("snp").jsonObject
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private val reasons = snp.getValue("reasons").jsonObject
    private val clean = ModelCandidates.Result.Clean

    /** The rows live under `snp` with `snpRule` beside them, and nowhere else in the file. */
    @Test fun theRowsAreUnderSnp() {
        assertTrue(kit.getValue("snpRule").jsonPrimitive.content.startsWith("0.9.13"))
        assertEquals(setOf("hardwareRootRule", "outcomes", "limits", "judged", "keyServiceRule", "keyService", "legsRule", "legs", "legAmongListed",
            "collateralRule", "collateral", "reasons", "privacy"), snp.keys)
        for (k in listOf("judged", "keyService", "legs", "legAmongListed", "collateral", "hardwareRootRule")) assertTrue("$k is not a top-level key", k !in kit)
    }

    /** Every approved line is the one Android shows, byte for byte. */
    @Test fun everyReasonLineIsAndroids() {
        assertEquals(ListedEnclaveReason.AMD_UNREACHABLE, reasons.s("amdUnreachable"))
        assertEquals(ListedEnclaveReason.AMD_REPORT_FAILED, reasons.s("amdFailed"))
        assertEquals(ListedEnclaveReason.AMD_UNKNOWN_CPU, reasons.s("tcbNotJudged"))
        assertEquals(ListedEnclaveReason.OTHER_KEY_SERVICE, reasons.s("otherKeyService"))
        assertEquals(ListedEnclaveReason.KEY_SERVICE_REPORTS_DISAGREE, reasons.s("keyServicesDisagree"))
        assertEquals("a line Android has no constant for", setOf("note", "amdUnreachable", "amdFailed", "tcbNotJudged", "otherKeyService", "keyServicesDisagree"), reasons.keys)
        assertEquals(KeyCustodyCopy.keyServiceLimit, snp.getValue("limits").jsonObject.getValue("keyServiceUnnamed").jsonObject.s("line"))
        assertEquals("the one host AMD's check asks", "https://" + snp.getValue("privacy").jsonObject.s("host"), ai.teemoon.nearai.NearAIHosts.AMD_KDS)
    }

    /** Each outcome's policy: only verified allows; an outage blocks with retry or don't send, never send anyway. */
    @Test fun onlyVerifiedAllows() {
        val outcomes = snp.getValue("outcomes").jsonObject.mapValues { it.value.jsonObject }
        assertEquals(setOf("verified", "evidence", "unjudged", "unchecked"), outcomes.keys)
        assertEquals(listOf("verified"), outcomes.filterValues { it.s("policy") == "allow" }.keys.toList())
        assertEquals(listOf("retryVerification", "dontSend"), outcomes.getValue("unchecked").getValue("choices").jsonArray.map { it.jsonPrimitive.content })
    }

    /**
     * `keyService`: rule A over one list, through ModelCandidates.sameKeyService and the record's line. A, B: two names; null: none.
     *
     * KNOWN DIFFERENCE, pinned here so it is seen: where a row's outcomes are all `evidence` ("leaves NO entry verified"), Android marks
     * the entries unlike the first and the first keeps its own result. The list is broken and nothing is sent either way; what differs is
     * the per-entry result the expert view shows for the first entry. Reported to review for the maintainer and iOS to settle
     * (ModelCandidates.sameKeyService says why it was not changed with the kit).
     */
    @Test fun everyKeyServiceRowGivesItsOutcomesPolicyAndLine() {
        val rows = snp.getValue("keyService").jsonArray.map { it.jsonObject }
        assertEquals(10, rows.size)
        val wrong = mutableListOf<String>()
        for (row in rows) {
            val name = row.s("name")
            val ids = row.getValue("listed").jsonArray.map { if (it is JsonNull) null else it.jsonPrimitive.content }
            var entries = ids.mapIndexed { i, id -> ModelCandidates.Enclave("s$i", "c", "a", id, null, clean, snp = SnpProofStandIn.VERIFIED) }
            // Intel entries on the same list: TDX entries that name no key service of their own
            if (row.s("besideIntelEntries") == "true") entries = entries + ModelCandidates.Enclave("t", "c", "a", null, null, clean, quoteHex = "04")
            val judged = ModelCandidates.sameKeyService(entries)
            val record = AttestationRecord.preview.copy(modelCandidates = ModelCandidates.Listed(judged))
            val outcomes = judged.take(ids.size).map { if (it.result == clean) "verified" else "evidence" }
            val want = row.getValue("outcomes").jsonArray.map { it.jsonPrimitive.content }
            if (want.all { it == "verified" }) { if (outcomes != want) wrong += "$name: outcomes $outcomes, kit $want" }
            else {
                // the list as a whole: broken, so no entry counts as checked. Per entry Android differs from the kit (above).
                if (!record.candidatesBroken) wrong += "$name: the list stands, kit $want"
                if (outcomes == want) wrong += "$name: every entry is marked now — the known difference is gone, drop this branch and compare outcomes as the first does"
                // (beside Intel entries the entry marked is the Intel one, after the AMD entries the row lists)
                if (judged.first().result != clean || judged.none { it.result != clean }) wrong += "$name: results ${judged.map { it.result }}, expected the first clean and those unlike it marked"
            }
            val policy = if (record.candidatesBroken) "block" else "allow"
            if (policy != row.s("policy")) wrong += "$name: policy $policy, kit ${row.s("policy")}"
            val line = row["reason"]?.jsonPrimitive?.content?.let { reasons.s(it) }
            if (record.candidatesReason != line) wrong += "$name: line ${record.candidatesReason}, kit ${row["reason"]}: $line"
            val limit = if (record.keyServiceUnnamed) "keyServiceUnnamed" else null
            if (limit != row["limit"]?.jsonPrimitive?.content) wrong += "$name: limit $limit, kit ${row["limit"]}"
        }
        assertTrue("${wrong.size} red:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** `legs`: what each read leg binds in REPORT_DATA's first 32 bytes, from the kit's own key, address and fingerprint. */
    @Test fun everyLegBindsItsPrefix() {
        val legs = snp.getValue("legs").jsonArray.map { it.jsonObject }
        assertEquals(listOf("model", "node", "tlsProbe"), legs.map { it.s("leg") })
        fun hex(b: ByteArray?) = b?.joinToString("") { "%02x".format(it) }
        for (leg in legs) {
            val got = when (leg.s("leg")) {
                "model" -> leg.s("key")   // the 32-byte Ed25519 key itself (ModelCandidates.checkSnp compares report_data[0..32] to it)
                "node" -> hex(AttestationService.nodeBinding(leg.s("address")))
                else -> hex(AttestationService.tlsBinding(leg.s("address"), leg.s("certKeyFingerprint")))
            }
            assertEquals(leg.s("leg"), leg.s("prefix"), got)
        }
    }

    /**
     * NOT driven from the kit here: `judged` (14 rows), `legAmongListed` (9) and `collateral` (7) need a report, certificates and a
     * revocation list built per row. Android's own tests hold the same cells on captured and synthesized fleets (SnpVerifierTest,
     * SnpListedEnclaveTest, SnpReadLegTest), not row by row. The counts are pinned so a new row is seen.
     */
    @Test fun theRowsNotDrivenFromTheKitAreCounted() {
        assertEquals(14, snp.getValue("judged").jsonArray.size)
        assertEquals(9, snp.getValue("legAmongListed").jsonArray.size)
        assertEquals(7, snp.getValue("collateral").jsonArray.size)
    }
}
