package ai.teemoon.confidential

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest

// Kit sendgate 0.9.11 (round 4): `count`, a notBound log that names more files than the pair cap.
// Kit sendgate 0.9.10 (backlog #108 round 3): `build` for the refresh rows of `unboundCases` (a log naming other files, the bound live log, fetches held).
// Backlog #108, kit sendgate 0.9.9 `unboundRunningRule`: the evidence of an `unbound/` vector, for the tests of :confidential and :app.
// Android's counterpart of iOS teemoonTests/UnboundRunningGateTests.swift (the iOS repo, an earlier commit), written from handoff/108-android.md:
// the Swift file was not read here.
//
// The kit's rule for a platform's test: the binding and the fetched bytes go through the real scope builder, never past it. So nothing here
// makes a NearTrustScope. It makes the two things the session is handed in production — the read enclave's report and what a fetch of
// raw.githubusercontent.com answers — and [run] has the session do the rest: its own DCAP step, its own compose-file pass
// (ConfidentialSession.verifyComposeFiles through ProvenanceService) and NearTrustScope.from(). No request leaves the JVM: the fetcher is [http].
// :app's unit tests hand the same answers over with [plant] (their JVM can't always load ProvenanceService); the scope is from()'s there too.
class UnboundRunningEvidence private constructor(
    /** The read enclave's GPU-node report: the live glm-5.3-flash capture, its compose-manager attestation as the vector's `binding` says. */
    val report: JsonObject,
    val nonce: String,
    val nodeQuote: String,
    /** The compose manager quote's DCAP verdict: none (there is no quote to check) for notBound, couldn't-check for unchecked. */
    val manager: DcapVerification?,
    /** The vector's `running`, null when it has none (`unbound/log-alone`). */
    val running: String?,
    private val answer: (url: String) -> ProvenanceResponse,
    /**
     * Kit 0.9.10 (`after: pending`, `landsAfterSend`): while this is not completed no fetch answers, so the comparison is still out; complete
     * it and the answers land. Null: every fetch answers at once.
     */
    val hold: CompletableDeferred<Unit>? = null,
    /** [hold] holds only from this request on (0: every one): the files before it answer, the rest are still out (the publish window, audit L2). */
    private val holdFrom: Int = 0,
) {
    /** Every URL the session asked for, in order. */
    val asked: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
    val http = ProvenanceHttp { url, _ -> asked += url; if (asked.size > holdFrom) hold?.await(); answer(url) }
    /**
     * The fetcher the session's compose pass reaches while [run] has it installed: [http] behind the real ProvenanceService, its own empty
     * cache. Lazy: :app's unit tests build this evidence for [plant] and must not load ProvenanceService (see [plant]).
     */
    val service: ProvenanceService by lazy { ProvenanceService(http = http, io = Dispatchers.Unconfined) }

    /** [record] with this evidence's read report on it. */
    fun on(record: AttestationRecord): AttestationRecord = record.copy(gpuNodeReport = report, gpuNonce = nonce, gpuIntelQuote = nodeQuote)

    /**
     * The session's own pass over [record] (already [on] it): `verifyDcap` answers through the session's Services seam ([Seam]), then the
     * compose files are fetched from [http]. Both run on the caller's thread (the session's scope must be unconfined), so the gate can be read
     * when this returns. ProvenanceService.default is put back, unless the fetches are held ([hold]): the pass is still out then and asks
     * [service] for its next file when released, so the caller puts the default back once it is done with the session.
     */
    fun run(session: ConfidentialSession, seam: Seam, record: AttestationRecord, dcap: RecordDcapVerification) {
        val before = ProvenanceService.default
        ProvenanceService.default = service
        try {
            seam.answer = dcap.copy(gpu = dcap.gpu ?: dcap.model, manager = manager)
            session.attestation = record
            session.verifyDcap(record)
        } finally { if (hold == null) ProvenanceService.default = before }
    }

    /**
     * For :app's unit tests only, where [run] can't be used: after a Paparazzi test has run in the JVM, OkHttp picks its Android platform and
     * ProvenanceService's class can no longer be loaded (its companion builds the real client; NoClassDefFoundError, conscrypt). The same
     * answers are written where the session's compose pass writes them ([ConfidentialSession.composeFileFetches]), in the pass's two stages
     * (the whole files, then the pairs the log names once their names are read), with ProvenanceService.fetchComposeFile's outcomes: 200 is the
     * body's digest and service names, 404 not found, anything else failed. The scope is still NearTrustScope.from()'s, read off the session;
     * what this skips is the session's own fetch loop, which :confidential's UnboundRunningGateTest drives through [run].
     */
    fun plant(session: ConfidentialSession, record: AttestationRecord, dcap: RecordDcapVerification) {
        session.attestation = record
        session.dcapVerification = dcap.copy(gpu = dcap.gpu ?: dcap.model, manager = manager)
        repeat(2) {
            val scope = session.nearScope ?: return
            val keys = scope.wholeFileSources.map { it.commit to it.file } + ComposeFiles.toFetch(scope.comparedRunning)
            val held = session.composeFileFetches
            session.composeFileFetches = held + keys.distinct().filter { it !in held }.associateWith { (commit, file) ->
                val url = ComposeFiles.url(commit, file)
                asked += url
                val r = answer(url)
                when (r.status) {
                    200 -> ComposeFileFetch.Digest(sha256Hex(r.body), DeployLog.serviceNames(String(r.body, Charsets.UTF_8)))
                    404 -> ComposeFileFetch.NotFound
                    else -> ComposeFileFetch.Failed
                }
            }
        }
    }

    /** The DCAP answer for a session built before its evidence is known: pass [verifyDcap] as ConfidentialSession.Services.verifyDcap. */
    class Seam {
        var answer: RecordDcapVerification? = null
        /** Kit 0.9.10 `binding: inFlight`: while set and not completed Intel has not answered, so the read scope's verdict is still out. */
        var hold: CompletableDeferred<Unit>? = null
        val verifyDcap: suspend (AttestationRecord) -> RecordDcapVerification = { hold?.await(); answer ?: error("no DCAP answer was set for this session") }
    }

    companion object {
        /** Is [change] one this evidence builds: a `binding` of notBound, or of unchecked beside a `running` outcome (0.9.9)? */
        fun covers(change: Map<String, String>): Boolean =
            change["binding"] == "notBound" || (change["binding"] == "unchecked" && "running" in change)

        /** The evidence for a vector's `binding` and `running`; null when [covers] is false. */
        fun of(change: Map<String, String>): UnboundRunningEvidence? = if (covers(change)) build(change) else null

        /**
         * The evidence for a `binding` (notBound, unchecked, and for the 0.9.10 refresh rows bound: the live log with its quote and Intel's
         * verdict) and a `running`. [firstFile]: where a notBound log's files start, so a refreshed record can name other files than the one
         * before it. [hold]: see the property. [count]: how many files a notBound log names (default: one, eleven for `notFetched`).
         */
        fun build(change: Map<String, String>, firstFile: Int = 0, hold: CompletableDeferred<Unit>? = null, count: Int? = null, holdFrom: Int = 0,
                  otherBytesFor: Set<Int> = emptySet()): UnboundRunningEvidence {
            val live = resource("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
            val nonce = resource("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
            val nodeQuote = live.getValue("intel_quote").jsonPrimitive.content
            val cm = live.getValue("compose_manager_attestation").jsonObject
            val running = change["running"]
            fun with(cm: JsonObject) = JsonObject(live + ("compose_manager_attestation" to cm))
            if (change["binding"] == "unchecked" || change["binding"] == "bound") {
                // the live log and its quote, Intel unreachable for the compose manager's quote (unchecked) or answering as for the node's
                // (bound); every file answers 200 with other bytes. The live files' own bytes are not in this repo, so only a mismatch, or a
                // comparison still out ([hold]), is built on this log.
                check(running == "mismatch" || hold != null) { "binding ${change["binding"]} beside running $running needs its fetcher here" }
                val manager = if (change["binding"] == "bound") DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "") else DcapVerification.Unchecked("collateral: pcs unreachable")
                return UnboundRunningEvidence(live, nonce, nodeQuote, manager, running, { ok(OTHER_BYTES) }, hold)
            }
            // notBound: actions and no quote. Nothing signs this log, so it is written here: one whole-file compose_up per file, each
            // pinning the hash of the bytes [body] gives for it.
            // [count] (kit 0.9.11 `after: notNamedPastCap | notFetched`): how many files a notBound log names. The newest ComposeFiles.CAP are
            // fetched; the oldest, [firstFile] itself, is past the cap when there are more.
            val files = count ?: if (running == null) 0 else if (running == "notFetched") ComposeFiles.CAP + 1 else 1
            val actions = JsonArray(List(files) { n ->
                val i = firstFile + n
                buildJsonObject {
                    put("timestamp", JsonPrimitive("2026-12-16T00:00:%02dZ".format(i)))
                    put("action", JsonPrimitive("compose_up")); put("tag", JsonPrimitive("v0.0.$i"))
                    put("commit", JsonPrimitive(commit(i))); put("file", JsonPrimitive(file(i)))
                    put("file_sha256", JsonPrimitive(sha256Hex(body(i))))
                }
            })
            val unbound = JsonObject(cm - "quote" - "actions_hash" + ("actions" to actions))
            val byUrl = (firstFile until firstFile + files).associate { ComposeFiles.url(commit(it), file(it)) to it }
            val answer: (String) -> ProvenanceResponse = { url ->
                val i = byUrl[url] ?: error("a file the log doesn't name was asked for: $url")
                // [otherBytesFor]: these files answer other bytes than their pin whatever `running` says (one mismatch among files that match)
                if (i in otherBytesFor) ok(OTHER_BYTES) else when (running) {
                    "verified" -> ok(body(i))
                    "mismatch" -> ok(OTHER_BYTES)
                    "inconclusive" -> ProvenanceResponse(503, emptyMap(), ByteArray(0))
                    "unpublished", "notFetched" -> ProvenanceResponse(404, emptyMap(), ByteArray(0))
                    else -> error("unknown running $running")
                }
            }
            return UnboundRunningEvidence(with(unbound), nonce, nodeQuote, manager = null, running = running, answer = answer, hold = hold, holdFrom = holdFrom)
        }

        private val OTHER_BYTES = "services:\n  not-what-the-log-pins:\n    image: other\n".toByteArray()
        private fun ok(bytes: ByteArray) = ProvenanceResponse(200, emptyMap(), bytes)
        private fun commit(i: Int) = "%040x".format(0xabc0 + i)
        private fun file(i: Int) = "prod/unbound-$i.yaml"
        private fun body(i: Int) = "services:\n  proxy-$i:\n    image: nearaidev/vllm-proxy\n".toByteArray()
        private fun sha256Hex(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

        /** confidential's trust fixtures: on the classpath in :confidential's tests, read from the module's folder in :app's. */
        private fun resource(name: String): JsonObject {
            val text = UnboundRunningEvidence::class.java.getResource("/fixtures/nearai-trust/$name")?.readText()
                ?: File("../confidential/src/test/resources/fixtures/nearai-trust/$name").readText()
            return Json.parseToJsonElement(text).jsonObject
        }
    }
}
