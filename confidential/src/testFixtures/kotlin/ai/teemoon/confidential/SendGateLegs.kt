// conformance/sendgate-legs.json (the iPhone's, byte for byte): each check of a send times each way it can end, on a first check and a later one. Every row's SDK error goes
// through the app's own mapping, onto a session whose every other check passed. The gate is asked in this module's tests, the question on screen in the app's.
package ai.teemoon.confidential

import ai.teemoon.nearai.AttestationReport
import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.NearAIException
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

object SendGateLegs {
    class Row(private val o: JsonObject, /** The SDK's own error, for a row that is not the table's ([ended]). */ private val given: NearAIException? = null, internal val attached: Boolean = false) {
        private fun s(k: String) = o.getValue(k).jsonPrimitive.content
        val leg get() = s("leg"); val gate get() = s("gate"); val outcome get() = s("outcome"); val check get() = s("check")
        val kept get() = s("kept") == "true"; val offersSend get() = s("offersSend") == "true"; val evidence get() = s("evidence") == "true"
        val name get() = "$leg, $outcome, $check"
        /** What the SDK throws; null for a pass. */
        val error: NearAIException? get() = given ?: o.getValue("error").takeIf { it != JsonNull }?.jsonObject?.let { e ->
            NearAIException(ErrorCode(e.getValue("code").jsonPrimitive.content), e.getValue("details").jsonObject.mapValues { (_, v) -> v.jsonPrimitive.let { if (it.isString) it.content else it.longOrNull ?: it.content } })
        }
        /** Null: the check itself passed, with a kept copy or without. */
        val failure: NearAIException? get() = if (kept) null else error
    }

    private val table: JsonObject by lazy { Json.parseToJsonElement(SendGateLegs::class.java.getResourceAsStream("/fixtures/sendgate-legs.json")!!.reader().readText()).jsonObject }
    val rows: List<Row> by lazy { table.getValue("rows").jsonArray.map { Row(it.jsonObject) } }

    /** [leg] ended on [error], whatever its code. [attached]: the AMD report brings its certificates. */
    fun ended(leg: String, error: NearAIException, attached: Boolean = false) = Row(JsonObject(mapOf("leg" to JsonPrimitive(leg), "kept" to JsonPrimitive("false"))), error, attached)

    /** One check refused beside another that ended [other]'s way. */
    class Pair(val refused: Row, val other: Row) { val name get() = "${refused.leg} refused, ${other.leg} ${other.outcome}" }
    val together: List<Pair> by lazy { table.getValue("together").jsonArray.map { it.jsonObject }.map { p ->
        fun s(k: String) = p.getValue(k).jsonPrimitive.content
        fun row(leg: String, outcome: String) = rows.first { it.leg == leg && it.outcome == outcome && it.check == "first" }
        Pair(row(s("refused"), "refused"), row(s("other"), s("outcome")))
    } }
    /** The question while near.ai is asked again and no record is here: its title, message and buttons. */
    val noRecordYet: Triple<String, String, List<String>> by lazy { table.getValue("question").jsonArray.map { it.jsonObject }.single { it.getValue("end").jsonPrimitive.content == "asked again, no record yet" }.let { row ->
        Triple(row.getValue("title").jsonPrimitive.content, row.getValue("message").jsonPrimitive.content, row.getValue("buttons").jsonArray.map { it.jsonPrimitive.content }) } }
    /** How the still-checking question ends when the checks do: `closes`, `says the block`, `stays`; and what it says with no record ([noRecordYet]). */
    val question: Map<String, String> by lazy { table.getValue("question").jsonArray.map { it.jsonObject }.associate { it.getValue("end").jsonPrimitive.content to it.getValue("question").jsonPrimitive.content } }

    /** An Intel guest's: only that there is one is read here. */
    private val report = AttestationReport()
    private val good = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    /** The enclave that answers: a recorded one, the first of the two listed. */
    private val read: JsonObject by lazy { Live20261222.directs.first { !it.json["intel_quote"]?.jsonPrimitive?.content.isNullOrEmpty() }.json }
    private val readID: String by lazy { Rtmr3Replay.instanceID(read["info"]?.jsonObject, read.getValue("intel_quote").jsonPrimitive.content)!! }

    /** A list of Intel guests as near.ai served it: the listed enclaves' own reports, whose boot records and action logs are read. */
    private val live: Live20261222.Answer by lazy { Live20261222.lists.first { l -> l.list.all { !it["intel_quote"]?.jsonPrimitive?.content.isNullOrEmpty() } } }

    /** Three listed enclaves, the last two with an answer of the SDK's when a row gives them one. */
    private fun AttestationRecord.listing(checks: List<ReportCheck?>): AttestationRecord = copy(modelCandidates = ModelCandidates.Listed(checks.mapIndexed { i, check ->
        ModelCandidates.Enclave(if (i == 0) readID else "ab".repeat(19) + "0$i", "c", "a", null, null, check?.why?.let { ModelCandidates.Result.Mismatch(it) } ?: ModelCandidates.Result.Clean, quoteHex = live.list[i % live.list.size].getValue("intel_quote").jsonPrimitive.content, nvidiaPayload = payload(i), report = live.list[i % live.list.size], snp = check?.snp, check = check)
    }, live.nonce), modelCandidatesListFailed = false, gpuNodeReport = read)

    private fun payload(i: Int) = "{\"m\":$i}"
    private const val NODE_QUOTE = "aa01"
    private const val NODE = "node.example"

