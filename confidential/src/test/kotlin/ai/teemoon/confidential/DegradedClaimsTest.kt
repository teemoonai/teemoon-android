package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.lang.reflect.Modifier
import java.time.Instant

/**
 * Trust copy is data (the project rule): every claim must trace to a code path that establishes it. While the session is
 * DEGRADED, or any leg is unchecked/inconclusive, NO string reachable from [AttestationSummary] may claim verification.
 *
 * Found in the 1.2.0 audit of the Intel PCS outage path: headerTitle / headerSubtitle said "verified hardware" and
 * "tamper-proof hardware verified, but E2EE is unavailable." with Intel's collateral unreachable
 * (DcapVerification.Unchecked from CollateralHttpException(-1)). No screen rendered them, but they were false-claim
 * text waiting to be wired up or quoted on an audit page. review (1.2.0): delete them, with dcapEvidence (also unrendered,
 * "verified · TCB up to date" over an unchecked model quote). The same sweep found timestampText and shareText's first
 * line claiming in every degraded state; reworded in 1.2.0 as hardening (see [FUNCTIONS]).
 *
 * EVERY STATE IS ONE THE APP PRODUCES (audit correction, 2026-12-02): each is the send-gate kit's baseline session
 * with one failure injected where the session takes it ([SendGateRuleTest.sessionWith]: the Intel outage through the real
 * DCAP verifier and CollateralHttpException(-1), NVIDIA and TLS verdicts, provenance), summarised by
 * [AttestationSummary.of], which is what the trust screen builds. A hand-set summary once paired DEGRADED with an unpaused
 * hero, which the session never does while hardware is unchecked (requiresE2EEConfirmation holds, so the hero's meta
 * line reads "could not verify"); [theOutagePausesTheSend] holds that.
 *
 * The members are found by REFLECTION, so a String property added later is covered without anyone remembering this
 * test. Two kinds:
 *  - a leg's own row ([LEG_MEMBERS]) reports that one check, and may say "verified" for a leg that passed; it must not
 *    claim while ITS leg is unchecked, inconclusive or failed;
 *  - every other String member speaks for the whole connection, and must not claim in any of [degradedStates].
 */
class DegradedClaimsTest {

    /** The claim vocabulary: GlossaryPrimerTest's verdict words, plus the phrases the deleted headers used. */
    private val claim = Regex("""\b(verified|confirmed|tamper-proof|genuine|authentic|guaranteed|attested and)\b""", RegexOption.IGNORE_CASE)
    /** "couldn't be verified", "not individually verified", "NOT FULLY VERIFIED", "unverified" are not claims. */
    private val negated = Regex("""\b(not|never|n['’]t)\s+(be\s+)?(\w+\s+)?(verified|confirmed)\b""", RegexOption.IGNORE_CASE)

    /** "Confirming this is genuine Intel TDX hardware…" says a check is running, not that it passed. */
    private val inProgress = Regex("""\b(confirming|checking|tracing)\b[^.…]*""", RegexOption.IGNORE_CASE)

    private fun claims(text: String?): String? {
        if (text == null) return null
        return claim.find(inProgress.replace(negated.replace(text, ""), ""))?.value
    }

    /** The kit's gate, offline, with the model's near.ai tier known (own fleet): an unknown tier holds every session at VERIFYING. */
    private val gate = SendGateRuleTest().also { it.offline(); AttestationFixtures.knownTier() }

    @org.junit.After fun forgetTier() = ai.teemoon.providers.NearAIModelCatalog.resetTierCache()

    private fun session(vararg change: Pair<String, String>, then: (ConfidentialSession) -> Unit = {}) =
        gate.sessionWith(mapOf(*change)).also(then)

