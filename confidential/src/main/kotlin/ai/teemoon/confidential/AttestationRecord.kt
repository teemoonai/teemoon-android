// ports: teemoon/Confidential/AttestationRecord.swift (iOS v1.3.2; 1.1.2: preview and previewDegraded are computed, stamped when read)
// ports: teemoon/Confidential/AttestationRecord.swift (iOS port pending (1.2.2); cause 5: gpuNodeFailure, GpuLegFailure)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; readReportUnreached; readInstanceUnlisted needs a report to have arrived)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; 1.1.2: readInstanceID is the replayed boot-log id; readInstanceIDContradicted, readInstanceBroken)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; 1.1.2: isReadInstance, a blank id never matches; candidatesReason reads ReadEnclaveReason on the read copy)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; 1.1.2: readInstanceUnlisted)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; 1.1.2: candidatesReason gives the read enclave's boot line on its own entry's boot-log mismatch)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; 1.1.2: readInstanceID)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; 1.1.2: candidatesBroken and candidatesReason read each instance once, its worst copy)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; card trust-copy-sweep-111 v4: candidatesReason reads ListedEnclaveReason)
// ports: teemoon/Confidential/AttestationRecord.swift (iOS v1.3.2; the data model, its bindings, and the
//        two preview records; the fetcher is AttestationService.kt)
//        teemoon/Confidential/ModelCandidates.swift (iOS v1.3.2; candidatesReason's copy-card marker)
//        teemoon/Confidential/AttestationRecord.swift (iOS v1.3.2; 1.1.1 C3a: modelCandidates, modelCandidatesListFailed, candidatesBroken, candidatesReason)
//        teemoon/Confidential/AttestationRecord.swift (iOS v1.3.2; 1.1.1 C1a/C2: gatewayTLS, gatewayBootLog, gatewayTLSBinding, gatewayEvidenceBroken)
//        teemoon/Confidential/AttestationRecord.swift (iOS v1.3.2; part 2: fetchValues, display only)
package ai.teemoon.confidential

import java.security.MessageDigest
import java.time.Instant

/**
 * Cryptographic attestation data returned by the near.ai attestation endpoint:
 * what one fetch produced, plus the pass/fail bindings derived from it.
 * Interpretation for the sheet lives in [AttestationSummary].
 */