    /** A session on which every check passed but [rows]', which ended as they say. */
    fun session(vararg rows: Row): ConfidentialSession {
        val log = NearFailureLog(); var unlisted = false
        var record = AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now(), nvidiaPayload = payload(0), gpuIntelQuote = NODE_QUOTE, gpuNodeHost = NODE)
        val place = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        var dcap = RecordDcapVerification(gateway = good, model = good)
        var gpu: NrasVerification = NrasVerification.Verified; var tls: TlsAttestation = TlsAttestation.Verified
        var scope = NearTrustScope(DeployLogBinding.Bound, BootLogReplay.Matches, null, emptyList(), LauncherIndex.NotChecked)
        val listed = arrayOfNulls<ReportCheck>(3)
        for (row in rows) {
            val e = row.failure
            fun quote(leg: NearSdk.Leg): ReportCheck? = e?.let { NearReports.failed(it, report, leg) }
            // a quote checked by itself
            val alone = e?.let { NearSdkTdx.refused(it, ByteArray(0), "").verification } ?: good
            fun note(subject: NearFailureLog.Subject, leg: NearSdk.Leg) { if (e != null) log.note(subject, listOf(NearFailure.of(e, leg))) }
            // near.ai gave no report, or no list: there is nothing to check, and the log alone has the error
            val request = e != null && row.leg == "listed quote" && (e.code.value.startsWith("api.") || e.code.value.startsWith("input.")) && e.code.value != "api.stale_model_key"
            val fetch = request || e != null && row.leg in setOf("gateway quote", "listed quote") && NearSdk.outcome(e, if (row.leg == "gateway quote") NearSdk.Leg.GATEWAY else NearSdk.Leg.LISTED) in setOf(NearSdk.Outcome.FETCH, NearSdk.Outcome.KEY)
            if (fetch) {
                if (row.leg == "gateway quote") { record = record.copy(gatewayTLS = null); dcap = dcap.copy(gateway = null) }
                if (row.leg == "gateway quote") note(NearFailureLog.Subject.Gateway(place.openAIBaseUrl!!), NearSdk.Leg.GATEWAY)
                else { note(NearFailureLog.Subject.ListOf(place.openAIBaseUrl!!, place.model), NearSdk.Leg.LISTED); unlisted = true; record = record.copy(keyRejected = NearSdk.outcome(e, NearSdk.Leg.LISTED) == NearSdk.Outcome.KEY) }
                continue
            }
            fun gateway() { val check = quote(NearSdk.Leg.GATEWAY); record = record.copy(gatewayCheck = check); dcap = dcap.copy(gateway = check?.dcap?.verification ?: good) }
            fun manager() {
                val a = Live20261222.lists.first { l -> l.list[0]["compose_manager_attestation"] != null && !l.list[0]["intel_quote"]?.jsonPrimitive?.content.isNullOrEmpty() }
                scope = NearTrustScope.fromDcap(a.list[0], a.nonce, a.list[0].getValue("intel_quote").jsonPrimitive.content, good, alone, emptyMap())
            }
            fun probe() { note(NearFailureLog.Subject.Probe(NODE), NearSdk.Leg.HARDWARE); tls = TlsAttestationVerifier.withQuoteCheck(TlsAttestation.Verified, alone) }
            when (row.leg) {
                "gateway quote" -> gateway()
                "listed quote" -> listed[1] = quote(NearSdk.Leg.LISTED)
                "model host's quote" -> { dcap = dcap.copy(gpu = alone); note(NearFailureLog.evidence(NODE_QUOTE), NearSdk.Leg.HARDWARE) }
                "compose manager's quote" -> { manager(); record.copy(gpuNodeReport = read).managerQuote?.let { note(NearFailureLog.evidence(it), NearSdk.Leg.HARDWARE) } }
                "tls probe" -> probe()
                "nvidia" -> { gpu = e?.let { NearSdkNvidia.refused(it).verification } ?: gpu; note(NearFailureLog.Subject.Gpu(payload(0)), NearSdk.Leg.NVIDIA) }
                "amd" -> listed[2] = e?.let { NearSdkAmd.refused(it, row.attached).let { auth -> NearReports.amd(auth, NearSdk.outcome(it, NearSdk.Leg.LISTED), it.code, null, listOf(NearFailure.of(it, NearSdk.Leg.LISTED, auth))) } }
                "every intel quote" -> { gateway(); listed[1] = quote(NearSdk.Leg.LISTED); dcap = dcap.copy(model = quote(NearSdk.Leg.LISTED)?.dcap?.verification ?: good, gpu = alone); manager(); probe() }
                else -> error("unknown leg ${row.leg}")
            }
        }
        if (unlisted) record = record.copy(modelCandidates = null, modelCandidatesListFailed = true, gpuNodeReport = read)
        else { record = record.listing(listed.toList()); dcap = dcap.copy(listed = listed.map { it?.dcap?.verification ?: good }, listedManagers = listed.map { good }) }
        return ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { place }, services = ConfidentialSession.Services(skipLiveAttestation = true, nearFailures = log), sealedModels = SealedModels(InMemorySealedModelStore())).also { s ->
            s.attestation = record; s.lastRequestUsedE2EE = true; s.nearScopeOverride = scope
            s.imageProvenance = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
            s.gpuAttestation = gpu; s.tlsAttestation = tls; s.dcapVerification = dcap
        }
    }
}