    private fun summaryOf(s: ConfidentialSession): AttestationSummary {
        val record = s.attestation ?: AttestationRecord.preview
        return AttestationSummary.of(s, Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model))
    }

    /** The real sessions, by what failed. Each is DEGRADED or has a leg that isn't done (asserted). */
    private val sessions: Map<String, ConfidentialSession> by lazy { linkedMapOf(
        // Intel answers nothing (status -1) on one collateral request, through the real verifier: the outage
        "Intel PCS outage (TCB info)" to session("pcs" to "tcb:-1"),
        "Intel PCS outage (QE identity)" to session("pcs" to "qeIdentity:-1"),
        // the audit's LOW pairing: Intel unreachable while GitHub didn't answer either
        "Intel outage + provenance unchecked" to session("pcs" to "tcb:-1", "image" to "inconclusive"),
        "NVIDIA unreachable" to session("nras" to "inconclusive"),
        "TLS check unreachable" to session("tls" to "inconclusive"),
        "unpublished image" to session("image" to "unpublished"),
        "GitHub didn't answer" to session("image" to "inconclusive"),
        "refresh failed, record stale" to session("refetch" to "failedStale"),
        "hard break (DCAP failed)" to session("dcap" to "failed"),
        // the report never arrived: the session's own fetch-failed state. No record, so no verdict on one either (the kit's
        // baseline verdicts are cleared: a session that never had a record never ran DCAP, NVIDIA, TLS or provenance on it)
        "attestation never arrived" to session { it.attestation = null; it.attestationFetchFailed = true; it.dcapVerification = null
            it.gpuAttestation = null; it.tlsAttestation = null; it.imageProvenance = null },
    ) }

    private val degradedStates: Map<String, AttestationSummary> by lazy { sessions.mapValues { summaryOf(it.value) } }

    private fun legOpen(s: AttestationSummary) = s.state == AttestationState.DEGRADED ||
        listOf(s.dcapState, s.nrasState, s.provenanceState).any { it != null && it != StepState.DONE } ||
        s.tlsAttestation?.isUnverified == true || s.provenanceUnchecked

    @Test fun everyStateIsDegradedOrHasAnOpenLeg() {
        for ((label, s) in degradedStates) assertTrue("$label: precondition, degraded or a leg open", legOpen(s))
        val outage = degradedStates.getValue("Intel PCS outage (TCB info)")
        assertEquals("the outage is Intel's couldn't-check", StepState.UNCHECKED, outage.dcapState)
        assertTrue(outage.dcapVerification!!.uncheckedReason!!.contains("no response from"))
    }

    /** The audit correction: while Intel can't be asked the send asks first, so the hero's stamp is "could not verify". */
    @Test fun theOutagePausesTheSend() {
        val s = sessions.getValue("Intel PCS outage (TCB info)")
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertTrue("requiresE2EEConfirmation holds in the outage", s.requiresE2EEConfirmation)
    }

    /** A leg's own rows, and when that leg has NOT been established. */
    private val LEG_MEMBERS: Map<String, (AttestationSummary) -> Boolean> = mapOf(
        "getDcapDetail" to { s -> s.dcapState != StepState.DONE },
        "getNrasDetail" to { s -> s.nrasState != StepState.DONE },
        "getNrasEvidence" to { s -> s.nrasState != StepState.DONE },
        "getGpuRowDetail" to { s -> s.nrasState != StepState.DONE },
        "getProvenanceDetail" to { s -> s.provenanceState != StepState.DONE },
        "getProvenanceEvidence" to { s -> s.provenanceState != StepState.DONE },
        "getCodeIdentityDetail" to { s -> s.codeIdentityValid != true },
        "getNonceDetail" to { s -> s.nonceEchoed != true },
        "getNonceEvidence" to { s -> s.nonceEchoed != true },
        "getResponseSigDetail" to { s -> s.responseSigState != StepState.DONE },
        "getResponseSigEvidence" to { s -> s.responseSigState != StepState.DONE },
        // AMD's row (1.2.2): its passing line says "verified" (the maintainer's wording, 2026-12-17). With no AMD report snpState is
        // null and nothing shows the line: the pillar row, the evidence row and the export line each read snpState first.
        "getSnpDetail" to { s -> s.snpState != null && s.snpState != StepState.DONE },
    )

    /**
     * The String functions that take arguments, each with the call that sweeps it. Two were rendered claims in every
     * degraded state until 1.2.0 (WORDING GO 2026-12-02, the maintainer: the planning notes, "WORDING GO 2026-12-02"):
     *  - timestampText: the trust hero's meta line (TrustChain.metaLine) read "verified just now"; now "checked …".
     *  - shareText's first line: the copied report read "(VERIFIED)" on the gateway quote alone; now only when every check passed.
     * shareText's lines below the first are per-check rows ("Gateway TDX Signature: Valid"), the expert detail of a leg.
     */
    private val FUNCTIONS: Map<String, (AttestationSummary) -> String?> = mapOf(
        "timestampText" to { s -> s.timestampText(Instant.now()) },
        "shareText" to { s -> s.shareText(0, 0, 0).lineSequence().first() },
    )

    private fun stringGetters() = AttestationSummary::class.java.methods.filter {
        it.declaringClass == AttestationSummary::class.java && !Modifier.isStatic(it.modifiers) &&
            it.returnType == String::class.java && it.name != "toString"
    }

    @Test fun noStringClaimsVerificationWhileDegradedOrUnchecked() {
        val getters = stringGetters().filter { it.parameterCount == 0 }
        assertTrue("the sweep found the summary's strings", getters.size >= LEG_MEMBERS.size)
        for (name in LEG_MEMBERS.keys) assertTrue("$name is still a String member — update LEG_MEMBERS", getters.any { it.name == name })

        val violations = ArrayList<String>()
        for ((label, s) in degradedStates) {
            for (m in getters) {
                val legNotDone = LEG_MEMBERS[m.name]
                if (legNotDone != null && !legNotDone(s)) continue   // a passed leg may say it passed
                val text = m.invoke(s) as String?
                claims(text)?.let { violations += "$label: ${m.name.removePrefix("get").replaceFirstChar(Char::lowercase)} claims '$it' — \"$text\"" }
            }
            for ((name, call) in FUNCTIONS) {
                val text = call(s)
                claims(text)?.let { violations += "$label: $name claims '$it' — \"$text\"" }
            }
            // a pillar speaks for its own checks: never a claim while one of them isn't done
            for (p in s.pillars) {
                if (p.checks.all { it.state == StepState.DONE }) continue
                for (text in listOf(p.summaryLine, p.chipLabel)) claims(text)?.let { violations += "$label: pillar ${p.id} claims '$it' — \"$text\"" }
            }
        }
        if (violations.isNotEmpty()) fail("a degraded/unchecked state claims verification:\n" + violations.joinToString("\n"))
    }

    @Test fun everyStringFunctionIsClassified() {
        val withArgs = stringGetters().filter { it.parameterCount > 0 }.map { it.name }.toSet()
        assertEquals("a new String function on AttestationSummary must be swept here", FUNCTIONS.keys, withArgs)
    }
}
