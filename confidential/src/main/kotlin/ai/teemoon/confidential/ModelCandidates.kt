// android leads (1.2.2, s): an entry with no TDX quote and an AMD SEV-SNP report is checked through checkSnp
//        (SnpEvidence, SnpLaunch; the signature check is near.ai's verifier, NearSdkVerifiers, since) with AttestationService.snpHardware, which is switched ON; with none wired, and for an
//        entry with neither, Why.NO_QUOTE. Why.HARDWARE_UNREACHABLE names one AMD gave no certificates for. The read enclave's own legs
//        go through the same check (snpLeg, SnpLeg). The TDX path is byte for byte what it was. docs/SNP_RULES.md states the rules.
//        Key service (rule A, match near.ai's inference SDK): a signed launch with key provider
//        `kms` and no `key_provider_id` passes, with a stated limit (KeyCustodyCopy.keyServiceLimit); an id named on some of a key's entries or legs
//        and not others, or two ids, blocks (sameKeyService, AttestationRecord.snpLegKeyServiceDiffers).
//        iOS port pending (1.2.2).
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; 1.1.2 final wording: ReadEnclaveReason.notListed; ListedEnclaveReason.enclaveFailed reads "an enclave")
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; 1.1.2: enclaves() names each entry by its replayed boot-log id)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; 1.1.2: ReadEnclaveReason)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; 1.1.2: Absent blocks through the enclave's trust scope, severity)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; 1.1.2: instances() counts one instance once, its worst copy; the list request's x-no-aliasing is AttestationService.kt)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; ListedEnclaveReason, the card's five lines verbatim)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; Enclave.osImageHash, trustScopes' host); (iOS v1.3.2; sameKeyService, Why.KEY_PROVIDER_DIFFERS); (iOS v1.3.2; Enclave.report, trustScopes); (iOS v1.3.2; Enclave.nvidiaPayload, Listed.nonce); before that (each Enclave carries its own quote and advertised report_data
//        for DcapService); before that (SDK track C3a: list, check, enclaves; the AttestationRecord
//        extension's candidatesBroken / candidatesReason are AttestationRecord.kt)
//
// SDK track C3 (docs/NEARAI_SDK_C.md §C3): every enclave near.ai lists for a model (gateway `?model=` →
// `model_attestations[]`) holds the key a sealed request goes to, so each passes the checks the read one passes.
//
// Residual, never to be called closed: the key is derived from app_id, so enclaves near.ai's key service admits but
// doesn't list hold it too. teemoon checks every enclave near.ai LISTED; no comment, doc or screen may say this closes
// the gap (audit, 2026-11-19).
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * One read leg answered from an AMD SEV-SNP guest, as the fetch checked it (1.2.2, android leads; iOS port pending (1.2.2)).
 * [why] null is the only pass: AMD's root vouches for the report, it binds what this leg must bind and this leg's nonce, HOST_DATA
 * commits the compose the leg serves under key provider `kms`, and the launch digest recomputes. Which key service the launch names
 * ([keyProviderId], often none) is held against the list's by the record ([AttestationRecord.snpLegKeyServiceDiffers]).
 */
class SnpLeg(val auth: SnpAuth, val why: ModelCandidates.Why?, val reportData: ByteArray?, private val launch: SnpLaunch?) {
    val clean: Boolean get() = why == null && auth is SnpAuth.Verified
    /** The guest HOST_DATA names, only under AMD's signature and a launch that checks out: an unverified report names no one. */
    val instanceId: String? get() = launch?.instanceId?.takeIf { auth is SnpAuth.Verified }
    val osImageHash: String? get() = launch?.osImageHash?.takeIf { auth is SnpAuth.Verified }
    /** The key service the signed launch names, under AMD's signature only; null when it names none (near.ai's fleet today) or nothing is verified. */
    val keyProviderId: String? get() = launch?.keyProviderId?.takeIf { auth is SnpAuth.Verified }

    /**
     * The leg in the shape the TDX gates read, so every gate that reads a quote's verdict, report_data or compose commitment reads this
     * leg's and none has to remember a second type. Verified only when [clean]; the compose commitment is dstack's `01 ‖ compose hash`
     * rebuilt from HOST_DATA's document, and all zero when the launch did not check out.
     */
    val verification: TdxVerificationResult
        get() {
            val mrConfig = ByteArray(48)
            launch?.composeHash?.hexToBytesOrNull()?.takeIf { it.size == 32 }?.let { mrConfig[0] = 1; it.copyInto(mrConfig, 1) }
            return TdxVerificationResult(TdxMeasurements.stub(reportData ?: ByteArray(64), mrConfig), signatureValid = auth is SnpAuth.Verified,
                certChainValid = clean, certChainError = why?.let { "amd sev-snp: ${it.name.lowercase()}" } ?: (auth as? SnpAuth.Failed)?.reason)
        }

    /** The leg's hardware verdict for the DCAP slot the gates read ([DcapService]): the fetch's, repeated. */
    val dcap: DcapOutcome
        get() = when (auth) {
            is SnpAuth.Verified -> reportData?.let { DcapOutcome.SnpVerified(it.toHex()) } ?: DcapOutcome.SnpRefused("unreadable report")
            is SnpAuth.Failed -> DcapOutcome.SnpRefused(auth.reason)
            is SnpAuth.Unreachable -> DcapOutcome.SnpUnreachable(auth.reason)
            is SnpAuth.Busy -> DcapOutcome.SnpBusy(auth.reason)
            is SnpAuth.Fault -> DcapOutcome.SnpLocalFault(auth.reason, auth.engineUnavailable)
            is SnpAuth.RevocationUnchecked -> DcapOutcome.SnpRevocationUnchecked(auth.reason)
            is SnpAuth.CollateralUnusable -> DcapOutcome.SnpCollateralUnusable(auth.reason)
        }
}

class PostQuantumKeys private constructor(val sealedKey: NearSealedKey, private val bound: ByteArray) {
    fun reportData(nonce: ByteArray): ByteArray = sha512(bound, byteArrayOf(0), nonce)

    companion object {
        private const val XWING_KEY_BYTES = 1216
        private const val ML_DSA_65_KEY_BYTES = 1952
        private const val ML_DSA_65_SUITE: Byte = 3

        fun of(entry: JsonObject, model: String): PostQuantumKeys? {
            fun s(k: String) = (entry[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val algorithm = NearEncryption.POST_QUANTUM.signatureName
            if (s("signing_algo") != algorithm || s("key_mode") != "ephemeral" || model.isEmpty() || s("model_name") != model) return null
            val encryption = s("encryption_public_key")?.hexToBytesOrNull()?.takeIf { it.size == XWING_KEY_BYTES } ?: return null
            val signing = s("signing_public_key")?.hexToBytesOrNull()?.takeIf { it.size == ML_DSA_65_KEY_BYTES } ?: return null
            val name = model.toByteArray(Charsets.UTF_8)
            val length = ByteArray(4) { (name.size ushr (8 * (3 - it))).toByte() }
            val bound = "nearai-ephemeral-xwing-$algorithm-model-key-v1".toByteArray(Charsets.US_ASCII) + 0 + encryption + signing + length + name
            val pin = byteArrayOf(ML_DSA_65_SUITE) + sha512("nearai-e2ee-bundle-v1".toByteArray(Charsets.US_ASCII), byteArrayOf(0), bound)
            return PostQuantumKeys(NearSealedKey.named(NearEncryption.POST_QUANTUM, pin.toHex()), bound)
        }

        private fun sha512(vararg parts: ByteArray): ByteArray = java.security.MessageDigest.getInstance("SHA-512").run { parts.forEach(::update); digest() }
    }
}

object ModelCandidates {
    enum class Why { KEY_DIFFERS, QUOTE_INVALID, KEY_NOT_IN_QUOTE, NONCE, QUOTE_POLICY, MR_CONFIG, BOOT_LOG, KEY_PROVIDER_DIFFERS,
        /** The entry gives no Intel TDX quote, and no AMD SEV-SNP report this build reads (1.2.2). As much a mismatch as a quote that fails: nothing binds its key. */
        NO_QUOTE,
        /** An SEV-SNP entry AMD's key server gave no certificates for (1.2.2): nothing in its report is authenticated, so it blocks. */
        HARDWARE_UNREACHABLE,
        /**
         * An SEV-SNP report from a processor teemoon has no minimum firmware level for (1.2.2): anything but Turin. The report says so
         * itself, before any signature is checked; a floor borrowed from another processor would mean nothing, so it blocks.
         */
        UNKNOWN_CPU,
        /**
         * near.ai's verifier could not run on this phone for an SEV-SNP report or its deployment: not loaded, its pin refused,
         * out of time or memory, trapped. Not evidence about the enclave and never clean: it blocks, said as a fault here.
         */
        LOCAL_FAULT,
        /**
         * near.ai's verifier cannot run on this phone at all (design §11): no WebView, no JavaScript sandbox, a WebView too old,
         * or a V8 without WebAssembly. As [LOCAL_FAULT], under the phone's own line ([ListedEnclaveReason.ENGINE_UNAVAILABLE]).
         */
        ENGINE_UNAVAILABLE,
        /**
         * AMD's revocation list for an SEV-SNP report was outside its window even after a fresh fetch: revocation could not be
         * checked (the phone's clock, or AMD serving a stale list). Not evidence, not a verifier fault, never clean: it blocks.
         */
        REVOCATION_UNCHECKED,
        /**
         * AMD's revocation list, or a certificate the phone fetched from AMD, could not be used for an SEV-SNP report: what
         * AMD served, not the enclave. Not evidence, never clean: it blocks.
         */
        COLLATERAL_UNUSABLE,
        /**
         * AMD's key server rate-limited the chip's certificate (HTTP 429 after one quiet retry, or the back-off after it). AMD was
         * reached; nothing in the report was authenticated. Not evidence, never clean: it blocks, under its own line.
         */
        HARDWARE_BUSY }

    sealed interface Result {
        data object Clean : Result
        data class Mismatch(val why: Why) : Result
    }

    /** One listed enclave, as the expert view shows it. [keyProviderID] and [mrKMS] are record-only. */
    data class Enclave(val instanceID: String, val composeHash: String, val appID: String, val keyProviderID: String?, val mrKMS: String?, val result: Result,
        /** The enclave's own quote and the report_data it advertises: DcapService runs them as it runs the model leg's. */
        val quoteHex: String? = null, val advertisedReportData: String? = null,
        /** The enclave's GPU evidence, checked with NRAS against the list's nonce like the model leg's. */
        val nvidiaPayload: String? = null,
        /** The entry as served: the trust scope reads it as it reads the model node's report. */
        val report: JsonObject? = null,
        /** The guest OS its boot measured: the reviewed row looks its page up as it does the read enclave's. */
        val osImageHash: String? = null,
        /** Set when the entry's hardware evidence is an AMD SEV-SNP report: what teemoon established about its signature (1.2.2). */
        val snp: SnpAuth? = null,
        /** What near.ai's SDK said of the whole report ([NearReports]); null only where a test builds an entry by hand. */
        val check: ReportCheck? = null,
        val sealedKey: NearSealedKey? = null)

    /** [nonce] is the one the list was asked with: each enclave's quote and GPU evidence must echo it. */
    data class Listed(val enclaves: List<Enclave>, val nonce: String? = null)

    /** `model_attestations[]` from the gateway's `?model=` answer; empty when there is none. */
    fun list(body: ByteArray): List<JsonObject> =
        runCatching { (Json.parseToJsonElement(String(body, Charsets.UTF_8)).jsonObject["model_attestations"] as? JsonArray)?.map { it.jsonObject } }.getOrNull() ?: emptyList()

    fun sealedKey(list: List<JsonObject>, model: String, encryption: NearEncryption): NearSealedKey? {
        if (list.isEmpty() || list.any { !it.str("model_name").equals(model, ignoreCase = true) }) return null
        return offered(list.first(), encryption, model)
    }

    fun offered(entry: JsonObject, encryption: NearEncryption, model: String): NearSealedKey? = when (encryption) {
        NearEncryption.TODAY -> hex(entry["signing_public_key"])?.takeIf { it.size == 32 }?.let(NearSealedKey::today)
        NearEncryption.POST_QUANTUM -> PostQuantumKeys.of(entry, model)?.sealedKey
    }

    fun reportData(entry: JsonObject, sealedKey: NearSealedKey, model: String, nonceHex: String): ByteArray? {
        val nonce = hexString(nonceHex)?.takeIf { it.size == 32 } ?: return null
        return when (sealedKey.encryption) {
            NearEncryption.TODAY -> sealedKey.id.hexToBytesOrNull()?.takeIf { it.size == 32 }?.plus(nonce)
            NearEncryption.POST_QUANTUM -> PostQuantumKeys.of(entry, model)?.takeIf { it.sealedKey == sealedKey }?.reportData(nonce)
        }
    }

    fun check(c: JsonObject, sealedKey: ByteArray, nonceHex: String, snp: SnpAuth? = null): Result = check(c, NearSealedKey.today(sealedKey), "", nonceHex, snp, null)

    internal fun check(c: JsonObject, listKey: NearSealedKey, model: String, nonceHex: String, snp: SnpAuth?, sdk: ReportCheck?): Result {
        val own = offered(c, listKey.encryption, model) ?: return Result.Mismatch(Why.KEY_DIFFERS)
        if (listKey.encryption == NearEncryption.TODAY && own != listKey) return Result.Mismatch(Why.KEY_DIFFERS)
        if (sdk?.verified != null && sdk.sealedKey != own) return Result.Mismatch(Why.KEY_DIFFERS)
        val bound = reportData(c, own, model, nonceHex)
        val key = own.id.hexToBytesOrNull()?.takeIf { it.size == 32 } ?: ByteArray(0)
        // Chosen by what the entry carries: a TDX quote is read exactly as it always was. With none, near.ai's SEV-SNP guests answer
        // `intel_quote: ""` beside an AMD report in `dstack_attestation` (1214, 2026-12-17). With neither, nothing binds the key.
        val whole = bound.takeIf { own.encryption == NearEncryption.POST_QUANTUM }
        if (own.encryption == NearEncryption.POST_QUANTUM && whole == null) return Result.Mismatch(Why.NONCE)
        val quoteHex = c.str("intel_quote")?.takeIf { it.isNotEmpty() } ?: return checkSnp(c, key, nonceHex, snp, whole).first
        val qv = runCatching { TdxQuoteVerifier.verify(quoteHex) }.getOrNull()?.takeIf { it.isVerified } ?: return Result.Mismatch(Why.QUOTE_INVALID)
        reportDataFault(qv.measurements.reportData, key, nonceHex, whole)?.let { return Result.Mismatch(it) }
        if (QuoteChecks.failure(quoteHex, c.str("report_data")) != null) return Result.Mismatch(Why.QUOTE_POLICY)
        val info = c["info"] as? JsonObject
        val tcb = tcbInfo(info)
        val compose = tcb?.str("app_compose")
        if (compose == null || !QuoteChecks.mrConfigCommits(qv.measurements.mrConfigId, AttestationRecord.sha256Hex(compose))) return Result.Mismatch(Why.MR_CONFIG)
        // the existing replay (NearTrustScope (b)): what is not a replay failure (no log, no node quote) is not evidence here
        if (NearTrustScope.bootLogReplay(c, quoteHex, info.str("os_image_hash"), sdk) is BootLogReplay.Mismatch) return Result.Mismatch(Why.BOOT_LOG)
        // `Absent` blocks through the enclave's trust scope (trustScopes, ConfidentialSession.listedScopeBroken): no IMR3 events is an error in the SDK (1.1.2)
        return Result.Clean
    }

    /** The app compose an entry or leg serves (its tcb_info), which verify_deployment is asked about; null when it names none. */
    internal fun snpCompose(c: JsonObject): String? = tcbInfo(c["info"] as? JsonObject)?.str("app_compose")

    /** The entry's SEV-SNP evidence as served, when it carries no TDX quote and does carry one; null otherwise. */
    fun snpEvidenceHex(c: JsonObject): String? =
        if (c.str("intel_quote").isNullOrEmpty()) c.str("dstack_attestation")?.takeIf { it.isNotEmpty() } else null

    /** The machine a verified entry [c] is, as its hardware measured it: the replayed boot log's id, or the one an SEV-SNP launch commits to. Null: none. */
    internal fun instanceID(c: JsonObject): String? = Rtmr3Replay.instanceID(c, c.str("intel_quote")) ?: snpLaunch(c)?.instanceId

    /** The launch an SNP entry's report commits to, checked against the compose the entry serves; null when any step fails. */
    private fun snpLaunch(c: JsonObject): SnpLaunch? {
        val hex = snpEvidenceHex(c) ?: return null
        val compose = tcbInfo(c["info"] as? JsonObject)?.str("app_compose") ?: return null
        return runCatching { SnpLaunch.verify(SnpEvidence.decode(hex), compose) }.getOrNull()
    }

    /**
     * [check] for an SEV-SNP entry (1.2.2): the same questions the TDX path asks, answered from AMD's report. [bound] is what the first
     * 32 bytes of report_data must be: a listed entry's and the model leg's sealed key; the node leg's address then twelve zero bytes;
     * the TLS leg's sha256(address ‖ certificate key fingerprint).
     *  - the report is one AMD's pinned root vouches for ([snp], asked by the fetch: [SnpHardwareCheck]); a refusal is QUOTE_INVALID,
     *    no answer from AMD is HARDWARE_UNREACHABLE. Never clean without [SnpAuth.Verified]. With no [snp] at all no check is wired
     *    and the report is not read: NO_QUOTE, as an entry with nothing.
     *  - report_data is [bound], then the nonce the leg was asked with; a report_data the entry advertises is the report's;
     *  - HOST_DATA commits the compose the entry serves (TDX: MRCONFIGID);
     *  - the launch digest and HOST_DATA carry the OS image, app id, compose hash and instance id the entry names (TDX: the RTMR3 replay);
     *  - HOST_DATA's document says the key provider is the KMS ([SnpLaunch.verify]). WHICH key service is not asked here (as
     *    near.ai's inference SDK does): a launch naming no `key_provider_id` passes, and the one it names,
     *    or none, comes back in the launch for [sameKeyService] and the record to hold every entry and leg of the key to the same answer.
     * The launch comes back with the result whenever HOST_DATA and the launch digest check out, whatever else failed: only a caller
     * holding [SnpAuth.Verified] may read it as signed.
     */
    private fun reportDataFault(rd: ByteArray, key: ByteArray, nonceHex: String, whole: ByteArray?): Why? {
        if (whole != null) return if (rd.contentEquals(whole)) null else Why.KEY_NOT_IN_QUOTE
        if (rd.size < 64 || key.size != 32 || !rd.copyOfRange(0, 32).contentEquals(key)) return Why.KEY_NOT_IN_QUOTE
        val nonce = hexString(nonceHex)
        return if (nonce == null || nonce.size != 32 || !rd.copyOfRange(32, 64).contentEquals(nonce)) Why.NONCE else null
    }

    internal fun checkSnp(c: JsonObject, bound: ByteArray, nonceHex: String, snp: SnpAuth?, whole: ByteArray? = null): Pair<Result, SnpLaunch?> {
        fun bad(why: Why, launch: SnpLaunch? = null) = Result.Mismatch(why) to launch
        val evidenceHex = snpEvidenceHex(c)?.takeIf { snp != null } ?: return bad(Why.NO_QUOTE)
        val evidence = try { SnpEvidence.decode(evidenceHex).also { it.report } } catch (e: SnpException) {
            // a processor teemoon holds no floor for says so in its own report: named, so the line can say what to wait for
            return bad(if (e.message == SnpReport.UNKNOWN_CPU) Why.UNKNOWN_CPU else Why.QUOTE_INVALID)
        }
        if (snp is SnpAuth.Failed) return bad(Why.QUOTE_INVALID)
        // an answer is about the attestation it was verified from: one for another entry's report vouches for nothing here
        if (snp is SnpAuth.Verified && snp.proof.attestationHex != evidence.attestationHex) return bad(Why.QUOTE_INVALID)
        val rd = evidence.report.reportData
        reportDataFault(rd, bound, nonceHex, whole)?.let { return bad(it) }
        if (!QuoteChecks.advertisedMatches(c.str("report_data"), rd.toHex())) return bad(Why.QUOTE_POLICY)
        val info = c["info"] as? JsonObject
        val compose = tcbInfo(info)?.str("app_compose") ?: return bad(Why.MR_CONFIG)
        val launch = try { SnpLaunch.verify(evidence, compose) } catch (e: SnpException) {
            return bad(if (e.message == "compose does not match SNP HOST_DATA") Why.MR_CONFIG else Why.BOOT_LOG)
        }
        // the entry's unsigned fields may not name anything the hardware didn't sign (TDX: an info.instance_id its boot log doesn't carry)
        fun differs(field: String, bound: String?) = info.str(field)?.takeIf { it.isNotBlank() }?.let { !it.equals(bound, ignoreCase = true) } ?: false
        if (differs("compose_hash", launch.composeHash) || differs("os_image_hash", launch.osImageHash) || differs("app_id", launch.appId) || differs("instance_id", launch.instanceId))
            return bad(Why.BOOT_LOG, launch)
        // near.ai's verifier could not run here: the report was not checked, which blocks, under its own line
        if (snp is SnpAuth.Fault) return bad(if (snp.engineUnavailable) Why.ENGINE_UNAVAILABLE else Why.LOCAL_FAULT, launch)
        // AMD's revocation list outside its window after a fresh fetch: revocation unchecked, its own line; it blocks
        if (snp is SnpAuth.RevocationUnchecked) return bad(Why.REVOCATION_UNCHECKED, launch)
        // AMD's list or a fetched certificate could not be used: couldn't check, its own line; it blocks
        if (snp is SnpAuth.CollateralUnusable) return bad(Why.COLLATERAL_UNUSABLE, launch)
        // AMD answered 429 for the chip's certificate: couldn't check yet, its own line; it blocks, never "send anyway"
        if (snp is SnpAuth.Busy) return bad(Why.HARDWARE_BUSY, launch)
        if (snp !is SnpAuth.Verified) return bad(Why.HARDWARE_UNREACHABLE, launch)
        // near.ai's verify_deployment, on the claims its verify_snp_report returned for THIS attestation: the proof is asked about
        // this entry's attestation only, and refuses any other. HOST_DATA, the compose and the launch digest are checked twice, by the SDK
        // and by SnpLaunch above, and the two must measure the same launch: any refusal or disagreement is the launch failing.
        val deployed = try { snp.proof.deployment(evidence.attestationHex, compose) } catch (e: kotlin.coroutines.cancellation.CancellationException) { throw e
        } catch (e: Exception) {
            return bad(when { NearSdkVerifiers.engineUnavailable(e) -> Why.ENGINE_UNAVAILABLE; NearSdkVerifiers.isLocalFault(e) -> Why.LOCAL_FAULT; else -> Why.BOOT_LOG }, launch)
        }
        if (deployed.composeHash != launch.composeHash || deployed.launchMeasurement != evidence.report.measurement.toHex() ||
            (deployed.osImageHash != null && deployed.osImageHash != launch.osImageHash)) return bad(Why.BOOT_LOG, launch)
        // Clean with or without a key_provider_id (rule A): with none, nothing signed says which key service gave this guest its key. That is a
        // stated limit ([KeyCustodyCopy.keyServiceLimit]), not a failure; the id's consistency across the key's entries and legs is checked by the callers.
        return Result.Clean to launch
    }

    /**
     * One of the read enclave's own legs, answered from an SEV-SNP guest (1.2.2): [checkSnp] on the leg as served. Null when the leg
     * carries a TDX quote or no SNP report (the TDX path reads it, as before) or no check is wired ([snp] null: the leg stays unread).
     */
    fun snpLeg(leg: JsonObject, bound: ByteArray?, nonceHex: String, snp: SnpAuth?, whole: ByteArray? = null): SnpLeg? {
        if (snp == null) return null
        val hex = snpEvidenceHex(leg) ?: return null
        val (result, launch) = checkSnp(leg, bound ?: ByteArray(0), nonceHex, snp, whole)
        val reportData = runCatching { SnpEvidence.decode(hex).report.reportData }.getOrNull()
        return SnpLeg(snp, (result as? Result.Mismatch)?.why, reportData, launch)
    }

    /**
     * Each listed enclave with its result and what the expert view names it by; null when the answer lists none.
     * [snp]: what the fetch established about each SEV-SNP entry's report, by its `dstack_attestation` as served; an entry it has no
     * answer for is never clean. Null: SEV-SNP checking is switched off, such an entry is not read and is one with no TDX quote.
     */
    fun enclaves(body: ByteArray, nonce: String, sealedKey: ByteArray, snp: Map<String, SnpAuth>? = null): Listed? = enclaves(list(body), nonce, NearSealedKey.today(sealedKey), "", snp, null)

    /**
     * The same for a list near.ai's SDK has checked, [checks] entry by entry. An entry is clean when BOTH say so: the SDK's whole
     * verification, and teemoon's own reading of the same bytes ([check]), which nothing it refuses today gets past. An entry only the
     * SDK refuses carries the SDK's reason; one both refuse keeps teemoon's, unless that is only "the hardware check failed".
     */
    internal fun enclaves(list: List<JsonObject>, nonce: String, listKey: NearSealedKey, model: String, snp: Map<String, SnpAuth>?, checks: List<ReportCheck>?): Listed? {
        if (list.isEmpty()) return null
        require(checks == null || checks.size == list.size) { "one check per listed entry" }
        return Listed(sameKeyService(list.mapIndexed { i, c ->
            val info = c["info"] as? JsonObject
            val sdk = checks?.get(i)
            // near.ai's SDK's own reading of a report it verified; the key provider, which the SDK doesn't give, is read from the report's logs ([Rtmr3Replay.read])
            val measured = if (c.str("intel_quote").isNullOrEmpty()) null else sdk?.verified?.deployment?.runtimeMeasurements
            val read = Rtmr3Replay.read(c, c.str("intel_quote"))
            val boot = read.measured
            val provider = boot?.keyProvider?.let { runCatching { Json.parseToJsonElement(String(it, Charsets.UTF_8)).jsonObject }.getOrNull() }
            // The entry's id is the one its boot log measured, near.ai's SDK's word for an entry it verified ("" when none); an unsigned info.instance_id naming another fails it (1.1.2, iOS)
            // an SNP entry has no boot log: its id is the one HOST_DATA commits to, once its launch checks out (1.2.2)
            val auth = if (snp == null) null else snpEvidenceHex(c)?.let { checks?.get(i)?.snp ?: snp[it] ?: SnpAuth.Unreachable("not asked") }
            val launch = if (auth == null) null else snpLaunch(c)
            // an SNP entry is named only by a launch AMD's signature covers: unverified, it has no id, as a TDX entry whose log doesn't replay
            val theirs = Rtmr3Replay.plainHex(measured?.instanceId)
            val replayed = theirs ?: boot?.instanceId ?: launch?.instanceId?.takeIf { auth is SnpAuth.Verified }
            val claimed = info.str("instance_id")?.takeIf { it.isNotBlank() }
            var result = check(c, listKey, model, nonce, auth, sdk)
            if (result == Result.Clean && replayed != null && claimed != null && claimed != replayed) result = Result.Mismatch(Why.BOOT_LOG)
            if (result == Result.Clean && measured != null && (read as? Rtmr3Replay.Reading.Refused)?.why == Rtmr3Replay.Why.TWICE) result = Result.Mismatch(Why.BOOT_LOG)
            // evidence under two names: near.ai's SDK holds one to this request's nonce, and NVIDIA would be asked about the other
            val (payload, named) = gpuEvidence(c)
            if (result == Result.Clean && named > 1) result = Result.Mismatch(Why.NONCE)
            if (sdk != null && sdk.verified == null) result.let { own ->
                if (own !is Result.Mismatch || (auth != null && own.why == Why.QUOTE_INVALID)) result = Result.Mismatch(sdk.why ?: Why.QUOTE_INVALID)
            }
            Enclave(replayed.orEmpty(), info.str("compose_hash").orEmpty(), info.str("app_id").orEmpty(),
                provider?.str("id") ?: launch?.keyProviderId, if (measured != null) Rtmr3Replay.plainHex(measured.mrKms) else boot?.mrKms, result,
                c.str("intel_quote"), c.str("report_data"), payload, c, launch?.osImageHash ?: info.str("os_image_hash"), auth, sdk, offered(c, listKey.encryption, model))
        }), nonce)
    }

    /** `nvidia_payload` arrives as a JSON string; an object is re-encoded so NRAS reads the same bytes either way. */
    internal fun nvidiaPayload(entry: JsonObject): String? = gpuEvidence(entry).first?.takeIf { it.isNotEmpty() }
    /** An entry's GPU evidence, its name in any capitals as near.ai's SDK reads it, and how many members have that name. Two are none. */
    internal fun gpuEvidence(entry: JsonObject): Pair<String?, Int> = entry.filterKeys { it.equals("nvidia_payload", ignoreCase = true) }.values.let { payloadString(it.singleOrNull()) to it.size }
    private fun payloadString(v: JsonElement?): String? = when (v) {
        is JsonPrimitive -> if (v.isString) v.content else null
        is JsonObject, is JsonArray -> v.toString()
        else -> null
    }

    /** One instance listed twice counts once: its worst copy. A failing copy must never be dropped for a clean one (1.1.2, iOS instances). */
    fun instances(enclaves: List<Enclave>): List<Enclave> {
        val out = ArrayList<Enclave>()
        for (e in enclaves) {
            val i = out.indexOfFirst { it.instanceID == e.instanceID }
            if (i < 0) out.add(e) else if (out[i].result == Result.Clean) out[i] = out[i].copy(result = e.result)
        }
        return out
    }

    /**
     * One key, one key service: every listed enclave holds the sealed key, so the key provider and mr-kms each names
     * must agree. An enclave whose pair differs from the FIRST listed enclave's is evidence (a split list marks every enclave unlike
     * the first); the pair absent on every enclave is nothing to compare; an enclave already failing a check keeps its own reason.
     * SEV-SNP (1.2.2, rule A): the id is HOST_DATA's `key_provider_id`, which near.ai's fleet does
     * not set today. Named on none: nothing to compare, clean. Named on some and not others, or two ids: unlike the first, as on TDX.
     * A list mixing TDX and SNP entries fails closed whatever each names: a TDX id is the RTMR3 `key-provider` event's and an SNP id is
     * HOST_DATA's, and nothing teemoon has seen shows the two compare.
     */
    fun sameKeyService(enclaves: List<Enclave>): List<Enclave> {
        // One whose boot log is refused names no key service, so it is not the first.
        val first = enclaves.firstOrNull { it.result != Result.Mismatch(Why.BOOT_LOG) } ?: return enclaves
        // KNOWN DIFFERENCE from kit sendgate 0.9.13 snp.keyService (iOS's cut), held by SnpKitTest: the kit's rows give every entry of
        // such a list the outcome evidence ("leaves NO entry verified"); here the entries unlike the first are marked and the first keeps
        // its own result. The list is broken and the send blocks either way ([AttestationRecord.candidatesBroken]). Marking every entry
        // was tried when the kit was vendored and backed out: an SEV-SNP entry names its instance only while clean, so the read enclave
        // then read as unlisted and the block's line changed. Open with iOS; not changed in 1.2.2 before that is settled.
        return enclaves.map { e ->
            if (e.result == Result.Clean && ((e.snp != null) != (first.snp != null) || e.keyProviderID != first.keyProviderID || e.mrKMS != first.mrKMS)) e.copy(result = Result.Mismatch(Why.KEY_PROVIDER_DIFFERS)) else e
        }
    }

    /** [sameKeyService] for a clean SEV-SNP read leg or probe naming [keyProviderId] (null: none) against the list's [first] entry. */
    fun sameKeyServiceAsList(first: Enclave, keyProviderId: String?): Boolean = first.snp != null && first.mrKMS == null && first.keyProviderID == keyProviderId

    /**
     * The read enclave's trust scope on each listed enclave (iOS ModelCandidates.trustScopes): the entry's own
     * quote and compose manager's quote (their DCAP verdicts are [dcap]'s `listed` and `listedManagers`) and the list's nonce.
     * An entry it can't read is not bound with no boot log, which blocks (1.1.2, the SDK's rule). Running pairs read [fetched]; the chat path resolves
     * against [host], the host the app connects to (a list entry carries none: iOS passes record.gpuNodeHost, A5), from [bodies]: unmatched, it is ambiguous
     * and every LEAKS page counts.
     */
    fun trustScopes(listed: Listed, dcap: RecordDcapVerification, fetched: Map<Pair<String, String>, ComposeFileFetch> = emptyMap(),
                    bodies: Map<DeployLog.Source, String> = emptyMap(), host: String? = null): List<NearTrustScope> =
        listed.enclaves.mapIndexed { i, enclave ->
            val report = enclave.report
            val quote = enclave.quoteHex
            // An SEV-SNP entry has no RTMR3 to replay: what the replay proves (compose hash, OS image, instance) its launch digest and HOST_DATA
            // prove, and [check] ran them. Clean under AMD's signature reads as a boot record that matches; anything else as none (1.2.2).
            if (report != null && enclave.snp != null)
                NearTrustScope.fromDcap(report, listed.nonce.orEmpty(), null, dcap.listed.getOrNull(i), dcap.listedManagers.getOrNull(i), fetched, bodies, host)
                    .copy(bootLogReplay = if (enclave.snp is SnpAuth.Verified && enclave.result == Result.Clean) BootLogReplay.Matches else BootLogReplay.Absent)
            else if (report == null || quote.isNullOrEmpty()) NearTrustScope(DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG), BootLogReplay.Absent, null, emptyList(), LauncherIndex.NotChecked, logAbsent = true)
            else NearTrustScope.fromDcap(report, listed.nonce.orEmpty(), quote, dcap.listed.getOrNull(i), dcap.listedManagers.getOrNull(i), fetched, bodies, host).let { scope ->
                if (enclave.check == null) scope else scope.copy(bootLogReplay = NearTrustScope.bootLogReplay(report, quote, (report["info"] as? JsonObject).str("os_image_hash"), enclave.check))
            }
        }

    internal fun tcbInfo(info: JsonObject?): JsonObject? = when (val t = info?.get("tcb_info")) {
        is JsonObject -> t
        is JsonPrimitive -> t.contentOrNull?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
        else -> null
    }

    private fun JsonObject?.str(k: String): String? = (this?.get(k) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    private fun hex(v: JsonElement?): ByteArray? = (v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.let(::hexString)
    private fun hexString(s: String): ByteArray? = s.removePrefix("0x").hexToBytesOrNull()
}

/**
 * The read enclave's own lines, for its listed copy as for its own legs (1.1.2, iOS ReadEnclaveReason). Existing wording, plus
 * [NOT_LISTED] (iOS): until it, an unlisted read enclave borrowed [QUOTE_FAILED], the closest existing line.
 */
object ReadEnclaveReason {
    const val QUOTE_FAILED = "the model's hardware attestation failed verification."
    /** The read enclave is unnamed or not on near.ai's list (iOS ReadEnclaveReason.notListed, bc242b9a). */
    const val NOT_LISTED = "this enclave isn't on near.ai's list for this model, so teemoon won't send to it."  // approved wording
    const val KEY_NOT_BOUND = "the encryption key isn't bound to verified hardware."
    const val NONCE = "the attestation didn't echo this session's nonce (possible replay)."
    const val DCAP = "the hardware quote failed Intel DCAP verification."
    const val CODE = "the running code doesn't match the attested manifest."

    /**
     * The line for one of the read enclave's own SEV-SNP legs failing its check (1.2.2). Never an Intel line: the verdict is AMD's.
     * The SNP-only causes read the shared drafts ([ListedEnclaveReason.AMD_UNREACHABLE], [ListedEnclaveReason.AMD_REPORT_FAILED],
     * [ListedEnclaveReason.AMD_UNKNOWN_CPU]); a leg naming another key service than the list's reads the list's approved line.
     */
    fun snp(why: ModelCandidates.Why): String = when (why) {
        ModelCandidates.Why.QUOTE_INVALID, ModelCandidates.Why.QUOTE_POLICY, ModelCandidates.Why.NO_QUOTE -> ListedEnclaveReason.AMD_REPORT_FAILED
        ModelCandidates.Why.KEY_PROVIDER_DIFFERS -> ListedEnclaveReason.OTHER_KEY_SERVICE
        else -> entry(why) ?: ListedEnclaveReason.AMD_REPORT_FAILED
    }

    /**
     * [snp]'s line with its failed check's kind, typed beside it: AMD refusing the read enclave's
     * report is its quote; a leg naming another key service is the list's; the read enclave's own entry lines keep their kinds; a check
     * that couldn't run is unfinished.
     */
    fun snpFailure(why: ModelCandidates.Why): CheckFailure = CheckFailure(when (why) {
        ModelCandidates.Why.QUOTE_INVALID, ModelCandidates.Why.QUOTE_POLICY, ModelCandidates.Why.NO_QUOTE -> FailedCheck.READ_QUOTE
        ModelCandidates.Why.KEY_PROVIDER_DIFFERS -> FailedCheck.LISTED_ENCLAVE
        ModelCandidates.Why.KEY_NOT_IN_QUOTE, ModelCandidates.Why.KEY_DIFFERS -> FailedCheck.KEY_NOT_BOUND
        ModelCandidates.Why.NONCE -> FailedCheck.NONCE
        ModelCandidates.Why.MR_CONFIG, ModelCandidates.Why.BOOT_LOG -> FailedCheck.CODE_MISMATCH
        ModelCandidates.Why.HARDWARE_UNREACHABLE, ModelCandidates.Why.UNKNOWN_CPU, ModelCandidates.Why.LOCAL_FAULT, ModelCandidates.Why.ENGINE_UNAVAILABLE,
        ModelCandidates.Why.REVOCATION_UNCHECKED, ModelCandidates.Why.COLLATERAL_UNUSABLE, ModelCandidates.Why.HARDWARE_BUSY -> FailedCheck.CHECK_UNFINISHED
    }, snp(why))

    /** [tlsSnp] with its kind: the guest that answered the probe is the read enclave's. */
    fun tlsSnpFailure(verdict: TlsAttestation?): CheckFailure? {
        val reason = (verdict as? TlsAttestation.Failed)?.reason ?: return null
        if (reason == TLS_SNP_UNLISTED) return CheckFailure(FailedCheck.NOT_LISTED, NOT_LISTED)
        if (!reason.startsWith(TLS_SNP_FAILED)) return null
        val why = ModelCandidates.Why.entries.firstOrNull { it.name.lowercase() == reason.removePrefix(TLS_SNP_FAILED).removeSuffix(")") } ?: return null
        return snpFailure(why)
    }

    /** The TLS probe's verdict reasons when an SEV-SNP guest answered it and failed (the verdict's own text; [tlsSnp] reads them back). */
    const val TLS_SNP_FAILED = "TLS attestation amd sev-snp report failed ("
    const val TLS_SNP_UNLISTED = "TLS attestation answered by a guest that is not a listed, verified enclave"

    /**
     * The session's line for a probe an SEV-SNP guest answered and failed, read from the VERDICT alone (the gates never read a recorded
     * probe value: VerifyValuesGateGuardTest); null for any other verdict, which keeps the TLS line it always had.
     */
    fun tlsSnp(verdict: TlsAttestation?): String? {
        val reason = (verdict as? TlsAttestation.Failed)?.reason ?: return null
        if (reason == TLS_SNP_UNLISTED) return NOT_LISTED
        if (!reason.startsWith(TLS_SNP_FAILED)) return null
        val why = ModelCandidates.Why.entries.firstOrNull { it.name.lowercase() == reason.removePrefix(TLS_SNP_FAILED).removeSuffix(")") } ?: return null
        return snp(why)
    }

    /** The read enclave's line for its own listed entry failing [ModelCandidates.check]; null keeps the list's line (key services differing is about the list). */
    fun entry(why: ModelCandidates.Why): String? = when (why) {
        ModelCandidates.Why.QUOTE_INVALID -> QUOTE_FAILED
        ModelCandidates.Why.KEY_NOT_IN_QUOTE, ModelCandidates.Why.KEY_DIFFERS -> KEY_NOT_BOUND
        ModelCandidates.Why.NONCE -> NONCE
        ModelCandidates.Why.QUOTE_POLICY -> DCAP
        ModelCandidates.Why.MR_CONFIG -> CODE
        ModelCandidates.Why.BOOT_LOG -> NearTrustScope.BOOT_LOG_BROKEN
        // no instance id without a boot log, so such an entry is never the read one's: the list's line
        ModelCandidates.Why.KEY_PROVIDER_DIFFERS, ModelCandidates.Why.NO_QUOTE -> null
        ModelCandidates.Why.HARDWARE_UNREACHABLE -> ListedEnclaveReason.AMD_UNREACHABLE
        ModelCandidates.Why.UNKNOWN_CPU -> ListedEnclaveReason.AMD_UNKNOWN_CPU
        ModelCandidates.Why.LOCAL_FAULT -> ListedEnclaveReason.AMD_LOCAL_FAULT
        ModelCandidates.Why.ENGINE_UNAVAILABLE -> ListedEnclaveReason.ENGINE_UNAVAILABLE
        ModelCandidates.Why.REVOCATION_UNCHECKED -> ListedEnclaveReason.AMD_CRL_STALE
        ModelCandidates.Why.COLLATERAL_UNUSABLE -> ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE
        ModelCandidates.Why.HARDWARE_BUSY -> ListedEnclaveReason.AMD_BUSY
    }
}

/**
 * Card trust-copy-sweep-111 v4 (A10, A12, A13), verbatim: why a send is held over the enclaves near.ai lists
 * (iOS ListedEnclaveReason, 8bdb06e7). The read enclave's own lines are NOT these: a reader must learn it was another one.
 */
object ListedEnclaveReason {
    const val LIST_FAILED = "teemoon couldn't load near.ai's list of enclaves for this model."
    const val ENCLAVE_FAILED = "an enclave near.ai lists for this model failed verification."  // approved wording
    /** A listed entry carries no Intel TDX quote (1.2.2; row 39, dcap.listed.noQuote). Proposed, not yet approved. */
    const val NO_TDX_QUOTE = "an enclave near.ai lists for this model gave no Intel TDX quote, so teemoon can't verify it."
    // The three AMD lines are shared with iOS (iOS port pending (1.2.2)). Approved, final.
    /** AMD's key server gave no certificates for an SEV-SNP enclave, listed or read, and none valid were kept (1.2.2). */
    const val AMD_UNREACHABLE = "teemoon couldn't reach AMD to check the hardware."
    /** An SEV-SNP report AMD's chain does not vouch for, or that fails the report policy, listed or read (1.2.2). Never the Intel DCAP line. */
    const val AMD_REPORT_FAILED = "AMD's hardware report failed teemoon's check."
    /** An SEV-SNP report from a processor teemoon has no minimum firmware level for: anything but Turin (1.2.2). */
    const val AMD_UNKNOWN_CPU = "this model runs on an AMD processor teemoon has no minimum firmware level for."
    /**
     * DRAFT, not yet approved (the wording follows iOS's draft, SNPDraftCopy on the iOS branch, iOS port
     * pending (1.2.2)): near.ai's verifier could not check an SEV-SNP report on this phone. It blocks; it says nothing about the hardware.
     * "on this phone", as Intel's line says it (not "here").
     */
    const val AMD_LOCAL_FAULT = "teemoon couldn't check AMD's hardware report."
    /**
     * DRAFT, proposed, not yet approved: near.ai's verifier cannot run
     * on this phone at all, Intel or AMD: no WebView, no JavaScript sandbox, a WebView too old, or WebAssembly off (a JIT turned off).
     * One line for all four, because the fix differs by phone and the app does not guess it; the typed reason is in the log line.
     * Android-only: iOS runs the modules in WasmKit, in the app (docs/ANDROID_NATIVE.md). It blocks, with no send-anyway.
     */
    const val ENGINE_UNAVAILABLE = "this phone's web engine can't run the check."
    /**
     * DRAFT, not yet approved: AMD's revocation list was outside its window even after a fresh fetch. The
     * phone's date and time are the likely cause; AMD serving a stale list the other. It blocks; it says nothing about the hardware.
     */
    const val AMD_CRL_STALE = "couldn't check AMD's revocation list (check this phone's date and time)."
    /**
     * DRAFT, not yet approved (iOS port pending (1.2.2)): AMD's revocation list, or a
     * certificate this phone fetched from AMD, could not be used (unreadable, or failed its own check). It blocks; it says nothing about
     * the hardware.
     */
    const val AMD_COLLATERAL_UNUSABLE = "couldn't check this AMD hardware report: AMD's revocation list or certificates couldn't be used on this phone."
    /**
     * DRAFT, not yet approved (the wording is iOS's draft, iOS port pending (1.2.2)): AMD's key server
     * answered HTTP 429 for the chip's certificate after one quiet retry. AMD was reached, so this is not [AMD_UNREACHABLE], which stays
     * for network failures. It blocks; it says nothing about the hardware.
     */
    const val AMD_BUSY = "teemoon couldn't check this hardware. AMD's server is busy."
    const val BOOT_LOG = "another enclave near.ai lists for this model runs code its boot log doesn't match."
    const val OTHER_KEY = "near.ai lists an enclave for this model that holds a different key."
    /** Every report compared names a key service and the ids differ (between the legs or on the list): the plain case. A TDX list, and the TLS probe (no ids), read it too. */
    const val OTHER_KEY_SERVICE = "near.ai's enclaves for this model name different key services for the same key."
    /**
     * near.ai's hardware reports don't agree on the key service: a key service named on only some of the reports compared (on the list,
     * between the read legs, or a leg against the list), or Intel TDX and AMD SEV-SNP reports compared with each other (1.2.2). Approved,
     * final; iOS is the reference for which case reads which line. Display only: the block is
     * [OTHER_KEY_SERVICE]'s, unchanged. The TLS probe's verdict carries no ids, so a probe's mismatch reads [OTHER_KEY_SERVICE].
     */
    const val KEY_SERVICE_REPORTS_DISAGREE = "near.ai's hardware reports don't agree on which key service gave this enclave its key."

    /** One report a key-service comparison reads: whether it is AMD SEV-SNP's, and whether it names a key service. */
    data class KeyServiceReport(val snp: Boolean, val named: Boolean, /** The key service it names, for telling two names from one. */ val id: String? = null)

    /** A listed entry as [keyService] reads it: an SNP entry names one by its `key_provider_id`, a TDX entry by its key provider or mr-kms. */
    fun report(e: ModelCandidates.Enclave) = KeyServiceReport(e.snp != null, e.keyProviderID != null || (e.snp == null && e.mrKMS != null), e.keyProviderID)

    /**
     * Which line a key-service mismatch among [reports] reads (iOS's mapping, the reference; ing):
     * - Intel TDX and AMD SEV-SNP reports mixed: [KEY_SERVICE_REPORTS_DISAGREE];
     * - Intel TDX only: [OTHER_KEY_SERVICE], as since 1.1.1;
     * - two different names among the reports, whether or not another names none: [OTHER_KEY_SERVICE] (kit sendgate 0.9.13
     *   snp.keyService `two-names-and-one-unnamed`: evidence keyServiceDiffers, reason otherKeyService; until the kit was vendored a
     *   report naming none beside two names read "don't agree" here);
     * - a key service named on only some of the reports: [KEY_SERVICE_REPORTS_DISAGREE];
     * - every report naming one, and the ids differ: [OTHER_KEY_SERVICE].
     */
    fun keyService(reports: List<KeyServiceReport>): String = when {
        reports.any { it.snp } && reports.any { !it.snp } -> KEY_SERVICE_REPORTS_DISAGREE
        reports.none { it.snp } -> OTHER_KEY_SERVICE
        reports.mapNotNull { it.id }.toSet().size > 1 -> OTHER_KEY_SERVICE
        reports.any { it.named } && reports.any { !it.named } -> KEY_SERVICE_REPORTS_DISAGREE
        else -> OTHER_KEY_SERVICE
    }
}
