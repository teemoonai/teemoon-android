// The fetch over near.ai's shared SDK (docs/SDK_ADOPTION.md, step 5): what near.ai is asked, by whom the key is seen, and what each answer
// becomes. The answers are recorded ones, decoded and checked by the SDK ([NearKit]). iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.near.inference.ErrorCode
import ai.near.inference.NearAIException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class NearFetchTest {
    init { TestEngine.install() }

    private val clean = ModelCandidates.Result.Clean
    private fun session(record: AttestationRecord): ConfidentialSession = SendGateRuleTest().also { it.offline() }.baselineSession(record.copy(providerID = AttestationRecord.preview.providerID, model = AttestationRecord.preview.model))

    /** Every report verified by the SDK, and the record says what 1.2.1's said of the same answers. */
    @Test fun theRecordedFleetVerifiesAndTheKeyIsTheLists() = runBlocking {
        val near = NearKit.Near(); val r = NearKit.fetch(near)
        // the list may go out after the gateway has verified: then with the key at once, on a connection held to that gateway
        assertTrue("${near.legs()}", near.legs().toSet() in setOf(setOf("gateway", "list"), setOf("gateway", "list+key")))
        assertTrue(near.asks.filter { it.keyed }.all { it.pin.equals(NearKit.gateway.peerSPKI, true) })
        assertNotNull(r.gatewayCheck!!.verified)
        assertEquals(List(3) { clean }, r.modelCandidates!!.enclaves.map { it.result })
        assertTrue(r.modelCandidates.enclaves.all { it.check!!.verified != null })
        assertTrue(NearKit.list.key.contentEquals(r.modelEd25519PubKey))
        assertEquals(NearKit.list.nonce, r.modelNonce); assertEquals(NearKit.gateway.nonce, r.gatewayNonce)
        assertEquals(GatewayTLSBinding.Bound, r.gatewayTLSBinding); assertEquals(BootLogReplay.Matches, r.gatewayBootLog)
        assertEquals(true, r.e2eeKeyBoundToModelTEE); assertEquals(true, r.nonceEchoed); assertEquals(true, r.codeIdentityVerified)
        assertEquals(NearKit.MODEL, r.attestedModelName); assertFalse(r.gatewayEvidenceBroken || r.candidatesBroken || r.modelCandidatesListFailed || r.keyRejected)
        val dcap = DcapService(TdxQuoteCheck { _, _ -> error("Intel is not asked twice") }).verify(r)
        assertFalse(dcap.hasHardFailure || dcap.hasUnchecked)
        assertEquals(DcapTcbStatus.UP_TO_DATE, dcap.worstTcbStatus)
    }

    // protects: near.ai gets 15 seconds for each try, and the list is asked for with post-quantum keys before today's
    @Test fun eachRequestForEvidenceHasFifteenSecondsAndAsksForPostQuantumKeysFirst() = runBlocking {
        val near = NearKit.Near(); val sent = java.util.Collections.synchronizedList(ArrayList<ai.near.inference.TransportRequest>())
        val reports = NearKit.reports()
        fun over(leg: VerifyLeg) = near.transport(leg, null).let { net -> object : ai.near.inference.HttpTransport by net {
            override suspend fun send(request: ai.near.inference.TransportRequest) = net.send(request.also(sent::add)) } }
        reports.gateway(NearKit.GATEWAY, over(VerifyLeg.Gateway))
        val listed = reports.list(NearKit.GATEWAY, NearKit.MODEL, "sk", over(VerifyLeg.EnclaveList)) { null } as NearReports.Listed.Given
        assertEquals(setOf(15_000L), sent.map { it.timeout.inWholeMilliseconds }.toSet())
        assertEquals(listOf("ecdsa", "ml-dsa-65", "ed25519"), sent.map { it.url.substringAfter("signing_algo=").substringBefore('&') })
        assertEquals(listOf(false, true, false), sent.map { "key_mode=ephemeral" in it.url })
        assertEquals(NearEncryption.TODAY, listed.encryption)
    }

    // protects: today's encryption is used only after near.ai said it has no post-quantum key; any other answer to that request is never a reason
    @Test fun onlyNotOfferedMovesTheListToTodaysKeys() = runBlocking {
        val notOffered = String(NearKit.NOT_OFFERED.second)
        val others = listOf(
            400 to notOffered.replace("key_mode", "model"), 400 to notOffered.replace("invalid_request_error", "server_error"), 400 to "{}", 400 to "not json",
            401 to notOffered, 403 to notOffered, 404 to notOffered, 408 to notOffered, 409 to notOffered, 422 to notOffered, 500 to notOffered, 503 to notOffered,
            200 to String(NearKit.list.body), 200 to "{}")
        for ((status, body) in others) {
            val near = NearKit.Near().apply { postQuantum = { status to body.toByteArray() } }
            val listed = NearKit.reports().list(NearKit.GATEWAY, NearKit.MODEL, "", near.transport(VerifyLeg.EnclaveList, null)) { null }
            assertEquals("$status $body".take(60), 0, near.count("list"))
            assertTrue("$status $body".take(60), (listed as? NearReports.Listed.Given)?.encryption != NearEncryption.TODAY)
        }
        val verified = NearKit.gateway.peerSPKI.hexToBytes()
        for (parameter in listOf("key_mode", "signing_algo")) {
            val near = NearKit.Near().apply { postQuantum = { 400 to notOffered.replace("key_mode", parameter).toByteArray() } }
            val listed = NearKit.reports().list(NearKit.GATEWAY, NearKit.MODEL, "", near.transport(VerifyLeg.EnclaveList, null)) { verified }
            assertEquals(parameter, NearEncryption.TODAY, (listed as NearReports.Listed.Given).encryption)
            assertEquals("asked openly, then once more over the verified gateway's pin", listOf(null, NearKit.gateway.peerSPKI), near.postQuantumAsks.map { it.pin?.lowercase() })
        }
    }

    // protects: "not offered" from an answer nobody vouches for never moves a chat to today's encryption
    @Test fun notOfferedCountsOnlyFromAVerifiedGateway() = runBlocking {
        val unverified = NearKit.Near()
        val held = NearKit.reports().list(NearKit.GATEWAY, NearKit.MODEL, "", unverified.transport(VerifyLeg.EnclaveList, null)) { null }
        assertTrue("no verified gateway: no list", held is NearReports.Listed.None)

        val verified = NearKit.gateway.peerSPKI.hexToBytes()
        val honest = NearKit.Near().apply { postQuantum = { ask -> if (ask.pin == null) NearKit.NOT_OFFERED else 200 to "{}".toByteArray() } }
        val listed = NearKit.reports().list(NearKit.GATEWAY, NearKit.MODEL, "", honest.transport(VerifyLeg.EnclaveList, null)) { verified }
        assertTrue("the gateway itself offers post-quantum keys: the open answer was not its own", listed is NearReports.Listed.None)

        val other = NearKit.Near(peer = { "cd".repeat(32) })
        val refused = NearKit.reports().list(NearKit.GATEWAY, NearKit.MODEL, "", other.transport(VerifyLeg.EnclaveList, null)) { verified }
        assertTrue("another certificate answers for the pin: nothing falls back", refused is NearReports.Listed.None)
    }

    // MARK: who sees the key

    /**
     * protects: "the API key never goes to a gateway that isn't verified", in a process that has verified nothing. The list is held back until the
     * gateway's check has ended, so whatever that check left behind is there to be used: the key goes, pinned, when the SDK's verdict, teemoon's
     * reading of the TLS key and its reading of the boot log all passed, and never when one of them did not.
     */
    @Test fun aFreshProcessSendsTheKeyOnlyAfterAllThreeChecksPassed() = runBlocking {
        fun leg(edit: (JsonObject) -> JsonObject): ByteArray = Json.parseToJsonElement(String(NearKit.gateway.body)).jsonObject.let { JsonObject(it + ("gateway_attestation" to edit(it.getValue("gateway_attestation").jsonObject))) }.toString().toByteArray()
        val yes = NearKit.reports().let { r -> r.gateway(NearKit.GATEWAY, NearKit.Near().transport(VerifyLeg.Gateway, null))!!.check.verified!! }
        val whole = NearKit.gateway.body
        // the gateway's answer, and what the SDK says of it: teemoon's two checks are asked about with the SDK's yes given
        val cases = mapOf<String, Pair<ByteArray, (() -> ai.near.inference.VerifiedAttestation)?>>("all three pass" to (whole to null),
            "the SDK refuses it" to (whole to { throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED) }), "Intel can't be reached" to (whole to { throw NearKit.intelUnreachable() }),
            "another boot log" to (leg(NearKit::otherBootLog) to { yes }), "another TLS key" to (leg { JsonObject(it + ("tls_cert_fingerprint" to JsonPrimitive("ab".repeat(32)))) } to { yes }))
        for ((what, case) in cases) for (wantsAKey in listOf(false, true)) for (heldBack in listOf(true, false)) {
            val name = "$what, wants a key: $wantsAKey, held back: $heldBack"
            val reports = NearReports({ ai.near.inference.SdkEnvironment() }, client = NearKit.asking(), bootClockMs = { 0 }, wallClockMs = { 0 }, verifier = { env ->
                val sdk = NearKit.Verifier(env, NearKit::intel)
                object : ReportVerifier by sdk {
                    override suspend fun gateway(report: ai.near.inference.AttestationReport, binding: ai.near.inference.ClientBinding) = case.second?.invoke()?.let { VerifiedReport(it, NearKit.signed(report)) } ?: sdk.gateway(report, binding)
                }
            })
            val near = NearKit.Near { ask, _ -> when {
                ask.leg == "gateway" -> 200 to case.first
                wantsAKey && !ask.keyed -> 401 to ByteArray(0)
                else -> NearKit.answers(ask) } }
            // nothing verified before; then, held back, the list asks only once the gateway's own check is over
            if (heldBack) reports.gateway(NearKit.GATEWAY, near.transport(VerifyLeg.Gateway, null))
            val r = reports.list(NearKit.GATEWAY, NearKit.MODEL, "sk", near.transport(VerifyLeg.EnclaveList, null)) {
                reports.gateway(NearKit.GATEWAY, near.transport(VerifyLeg.Gateway, null))?.keyPin }
            val keyed = near.asks.filter { it.keyed }
            if (what != "all three pass") { assertEquals(name, emptyList<NearKit.Ask>(), keyed); continue }
            assertEquals(name, if (heldBack || wantsAKey) 1 else 0, keyed.size)
            for (ask in keyed) { assertTrue("$name: pinned", ask.pin.equals(NearKit.gateway.peerSPKI, true)); assertTrue("$name: after the gateway", near.legs().indexOf("gateway").let { it >= 0 && it < near.asks.indexOf(ask) }) }
            assertTrue(name, r is NearReports.Listed.Given)
        }
    }

    // protects: "the API key never goes to a gateway that isn't verified"
    @Test fun aListAnsweredWithoutTheKeyNeverSeesIt() = runBlocking {
        val near = NearKit.Near(listFirst = true); NearKit.fetch(near)
        assertTrue(near.legs().toString(), near.asks.none { it.keyed })
    }

    // protects: the same, when near.ai wants a key for the list: it goes only after the gateway verified, on a connection pinned to it
    @Test fun aRefusedKeylessListIsAskedAgainWithTheKeyOnceTheGatewayVerified() = runBlocking {
        for (status in listOf(401, 403)) {
            val near = NearKit.Near { ask, _ -> if (ask.leg == "list" && !ask.keyed) status to ByteArray(0) else NearKit.answers(ask) }
            val r = NearKit.fetch(near)
            assertEquals(1, near.asks.count { it.keyed })
            assertEquals("the key's request is the last", "list+key", near.legs().last())
            assertEquals("Bearer sk", near.asks.last().headers.entries.first { it.key.equals("Authorization", true) }.value)
            assertTrue(NearKit.list.key.contentEquals(r.modelEd25519PubKey)); assertFalse(r.keyRejected)
        }
    }

    // protects: the same, for a gateway that does not verify: no key, no list, no send, and never "your key was rejected"
    @Test fun aGatewayThatDoesNotVerifyGetsNoKey() = runBlocking {
        val refusesKeyless: suspend (NearKit.Ask, Int) -> Pair<Int, ByteArray> = { ask, _ -> if (ask.leg == "list" && !ask.keyed) 401 to ByteArray(0) else NearKit.answers(ask) }
        val cases = mapOf<String, Pair<NearKit.Near, NearReports>>(
            "another certificate than it attests" to (NearKit.Near(peer = { "ab".repeat(32) }, answer = refusesKeyless) to NearKit.reports()),
            "a replayed report" to (NearKit.Near(answer = refusesKeyless) to NearKit.reports(gatewayNonce = "5a".repeat(32))),
            "intel can't be reached" to (NearKit.Near(answer = refusesKeyless) to NearKit.reports { throw NearKit.intelUnreachable() }),
            "no report at all" to (NearKit.Near { ask, n -> if (ask.leg == "gateway") 404 to ByteArray(0) else refusesKeyless(ask, n) } to NearKit.reports()))
        for ((name, case) in cases) {
            val (near, reports) = case
            val r = runCatching { NearKit.fetch(near, reports) }
            assertTrue("$name: ${near.legs()}", near.asks.none { it.keyed } && near.refused.none { it.keyed })
            r.getOrNull()?.let { assertFalse(name, it.keyRejected); assertTrue(name, it.modelCandidatesListFailed); assertNull(name, it.modelEd25519PubKey); assertEquals(name, TrustSendPolicy.BLOCK, session(it).sendPolicy) }
        }
    }

    // protects: "fix key" is said only when near.ai refused the key itself (1.1.2), on the request that carried it
    @Test fun onlyTheKeyedRequestsRefusalIsTheKeysFault() = runBlocking {
        val near = NearKit.Near(listFirst = true) { ask, _ -> if (ask.leg == "list") 401 to ByteArray(0) else NearKit.answers(ask) }
        val r = NearKit.fetch(near)
        assertTrue(r.keyRejected); assertEquals(listOf("list", "list+key"), near.legs().filter { it.startsWith("list") })
        val keyless = NearKit.Near { ask, _ -> if (ask.leg == "list") 401 to ByteArray(0) else NearKit.answers(ask) }
        assertFalse(NearKit.fetch(keyless, key = "").keyRejected)
        assertEquals("no key, nothing to ask again with", 1, keyless.count("list"))
    }

    // protects: a re-verify within the hour is no slower, and its key still only goes to the verified gateway's certificate
    @Test fun withinTheHourTheKeyGoesPinnedToTheGatewayVerifiedLast() = runBlocking {
        var now = 0L; var peer = NearKit.gateway.peerSPKI
        val near = NearKit.Near(peer = { peer }, listFirst = true); val reports = NearKit.reports(clock = { now })
        NearKit.fetch(near, reports); near.forgetAsks()
        val hour = ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS * 1000
        now = hour - 1_000
        NearKit.fetch(near, reports)
        assertEquals(listOf("list+key"), near.legs().filter { it.startsWith("list") }); near.forgetAsks()
        // the hour is over: keyless again
        now = 2 * hour
        NearKit.fetch(near, reports)
        assertEquals(listOf("list"), near.legs().filter { it.startsWith("list") }); near.forgetAsks()
        // near.ai renewed its certificate: refused before a byte, then asked without the key
        peer = "cd".repeat(32)
        NearKit.fetch(near, reports)
        assertEquals(1, near.refused.size); assertTrue(near.asks.none { it.keyed })
    }

    // protects: "a gateway verified under an hour ago" is read on both clocks (security review, 2026-12-23): a wall clock set back, or forward and
    // back again, never stretches the hour in which the key goes out at once. One clock stood for both in every test, so either read could go.
    @Test fun theVerifiedGatewaysHourIsReadOnTheBootClockAndOnTheWallClock() = runBlocking {
        val hour = ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS * 1000
        // the boot clock and the wall clock at the second check, the first being at 0 on both, and whether the key may go at once
        val cases = listOf(Triple(hour - 1_000, hour - 1_000, true), Triple(2 * hour, hour - 1_000, false), Triple(hour - 1_000, 2 * hour, false), Triple(1_000L, -1_000L, false))
        for ((bootAt, wallAt, atOnce) in cases) {
            var boot = 0L; var wall = 0L
            val reports = NearReports({ ai.near.inference.SdkEnvironment() }, client = NearKit.asking(), bootClockMs = { boot }, wallClockMs = { wall }, verifier = { NearKit.Verifier(it, NearKit::intel) })
            val near = NearKit.Near(listFirst = true); NearKit.fetch(near, reports); near.forgetAsks()
            boot = bootAt; wall = wallAt
            NearKit.fetch(near, reports)
            assertEquals("boot clock $bootAt ms, wall clock $wallAt ms", listOf(if (atOnce) "list+key" else "list"), near.legs().filter { it.startsWith("list") })
        }
    }

    // protects: a gateway whose later report fails as evidence is no longer "the gateway verified last" (docs/SDK_ADOPTION.md 11.3, item 5): the
    // next check asks for the list without the key again, although the hour is not over and the certificate is the same
    @Test fun aGatewayThatLaterFailsAsEvidenceNoLongerGetsTheKeyAtOnce() = runBlocking {
        var refused = false
        val reports = NearKit.reports(intel = { quote -> if (refused) throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED) else NearKit.intel(quote) })
        val near = NearKit.Near(listFirst = true); NearKit.fetch(near, reports)
        refused = true
        val failed = NearKit.fetch(near, reports)
        assertTrue("precondition: the gateway's report failed as evidence", failed.gatewayEvidenceBroken && failed.gatewayCheck?.outcome == NearSdk.Outcome.HARD)
        refused = false; near.forgetAsks()
        NearKit.fetch(near, reports)
        assertEquals(listOf("list"), near.legs().filter { it.startsWith("list") })
    }

    // protects: GPU evidence goes to NVIDIA before the SDK has accepted the list, so only for a list teemoon could adopt (security review,
    // 2026-12-23): one over the cap of eight is no list, and whatever it carries is sent to nobody
    @Test fun aListOverTheCapSendsNoEvidenceToNvidia() = runBlocking {
        val announced = ArrayList<String>()
        val nine = NearKit.listBody { entries -> while (entries.size < 9) entries += entries.first() }
        val near = NearKit.Near { ask, _ -> if (ask.leg == "list") 200 to nine else NearKit.answers(ask) }
        val got = NearKit.reports().list(NearKit.GATEWAY, NearKit.MODEL, "sk", near.transport(VerifyLeg.EnclaveList, null), onList = { payloads, _ -> announced += payloads }) { null }
        assertTrue("$got", got is NearReports.Listed.None)
        assertEquals("evidence of a list that is none, announced for NVIDIA", emptyList<String>(), announced)
    }

    // MARK: retries (the SDK asks once; the waits are teemoon's)

    /** 408, 425 and 429 after near.ai's hint, a drop or a 5xx after 1 s then 2 s, three tries; any other refusal is final. A nonce per try is the SDK's. */
    @Test fun whatIsAskedAgainAndWhen() = runTest {
        suspend fun tries(answer: suspend (Int) -> Pair<Int, ByteArray>): Triple<Int, Long, Boolean> {
            val near = NearKit.Near { _, n -> answer(n) }; val t0 = testScheduler.currentTime
            val got = NearKit.reports().list(NearKit.GATEWAY, NearKit.MODEL, "", near.transport(VerifyLeg.EnclaveList, null)) { NearKit.gateway.peerSPKI.hexToBytes() }
            return Triple(near.asks.size, testScheduler.currentTime - t0, got is NearReports.Listed.Given)
        }
        val ok = 200 to NearKit.list.body; val nothing = ByteArray(0)
        assertEquals(Triple(3, 3_000L, true), tries { if (it < 2) 503 to nothing else ok })
        assertEquals(Triple(3, 3_000L, false), tries { throw IOException("dropped") })
        assertEquals(Triple(2, 1_000L, true), tries { if (it == 0) 429 to nothing else ok })
        assertEquals(Triple(2, 4_000L, true), tries { if (it == 0) { RetryHint.note(RetryAfter.Delay(4_000)); 429 to nothing } else ok })
        assertEquals("a hint too long to wait for is final", Triple(1, 0L, false), tries { RetryHint.note(RetryAfter.TooLong); 429 to nothing })
        for (status in listOf(400, 404, 302)) assertEquals("$status", Triple(1, 0L, false), tries { status to nothing })
        assertEquals("a refusal that carries a list is no list", Triple(1, 0L, false), tries { 404 to NearKit.list.body })
        assertEquals("no JSON: final", Triple(1, 0L, false), tries { 200 to "<html>".toByteArray() })
    }

    /** near.ai's own list request: the model, no alias, no redirect hint, the nonce the answer is held to (kit requests.json `attestationListRequest`). */
    @Test fun theListsRequestIsTheKits() = runBlocking {
        val near = NearKit.Near(); NearKit.fetch(near)
        val ask = near.asks.first { it.leg == "list" }
        assertTrue(ask.url, ask.url.startsWith("${NearKit.GATEWAY}/attestation/report?") && "model=z-ai%2Fglm-5.3-flash" in ask.url && "nonce=${NearKit.list.nonce}" in ask.url)
        assertEquals("true", ask.headers.entries.first { it.key.equals("x-no-aliasing", true) }.value)
        assertTrue("include_tls_fingerprint=true" in near.asks.first { it.leg == "gateway" }.url)
    }

    // MARK: what a bad answer becomes

    private fun tcb(e: JsonObject, edit: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit) = LiveCandidates.editTcb(e, edit)

    // protects: nothing the app refused before the move passes, and each refusal keeps its reason
    @Test fun anEntryThatFailsAnyCheckIsNeverClean() = runBlocking {
        val other = JsonPrimitive("ab".repeat(32))
        val cases = listOf<Triple<String, ModelCandidates.Why, (JsonObject) -> JsonObject>>(
            Triple("another key", ModelCandidates.Why.KEY_DIFFERS) { JsonObject(it + ("signing_public_key" to other) + ("signing_address" to other)) },
            Triple("another compose", ModelCandidates.Why.MR_CONFIG) { e -> tcb(e) { it["app_compose"] = JsonPrimitive(it.getValue("app_compose").jsonPrimitive.content + " ") } },
            Triple("another advertised report data", ModelCandidates.Why.QUOTE_POLICY) { JsonObject(it + ("report_data" to JsonPrimitive("00".repeat(64)))) },
            // the SDK reads the entry's own event log, teemoon the one in tcb_info: either one broken fails it
            Triple("the SDK's event log cut", ModelCandidates.Why.BOOT_LOG) { e ->
                val events = e.getValue("event_log").jsonArray
                JsonObject(e + ("event_log" to kotlinx.serialization.json.JsonArray(events.dropLast(1)))) },
            Triple("teemoon's event log with a hole", ModelCandidates.Why.BOOT_LOG) { e ->
                val info = e.getValue("info").jsonObject; val own = ModelCandidates.tcbInfo(info)!!
                val events = own.getValue("event_log").jsonArray
                val holed = kotlinx.serialization.json.JsonArray(events.filterIndexed { i, _ -> i != events.lastIndex - 1 })
                JsonObject(e + ("info" to JsonObject(info + ("tcb_info" to JsonObject(own + ("event_log" to holed)))))) },
            Triple("an action more in the log", ModelCandidates.Why.MR_CONFIG) { e ->
                val m = e.getValue("compose_manager_attestation").jsonObject
                JsonObject(e + ("compose_manager_attestation" to JsonObject(m + ("actions" to kotlinx.serialization.json.JsonArray(m.getValue("actions").jsonArray.drop(1)))))) })
        for ((name, why, edit) in cases) {
            val near = NearKit.Near { ask, _ -> if (ask.leg == "list") 200 to NearKit.listBody { it[1] = edit(it[1]) } else NearKit.answers(ask) }
            val r = NearKit.fetch(near)
            assertEquals(name, listOf(clean, ModelCandidates.Result.Mismatch(why), clean), r.modelCandidates?.enclaves?.map { it.result })
            assertEquals(name, TrustSendPolicy.BLOCK, session(r).sendPolicy)
        }
        val replayed = NearKit.fetch(NearKit.Near(), NearKit.reports(listNonce = "5a".repeat(32)))
        // the SDK refuses the whole list when it doesn't echo the nonce it was asked with, or every entry of it
        assertTrue(replayed.modelCandidatesListFailed || replayed.modelCandidates!!.enclaves.all { it.result != clean })
        assertEquals(TrustSendPolicy.BLOCK, session(replayed).sendPolicy)
    }

    // protects: NVIDIA is asked about the evidence that was held to this request's nonce. The SDK takes "nvidia_payload" under any capitals, the last of two
    @Test fun anEntryWhoseGpuEvidenceIsNamedTwoWaysIsRefused() = runBlocking {
        suspend fun record(edit: (JsonObject) -> JsonObject) = NearKit.fetch(NearKit.Near { ask, _ -> if (ask.leg == "list") 200 to NearKit.listBody { it[1] = edit(it[1]) } else NearKit.answers(ask) })
        fun results(r: AttestationRecord) = r.modelCandidates?.enclaves?.map { it.result }
        val served = record { it }; val payload = served.modelCandidates!!.enclaves[1].nvidiaPayload
        assertEquals("as served", listOf(clean, clean, clean), results(served)); assertTrue(!payload.isNullOrEmpty())
        val capitals = record { e -> JsonObject(e - "nvidia_payload" + ("Nvidia_payload" to e.getValue("nvidia_payload"))) }
        assertEquals("one name is read whatever its capitals", listOf(clean, clean, clean) to payload, results(capitals) to capitals.modelCandidates!!.enclaves[1].nvidiaPayload)
        for ((name, r) in listOf(
            "first" to record { e -> JsonObject(mapOf("NVIDIA_PAYLOAD" to JsonPrimitive("""{"nonce":"${"ab".repeat(32)}"}""")) + e) },
            "last" to record { e -> JsonObject(e + ("Nvidia_payload" to e.getValue("nvidia_payload"))) })) {
            assertEquals(name, ModelCandidates.Result.Mismatch(ModelCandidates.Why.NONCE), results(r)!![1]); assertNull(name, r.modelCandidates!!.enclaves[1].nvidiaPayload)
            assertEquals(name, TrustSendPolicy.BLOCK, session(r).sendPolicy)
        }
    }

    // protects: near.ai's SDK's verified reading of the boot log counts. An entry without the app's own list takes it, and one whose own list says something else is refused
    @Test fun aVerifiedEntryIsReadAsTheSdkMeasuredIt() = runBlocking {
        suspend fun entry(log: (JsonElement) -> JsonElement?): ModelCandidates.Enclave = NearKit.fetch(NearKit.Near { ask, _ -> if (ask.leg == "list") 200 to NearKit.listBody { list ->
            val info = list[1].getValue("info").jsonObject; val tcb = ModelCandidates.tcbInfo(info)!!; val edited = log(tcb.getValue("event_log"))
            list[1] = JsonObject(list[1] + ("info" to JsonObject(info + ("tcb_info" to JsonObject(if (edited == null) tcb - "event_log" else tcb + ("event_log" to edited))))))
        } else NearKit.answers(ask) }).modelCandidates!!.enclaves[1]
        fun said(e: ModelCandidates.Enclave) = listOf(e.result, e.instanceID, e.keyProviderID, e.mrKMS)
        val served = entry { it }
        assertEquals(clean, served.result); assertTrue(served.instanceID.isNotEmpty() && served.keyProviderID != null)
        for (none in listOf(null, JsonNull, JsonArray(emptyList()))) assertEquals("$none", said(served), said(entry { none }))
        for (other in listOf(JsonPrimitive("no list"), JsonArray(listOf(JsonPrimitive(1))))) assertEquals("$other", ModelCandidates.Result.Mismatch(ModelCandidates.Why.BOOT_LOG), entry { other }.result)
        assertEquals("one event behind the report's own copy", said(served), said(entry { JsonArray(it.jsonArray.dropLast(1)) }))
        assertEquals("one missing in the middle", ModelCandidates.Result.Mismatch(ModelCandidates.Why.BOOT_LOG),
            entry { log -> JsonArray(log.jsonArray.filterIndexed { i, _ -> i != log.jsonArray.lastIndex - 1 }) }.result)
    }

    /** protects: one name of the nonce, whatever its capitals, for every payload sent to NVIDIA. The cases are the iPhone's conformance/gpupayload.json, byte for byte. */
    @Test fun everySharedPayloadIsHeldToOneNonce() {
        val root = Json.parseToJsonElement(javaClass.getResource("/fixtures/gpupayload.json")!!.readText()).jsonObject
        fun rows(k: String) = root.getValue(k).jsonArray.map { it.jsonObject }.also { assertTrue(it.isNotEmpty()) }
        fun JsonObject.takes() = getValue("takes").jsonPrimitive.content == "true"
        for (r in rows("payloads")) assertEquals(r["name"].toString(), r.takes(), GpuBeside.sameHex(GpuBeside.nonce(r.getValue("payload").jsonPrimitive.content), root.getValue("asked").jsonPrimitive.content))
        for (r in rows("entries")) assertEquals(r["name"].toString(), r.takes(), ModelCandidates.nvidiaPayload(JsonObject(r.getValue("members").jsonArray.associate { it.jsonPrimitive.content to JsonPrimitive("{}") })) != null)
    }

    // protects: "teemoon only seals to enclaves serving the model you chose" (sendgate modelNameRule) and the limits on a list
    @Test fun aListThatIsNotThisModelsGivesNoKey() = runBlocking {
        suspend fun record(edit: (MutableList<JsonObject>) -> Unit) = NearKit.fetch(NearKit.Near { ask, _ -> if (ask.leg == "list") 200 to NearKit.listBody(edit) else NearKit.answers(ask) })
        for (name in listOf(JsonPrimitive("z-ai/glm-5.2"), JsonPrimitive(""), null)) {
            val r = record { l -> l[2] = JsonObject(if (name == null) l[2] - "model_name" else l[2] + ("model_name" to name)) }
            assertNull("$name", r.modelEd25519PubKey); assertNull("$name", r.modelCandidates)
            assertTrue("$name", session(r).sendPolicy != TrustSendPolicy.ALLOW)
        }
        for ((n, r) in mapOf(0 to record { it.clear() }, 9 to record { l -> repeat(6) { l += l[0] } })) { assertTrue("$n entries", r.modelCandidatesListFailed); assertNull(r.modelEd25519PubKey) }
        val eight = record { l -> repeat(5) { l += l[0] } }
        assertEquals(8, eight.modelCandidates!!.enclaves.size)
        val long = NearKit.fetch(NearKit.Near { ask, _ -> if (ask.leg == "list") 200 to NearKit.list.body.copyOf(AttestationService.MAX_LIST_BYTES + 1) else NearKit.answers(ask) })
        assertTrue("over 4 MB", long.modelCandidatesListFailed)
    }

    // protects: an outage keeps its meaning (Q1's build, 2026-12-22): Intel out of reach with nothing kept blocks, in Intel's words, and is never "failed"
    @Test fun intelOutOfReachBlocksAndSaysSo() = runBlocking {
        val gatewayQuote = NearKit.gateway.leg.getValue("intel_quote").jsonPrimitive.content
        for ((name, down) in mapOf<String, (String) -> Boolean>("the gateway's" to { it == gatewayQuote }, "a listed one's" to { it != gatewayQuote })) {
            val r = NearKit.fetch(NearKit.Near(), NearKit.reports { q -> if (down(q)) throw NearKit.intelUnreachable() else NearKit.intel(q) })
            val s = session(r); s.dcapVerification = DcapService(TdxQuoteCheck { _, _ -> error("asked twice") }).verify(r)
            assertEquals(name, TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals(name, CheckFailure(FailedCheck.CHECK_UNFINISHED, ConfidentialSession.INTEL_UNREACHABLE), s.e2eeDegradedBlock)
            // the same line before DCAP's slot is in
            assertEquals(name, ConfidentialSession.INTEL_UNREACHABLE, session(r).also { it.dcapVerification = null }.e2eeDegradedReason)
        }
    }

    // protects: "near.ai's gateway certificate doesn't match its attestation" blocks, now from the SDK's binding too
    @Test fun aGatewayRefusalBlocksUnderItsOwnLine() = runBlocking {
        val r = NearKit.fetch(NearKit.Near(peer = { "ab".repeat(32) }))
        assertNull(r.gatewayCheck!!.verified); assertEquals(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH, r.gatewayCheck.code)
        val s = session(r)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertEquals(GatewayTLSBinding.REASON_LINE, s.e2eeDegradedReason)
    }

    /** near.ai answers for its gateway with something that is no report of it: it blocks, and nothing is said of the hardware. */
    @Test fun aGatewayAnswerThatIsNoReportBlocks() = runBlocking {
        for (body in listOf("""{"gateway_attestation":{}}""", """{"error":"x"}""")) {
            val r = NearKit.fetch(NearKit.Near { ask, _ -> if (ask.leg == "gateway") 200 to body.toByteArray() else NearKit.answers(ask) })
            assertTrue(body, r.gatewayReportBroken)
            val s = session(r.copy(composeHash = "", quoteVerification = null)); s.dcapVerification = DcapService(TdxQuoteCheck { _, _ -> error("asked") }).verify(r)
            assertEquals(body, TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals(body, CheckFailure(FailedCheck.CHECK_UNFINISHED, GatewayNoEvidence.REASON_LINE), s.e2eeDegradedBlock)
        }
    }

    // MARK: the parts are independent (the key-orphan incident, iOS 2026-09-04: one part's failure threw away another's answer)

    @Test fun eachPartStandsWithoutTheOthers() = runTest {
        suspend fun fetch(down: Set<String>, node: String? = null, status: Int = 404) = NearKit.fetch(NearKit.Near { ask, _ ->
            if (ask.leg in down) status to """{"error":{"message":"Missing authorization header"}}""".toByteArray() else if (ask.leg == "node") 200 to """{"signing_address":"0xgpu"}""".toByteArray() else NearKit.answers(ask) }, node = node)
        assertTrue("today's list is taken only from a verified gateway", runCatching { fetch(setOf("gateway")) }.exceptionOrNull() is IOException)
        val noList = fetch(setOf("list"))
        assertNotNull(noList.gatewayCheck!!.verified); assertNull(noList.modelEd25519PubKey); assertTrue(noList.modelCandidatesListFailed)
        assertEquals("teemoon couldn't load near.ai's list of enclaves for this model.", session(noList).e2eeDegradedReason)
        assertEquals("0xgpu", fetch(setOf("gateway", "list"), node = NearKit.NODE).gpuSigningAddress)
        for (status in listOf(404, 503)) assertTrue(runCatching { fetch(setOf("gateway", "list", "node"), NearKit.NODE, status) }.exceptionOrNull() is IOException)
    }

    /** No model: the gateway alone is asked, and nothing is said of a list. */
    @Test fun withoutAModelNoListIsAsked() = runBlocking {
        val near = NearKit.Near(); val r = NearKit.fetch(near, model = "")
        assertEquals(listOf("gateway"), near.legs()); assertNull(r.modelCandidates); assertFalse(r.modelCandidatesListFailed)
    }

    /** Each part's answer is noted for the re-verify card (part 2). */
    @Test fun eachPartIsRecorded() = runBlocking {
        val r = kotlinx.coroutines.withContext(FetchLegLog()) { NearKit.fetch(NearKit.Near { ask, _ -> if (ask.leg == "node") 401 to ByteArray(0) else NearKit.answers(ask) }, node = NearKit.NODE) }
        assertEquals(mapOf(VerifyLeg.Gateway to 200, VerifyLeg.EnclaveList to 200, VerifyLeg.GpuNode to 401), r.fetchValues!!.legs.associate { it.leg to (it.status as TransportStatus.Http).status })
        assertNull(r.fetchValues.listFailure)
        val lost = kotlinx.coroutines.withContext(FetchLegLog()) { NearKit.fetch(NearKit.Near { ask, _ -> if (ask.leg == "list") 500 to ByteArray(0) else NearKit.answers(ask) }) }
        assertEquals(ListFailure.STATUS, lost.fetchValues!!.listFailure)
    }

    /** A code of the SDK this build does not know, on either report: it blocks, said as a check that couldn't be done. */
    @Test fun anUnknownCodeNeverSends() = runBlocking {
        val r = NearKit.fetch(NearKit.Near(), NearKit.reports { throw NearAIException(ErrorCode("policy.of_tomorrow")) })
        assertTrue(r.gatewayReportBroken)
        assertEquals(TrustSendPolicy.BLOCK, session(r).sendPolicy)
        assertEquals(FailedCheck.CHECK_UNFINISHED, r.gatewayReportFailure!!.check)
    }
}
