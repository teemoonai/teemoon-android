package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Hex
import ai.teemoon.nearai.json.GoJson
import ai.teemoon.nearai.testing.BlockingTransport
import ai.teemoon.nearai.testing.FixtureTransport
import ai.teemoon.nearai.testing.FixtureTransport.Exchange
import ai.teemoon.nearai.testing.FixtureTransport.Reply
import ai.teemoon.nearai.verifier.*
import java.time.Instant
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class AttestationVerifierTest {
    private fun file(reference: String): ByteArray = CrossCheck.repoFile(reference)
    private fun fileHex(value: String): String = if (value.startsWith("@")) hex(file(value)) else value
    private fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun log(fields: JsonObject): EventLog? = fields["event_log"]?.let { EventLog.fromJson(it.toString().toByteArray()) }

    private fun attestation(f: JsonObject): AttestationReport {
        fun text(name: String) = f.text(name) ?: ""
        val manager = f["compose_manager"]?.jsonObject?.let { m ->
            val actions = (m["actions"] as? JsonArray ?: JsonArray(emptyList())).map { action ->
                ComposeManagerAction(
                    action.jsonObject.mapValues { (_, value) ->
                        if (value is JsonPrimitive && value.isString) {
                            ComposeManagerAction.Value.Text(value.content)
                        } else {
                            ComposeManagerAction.Value.TextList((value as? JsonArray ?: JsonArray(emptyList())).map { (it as? JsonPrimitive)?.takeIf { item -> item.isString }?.content ?: "" })
                        }
                    },
                )
            }
            ComposeManagerAttestation(actions, m.text("actions_hash") ?: "", m.text("nonce") ?: "", m.text("quote") ?: "", log(m), m.text("report_data") ?: "")
        }
        return AttestationReport(
            composeManagerAttestation = manager, nonce = text("nonce"),
            signer = SigningAlgorithm.fromWireName(text("signing_algo"))?.let { SigningIdentity(it, text("signing_address")) },
            dstackAttestation = f.text("dstack")?.let(::fileHex) ?: text("dstack_hex"), intelQuote = fileHex(text("intel_quote")), eventLog = log(f),
            appCompose = text("app_compose"), reportedQuoteData = text("report_data"), signingPublicKey = text("signing_public_key"),
            nvidiaPayload = f.text("nvidia_payload"), spkiFingerprint = text("tls_cert_fingerprint"), modelName = text("model_name"),
            keyMode = text("key_mode"), instanceId = text("instance_id"),
        )
    }

    private fun quote(q: JsonObject) = FixedIntelQuote.of(
        tcbStatus = q.text("tcb_status")!!, advisoryIds = q["advisory_ids"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList(),
        debugEnabled = q["debug_enabled"]?.jsonPrimitive?.boolean ?: false, reportData = Hex.decode(q.text("report_data")!!) ?: ByteArray(0),
        mrConfigId = Hex.decode(q.text("mr_config_id")!!) ?: ByteArray(0), rtmr3 = Hex.decode(q.text("rtmr3")!!) ?: ByteArray(0),
    ).also { fixed -> fixed.bootMeasurements = q["boot"]?.jsonObject?.let(MadeResults::boot) }

    private class UnknownQuote : Exception("unknown quote")

    private fun fixedIntel(quotes: JsonObject): suspend (String) -> FixedIntelQuote {
        val fixed = quotes.mapValues { quote(it.value.jsonObject) }
        return { text -> fixed[text] ?: throw UnknownQuote() }
    }

    private fun replies(scripted: JsonElement): List<Reply> = scripted.jsonArray.map { it.jsonObject }.map { reply ->
        val headers = reply["headers"]?.jsonObject?.map { (name, value) ->
            val text = value.jsonPrimitive.content
            name to if (text.startsWith("@")) String(file(text), Charsets.UTF_8) else text
        } ?: emptyList()
        Reply.Response(reply.getValue("status").jsonPrimitive.int, HttpHeaders(headers), reply.text("body")?.let(::file) ?: ByteArray(0))
    }

    private fun intelCollateral(spec: JsonObject): IntelTdxCollateral {
        val intel = spec["intel"]?.jsonObject
            ?: return IntelTdxCollateral(IntelPcsResponse(ByteArray(0)), IntelPcsResponse(ByteArray(0)), IntelPcsResponse(ByteArray(0)), ByteArray(0))
        fun response(name: String): IntelPcsResponse {
            val r = intel.getValue(name).jsonObject
            val headers = r["headers"]?.jsonObject?.map { (field, value) -> field to String(file(value.jsonPrimitive.content), Charsets.UTF_8) } ?: emptyList()
            return IntelPcsResponse(file(r.text("body")!!), HttpHeaders(headers))
        }
        return IntelTdxCollateral(response("pck_crl"), response("tcb_info"), response("qe_identity"), file(intel.text("root_ca_crl")!!))
    }

    private fun cpuCollateral(spec: JsonObject): CpuCollateral {
        val amd = spec["amd"]?.jsonObject ?: return CpuCollateral.Intel(intelCollateral(spec))
        fun bytes(name: String): ByteArray? = amd.text(name)?.let(::file)
        return CpuCollateral.Amd(SnpCollateral(bytes("crl") ?: ByteArray(0), bytes("vcek"), bytes("chain")))
    }

    private class Denied : Exception("denied")
    internal class Outcome(val verified: VerifiedAttestation?, val error: Throwable?, val requests: List<String>, val unexpected: List<TransportRequest>)

    internal suspend fun run(c: JsonObject, withoutEvidence: Boolean = false): Outcome {
        val world = KdsWorld(start = Instant.ofEpochSecond(c["now"]?.jsonPrimitive?.long ?: 1_751_328_000))
        val exchanges = mutableListOf<Exchange>()
        for ((url, scripted) in c["pccs"]?.jsonObject ?: JsonObject(emptyMap())) exchanges += Exchange("GET", url, replies(scripted))
        val kds = c["kds"]?.jsonObject ?: JsonObject(emptyMap())
        if (kds.isNotEmpty()) {
            val paths = Turin.detachedReport.paths
            for ((kind, path) in listOf("crl" to paths.crlPath, "vcek" to paths.vcekPath!!, "chain" to paths.chainPath!!)) {
                kds[kind]?.let { exchanges += Exchange("GET", Turin.KDS + path, replies(it)) }
            }
        }
        val nvidia = c["nvidia"]?.jsonObject
        for ((target, scripted) in nvidia?.get("http")?.jsonObject ?: JsonObject(emptyMap())) {
            exchanges += Exchange(target.substringBefore(' '), target.substringAfter(' '), replies(scripted))
        }
        val transport = FixtureTransport(exchanges)
        val verifier = AttestationVerifier.withFixed(
            world.environment(transport), pccsUrl = c.text("pccs_url"), nrasUrl = nvidia?.text("nras_url"), jwksUrl = nvidia?.text("jwks_url"),
            fixedIntel = c["quotes"]?.jsonObject?.let(::fixedIntel),
        )
        val b = c["binding"]?.jsonObject ?: JsonObject(emptyMap())
        val binding = ClientBinding(
            b.text("nonce") ?: "", b.text("spki_fingerprint"), b.text("model_name"),
            b.text("key_mode")?.let { mode -> E2eeKeyMode.entries.firstOrNull { it.wireName == mode } }, b.text("signing_algo")?.let(SigningAlgorithm::fromWireName),
        )
        val policy = c["policy"]?.jsonObject ?: JsonObject(emptyMap())
        val accepted = policy["accepted_tcb_statuses"]?.jsonArray?.map { TcbStatus(it.jsonPrimitive.content) } ?: AttestationVerifier.DEFAULT_ACCEPTED_TCB_STATUSES
        val deploymentVerifier = when (c.text("deployment_verifier")) {
            "accept" -> DeploymentVerifier { }
            "reject" -> DeploymentVerifier { throw Denied() }
            "reject-unchecked-manager" -> DeploymentVerifier { deployment -> if (deployment.composeManagerEvidence == ComposeManagerEvidence.NOT_CHECKED) throw Denied() }
            else -> null
        }
        val whole = attestation(c.getValue("attestation").jsonObject)
        val a = if (withoutEvidence) whole.withoutGpuEvidence() else whole
        val supplied = c["collateral"]?.jsonObject
        var verified: VerifiedAttestation? = null
        var error: Throwable? = null
        try {
            verified = if (c.text("call") == "verify_gateway_attestation") {
                verifier.verifyGatewayAttestation(a, binding, accepted, supplied?.get("cpu")?.jsonObject?.let(::intelCollateral), deploymentVerifier)
            } else {
                val collateral = supplied?.let {
                    val gpu = it["gpu"]?.jsonObject?.takeUnless { withoutEvidence }?.let { g ->
                        val reply = Json.parseToJsonElement(String(file(g.text("jwt_in")!!), Charsets.UTF_8)).jsonArray
                        GpuCollateral(g.text("request_payload")!!, reply[0].jsonArray[1].jsonPrimitive.content, file(g.text("jwks")!!))
                    }
                    ModelCollateral(cpuCollateral(it.getValue("cpu").jsonObject), gpu, it["compose_manager"]?.jsonObject?.let(::intelCollateral))
                }
                val requireGpu = !withoutEvidence && policy["require_gpu_evidence"]?.jsonPrimitive?.boolean ?: false
                verifier.verifyModelAttestation(a, binding, accepted, requireGpu, collateral, deploymentVerifier)
            }
        } catch (e: Throwable) {
            error = e
        }
        val requests = transport.requests.map { request ->
            if (!request.url.startsWith(Turin.KDS)) {
                "${request.method} ${request.url}"
            } else {
                val path = java.net.URI(request.url).path
                "KDS " + if (path.endsWith("/crl")) "crl" else if (path.endsWith("/cert_chain")) "chain" else "vcek"
            }
        }.sorted()
        return Outcome(verified, error, requests, transport.unexpected)
    }

    private fun AttestationReport.withoutGpuEvidence() = AttestationReport(
        vmConfig, composeManagerAttestation, nonce, signer, dstackAttestation, intelQuote, eventLog, appCompose, reportedQuoteData, signingPublicKey,
        null, spkiFingerprint, modelName, keyMode, instanceId,
    )

    private fun measurements(m: RuntimeMeasurements) = buildJsonObject {
        put("app_id", m.appId ?: ""); put("mr_kms", m.mrKms ?: ""); put("instance_id", m.instanceId ?: "")
        put("snp_launch_measurement", m.snpLaunchMeasurement ?: ""); put("os_image_hash", m.osImageHash ?: ""); put("compose_hash", m.composeHash ?: "")
    }

    private fun strings(list: List<String>) = JsonArray(list.map { JsonPrimitive(it) })

    private fun actions(list: List<ComposeManagerAction>) = JsonArray(
        list.map { action ->
            JsonObject(
                action.fields.mapValues { (_, value) ->
                    when (value) {
                        is ComposeManagerAction.Value.Text -> JsonPrimitive(value.value)
                        is ComposeManagerAction.Value.TextList -> strings(value.values)
                    }
                },
            )
        },
    )

    private fun record(v: VerifiedAttestation) = buildJsonObject {
        put("signer", buildJsonObject { put("signing_algo", v.signer.signingAlgorithm.wireName); put("signing_address", v.signer.signingAddress) })
        put("tcb_status", v.tcbStatus.value); put("advisory_ids", strings(v.advisoryIds))
        put(
            "deployment",
            buildJsonObject {
                put("app_compose", v.deployment.appCompose); put("runtime_measurements", measurements(v.deployment.runtimeMeasurements))
                put(
                    "compose_manager",
                    v.deployment.composeManager?.let { m ->
                        buildJsonObject {
                            put("actions", actions(m.actions)); put("tcb_status", m.tcbStatus.value); put("advisory_ids", strings(m.advisoryIds))
                            put("runtime_measurements", measurements(m.runtimeMeasurements))
                        }
                    } ?: JsonNull,
                )
            },
        )
        put("deployment_provenance", v.deploymentProvenance.value); put("gpu_evidence", v.gpuEvidence?.value ?: "")
        put("signing_public_key", v.signingPublicKey ?: ""); put("spki_fingerprint", v.spkiFingerprint ?: ""); put("model_name", v.modelName)
        put("instance_id", v.instanceId)
        val boot = v.bootMeasurements
        put("boot_measurements", buildJsonObject { put("mr_td", boot?.mrTd ?: ""); put("rtmr0", boot?.rtmr0 ?: ""); put("rtmr1", boot?.rtmr1 ?: ""); put("rtmr2", boot?.rtmr2 ?: "") })
    }

    private val name = "attestation-verify"
    internal fun named(id: String): JsonObject = CrossCheck.cases(name).first { it.text("id") == id }

    @Test fun crossCheckCasesGiveTheExpectedResults() = runBlocking<Unit> {
        val couldNotCheck = setOf("tdx-quote-when-the-pccs-is-down", "snp-envelope-when-kds-is-down", "gpu-service-busy")
        val quick = System.getenv("NEARAI_FIXED_QUOTE_CASES_ONLY") != null
        val cases = CrossCheck.cases(name).filter { !quick || "quotes" in it }
        val undecided = mutableSetOf<String>()
        val results = cases.map { c ->
            val id = c.getValue("id").jsonPrimitive.content
            val outcome = run(c)
            val result = LinkedHashMap<String, JsonElement>()
            result["id"] = JsonPrimitive(id)
            val verified = outcome.verified
            val error = outcome.error
            if (verified != null) {
                result["ok"] = JsonPrimitive(true)
                result["result"] = record(verified)
                assertEquals(attestation(c.getValue("attestation").jsonObject), verified.report, id)
                assertEquals(c.text("call") == "verify_gateway_attestation", verified.isGateway, id)
            } else if (error is NearAIException) {
                result["ok"] = JsonPrimitive(false)
                result["code"] = JsonPrimitive(error.code.value)
                result["retryable"] = JsonPrimitive(error.isRetryable)
                if (error.code == ErrorCode.MEASUREMENT_RTMR3_MISMATCH) result["reason"] = JsonPrimitive(error.details["reason"] as String)
                if (error.couldNotCheck) undecided += id
            } else {
                fail("$id: $error")
            }
            if (c["count_requests"]?.jsonPrimitive?.boolean != false) {
                val expected = c.getValue("expect").jsonObject["requests"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
                result["requests"] = strings(CrossCheck.withoutDeclaredExtras(id, outcome.requests, expected, CrossCheck.mayAlsoAsk(c)))
            }
            val unscripted = CrossCheck.undeclared(id, outcome.unexpected, CrossCheck.mayAlsoAsk(c))
            assertTrue(unscripted.isEmpty(), "$id: $unscripted")
            if (c["offline"]?.jsonPrimitive?.boolean == true) assertEquals(emptyList(), outcome.requests, "$id: caller-supplied collateral must fetch nothing")
            JsonObject(result)
        }
        CrossCheck.compare(cases, results, unorderedRequests = true)
        if (quick) return@runBlocking
        assertEquals(234, results.size)
        assertEquals(couldNotCheck, undecided, "could-not-check must be told apart from refused")
        CrossCheck.write(name, results)
    }

    @Test fun aReportWithoutItsGpuEvidenceAnswersAsBeforeButForNvidia() = runBlocking<Unit> {
        val cases = CrossCheck.cases(name).filter { it.text("call") == "verify_model_attestation" && "quotes" in it }
        var withEvidence = 0
        var became = 0
        for (c in cases) {
            val id = c.text("id")!!
            val expect = c.getValue("expect").jsonObject
            val outcome = run(c, withoutEvidence = true)
            val payload = attestation(c.getValue("attestation").jsonObject).nvidiaPayload
            val nvidiaUrls = listOfNotNull(c["nvidia"]?.jsonObject?.text("nras_url"), c["nvidia"]?.jsonObject?.text("jwks_url"), NvidiaGpuVerifier.DEFAULT_NRAS_URL, NvidiaGpuVerifier.DEFAULT_JWKS_URL)
            assertTrue(outcome.requests.none { request -> nvidiaUrls.any { it in request } }, "$id: NVIDIA was asked: ${outcome.requests}")
            val error = outcome.error as NearAIException?
            assertFalse(error?.code?.value?.startsWith("gpu.") == true, "$id: a gpu code without asking NVIDIA")
            outcome.verified?.let { assertEquals(GpuEvidence.NOT_PROVIDED, it.gpuEvidence, id) }
            val whole = expect.text("code")
            val aboutTheEvidence = whole != null && (whole.startsWith("gpu.") || whole == "policy.gpu_evidence_required" ||
                payload != null && (whole == "binding.nonce_mismatch" || c["collateral"] != null && whole == "input.invalid"))
            if (payload != null) withEvidence++
            if (expect.getValue("ok").jsonPrimitive.boolean) {
                val verified = assertNotNull(outcome.verified, "$id: $error")
                assertEquals(JsonObject(expect.getValue("result").jsonObject + ("gpu_evidence" to JsonPrimitive("not_provided"))), record(verified), id)
            } else if (error == null) {
                assertTrue(aboutTheEvidence, "$id: $whole became a result")
                became++
            } else if (error.code.value != whole) {
                assertTrue(aboutTheEvidence && error.code == ErrorCode.BINDING_MODEL_PUBLIC_KEY_MISMATCH, "$id: $whole became ${error.code}")
            }
        }
        assertTrue(cases.size == 149 && withEvidence == 14 && became >= 8, "${cases.size} $withEvidence $became")
    }

    @Test fun theGpuEvidenceIsReadOnce() = runBlocking<Unit> {
        val c = CrossCheck.cases(name).first { "nvidia_payload" in it.getValue("attestation").jsonObject && it.getValue("expect").jsonObject["ok"]?.jsonPrimitive?.boolean == true && it["collateral"] == null }
        val texts = mutableListOf<Int>()
        GoJson.onRead.set { texts += it }
        val verified = try {
            assertNotNull(run(c).verified)
        } finally {
            GoJson.onRead.remove()
        }
        assertEquals(GpuEvidence.VERIFIED, verified.gpuEvidence)
        assertEquals(1, texts.count { it == verified.report.nvidiaPayload!!.toByteArray().size }, "$texts")
        assertNull(assertNotNull(run(CrossCheck.cases(name).first { it.text("call") == "verify_gateway_attestation" && it.getValue("expect").jsonObject["ok"]?.jsonPrimitive?.boolean == true }).verified).gpuEvidence)
    }

    private fun envelopeVerifier(
        reportData: String, measurements: RuntimeMeasurements = RuntimeMeasurements(appId = "a1", snpLaunchMeasurement = "b2", composeHash = "c3"),
    ) = AttestationVerifier.withFixed(
        KdsWorld().environment(BlockingTransport()),
        fixedEnvelope = { _, _ -> VerifiedEnvelope.of(AuthenticatedQuote.of("UpToDate", emptyList(), Hex.decode(reportData)!!, ByteArray(0), ByteArray(0), null), measurements) },
    )

    private val nonce = "ab".repeat(32)
    private val signer = "aa".repeat(32)

    private fun envelopeReport(reportedQuoteData: String = "") = AttestationReport(
        nonce = nonce, signer = SigningIdentity(SigningAlgorithm.ED25519, signer), dstackAttestation = "0102", appCompose = "compose",
        reportedQuoteData = reportedQuoteData, signingPublicKey = signer, modelName = "m", instanceId = "i",
    )

    private fun code(call: suspend () -> Any?): ErrorCode = runBlocking {
        try {
            fail("expected a NearAIException, got ${call()}")
        } catch (e: NearAIException) {
            e.code
        }
    }

    @Test fun anEnvelopeReportVerifiesWithItsModuleMeasurements() = runBlocking<Unit> {
        val v = envelopeVerifier(signer + nonce).verifyModelAttestation(envelopeReport(), ClientBinding(nonce))
        assertTrue(v.tcbStatus == TcbStatus.UP_TO_DATE && v.advisoryIds.isEmpty() && v.bootMeasurements == null)
        assertTrue(v.deployment.appCompose == "compose" && v.deployment.runtimeMeasurements.snpLaunchMeasurement == "b2" && v.deployment.runtimeMeasurements.appId == "a1")
        assertTrue(v.deployment.composeManager == null && v.deploymentProvenance == DeploymentProvenance.NOT_CHECKED && v.gpuEvidence == GpuEvidence.NOT_PROVIDED)
        assertTrue(v.signingPublicKey == signer && v.signer.signingAddress == signer && v.modelName == "m" && v.instanceId == "i" && !v.isGateway)
    }

    @Test fun anEnvelopeReportIsBoundToTheNonceAndTheSigner() {
        val other = "cd".repeat(32)
        assertEquals(ErrorCode.BINDING_NONCE_MISMATCH, code { envelopeVerifier(signer + other).verifyModelAttestation(envelopeReport(), ClientBinding(nonce)) })
        assertEquals(ErrorCode.BINDING_REPORT_DATA_MISMATCH, code { envelopeVerifier(other + nonce).verifyModelAttestation(envelopeReport(), ClientBinding(nonce)) })
        assertEquals(
            ErrorCode.BINDING_REPORT_DATA_MISMATCH,
            code { envelopeVerifier(signer + nonce).verifyModelAttestation(envelopeReport(reportedQuoteData = other + nonce), ClientBinding(nonce)) },
        )
        assertEquals(ErrorCode.QUOTE_INVALID_RESULT, code { envelopeVerifier(signer).verifyModelAttestation(envelopeReport(), ClientBinding(nonce)) })
        var seen: String? = null
        val rejected = runBlocking {
            assertFailsWith<NearAIException> {
                envelopeVerifier(signer + nonce).verifyModelAttestation(envelopeReport(), ClientBinding(nonce)) { deployment ->
                    seen = deployment.runtimeMeasurements.composeHash
                    throw Denied()
                }
            }
        }
        assertTrue(rejected.code == ErrorCode.PROVENANCE_VERIFICATION_FAILED && rejected.cause is Denied && seen == "c3", "$rejected $seen")
    }

    private fun thrownInItsOwnJob(body: suspend () -> Throwable?): Throwable? {
        val seen = CompletableDeferred<Throwable?>()
        runBlocking {
            launch {
                try {
                    seen.complete(body())
                } catch (e: Throwable) {
                    seen.complete(e)
                }
            }.join()
        }
        return runBlocking { seen.await() }
    }

    @Test fun aCancelledVerificationReturnsNothing() {
        val case = named("model-ok")
        var verified: VerifiedAttestation? = null
        val thrown = thrownInItsOwnJob {
            currentCoroutineContext().cancel()
            val outcome = run(case)
            verified = outcome.verified
            outcome.error
        }
        assertIs<CancellationException>(thrown)
        assertNull(verified)
        assertNotNull(runBlocking { run(case) }.verified)
    }

    @Test fun aCancellationInTheDeploymentVerifierIsNotARejection() {
        val thrown = thrownInItsOwnJob {
            envelopeVerifier(signer + nonce).verifyModelAttestation(envelopeReport(), ClientBinding(nonce)) { throw CancellationException("cancelled") }
            null
        }
        assertIs<CancellationException>(thrown)
    }

    @Test fun theDeploymentVerifierSeesTheVerifiedDeployment() = runBlocking<Unit> {
        val c = named("manager-ok")
        val verifier = AttestationVerifier.withFixed(KdsWorld().environment(BlockingTransport()), fixedIntel = fixedIntel(c.getValue("quotes").jsonObject))
        var seen: MeasuredDeployment? = null
        val v = verifier.verifyModelAttestation(
            attestation(c.getValue("attestation").jsonObject), ClientBinding(c.getValue("binding").jsonObject.text("nonce")!!), deploymentVerifier = { seen = it },
        )
        assertTrue(seen == v.deployment && v.deployment.composeManager?.actions?.size == 2 && v.deploymentProvenance == DeploymentProvenance.VERIFIED)
        assertEquals(listOf("model"), v.deployment.composeManager?.actions?.first()?.services)
    }

    @Test fun aVerifiedAttestationGivesTheNextLayersTheirInputs() = runBlocking<Unit> {
        val model = assertNotNull(run(named("ecdsa-model-with-the-04-prefix")).verified)
        val key = model.e2eeModelKey()
        assertTrue(key.signingAlgorithm == SigningAlgorithm.ECDSA && key.publicKey == model.signingPublicKey && key.publicKey.length == 128)
        val gateway = assertNotNull(run(named("gateway-ok")).verified)
        assertNull(gateway.signingPublicKey)
        assertEquals(ErrorCode.E2EE_MODEL_PUBLIC_KEY_REQUIRED, assertFailsWith<NearAIException> { gateway.e2eeModelKey() }.code)
        val withoutKey = assertNotNull(run(named("ecdsa-model-without-a-public-key")).verified)
        assertEquals(ErrorCode.E2EE_MODEL_PUBLIC_KEY_REQUIRED, assertFailsWith<NearAIException> { withoutKey.e2eeModelKey() }.code)
        for ((algorithm, length, otherAlgorithm) in listOf(Triple(SigningAlgorithm.ED25519, 32, SigningAlgorithm.ECDSA), Triple(SigningAlgorithm.ECDSA, 20, SigningAlgorithm.ED25519))) {
            fun identity(byte: String, algo: SigningAlgorithm = algorithm) = SigningIdentity(algo, byte.repeat(length))
            val signer = identity("ab")
            val items = listOf(
                VerifiedAttestation.forTest(identity("cd")), VerifiedAttestation.forTest(signer),
                VerifiedAttestation.forTest(SigningIdentity(algorithm, "0X" + "AB".repeat(length))),
            )
            fun receipt(kind: String, who: SigningIdentity) = CompletionSignature.of(kind, "", "", who)
            fun refused(body: () -> Any?) = assertFailsWith<NearAIException> { body() }
            val matches = receipt("provider_tee", signer).modelAttestations(items + items[2])
            assertEquals(listOf(items[1], items[2], items[2]), matches)
            assertEquals(1, receipt("provider_tee", signer).modelAttestations(listOf(items[1])).size)
            val none = refused { receipt("provider_tee", signer).modelAttestations(emptyList()) }
            assertTrue(none.code == ErrorCode.API_MODEL_ATTESTATION_NOT_FOUND && none.details == mapOf("matches" to 0), "$none")
            assertEquals(ErrorCode.API_INVALID_INPUT, refused { receipt("gateway", signer).modelAttestations(items) }.code)
            assertEquals(ErrorCode.API_MODEL_ATTESTATION_NOT_FOUND, refused { receipt("provider_tee", identity("ef")).modelAttestations(items) }.code)
            assertEquals(
                ErrorCode.API_MODEL_ATTESTATION_NOT_FOUND,
                refused { receipt("provider_tee", SigningIdentity(otherAlgorithm, signer.signingAddress)).modelAttestations(items) }.code,
            )
        }
    }

    @Test fun anAbsentModuleMeasurementIsNullNeverEmpty() = runBlocking<Unit> {
        val module = RuntimeMeasurements("", "", "", "", "", "")
        val v = envelopeVerifier(signer + nonce, module).verifyModelAttestation(envelopeReport(), ClientBinding(nonce))
        assertEquals(RuntimeMeasurements(), v.deployment.runtimeMeasurements)
    }

    @Test fun theDefaultsAreUpstreams() {
        assertEquals(listOf(TcbStatus.UP_TO_DATE, TcbStatus.OUT_OF_DATE, TcbStatus.TD_RELAUNCH_ADVISED), AttestationVerifier.DEFAULT_ACCEPTED_TCB_STATUSES)
        assertTrue(DeploymentProvenance.NOT_CHECKED.value == "not_checked" && DeploymentProvenance.VERIFIED.value == "verified")
        assertTrue(GpuEvidence.NOT_PROVIDED.value == "not_provided" && GpuEvidence.VERIFIED.value == "verified")
        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> { (AttestationVerifier.DEFAULT_ACCEPTED_TCB_STATUSES as MutableList<TcbStatus>).clear() }
    }

    @Test fun withoutAnEngineEveryFunctionSaysSo() = runBlocking<Unit> {
        val blocked = BlockingTransport()
        val world = KdsWorld()
        val verifier = AttestationVerifier(SdkEnvironment(blocked, world.clock, caches = world.caches))
        val report = AttestationReport(intelQuote = "00")
        val errors = listOf(
            assertFailsWith<NearAIException> { verifier.verifyGatewayAttestation(report, ClientBinding("")) },
            assertFailsWith<NearAIException> { verifier.verifyModelAttestation(report, ClientBinding("")) },
            assertFailsWith<NearAIException> { verifier.intelCollateralParams("00") }, assertFailsWith<NearAIException> { verifier.modelCpuCollateralParams(report) },
            assertFailsWith<NearAIException> { verifier.modelCollateralParams(report) }, assertFailsWith<NearAIException> { verifier.modelIntelQuote(report) },
        )
        for (error in errors) {
            assertTrue(error.code == ErrorCode.API_INVALID_INPUT && error.details == mapOf("field" to "verifierEngine") && !error.isRetryable, "$error")
        }
        assertTrue(blocked.attempts.isEmpty())
    }

    @Test fun suppliedCollateralKeepsItsOwnCopies() {
        val body = byteArrayOf(1, 2, 3)
        val response = IntelPcsResponse(body, HttpHeaders.of("A" to "b"))
        val intel = IntelTdxCollateral(response, response, response, body)
        val nvidia = GpuCollateral("p", "t", body)
        val amd = CpuCollateral.Amd(SnpCollateral(body, body, null))
        body[0] = 9
        response.body[1] = 9
        intel.rootCaCrl[1] = 9
        nvidia.trustedJwks[1] = 9
        amd.collateral.crl[1] = 9
        for (kept in listOf(response.body, intel.rootCaCrl, nvidia.trustedJwks, amd.collateral.crl, amd.collateral.vcek)) assertContentEquals(byteArrayOf(1, 2, 3), kept)
        assertTrue(amd.collateral.chain == null && response.headers["a"] == "b" && intel.pckCertificate == null)
        val model = ModelCollateral(CpuCollateral.Intel(intel))
        assertTrue(model.gpu == null && model.composeManager == null && (model.cpu as CpuCollateral.Intel).collateral === intel)
        assertContentEquals(byteArrayOf(0x30, 0x00), LocalCollateral.crlBytes(" 3000\n".toByteArray()))
        assertContentEquals(byteArrayOf(0x30, 0x7f), LocalCollateral.crlBytes(byteArrayOf(0x30, 0x7f)))
        for (bad in listOf("", "1x", "zz", "\n", " 30 00")) assertNull(LocalCollateral.crlBytes(bad.toByteArray()), bad)
        assertContentEquals("0x3000".toByteArray(), LocalCollateral.crlBytes("0x3000".toByteArray()))
    }
}

class TdxResultChecksTest {
    private val baseline = Json.parseToJsonElement(TestFiles.file("verifier-fixtures/go/internal/dcap/testdata/native_verified_report.json").readText()).jsonObject

    private fun core(status: String, debug: Boolean, lengths: Triple<Int, Int, Int>, policy: TcbPolicy): String {
        val fields = baseline.getValue("report").jsonObject
        fun sized(name: String, bytes: Int) = name to JsonPrimitive(fields.getValue(name).jsonPrimitive.content.padEnd(128, '0').take(bytes * 2))
        val attributes = (if (debug) "01" else "00") + fields.getValue("td_attributes").jsonPrimitive.content.drop(2)
        val report = JsonObject(
            fields + sized("report_data", lengths.first) + sized("mr_config_id", lengths.second) + sized("rt_mr3", lengths.third) +
                ("td_attributes" to JsonPrimitive(attributes)),
        )
        val verified = TestReports.verifiedTdx(JsonObject(baseline + ("status" to JsonPrimitive(status)) + ("report" to report)).toString())
        return try {
            HardwareClaims.fromVerifiedTdx(verified, policy)
            "ok"
        } catch (e: VerifierException.Check) {
            e.code + (e.details["actual"]?.let { " $it" } ?: "")
        }
    }

    private fun seam(status: String, debug: Boolean, lengths: Triple<Int, Int, Int>, policy: TcbPolicy): String = try {
        FixedIntelQuote.of(status, emptyList(), debug, ByteArray(lengths.first), ByteArray(lengths.second), ByteArray(lengths.third)).accepted(policy)
        "ok"
    } catch (e: NearAIException) {
        e.code.value + (e.details["actual"]?.let { " $it" } ?: "")
    }

    @Test fun theCoreAndTheFixedAnswersAgreeOnEveryResult() {
        val statuses = TcbPolicy.KNOWN_STATUSES.map { it.value }.sorted() + listOf("Bogus", "", "uptodate")
        val shapes = listOf(Triple(64, 48, 48), Triple(63, 48, 48), Triple(64, 47, 48), Triple(64, 48, 47), Triple(0, 48, 48))
        val seen = mutableMapOf<String, Int>()
        var combinations = 0
        for (status in statuses) for (debug in listOf(false, true)) for (shape in shapes) {
            for (policy in listOf(TcbPolicy(), TcbPolicy(listOf(TcbStatus(status))), TcbPolicy(TcbStatus.listOf("UpToDate")), TcbPolicy(emptyList()), TcbPolicy(statuses.map { TcbStatus(it) }))) {
                val answer = core(status, debug, shape, policy)
                assertEquals(answer, seam(status, debug, shape, policy), "$status debug=$debug $shape ${policy.acceptedStatuses}")
                seen.merge(answer.substringBefore(' '), 1, Int::plus)
                combinations++
            }
        }
        assertEquals(13 * 2 * 5 * 5, combinations)
        assertEquals(setOf("ok", ErrorCode.QUOTE_INVALID_RESULT.value, ErrorCode.POLICY_DEBUG_ENABLED.value, ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED.value), seen.keys)
        assertTrue(seen.values.all { it >= 10 }, "$seen")
        assertEquals(ErrorCode.QUOTE_INVALID_RESULT.value, seam("Bogus", true, Triple(63, 48, 48), TcbPolicy(emptyList())))
        assertEquals(ErrorCode.QUOTE_INVALID_RESULT.value, seam("Bogus", true, Triple(64, 48, 48), TcbPolicy(emptyList())))
        assertEquals(ErrorCode.POLICY_DEBUG_ENABLED.value, seam("Revoked", true, Triple(64, 48, 48), TcbPolicy(emptyList())))
        assertEquals(ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED.value + " Revoked", seam("Revoked", false, Triple(64, 48, 48), TcbPolicy()))
        assertEquals(64, Hex.decode(baseline.getValue("report").jsonObject.getValue("report_data").jsonPrimitive.content)!!.size)
    }
}