data class AttestationRecord(
    /** Docker Compose hash pinning the gateway service images (gateway_attestation.info.compose_hash). */
    val composeHash: String,
    /** Intel TDX MRTD measurement of the gateway TEE (gateway_attestation.info.tcb_info.mrtd). */
    val mrtd: String,
    /** OS image hash of the GATEWAY node (gateway_attestation.info.os_image_hash). */
    val osImageHash: String,
    /** Full Intel TDX quote hex from the gateway TEE (gateway_attestation.intel_quote). */
    val intelQuote: String,
    /** Raw docker-compose.yaml manifest from the gateway TEE (tcb_info.app_compose). */
    val composeManifest: String?,
    /** GPU architecture string from the model TEE (nvidia_payload.arch), e.g. "HOPPER". */
    val gpuArch: String?,
    /** TEE-measured compose hash of the GPU inference node (info.compose_hash). */
    val gpuNodeComposeHash: String?,
    /** SHA256 of the model-specific compose YAML file (compose_manager_attestation.actions[last].file_sha256). */
    val modelFileHash: String?,
    /** Ethereum-style address of the gateway TEE signing key. Used when inference goes through the gateway router. */
    val signingAddress: String?,
    /** Ethereum-style address of the GPU node TEE signing key. Used when inference bypasses the gateway. */
    val gpuSigningAddress: String?,
    val sealedKey: NearSealedKey?,
    /** On-device TDX quote verification for the gateway (null if not yet checked or quote was empty). */
    val quoteVerification: TdxVerificationResult?,
    /** On-device TDX quote verification for the GPU node (null if no GPU node or quote unavailable). */
    val gpuQuoteVerification: TdxVerificationResult?,
    /**
     * On-device TDX quote verification for the model TEE (model_attestations[0].intel_quote).
     * This is the strongest E2EE guarantee: the Ed25519 key is bound to a verified TDX quote.
     */
    val modelQuoteVerification: TdxVerificationResult?,
    /** When this record was fetched from the endpoint. */
    val fetchedAt: Instant,
    /** Provider id this was fetched for — used for stale detection. */
    val providerID: String,
    /**
     * OS image hash of the MODEL node — the guest image the enclave that actually
     * touches your plaintext boots on. Distinct from [osImageHash]. Ephemeral.
     */
    val modelOSImageHash: String? = null,
    /** Full Intel TDX quote hex from the model TEE, retained raw so real DCAP verification can run on it. */
    val modelIntelQuote: String? = null,
    /** Full Intel TDX quote hex from the direct GPU node, retained raw for DCAP. */
    val gpuIntelQuote: String? = null,
    /** Random nonces teemoon sent with each attestation request; each quote must echo its nonce in report_data[32..64]. */
    val gatewayNonce: String? = null,
    val modelNonce: String? = null,
    val gpuNonce: String? = null,
    /** Raw `nvidia_payload` JSON from the model attestation, retained for NRAS verification. */
    val nvidiaPayload: String? = null,
    /** The report_data each leg's JSON advertises beside its quote; DcapService fails a quote whose own differs (S37 B2). */
    val gatewayAdvertisedReportData: String? = null,
    val modelAdvertisedReportData: String? = null,
    /**
     * The `model_name` string of the model attestation JSON that carried the key, verbatim: the id a v4 request names (iOS).
     * The quote does not bind it: it is the JSON field beside the quote, checked only against the requested id, case-blind
     * ([ModelCandidates.sealedKey]), so it proves nothing about which model holds the key beyond that check.
     */
    val attestedModelName: String? = null,
    val gpuAdvertisedReportData: String? = null,
    /** Every enclave near.ai listed for the model and each one's result; null when no list was read. */
    val modelCandidates: ModelCandidates.Listed? = null,
    val modelKeyReportData: ByteArray? = null,
    /** The list was asked for and never came: a couldn't-check, never "verified". */
    val modelCandidatesListFailed: Boolean = false,
    /**
     * near.ai answered 401/403 to the gateway's attestation or the enclave list, asked with a key:
     * the key is the cause, not the enclaves. [AttestationFetchFailure.KEY_REJECTED]; the session asks "fix key", never "retry".
     */
    val keyRejected: Boolean = false,
    /** The gateway leg's TLS fingerprint and the key of the connection that served it; null when not asked. */
    val gatewayTLS: GatewayTLSEvidence? = null,
    /** Each leg's host, answering address and status (docs/REVERIFY.md). Display only: no check or gate reads it. */
    val fetchValues: FetchValues? = null,
    /** The gateway leg's boot event log replayed against its quote; null when there was no gateway leg. */
    val gatewayBootLog: BootLogReplay? = null,
    /** The model leg's measured compose (its info.tcb_info.app_compose), read from the attestation its quote came from (S37 B3). */
    val modelComposeManifest: String? = null,
    /** Raw docker-compose.yaml manifest the GPU node measured at boot — the model enclave's own container set. */
    val gpuNodeComposeManifest: String? = null,
    /** Repo-relative path, git commit, and tag of the model compose YAML, from the same compose-manager action. */
    val modelComposePath: String? = null,
    val modelComposeCommit: String? = null,
    val modelComposeTag: String? = null,
    /** The model node's host the report came from: the chat path is resolved for this host (iOS). */
    val gpuNodeHost: String? = null,
    /**
     * ISO8601 times of the newest and previous engine-layer `compose_up`, read
     * from compose-manager's signed action log (the operator's clock, inside the
     * signed log — label as log data, never as proven time). Never persisted.
     */
    val modelDeployedAt: String? = null,
    val modelPreviouslyDeployedAt: String? = null,
    /**
     * The model id this record was fetched FOR. The session's read gate refuses
     * to expose a record whose model doesn't match the active provider — making
     * stale-model display structurally impossible.
     */
    val model: String? = null,    /** The GPU node's report as it answered, for the trust scope's checks over its action log and boot log (NearTrustScope). */
    val gpuNodeReport: kotlinx.serialization.json.JsonObject? = null,
    /**
     * Why the direct GPU-node leg gave no report ([gpuNodeReport] null), when it was asked: unreachable, rejected(status) or misrouted
     * (iOS port pending (1.2.2)). For the record's readers only: the send gate reads [readReportUnreached], whatever the
     * kind, and its reason line and choices are the same for all three (sendgate.json readInstance:unreached, unreachedRejected,
     * unreachedMisrouted). Null when the report arrived or no GPU node was asked.
     */
    val gpuNodeFailure: GpuLegFailure? = null,
    /**
     * The model leg and the node leg as the fetch checked them, when an AMD SEV-SNP guest answered (1.2.2, android leads; iOS port
     * pending (1.2.2)); null for a TDX leg. [modelQuoteVerification] and [gpuQuoteVerification] then carry [SnpLeg.verification].
     */
    val modelSnp: SnpLeg? = null,
    val gpuSnp: SnpLeg? = null,
    /** What near.ai's SDK said of the gateway's report ([NearReports]); null when near.ai gave none, or where a test builds a record by hand. */
    val gatewayCheck: ReportCheck? = null,
    /** The same for the listed report whose quote, key and compose this record carries as the model's. */
    val modelCheck: ReportCheck? = null,
) {
    internal var askedAtBootMs: Long? = null

    /**
     * near.ai's SDK did not verify the gateway's report: evidence, or a check that couldn't be done. Both block; [gatewayReportFailure] says
     * which. A listed report the SDK did not verify is [candidatesBroken].
     */
    val gatewayReportBroken: Boolean get() = gatewayCheck != null && gatewayCheck.verified == null

    /** The same, for what the report says and not for its quote: a binding, a nonce, a measurement. */
    val gatewayBindingBroken: Boolean get() = gatewayReportBroken && gatewayCheck?.dcap is DcapOutcome.OtherCheckFailed

    /** [gatewayReportBroken]'s line, for what teemoon's own reading of the report (the TLS key, the boot log, the compose, the nonce) does not name first. */
    val gatewayReportFailure: CheckFailure?
        get() {
            val check = gatewayCheck?.takeIf { it.verified == null } ?: return null
            RecordDcapVerification(gateway = check.dcap.verification).couldntCheckLine?.let { return CheckFailure(FailedCheck.CHECK_UNFINISHED, it) }
            if (check.dcap !is DcapOutcome.OtherCheckFailed) return CheckFailure(FailedCheck.READ_QUOTE, ReadEnclaveReason.DCAP)
            return when (check.why) {
                // near.ai answered with something that is no report of its gateway's
                ModelCandidates.Why.LOCAL_FAULT -> CheckFailure(FailedCheck.CHECK_UNFINISHED, GatewayNoEvidence.REASON_LINE)
                ModelCandidates.Why.NONCE -> CheckFailure(FailedCheck.NONCE, ReadEnclaveReason.NONCE)
                ModelCandidates.Why.MR_CONFIG -> CheckFailure(FailedCheck.CODE_MISMATCH, ReadEnclaveReason.CODE)
                ModelCandidates.Why.BOOT_LOG -> CheckFailure(FailedCheck.GATEWAY_CERTIFICATE, GatewayBootLog.REASON_LINE)
                else -> CheckFailure(FailedCheck.GATEWAY_CERTIFICATE, GatewayTLSBinding.REASON_LINE)
            }
        }

    /**
     * One expert-sheet caption line for the model enclave's deployment recency:
     * "config deployed 2026-07-16 · previous 2026-07-12 · per the signed action
     * log". Dates only. null when the action log carried no timestamps.
     */
    val deploymentCaption: String? get() = deploymentCaption(signed = true)

    /** The same, saying "signed" only once (a) has bound the log to the hardware (near-trust-scope). */
    fun deploymentCaption(signed: Boolean): String? {
        val latest = modelDeployedAt?.takeIf { it.length >= 10 } ?: return null
        var line = "config deployed ${latest.take(10)}"
        modelPreviouslyDeployedAt?.takeIf { it.length >= 10 }?.let { line += " · previous ${it.take(10)}" }
        return "$line · per the ${if (signed) "signed " else ""}action log"
    }

    /**
     * Whether the gateway signing address is cryptographically bound to the TDX quote's report_data.
     *
     * Canonical layout: the 20-byte Ethereum signing address occupies the first
     * 20 bytes of report_data — the same layout address *extraction* uses
     * elsewhere. Previously this check compared 32 zero-padded bytes, which
     * silently also asserted that bytes 20..<32 are zero — a different, stricter
     * layout than extraction assumed.
     */
    val signingKeyBoundToHardware: Boolean?
        get() {
            val qv = quoteVerification ?: return null
            val addr = signingAddress?.takeIf { it.isNotEmpty() } ?: return null
            val reportData = qv.measurements.reportData
            // The TLS layout (C1, iOS) commits to the signer through SHA256(signer ‖ fingerprint).
            if (gatewayTLS?.fingerprint != null) return gatewayTLSBinding == GatewayTLSBinding.Bound
            val addrBytes = addr.removePrefix("0x").hexToBytesOrNull()
            if (addrBytes == null || addrBytes.size != 20 || reportData.size < 20) return false
            return reportData.copyOfRange(0, 20).contentEquals(addrBytes)
        }

    /**
     * The gateway's TLS key against its quote. null when the leg was not asked for it, has no quote, or its quote did not
     * verify on this device: report_data is only evidence once the quote's signature and Intel chain hold (audit LOW, iOS audit
     * relayed by release 2026-12-09: the binding read report_data without asking). No binding is no pin, so rule 7 asks.
     */
    val gatewayTLSBinding: GatewayTLSBinding?
        get() {
            val tls = gatewayTLS ?: return null
            val qv = quoteVerification?.takeIf { it.isVerified } ?: return null
            return GatewayTLSBinding.check(qv.measurements.reportData, signingAddress, tls.fingerprint, tls.peerSPKI)
        }

    /**
     * C1/C2 evidence against the gateway: hard wherever it is read. Absent evidence makes no claim.
     * (Rule 7, 1.2.0, iOS: a nil binding on a near.ai record that seals to a model key is `ConfidentialSession.gatewayUnchecked`, a soft ask, not a claim.)
     */
    val gatewayEvidenceBroken: Boolean
        get() = gatewayTLSBinding is GatewayTLSBinding.Mismatch || gatewayBootLog is BootLogReplay.Mismatch || gatewayReportBroken

    /**
     * The read enclave's instance (its GPU node report's info.instance_id); null when the report names none. A listed entry with this
     * instance_id is the read enclave itself (1.1.2, iOS readInstanceID): its own boot line, never "another enclave".
     */
    val readInstanceID: String? get() = readInstanceNames.first

    /**
     * The read report's id as its boot log replays against the report's own node quote (the `gpuIntelQuote` DCAP checks), as a listed entry's does, and its
     * unsigned info.instance_id (1.1.2, iOS: never the unsigned field alone).
     */
    //
    // ONCE PER RECORD (android-only, the send glide 2026-12-07): the replay parses the report's node quote, reads its boot log and
    // hashes every event, and it was a computed property, so each read replayed it. The verdict, its reason and the trust snapshot
    // read it on the main thread after every change of the session — 24 replays per snapshot of the gpu04 record, during a near.ai
    // send's glide (SendGlideJankTest, active arm: 500-750 ms main-thread stalls). Its only inputs are [gpuNodeReport], an immutable
    // JsonObject in a val of this immutable record, so it is the same answer every time: kept with the record (a copy is a new record
    // and replays for itself). Not [preview]'s rule ("computed, never by lazy"): that one reads the clock; this reads nothing else.
    private val readInstanceNames: Pair<String?, String?> by lazy {
        val report = gpuNodeReport ?: return@lazy null to null
        val info = report["info"] as? kotlinx.serialization.json.JsonObject
        val quote = (report["intel_quote"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        // an SEV-SNP node has no boot log: its id is the one HOST_DATA commits to, under AMD's signature only (1.2.2)
        (Rtmr3Replay.instanceID(report, quote) ?: gpuSnp?.instanceId) to named(info?.get("instance_id"))
    }

    /**
     * Whether the guest-OS row may name a recorded release for [hash]. On a TDX record the boot log carries the hash. On an AMD record only a launch measurement
     * AMD's root verified does: the report's own `os_image_hash` field is unsigned.
     */
    fun osImageIsMeasured(hash: String): Boolean {
        if (modelSnp == null && gpuSnp == null) return true
        return launchRecomputed(hash)
    }

    /** AMD's root verified the model's report, and with it that its launch measurement recomputes for the guest image it names. */
    val modelLaunchRecomputed: Boolean get() = modelSnp?.let { it.clean && it.osImageHash != null } == true

    /** A launch measurement AMD's root verified recomputes for [hash]. Never on an Intel record. */
    fun launchRecomputed(hash: String): Boolean {
        val bare = hash.replace("sha256:", "", ignoreCase = true).lowercase()
        return listOfNotNull(modelSnp, gpuSnp).any { it.clean && it.osImageHash == bare }
    }

    /**
     * An SEV-SNP read leg that failed a check (1.2.2): the first of the model leg's and the node leg's. Evidence wherever it is read,
     * except [ModelCandidates.Why.HARDWARE_UNREACHABLE], which is AMD not answering: it blocks all the same (nothing in the report is
     * authenticated), under its own line.
     */
    val snpLegFinding: ModelCandidates.Why? get() = (modelSnp?.takeIf { !it.clean } ?: gpuSnp?.takeIf { !it.clean })?.let { it.why ?: ModelCandidates.Why.QUOTE_INVALID }

    /**
     * The SNP model leg was answered by a guest that is not a listed, clean entry (1.2.2). near.ai balances a host across guests, so the
     * model leg and the node leg may name different ones: each must be one near.ai lists and teemoon verified. The node leg's is
     * [readInstanceUnlisted]. With no list loaded, [modelCandidatesListFailed] holds the send.
     */
    /**
     * Why a listed SEV-SNP entry's check couldn't finish (the line shown to the reader is
     * AMD's line when AMD is the cause): AMD busy, unreachable, a stale revocation list, unusable collateral, a verifier fault. Such an
     * entry has no id ([ModelCandidates.enclaves] names an SNP entry only once AMD's signature covers it), so a leg answered by its guest
     * reads as unlisted; this is the cause to say instead. Display only: the block is unchanged.
     */
    val listUncheckedWhy: ModelCandidates.Why? get() = modelCandidates?.enclaves.orEmpty().firstNotNullOfOrNull { e ->
        (e.result as? ModelCandidates.Result.Mismatch)?.why?.takeIf { e.snp != null && e.snp !is SnpAuth.Verified &&
            ReadEnclaveReason.snpFailure(it).check == FailedCheck.CHECK_UNFINISHED } }

    val snpModelLegUnlisted: Boolean
        get() {
            val leg = modelSnp?.takeIf { it.clean } ?: return false
            val enclaves = modelCandidates?.enclaves?.takeIf { it.isNotEmpty() } ?: return false
            val id = leg.instanceId?.takeIf { it.isNotBlank() } ?: return true
            return enclaves.none { it.instanceID == id && it.result == ModelCandidates.Result.Clean }
        }

    /**
     * Rule A's consistency half on the read legs: a clean SEV-SNP leg must name the key
     * service the list's entries name, none included, and the list must be an SEV-SNP one. The legs hold the same key as the listed
     * entries, so a `key_provider_id` on a leg and not on the list (or the reverse, or another id, or a TDX list) is the key named
     * under two key services. The model leg and the node leg are held to each other too. With no list loaded,
     * [modelCandidatesListFailed] holds the send.
     */
    val snpLegKeyServiceDiffers: Boolean
        get() {
            val legs = listOfNotNull(modelSnp, gpuSnp).filter { it.clean }
            if (legs.isEmpty()) return false
            if (legs.map { it.keyProviderId }.toSet().size > 1) return true
            val first = modelCandidates?.enclaves?.firstOrNull() ?: return false
            return legs.any { !ModelCandidates.sameKeyServiceAsList(first, it.keyProviderId) }
        }

    /** An SEV-SNP read leg failed, names an unlisted guest or names another key service than the list: hard wherever it is read, as [candidatesBroken] is. */
    val snpLegBroken: Boolean get() = snpLegFinding != null || snpModelLegUnlisted || snpLegKeyServiceDiffers

    /**
     * [snpLegBroken]'s line: the read enclave's own. The key-service one reads iOS's mapping ([ListedEnclaveReason.keyService], the
     * wording) over the clean legs and the list's entries: every one naming a key service with the ids differing
     * (between the legs, or a leg against the list) is [ListedEnclaveReason.OTHER_KEY_SERVICE]; one named on only some of them, or an SNP
     * leg beside a TDX list, is [ListedEnclaveReason.KEY_SERVICE_REPORTS_DISAGREE]. Display only: the block is unchanged.
     */
    val snpLegReason: String? get() = snpLegFailure?.line

    /** [snpLegReason] with its failed check's kind, typed where the line is chosen. */
    val snpLegFailure: CheckFailure?
        get() {
            snpLegFinding?.let { return ReadEnclaveReason.snpFailure(it) }
            // an unlisted leg because a listed entry's check couldn't finish says that cause: display only
            if (snpModelLegUnlisted) return listUncheckedWhy?.let(ReadEnclaveReason::snpFailure) ?: CheckFailure(FailedCheck.NOT_LISTED, ReadEnclaveReason.NOT_LISTED)
            if (!snpLegKeyServiceDiffers) return null
            val legs = listOfNotNull(modelSnp, gpuSnp).filter { it.clean }.map { ListedEnclaveReason.KeyServiceReport(true, it.keyProviderId != null, it.keyProviderId) }
            return CheckFailure(FailedCheck.LISTED_ENCLAVE, ListedEnclaveReason.keyService(legs + keyServiceListed.map(ListedEnclaveReason::report)))
        }

    /** The listed entries a key-service comparison reads: those clean, or unlike the first on the key service alone ([ModelCandidates.sameKeyService]). */
    private val keyServiceListed: List<ModelCandidates.Enclave>
        get() = ModelCandidates.instances(modelCandidates?.enclaves.orEmpty()).filter {
            it.result == ModelCandidates.Result.Clean || it.result == ModelCandidates.Result.Mismatch(ModelCandidates.Why.KEY_PROVIDER_DIFFERS)
        }

    /**
     * The key service this record's list names: whether its entries are AMD guests, and the ids the first one names ([ModelCandidates.sameKeyService]
     * holds the others to it). A turn's later round moves to a record that replaced its own only when this is the same (docs/SDK_ADOPTION.md).
     */
    val keyService: Triple<Boolean, String?, String?>?
        get() = modelCandidates?.enclaves?.firstOrNull()?.let { Triple(it.snp != null, it.keyProviderID, it.mrKMS) }

    /**
     * The stated limit of rule A (1.2.2): the model is served from AMD SEV-SNP guests that passed every check and whose signed launch
     * names no key service, so teemoon can't say which one gave them the key. Display only: no gate reads it. False while anything of
     * the list or the legs is not clean, and for a fleet that names its key service.
     */
    val keyServiceUnnamed: Boolean
        get() {
            val enclaves = modelCandidates?.enclaves.orEmpty()
            val legs = listOfNotNull(modelSnp, gpuSnp)
            if (enclaves.none { it.snp != null } && legs.isEmpty()) return false
            if (candidatesBroken || snpLegBroken) return false
            return enclaves.all { it.snp != null && it.keyProviderID == null } && legs.all { it.clean && it.keyProviderId == null }
        }

    /** A non-blank id string, else null: an empty or blank id names no one. */
    private fun named(v: kotlinx.serialization.json.JsonElement?): String? =
        (v as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

    /** Whether a listed entry is the read enclave's own. An entry with no instance_id parses to "": never anyone's (1.1.2, iOS). */
    fun isReadInstance(listedID: String): Boolean {
        val id = readInstanceID ?: return false
        return listedID.isNotBlank() && listedID == id
    }

    /** Whether [entry] is the read enclave's, by its instance or, where its check failed and left it none, by its quote. Display only. */
    internal fun isReadEntry(entry: ModelCandidates.Enclave): Boolean = isReadInstance(entry.instanceID) ||
        entry.quoteHex?.takeIf { it.isNotEmpty() }?.let { it.equals(modelIntelQuote, ignoreCase = true) || it.equals(gpuIntelQuote, ignoreCase = true) } == true

    /**
     * The SDK seals only to a listed entry that passed (nearai/inference-sdk 9cc67f72 inference.rs:1025-1038): a read enclave near.ai doesn't list is
     * evidence, and so is a read report that names none (fail closed). No list: listFailed gates (1.1.2, iOS).
     * No report at all is [readReportUnreached], an outage: never fold it in here (iOS).
     */
    val readInstanceUnlisted: Boolean
        get() {
            val enclaves = modelCandidates?.enclaves?.takeIf { it.isNotEmpty() } ?: return false
            if (gpuNodeReport == null) return false
            val id = readInstanceID ?: return true
            return enclaves.none { isReadInstance(it.instanceID) }
        }

    /**
     * The direct GPU-node leg gave no report beside a loaded list: nothing names the read enclave. No send, but retryable, never evidence
     * (ConfidentialSession.readNodeUnreachedAsks; iOS).
     */
    val readReportUnreached: Boolean
        get() {
            if (modelCandidates?.enclaves.isNullOrEmpty()) return false
            return gpuNodeReport == null
        }

    /** The read report's unsigned info.instance_id names another instance than its boot log: evidence, the boot-log line. */
    val readInstanceIDContradicted: Boolean
        get() { val (replayed, claimed) = readInstanceNames; return replayed != null && claimed != null && claimed != replayed }
    /** The read enclave isn't one near.ai lists, or its report names another instance than its boot log: evidence. */
    val readInstanceBroken: Boolean get() = readInstanceUnlisted || readInstanceIDContradicted

    /** The read enclave is one near.ai lists, also where its entry's boot log failed and left it no name. Display only: the gate reads [readInstanceBroken]. */
    internal val readInstanceStands: Boolean
        get() = !readInstanceIDContradicted && (!readInstanceUnlisted || modelCandidates?.enclaves.orEmpty().any(::isReadEntry))

    /** C3a: a listed enclave failed a check. Evidence wherever it is read. (The listed enclaves only: see [ModelCandidates].) */
    val candidatesBroken: Boolean get() = ModelCandidates.instances(modelCandidates?.enclaves ?: emptyList()).any { it.result != ModelCandidates.Result.Clean }

    /** The worst listed enclave's reason. Never the read enclave's lines: the reader must learn it was another enclave (iOS). */
    val candidatesReason: String?
        get() {
            val worst = ModelCandidates.instances(modelCandidates?.enclaves ?: emptyList()).firstOrNull { it.result != ModelCandidates.Result.Clean } ?: return null
            val bad = worst.result as? ModelCandidates.Result.Mismatch ?: return null
            // An AMD verdict is said in AMD's words wherever the entry sits, never "intel dcap" (1.2.2)
            if (worst.snp != null) when (bad.why) {
                ModelCandidates.Why.QUOTE_INVALID, ModelCandidates.Why.QUOTE_POLICY -> return ListedEnclaveReason.AMD_REPORT_FAILED
                ModelCandidates.Why.UNKNOWN_CPU -> return ListedEnclaveReason.AMD_UNKNOWN_CPU
                ModelCandidates.Why.LOCAL_FAULT -> return ListedEnclaveReason.AMD_LOCAL_FAULT
                ModelCandidates.Why.ENGINE_UNAVAILABLE -> return ListedEnclaveReason.ENGINE_UNAVAILABLE
                ModelCandidates.Why.REVOCATION_UNCHECKED -> return ListedEnclaveReason.AMD_CRL_STALE
                ModelCandidates.Why.COLLATERAL_UNUSABLE -> return ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE
                ModelCandidates.Why.HARDWARE_BUSY -> return ListedEnclaveReason.AMD_BUSY
                else -> Unit
            }
            // Intel's couldn't-checks, in Intel's words: the Whys are shared with AMD's (2026-12-22)
            worst.check?.dcap?.verification?.let { v -> RecordDcapVerification(listed = listOf(v)).couldntCheckLine?.let { return it } }
            // The read enclave's own entry failing its boot-log replay: the read enclave's line; elsewhere the reader must learn it was another enclave
            if (isReadInstance(worst.instanceID)) ReadEnclaveReason.entry(bad.why)?.let { return it }
            return when (bad.why) {
                ModelCandidates.Why.KEY_DIFFERS -> ListedEnclaveReason.OTHER_KEY
                // which key-service line, read over the whole list (iOS's mapping, ing): only some entries
                // naming one, or TDX and SNP entries mixed, is the reports' line; every entry naming one with two ids, or a TDX list, the list's
                ModelCandidates.Why.KEY_PROVIDER_DIFFERS -> ListedEnclaveReason.keyService(keyServiceListed.map(ListedEnclaveReason::report))
                ModelCandidates.Why.BOOT_LOG -> ListedEnclaveReason.BOOT_LOG
                ModelCandidates.Why.NO_QUOTE -> ListedEnclaveReason.NO_TDX_QUOTE
                ModelCandidates.Why.HARDWARE_UNREACHABLE -> ListedEnclaveReason.AMD_UNREACHABLE
                ModelCandidates.Why.UNKNOWN_CPU -> ListedEnclaveReason.AMD_UNKNOWN_CPU
                ModelCandidates.Why.LOCAL_FAULT -> ListedEnclaveReason.AMD_LOCAL_FAULT
                ModelCandidates.Why.ENGINE_UNAVAILABLE -> ListedEnclaveReason.ENGINE_UNAVAILABLE
                ModelCandidates.Why.REVOCATION_UNCHECKED -> ListedEnclaveReason.AMD_CRL_STALE
                ModelCandidates.Why.COLLATERAL_UNUSABLE -> ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE
                ModelCandidates.Why.HARDWARE_BUSY -> ListedEnclaveReason.AMD_BUSY
                else -> ListedEnclaveReason.ENCLAVE_FAILED
            }
        }

    /**
     * Whether the E2EE Ed25519 key is cryptographically bound to the model TEE's TDX quote: the key is in the first
     * 32 bytes of report_data AND the quote verified. A key in a quote that didn't verify is not bound (T6,
     * trust-quote-failed; iOS e2eeKeyBoundToModelTEE with its T6 change).
     */
    val e2eeKeyBoundToModelTEE: Boolean?
        get() {
            val inReportData = e2eeKeyInModelReportData ?: return null
            return inReportData && modelQuoteVerification?.isVerified == true
        }

    /**
     * The model leg answered with a key and no Intel TDX quote beside it (1.2.2): nothing to check, so the key's step is not "checking".
     * Display only: no gate reads it (the gates block on the key being unbound, as before).
     */
    val modelQuoteAbsent: Boolean get() = sealedKey != null && modelIntelQuote.isNullOrEmpty() && modelQuoteVerification == null

    val encryption: NearEncryption? get() = sealedKey?.encryption

    val sealedMachine: String? get() = sealedKey?.let { key -> modelCandidates?.enclaves?.firstOrNull { it.sealedKey == key }?.instanceID?.takeIf { it.isNotEmpty() } }

    /** Only that the key bytes appear in the model quote's report_data, whether or not the quote verified. */
    val e2eeKeyInModelReportData: Boolean?
        get() {
            val mqv = modelQuoteVerification ?: return null
            val key = sealedKey ?: return null
            val reportData = mqv.measurements.reportData
            if (key.encryption == NearEncryption.POST_QUANTUM) return modelKeyReportData?.contentEquals(reportData) == true
            if (key.id.length != 64) return null
            if (reportData.size < 32) return false
            return reportData.copyOfRange(0, 32).toHex() == key.id
        }

    /**
     * Whether the code the gateway enclave actually booted matches the manifest
     * we were shown — i.e. the "running code" binding.
     *
     * Two links, both required:
     *  1. `SHA256(app_compose) == compose_hash` — the displayed manifest hashes
     *     to the reported compose hash (manifest integrity).
     *  2. `mr_config == "01" ‖ compose_hash` — the gateway quote's MRCONFIGID
     *     register commits to that hash, proving the enclave booted *this*
     *     manifest and not a substituted one (dstack tags MRCONFIGID with a
     *     leading `01` version byte; near.ai's own verifier checks the same).
     *
     * null when the inputs aren't present. This binding is only as strong as
     * the quote it reads MRCONFIGID from — full strength requires real DCAP
     * quote verification. It does NOT verify that the manifest's image digests
     * came from near.ai's source — that is the separate provenance check.
     */
    /**
     * The model leg's and the GPU node's quotes each commit to their own app_compose (dstack MRCONFIGID; S37 B3, iOS
     * d5e40fee); null when neither has a quote and a compose to compare.
     */
    // Once per record, as [readInstanceNames] (2026-12-23): both hash whole composes and are read many times at every change of the session,
    // on the main thread. Their inputs are immutable values of this record; [warmReads] asks them off that thread before it is adopted.
    val modelNodesBootedTheirCompose: Boolean? by lazy {
            fun binds(qv: TdxVerificationResult?, manifest: String?): Boolean? {
                if (qv == null || manifest.isNullOrEmpty()) return null
                return QuoteChecks.mrConfigCommits(qv.measurements.mrConfigId, sha256Hex(manifest))
            }
            val legs = listOfNotNull(binds(modelQuoteVerification, modelComposeManifest), binds(gpuQuoteVerification, gpuNodeComposeManifest))
            if (legs.isEmpty()) null else legs.all { it }
        }

    val codeIdentityVerified: Boolean? by lazy {
            // every model-node quote commits to the compose it served (S37 B3): never drop the model nodes from this
            if (modelNodesBootedTheirCompose == false) return@lazy false
            val manifest = composeManifest?.takeIf { it.isNotEmpty() } ?: return@lazy null
            if (composeHash.isEmpty()) return@lazy null
            val qv = quoteVerification ?: return@lazy null
            val computed = sha256Hex(manifest)
            if (computed != composeHash.lowercase()) return@lazy false
            QuoteChecks.mrConfigCommits(qv.measurements.mrConfigId, composeHash)
        }

    internal val modelKeyUsable: Boolean by lazy {
        when (sealedKey?.encryption) {
            NearEncryption.TODAY -> sealedKey.id.hexToBytesOrNull()?.let(E2EEPeer::keyUsable) == true
            NearEncryption.POST_QUANTUM -> true
            null -> false
        }
    }

    /** The answers above, asked ahead: the session does so off the main thread before it adopts this record. */
    internal fun warmReads() { codeIdentityVerified; modelKeyUsable; readInstanceID }

    /**
     * Whether every fetched quote echoes the nonce teemoon sent with its
     * attestation request in report_data[32..64] — proving the quote was
     * generated for THIS request, not replayed from an earlier one.
     *
     * false if any checkable pair mismatches; true if at least one pair checked
     * and none mismatched; null when nothing is checkable.
     */
    val nonceEchoed: Boolean?
        get() {
            val checked = listOfNotNull(
                nonceMatches(gatewayNonce, quoteVerification),
                modelNonceMatches,
                nonceMatches(gpuNonce, gpuQuoteVerification),
            )
            if (checked.isEmpty()) return null
            return checked.all { it }
        }

    /**
     * The expert view's per-machine nonce rows (1.1.2, android leads): the gateway quote echoes this session's gateway nonce; null
     * when there is no gateway quote or nonce to compare. [nonceEchoed] stays the rollup the summary reads.
     */
    val gatewayNonceEchoed: Boolean? get() = nonceMatches(gatewayNonce, quoteVerification)

    private val modelNonceMatches: Boolean?
        get() = if (encryption != NearEncryption.POST_QUANTUM) nonceMatches(modelNonce, modelQuoteVerification)
        else modelQuoteVerification?.takeIf { modelNonce != null }?.let { modelKeyReportData?.contentEquals(it.measurements.reportData) == true }

    /** The model machine's quotes (the model leg's and the GPU node's) each echo their own nonce; null when neither is checkable. */
    val modelNonceEchoed: Boolean?
        get() {
            val checked = listOfNotNull(modelNonceMatches, nonceMatches(gpuNonce, gpuQuoteVerification))
            return if (checked.isEmpty()) null else checked.all { it }
        }

    /**
     * The gateway's half of [codeIdentityVerified] alone: its app_compose hashes to compose_hash, and its quote's MRCONFIGID
     * commits to that hash. null when there is no gateway compose, hash or quote. The model machine's half is
     * [modelNodesBootedTheirCompose]; the expert view shows each on its own machine's row.
     */
    val gatewayBootedItsCompose: Boolean?
        get() {
            val manifest = composeManifest?.takeIf { it.isNotEmpty() } ?: return null
            if (composeHash.isEmpty()) return null
            val qv = quoteVerification ?: return null
            if (sha256Hex(manifest) != composeHash.lowercase()) return false
            return QuoteChecks.mrConfigCommits(qv.measurements.mrConfigId, composeHash)
        }

    /** The model node's manifest, the one its image list is read from, runs a start script beside its Compose file ([StartScript]). */
    val modelStartScript: Boolean get() = StartScript.runsIn(gpuNodeComposeManifest)
    /** The gateway's manifest does. */
    val gatewayStartScript: Boolean get() = StartScript.runsIn(composeManifest)
    /** The start script's row for one machine; null when its manifest has none. It says "attested" only of a manifest a verified quote commits to. */
    fun startScriptRow(model: Boolean): String? {
        if (!(if (model) modelStartScript else gatewayStartScript)) return null
        val quote = if (model) gpuQuoteVerification else quoteVerification
        val manifest = (if (model) gpuNodeComposeManifest else composeManifest).orEmpty()
        return StartScriptCopy.row(attested = quote?.isVerified == true && QuoteChecks.mrConfigCommits(quote.measurements.mrConfigId, sha256Hex(manifest)))
    }

    /** Human-readable GPU model name derived from [gpuArch]. */
    val gpuModelName: String?
        get() = when (val arch = gpuArch?.uppercase()) {
            null -> null
            "HOPPER" -> "NVIDIA H100"
            "AMPERE" -> "NVIDIA A100"
            "ADA" -> "NVIDIA L40S"
            "BLACKWELL" -> "NVIDIA B200"
            else -> "NVIDIA " + arch.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        }

    companion object {
        private fun nonceMatches(nonce: String?, verification: TdxVerificationResult?): Boolean? {
            if (nonce == null || verification == null) return null
            val reportData = verification.measurements.reportData
            if (reportData.size < 64) return false
            return reportData.copyOfRange(32, 64).toHex() == nonce.lowercase()
        }

        internal fun sha256Hex(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).toHex()

        // MARK: - Mock TDX data for previews

        /** A mock verification with the given report_data and verification flags. */
        private fun mockVerification(
            reportData: ByteArray,
            mrConfigId: ByteArray = ByteArray(48),
            signatureValid: Boolean = true,
            certChainValid: Boolean = true,
            certChainError: String? = null,
        ) = TdxVerificationResult(TdxMeasurements.stub(reportData, mrConfigId), signatureValid, certChainValid, certChainError)

        /** Report_data with the signing address in the first 20 bytes, right-padded to 64. */
        private fun reportDataWithAddress(hex: String): ByteArray {
            val data = ByteArray(64)
            hex.removePrefix("0x").hexToBytesOrNull()?.let { it.copyInto(data, 0, 0, minOf(it.size, 32)) }
            return data
        }

        /** The gateway's TLS layout: SHA256(signer ‖ fingerprint), then 32 zero bytes where the nonce goes. */
        private fun reportDataWithTLS(addressHex: String, fingerprintHex: String): ByteArray {
            val addr = addressHex.removePrefix("0x").hexToBytesOrNull() ?: ByteArray(0)
            val fp = fingerprintHex.hexToBytesOrNull() ?: ByteArray(0)
            return java.security.MessageDigest.getInstance("SHA-256").digest(addr + fp) + ByteArray(32)
        }

        /** The preview gateway's certificate key (SPKI SHA-256): bound in its quote, so previews pin and never ask (iOS). */
        const val PREVIEW_GATEWAY_FINGERPRINT = "7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a7a"

        /** The preview with its gateway bound to [fingerprint] instead: a renewed certificate's record (tests, previews). */
        internal fun previewBoundTo(fingerprint: String): AttestationRecord = preview.copy(gatewayTLS = GatewayTLSEvidence(fingerprint, fingerprint),
            quoteVerification = mockVerification(reportDataWithTLS(PREVIEW_SIGNING_ADDRESS, fingerprint), preview.quoteVerification!!.measurements.mrConfigId))

        /** Report_data with a 32-byte key in the first 32 bytes. */
        private fun reportDataWithKey(key: ByteArray): ByteArray {
            val data = ByteArray(64)
            key.copyInto(data, 0, 0, minOf(key.size, 32))
            return data
        }

        private const val PREVIEW_SIGNING_ADDRESS = "0x4a8b3f2e9d1c7a5e2b0f8d3c6e1a4b7f2e9d1c7a"
        private const val NEAR_AI_PRESET_ID = "A0000000-0000-0000-0000-000000000001"

        // MARK: - Preview records
        // Computed, never `by lazy` (1.1.2, iOS): `fetchedAt` is the read's moment, or a fixture read once goes stale after ATTESTATION_MAX_AGE_SECONDS and every later reader sees a different verdict.

        /** Preview record without Ed25519 key — simulates degraded (no E2EE) state. */
        val previewDegraded: AttestationRecord get() = run {
            AttestationRecord(
                composeHash = "3a5b9747bc6731c5de6c6d6740c3c37cc4522a935b1655e2b757d81089df31f0",
                mrtd = "f06dfda6dce1cf904d4e2bab1dc370634cf95cefa2ceb2de2eee127c9382698090d7a4a13e14c536",
                osImageHash = "da9a3d5cc196a1a76d953fb27069be428ddf60a1ce10b0534c3cf968d3053fde",
                modelOSImageHash = "9b69bb1698bacbb6985409a2c272bcb892e09cdcea63d5399c6768b67d3ff677",
                intelQuote = "04020000000000000a0013000000000043414c00000000005c5c9eb4e7ff3b2a",
                composeManifest = null,
                gpuArch = "HOPPER",
                gpuNodeComposeHash = "242a62724303cc32f364da0fc92738706b0078e7587821b7ba3e75488223797b",
                modelFileHash = "ae5fa3a8ee2e826bf2a089dadda7270032dd358b8c2af67844e143951baeee5e",
                signingAddress = PREVIEW_SIGNING_ADDRESS,
                gpuSigningAddress = "0x614bc66ff0407dbb70b9c7ca1f5e983e4a02c921",
                sealedKey = null,
                quoteVerification = mockVerification(reportDataWithAddress(PREVIEW_SIGNING_ADDRESS)),
                gpuQuoteVerification = null,   // GPU unreachable
                modelQuoteVerification = null, // No model attestation without E2EE
                fetchedAt = Instant.now(),
                providerID = NEAR_AI_PRESET_ID,
                model = "zai-org/GLM-5.1-FP8",
            )
        }

        val preview: AttestationRecord get() = run {
            val e2eeKey = ByteArray(32) { 0xAB.toByte() }
            // Manifest, its hash, and the matching MRCONFIGID (0x01 ‖ hash ‖ pad),
            // computed together so the code-identity check binds in previews.
            val manifest = "services:\n  cloud-api:\n    image: nearaidev/cloud-api@sha256:ac8a539ce1ac9ae3ebd0dfcffdba18effaaedfa69685fce220e3b3a35357e326\n  dstack-service-mesh:\n    image: nearaidev/dstack-vpc@sha256:03bd4b222d07059af91fc3d2aa851026cecbecf719ba7423616058272db57b2c\n    ports:\n      - \"443:443\"\n  ingress:\n    image: nearaidev/cvm-ingress@sha256:2d5d9d4fe317ae6f04fe8a46f61fecfadc14bb75dceca06ae51dc2e9621fc34d"
            val manifestHash = sha256Hex(manifest)
            val mrConfig = ("01$manifestHash").hexToBytes() + ByteArray(15)
            // Model-node OUTER app_compose: production shape — the management
            // harness only (compose-manager, launcher, telemetry). It carries NO
            // plaintext-toucher signals; the engine + E2EE proxy live in the INNER
            // model-layer compose. Planting engine services here would mask the
            // wrong-document bug PlaintextExposure fixed.
            val modelCompose = """
                services:
                  compose-manager:
                    image: nearaidev/compose-manager@sha256:b487f391aabbccddeeff001122334455667788990011223344556677889900aa
                    pid: host
                  launcher:
                    image: nearaidev/compose-manager-launcher@sha256:6e035c8faabbccddeeff001122334455667788990011223344556677889900bb
                  datadog:
                    image: datadog/agent:7.55.0
                    volumes:
                      - /var/run/docker.sock:/var/run/docker.sock:ro
                      - /var/lib/docker/containers:/var/lib/docker/containers:ro
                  otelcol:
                    image: otel/opentelemetry-collector-contrib:0.98.0
                    volumes:
                      - /var/lib/docker/containers:/var/lib/docker/containers:ro
            """.trimIndent()
            AttestationRecord(
                composeHash = manifestHash,
                mrtd = "f06dfda6dce1cf904d4e2bab1dc370634cf95cefa2ceb2de2eee127c9382698090d7a4a13e14c536",
                osImageHash = "da9a3d5cc196a1a76d953fb27069be428ddf60a1ce10b0534c3cf968d3053fde",
                modelOSImageHash = "9b69bb1698bacbb6985409a2c272bcb892e09cdcea63d5399c6768b67d3ff677",
                intelQuote = "04020000000000000a0013000000000043414c00000000005c5c9eb4e7ff3b2a",
                composeManifest = manifest,
                gpuArch = "HOPPER",
                gpuNodeComposeHash = "242a62724303cc32f364da0fc92738706b0078e7587821b7ba3e75488223797b",
                gpuNodeComposeManifest = modelCompose,
                modelFileHash = "ae5fa3a8ee2e826bf2a089dadda7270032dd358b8c2af67844e143951baeee5e",
                modelComposePath = "prod/GLM-5.1-SGL-AWQ-TP4.yaml",
                modelComposeCommit = "c545c95545dba47d8bea293aaae317089ea52f4d",
                modelComposeTag = "v0.0.296",
                modelDeployedAt = "2026-07-16T22:16:29.773189510+00:00",
                modelPreviouslyDeployedAt = "2026-07-12T09:41:03.000000000+00:00",
                signingAddress = PREVIEW_SIGNING_ADDRESS,
                gpuSigningAddress = "0x614bc66ff0407dbb70b9c7ca1f5e983e4a02c921",
                sealedKey = NearSealedKey.today(e2eeKey),
                quoteVerification = mockVerification(reportDataWithTLS(PREVIEW_SIGNING_ADDRESS, PREVIEW_GATEWAY_FINGERPRINT), mrConfig),
                gpuQuoteVerification = null,  // GPU unreachable — shows as gray dash
                modelQuoteVerification = mockVerification(reportDataWithKey(e2eeKey)),
                fetchedAt = Instant.now(),
                providerID = NEAR_AI_PRESET_ID,
                model = "zai-org/GLM-5.1-FP8",
                gatewayTLS = GatewayTLSEvidence(fingerprint = PREVIEW_GATEWAY_FINGERPRINT, peerSPKI = PREVIEW_GATEWAY_FINGERPRINT),
            )
        }
    }
}

/** The GPU node's compose-manager quote, when its report carries the action log's attestation. */
val AttestationRecord.managerQuote: String?
    get() = ((gpuNodeReport?.get("compose_manager_attestation") as? kotlinx.serialization.json.JsonObject)?.get("quote") as? kotlinx.serialization.json.JsonPrimitive)?.content

/**
 * Why the direct GPU-node leg gave no report (iOS port pending (1.2.2)). Before it every failure read as unreachable, so a
 * node that answered 401/403, or served another model on every try, looked like an outage. The kind is the LAST try's: a 4xx is final
 * at once (it cannot pass on a retry), a transport error, a 5xx and an undecodable body are retried and end as unreachable, and a node
 * serving another model is retried (the load balancer re-rolls) and ends as misrouted when the last try still was.
 */
sealed interface GpuLegFailure {
    data object Unreachable : GpuLegFailure
    data class Rejected(val status: Int) : GpuLegFailure
    data object Misrouted : GpuLegFailure
}
