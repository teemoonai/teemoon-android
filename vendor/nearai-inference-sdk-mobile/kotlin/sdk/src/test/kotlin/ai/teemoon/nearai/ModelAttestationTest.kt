package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Bytes
import ai.teemoon.nearai.crypto.Hex
import ai.teemoon.nearai.json.GoJson
import ai.teemoon.nearai.testing.BlockingTransport
import ai.teemoon.nearai.testing.FixtureTransport
import ai.teemoon.nearai.testing.FixtureTransport.Exchange
import ai.teemoon.nearai.testing.FixtureTransport.Reply
import ai.teemoon.nearai.verifier.TcbPolicy
import ai.teemoon.nearai.verifier.TcbStatus
import ai.teemoon.nearai.verifier.TestReports
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class ModelReportRuleTest {
    private val seed = ByteArray(32) { 7 }
    private val otherSeed = ByteArray(32) { 9 }
    private val other = TestCloud.Signer(otherSeed)
    private val last = TestCloud.Signer(seed, instanceId = "last")

    private fun world(extra: List<TestCloud.Signer>, signer: TestCloud.Signer = last, change: TestCloud.Options.() -> TestCloud.Options = { this }): ClientWorld {
        val world = ClientWorld(TestCloud.Options(tee = true, signer = signer, extraSigners = extra).change())
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json("""{"id":"chat-1","choices":[{"message":{"content":"answer"}}]}""")))
        return world
    }

    @Test fun theCallersPlatformPolicyHoldsForEveryReport() = runBlocking<Unit> {
        val old = TestCloud.Signer(otherSeed, tcbStatus = "OutOfDate")
        for (world in listOf(world(listOf(old)), world(listOf(other), TestCloud.Signer(seed, tcbStatus = "OutOfDate")))) {
            val client = world.client { modelAcceptedTcbStatuses = listOf(TcbStatus.UP_TO_DATE) }
            expectCode(ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED) { client.verify(TestCloud.MODEL) }
            assertTrue(world.cloud.requests("/chat/completions").isEmpty())
            assertTrue(client.engine.snapshot.sessions.isEmpty())
            client.closeAndJoin()
        }
        val client = world(listOf(old)).client()
        assertEquals(listOf(TcbStatus.OUT_OF_DATE, TcbStatus.UP_TO_DATE), client.verify(TestCloud.MODEL).models.map { it.tcbStatus })
        client.closeAndJoin()
    }

    @Test fun gpuEvidenceIsRequiredOfEveryReport() = runBlocking<Unit> {
        for (world in listOf(world(listOf(other), TestCloud.Signer(seed, gpuEvidence = true)), world(listOf(TestCloud.Signer(otherSeed, gpuEvidence = true))))) {
            val client = world.client {
                requireGpuEvidence = true
                modelGpu = GpuVerifiers(NvidiaGpuVerifier { })
            }
            expectCode(ErrorCode.POLICY_GPU_EVIDENCE_REQUIRED) { client.verify(TestCloud.MODEL) }
            client.closeAndJoin()
        }
    }

    @Test fun theGPUVerifierIsAskedAboutEveryReportAndOneRefusalRefusesThemAll() = runBlocking<Unit> {
        for (refusal in listOf(null, 0, 1)) {
            val asked = AtomicInteger()
            val world = world(listOf(TestCloud.Signer(otherSeed, gpuEvidence = true)), TestCloud.Signer(seed, gpuEvidence = true))
            val client = world.client {
                modelGpu = GpuVerifiers(NvidiaGpuVerifier { if (asked.getAndIncrement() == refusal) throw NearAIException(ErrorCode.GPU_ATTESTATION_REJECTED) })
            }
            if (refusal == null) {
                assertEquals(listOf(GpuEvidence.VERIFIED, GpuEvidence.VERIFIED), client.verify(TestCloud.MODEL).models.map { it.gpuEvidence })
                assertEquals(2, asked.get())
            } else {
                expectCode(ErrorCode.GPU_ATTESTATION_REJECTED) { client.verify(TestCloud.MODEL) }
                assertTrue(client.engine.snapshot.sessions.isEmpty())
            }
            client.closeAndJoin()
        }
    }

    @Test fun theDeploymentVerifierIsAskedAboutEveryReportAlsoOfInstancesThatShareAKey() = runBlocking<Unit> {
        for (refusal in listOf(null, 0, 1)) {
            val asked = AtomicInteger()
            val client = world(listOf(TestCloud.Signer(seed, instanceId = "first"))).client {
                modelDeploymentVerifier = DeploymentVerifier { if (asked.getAndIncrement() == refusal) throw IllegalStateException("no") }
            }
            if (refusal == null) {
                val provenance = client.verify(TestCloud.MODEL).models.map { it.deploymentProvenance }
                assertEquals(listOf(DeploymentProvenance.VERIFIED, DeploymentProvenance.VERIFIED), provenance)
                assertEquals(2, asked.get())
            } else {
                expectCode(ErrorCode.PROVENANCE_VERIFICATION_FAILED) { client.verify(TestCloud.MODEL) }
                assertTrue(client.engine.snapshot.sessions.isEmpty())
            }
            client.closeAndJoin()
        }
    }

    @Test fun aReceiptNamesEveryReportUnderItsSignerAndNoOther() = runBlocking<Unit> {
        val named = TestCloud.Signer(otherSeed, instanceId = "other")
        val client = world(listOf(TestCloud.Signer(seed, instanceId = "first"), named)).client()
        val reply = client.chat.completions.create(TestCloud.MODEL, listOf(ChatMessage.user("review")))
        val receipt = client.verifyResponse(reply)
        assertTrue(receipt.signatureKind == SignatureKind.PROVIDER_TEE && receipt.attestation.instanceId == "first")
        assertEquals(listOf("first", "last"), receipt.attestations.map { it.instanceId }, "every instance under the signer, not one of them")
        client.closeAndJoin()
        val second = world(listOf(named)) { copy(receiptSigner = other) }.client()
        second.chat.completions.create(TestCloud.MODEL, listOf(ChatMessage.user("review")))
        assertEquals(listOf("other"), second.verifyResponse("chat-1").attestations.map { it.instanceId })
        second.closeAndJoin()
    }

    @Test fun aRelaysKeyConfigurationSignedByAModelsKeyIsRefused() = runBlocking<Unit> {
        val config = byteArrayOf(1, 0, 32) + ByteArray(32) { 0x42 } + byteArrayOf(0, 4, 0, 1, 0, 1)
        val world = world(listOf(other)) { copy(ohttp = OhttpAttestation(SigningAlgorithm.ED25519, other.address, hex(config), other.sign(config))) }
        val client = world.client { ohttp = true }
        expectCode(ErrorCode.OHTTP_SIGNER_MISMATCH) { client.verify(TestCloud.MODEL) }
        client.closeAndJoin()
    }
}

class ModelHardwareTest {
    private fun replies(scripted: JsonElement): List<Reply> = scripted.jsonArray.map { it.jsonObject }.map { reply ->
        val headers = reply["headers"]?.jsonObject?.map { (name, value) ->
            val text = value.jsonPrimitive.content
            name to if (text.startsWith("@")) String(CrossCheck.repoFile(text), Charsets.UTF_8) else text
        } ?: emptyList()
        Reply.Response(reply.getValue("status").jsonPrimitive.int, HttpHeaders(headers), reply["body"]?.let { CrossCheck.repoFile(it.jsonPrimitive.content) } ?: ByteArray(0))
    }

    private fun intel(p: IntelCollateralParams) = buildJsonObject { put("fmspc", p.fmspc); put("ca", p.ca) }

    private fun cpu(p: CpuCollateralParams) = when (p) {
        is CpuCollateralParams.Intel -> buildJsonObject { put("kind", "intel"); put("fmspc", p.params.fmspc); put("ca", p.params.ca) }
        is CpuCollateralParams.Amd -> buildJsonObject {
            put("kind", "amd"); put("crl_path", p.params.crlPath); put("vcek_path", p.params.vcekPath ?: ""); put("chain_path", p.params.chainPath ?: "")
        }
    }

    @Test fun crossCheckCasesGiveTheExpectedResults() = runBlocking<Unit> {
        val name = "model-hardware"
        val cases = CrossCheck.cases(name)
        val results = cases.map { case ->
            val id = case.getValue("id").jsonPrimitive.content
            val fields = case["attestation"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
            fun fileHex(field: String): String? = fields[field]?.let { hex(CrossCheck.repoFile(it)) }
            val model = AttestationReport(
                dstackAttestation = fileHex("dstack") ?: fields["dstack_hex"] ?: "",
                intelQuote = fileHex("intel_quote") ?: "",
                appCompose = fields["app_compose"] ?: "",
                composeManagerAttestation = fileHex("compose_manager_quote")?.let { ComposeManagerAttestation(intelQuote = it) },
            )
            val quoteHex = case["quote"]?.let { hex(CrossCheck.repoFile(it.jsonPrimitive.content)) } ?: case["quote_hex"]?.jsonPrimitive?.content ?: ""
            val world = KdsWorld(start = Instant.ofEpochSecond(case["now"]?.jsonPrimitive?.long ?: 1_751_328_000))
            val exchanges = mutableListOf<Exchange>()
            for ((url, scripted) in case["pccs"]?.jsonObject ?: JsonObject(emptyMap())) exchanges += Exchange("GET", url, replies(scripted))
            val kds = case["kds"]?.jsonObject ?: JsonObject(emptyMap())
            if (kds.isNotEmpty()) {
                val paths = Turin.detachedReport.paths
                for ((kind, path) in listOf("crl" to paths.crlPath, "vcek" to paths.vcekPath!!, "chain" to paths.chainPath!!)) {
                    kds[kind]?.let { exchanges += Exchange("GET", Turin.KDS + path, replies(it)) }
                }
            }
            val transport = FixtureTransport(exchanges)
            val environment = world.environment(transport)
            val call = case.getValue("call").jsonPrimitive.content
            var result: Map<String, JsonElement> = try {
                val answer: Map<String, JsonElement> = when (call) {
                    "parse_intel_collateral_params" -> mapOf("intel" to intel(AttestationVerifier(environment).intelCollateralParams(quoteHex)))
                    "parse_model_cpu_collateral_params" -> mapOf("cpu" to cpu(AttestationVerifier(environment).modelCpuCollateralParams(model)))
                    "parse_model_collateral_params" -> {
                        val params = AttestationVerifier(environment).modelCollateralParams(model)
                        mapOf("cpu" to cpu(params.cpu), "compose_manager" to (params.composeManager?.let(::intel) ?: JsonNull))
                    }
                    "model_intel_quote" -> {
                        val quote = assertNotNull(IntelCpuVerifier.unhex(AttestationVerifier(environment).modelIntelQuote(model)), id)
                        mapOf("quote_sha256" to JsonPrimitive(hex(MessageDigest.getInstance("SHA-256").digest(quote))))
                    }
                    "verify_model_hardware" -> {
                        val policy = case["accepted_tcb_statuses"]?.jsonArray?.let { statuses -> TcbPolicy(statuses.map { TcbStatus(it.jsonPrimitive.content) }) } ?: TcbPolicy()
                        val intel = IntelCpuVerifier.default(case["pccs_url"]?.jsonPrimitive?.content, environment)
                        val amd = AmdCpuVerifier.default(environment = environment)
                        val verified = ModelHardware.verify(model, policy, { quote, tcb -> intel.verify(quote, tcb) }, { report, tcb -> amd.verify(report, tcb) }, environment)
                        val m = verified.measurements
                        mapOf(
                            "report_data" to JsonPrimitive(verified.claims.reportData),
                            "measurements" to buildJsonObject {
                                put("app_id", m.appId ?: ""); put("mr_kms", m.mrKms ?: ""); put("instance_id", m.instanceId ?: "")
                                put("snp_launch_measurement", m.snpLaunchMeasurement ?: ""); put("os_image_hash", m.osImageHash ?: ""); put("compose_hash", m.composeHash ?: "")
                            },
                        )
                    }
                    else -> fail("$id: unknown call $call")
                }
                answer + ("ok" to JsonPrimitive(true))
            } catch (e: NearAIException) {
                mapOf("ok" to JsonPrimitive(false), "code" to JsonPrimitive(e.code.value), "retryable" to JsonPrimitive(e.isRetryable))
            }
            if (call == "verify_model_hardware" && case["count_requests"]?.jsonPrimitive?.boolean != false) {
                val requests = transport.requests.map { request ->
                    if (!request.url.startsWith(Turin.KDS)) {
                        "GET ${request.url}"
                    } else {
                        val path = java.net.URI(request.url).path
                        "KDS " + if (path.endsWith("/crl")) "crl" else if (path.endsWith("/cert_chain")) "chain" else "vcek"
                    }
                }.sorted()
                result = result + ("requests" to JsonArray(requests.map { JsonPrimitive(it) }))
                assertTrue(transport.unexpected.isEmpty(), "$id: ${transport.unexpected.map { it.url }}")
            }
            JsonObject(mapOf("id" to JsonPrimitive(id)) + result)
        }
        CrossCheck.compare(cases, results)
        CrossCheck.write(name, results)
    }

    @Test fun theDeploymentCheckIsGivenTheReportsAppCompose() = runBlocking<Unit> {
        val vector = Json.parseToJsonElement(TestFiles.file("verifier-fixtures/derived/tdx-runtime-events-v2.json").readText()).jsonObject
        val claims = TestReports.claims(vector.getValue("claims").toString())
        val envelope = vector.getValue("valid").jsonObject.getValue("attestation").jsonPrimitive.content
        val compose = vector.getValue("app_compose").jsonPrimitive.content
        val environment = KdsWorld().environment(BlockingTransport())
        val asked = mutableListOf<String>()
        suspend fun verify(appCompose: String) = ModelHardware.verify(
            AttestationReport(dstackAttestation = envelope, appCompose = appCompose), TcbPolicy(), { quote, _ -> claims.also { asked += quote } },
            { _, _ -> fail("the envelope holds a TDX quote") }, environment,
        )
        val verified = verify(compose)
        assertTrue(verified.claims == claims && asked == listOf("aa"), "$asked")
        for (other in listOf("", "$compose ", "{\"a\":1}")) {
            val refused = assertFailsWith<NearAIException>(other) { verify(other) }
            assertEquals(ErrorCode.MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH, refused.code, "$other: $refused ${refused.cause}")
        }
        val tampered = vector.getValue("tampered_preimage").jsonObject.getValue("attestation").jsonPrimitive.content
        assertFailsWith<NearAIException> {
            ModelHardware.verify(AttestationReport(dstackAttestation = tampered, appCompose = compose), TcbPolicy(), { _, _ -> claims }, { _, _ -> fail("TDX") }, environment)
        }
    }

    @Test fun theLookupFunctionsMakeNoRequest() = runBlocking<Unit> {
        val blocked = BlockingTransport()
        val environment = KdsWorld().environment(blocked)
        val model = AttestationReport(dstackAttestation = hex(TestFiles.file(Turin.DETACHED).readBytes()))
        val params = AttestationVerifier(environment).modelCollateralParams(model)
        val amd = (params.cpu as? CpuCollateralParams.Amd)?.params ?: fail("expected AMD lookup inputs")
        assertTrue(amd.crlPath == Turin.detachedReport.paths.crlPath && amd.vcekPath == Turin.detachedReport.paths.vcekPath && params.composeManager == null)
        assertEquals(params, AttestationVerifier(environment).modelCollateralParams(model))
        assertEquals(params.cpu, AttestationVerifier(environment).modelCpuCollateralParams(model))
        assertTrue(blocked.attempts.isEmpty())
    }

    @Test fun withoutAnEngineTheLookupFunctionsSaySo() = runBlocking<Unit> {
        val blocked = BlockingTransport()
        val world = KdsWorld()
        val environment = SdkEnvironment(blocked, world.clock, caches = world.caches)
        val model = AttestationReport(intelQuote = "00")
        val errors = listOf(
            nearAIError { AttestationVerifier(environment).intelCollateralParams("00") }, nearAIError { AttestationVerifier(environment).modelCpuCollateralParams(model) },
            nearAIError { AttestationVerifier(environment).modelCollateralParams(model) }, nearAIError { AttestationVerifier(environment).modelIntelQuote(model) },
            nearAIError { ModelHardware.verify(model, TcbPolicy(), { _, _ -> fail("no engine, no verification") }, { _, _ -> fail("no engine, no verification") }, environment) },
        )
        for (error in errors) {
            assertTrue(error.code == ErrorCode.API_INVALID_INPUT && error.details == mapOf("field" to "verifierEngine") && !error.isRetryable, "$error")
        }
        assertTrue(blocked.attempts.isEmpty())
    }

    @Test fun attestationsArePlainValues() {
        val entries = mutableListOf(EventLog.Entry(imr = 3, digest = "00"))
        val actions = mutableListOf(ComposeManagerAction(mapOf("action" to ComposeManagerAction.Value.Text("deploy"), "timestamp" to ComposeManagerAction.Value.Text("t"))))
        val log = EventLog(entries)
        val manager = ComposeManagerAttestation(actions = actions, actionsHash = "h", nonce = "n", intelQuote = "q", eventLog = log, reportedQuoteData = "r")
        val a = AttestationReport(composeManagerAttestation = manager, eventLog = log, dstackAttestation = "d", nvidiaPayload = "{}", signer = SigningIdentity(SigningAlgorithm.ED25519, "00"))
        val b = AttestationReport(composeManagerAttestation = ComposeManagerAttestation(actions.toList(), "h", "n", "q", EventLog(entries.toList()), "r"), eventLog = EventLog(entries.toList()), dstackAttestation = "d", nvidiaPayload = "{}", signer = SigningIdentity(SigningAlgorithm.ED25519, "00"))
        assertTrue(a == b && a.hashCode() == b.hashCode() && manager == b.composeManagerAttestation)
        assertNotEquals(a, AttestationReport(eventLog = log, dstackAttestation = "d"))
        assertNotEquals(a, AttestationReport(composeManagerAttestation = manager, eventLog = EventLog(emptyList()), dstackAttestation = "d", nvidiaPayload = "{}", signer = SigningIdentity(SigningAlgorithm.ED25519, "00")))
        entries.clear()
        actions.clear()
        assertEquals(listOf(EventLog.Entry(imr = 3, digest = "00")), a.eventLog?.entries)
        assertEquals(1, manager.actions?.size)
        assertEquals(a, b)
        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> { (a.eventLog!!.entries as MutableList<EventLog.Entry>).clear() }
        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> { (manager.actions as MutableList<ComposeManagerAction>).clear() }
        val empty = AttestationReport()
        assertTrue(empty.dstackAttestation == "" && empty.intelQuote == "" && empty.eventLog == null && empty.composeManagerAttestation == null && empty.nvidiaPayload == null && empty.signer == null)
        assertFalse(a.toString().contains("@"), a.toString())
        assertNull(ComposeManagerAttestation().actions)
        assertNull(ComposeManagerAttestation().eventLog)
    }
}

class VerifySideBySideTest {
    private val GUARD = 180.seconds
    private fun signer(n: Int, debug: Boolean = false) = TestCloud.Signer(ByteArray(32) { (n + 40).toByte() }, debug = debug)

    private suspend fun within(what: String, condition: () -> Boolean) {
        withTimeoutOrNull(GUARD) { while (!condition()) delay(2.milliseconds) }
        assertTrue(condition(), "never happened: $what")
    }

    private suspend fun failure(block: suspend () -> Any?): NearAIException {
        val error = withTimeout(GUARD) { runCatching { block() }.exceptionOrNull() }
        return assertNotNull(error as? NearAIException, "expected an SDK error, got $error")
    }

    private suspend fun settle() = delay(150.milliseconds)
    private val callers = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test fun aFailureThatArrivesLastStillFailsTheWhole() = runBlocking<Unit> {
        val bad = signer(2, debug = true)
        val gate = TestGate()
        val world = SideBySideWorld(
            TestCloud.Options(tee = true, extraSigners = listOf(signer(1), bad)),
            onQuote = { who -> if (who == "model:${bad.address}") gate.wait() },
        )
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json("""{"id":"chat-1","choices":[]}""")))
        val engine = world.engine()
        val client = InferenceClient.of(engine)
        val sending = callers.async { runCatching { client.send(inferenceRequest()) }.exceptionOrNull() }
        within("all three reports are being verified") { world.began.count { it.startsWith("model:") } == 3 }
        settle()
        gate.open()
        val error = withTimeout(GUARD) { sending.await() }
        assertEquals(ErrorCode.POLICY_DEBUG_ENABLED, (error as? NearAIException)?.code, "$error")
        assertTrue(engine.snapshot.sessions.isEmpty() && engine.snapshot.pending == 0, "something is kept of a verification that failed")
        assertTrue(world.cloud.requests("/chat/completions").isEmpty(), "an inference request left although a report failed")
        withTimeout(GUARD) { engine.close() }
        val hardwareGate = TestGate()
        val one = SideBySideWorld(
            TestCloud.Options(tee = true, gpuPayload = true, signer = signer(3, debug = true)),
            onQuote = { who -> if (who.startsWith("model:")) hardwareGate.wait() },
        )
        val fetched = one.reports()
        val verifying = callers.async { runCatching { one.verifier.verifyModelAttestation(fetched.attestations[0], fetched.clientBinding) }.exceptionOrNull() }
        within("NVIDIA was asked while the hardware evidence was out") { "nvidia-verdict" in one.began && "nvidia-keys" in one.began }
        settle()
        hardwareGate.open()
        assertEquals(ErrorCode.POLICY_DEBUG_ENABLED, (withTimeout(GUARD) { verifying.await() } as? NearAIException)?.code)
        val verdictGate = TestGate()
        val other = SideBySideWorld(
            TestCloud.Options(tee = true, gpuPayload = true),
            onRequest = { what -> if (what == "nvidia-verdict") verdictGate.wait() },
            verdict = "wrong-signature",
        )
        val second = other.reports()
        val judging = callers.async { runCatching { other.verifier.verifyModelAttestation(second.attestations[0], second.clientBinding) }.exceptionOrNull() }
        within("the hardware evidence was answered while NVIDIA was out") { other.began.any { it.startsWith("model:") } && "nvidia-verdict" in other.began }
        settle()
        verdictGate.open()
        val gpu = withTimeout(GUARD) { judging.await() } as? NearAIException
        assertTrue(gpu?.code?.value?.startsWith("gpu.") == true, "expected NVIDIA's refusal, got $gpu")
        callers.cancel()
    }

    @Test fun modelReportsAreVerifiedSideBySideAndTheFirstFailureInTheirOrderIsTheAnswer() = runBlocking<Unit> {
        val signers = listOf(signer(1), signer(2, debug = true), signer(3), signer(4), signer(5))
        val gates = ConcurrentHashMap<String, TestGate>()
        val running = AtomicInteger()
        val most = AtomicInteger()
        val world = SideBySideWorld(
            TestCloud.Options(tee = true, extraSigners = signers),
            onQuote = { who ->
                if (who.startsWith("model:")) {
                    most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                    try {
                        gates.getOrPut(who) { TestGate() }.wait()
                        if (who == "model:${signers[3].address}") throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED)
                    } finally {
                        running.decrementAndGet()
                    }
                }
            },
        )
        fun open(index: Int) = gates.getValue("model:" + (signers + world.cloud.options.signer)[index].address).open()
        val engine = world.engine()
        val verifying = callers.async { runCatching { engine.verify(TestCloud.MODEL, forceRefresh = false) }.exceptionOrNull() }
        within("four reports are being verified at once") { running.get() == InferenceEngine.REPORTS_VERIFIED_AT_ONCE }
        settle()
        assertEquals(4, running.get(), "more than four reports were verified at once")
        open(3)
        settle()
        open(0)
        open(2)
        settle()
        open(1)
        val error = withTimeout(GUARD) { verifying.await() }
        assertEquals(ErrorCode.POLICY_DEBUG_ENABLED, (error as? NearAIException)?.code, "$error")
        assertEquals(4, most.get())
        assertEquals(4, world.began.count { it.startsWith("model:") }, "${world.began}")
        assertTrue(engine.snapshot.sessions.isEmpty())
        withTimeout(GUARD) { engine.close() }
        callers.cancel()
    }

    @Test fun theModelsMetadataAndReportsAreAskedForTogetherAndTheMetadataIsJudgedFirst() = runBlocking<Unit> {
        val metadata = TestGate()
        val reports = TestGate()
        val world = SideBySideWorld(TestCloud.Options(tee = true, metadataGate = metadata, modelReportGate = reports))
        val engine = world.engine()
        val verifying = callers.async { runCatching { engine.verify(TestCloud.MODEL, forceRefresh = false) } }
        within("the metadata and the reports are both asked for") { "metadata" in world.began && "model-reports" in world.began }
        assertTrue(world.began.indexOf("gateway") < world.began.indexOf("metadata") && world.began.indexOf("gateway") < world.began.indexOf("model-reports"), "${world.began}")
        assertFalse(verifying.isCompleted)
        metadata.open()
        reports.open()
        assertEquals(1, withTimeout(GUARD) { verifying.await() }.getOrThrow().models.size)
        withTimeout(GUARD) { engine.close() }
        val late = TestGate()
        val failing = SideBySideWorld(TestCloud.Options(tee = true, metadataGate = late, metadataStatus = 500))
        val second = failing.engine()
        val refused = callers.async { runCatching { second.verify(TestCloud.MODEL, forceRefresh = false) }.exceptionOrNull() }
        within("the reports were served") { failing.cloud.modelReports == 1 }
        settle()
        late.open()
        val error = withTimeout(GUARD) { refused.await() } as? NearAIException
        assertTrue(error?.code == ErrorCode.API_HTTP_STATUS && error.details["status"] == 500, "$error")
        assertTrue(failing.began.none { it.startsWith("model:") }, "a report was verified although the metadata failed: ${failing.began}")
        withTimeout(GUARD) { second.close() }
        for (options in listOf(TestCloud.Options(modelReportStatus = 500), TestCloud.Options(modelReportGate = TestGate()))) {
            val plain = SideBySideWorld(options)
            val third = plain.engine()
            val result = withTimeout(GUARD) { third.verify(TestCloud.MODEL, forceRefresh = false) }
            assertTrue(result.models.isEmpty())
            withTimeout(GUARD) { third.close() }
        }
        callers.cancel()
    }

    @Test fun theGPUAndManagerLookupsStartWithTheReportAndAreJudgedInUpstreamsOrder() = runBlocking<Unit> {
        val hardware = TestGate()
        val world = SideBySideWorld(
            TestCloud.Options(tee = true, composeManager = true, gpuPayload = true),
            onQuote = { who -> if (who.startsWith("model:")) hardware.wait() },
        )
        val fetched = world.reports()
        val verifying = callers.async { runCatching { world.verifier.verifyModelAttestation(fetched.attestations[0], fetched.clientBinding) } }
        within("the manager's quote and NVIDIA are asked while the hardware evidence is out") {
            world.began.any { it.startsWith("manager:") } && "nvidia-verdict" in world.began && world.began.any { it.startsWith("model:") }
        }
        assertFalse(verifying.isCompleted)
        hardware.open()
        val verified = withTimeout(GUARD) { verifying.await() }.getOrThrow()
        assertTrue(verified.gpuEvidence == GpuEvidence.VERIFIED && verified.deployment.composeManagerEvidence == ComposeManagerEvidence.VERIFIED)
        suspend fun code(hardwareFails: Boolean, managerFails: Boolean): ErrorCode {
            val w = SideBySideWorld(
                TestCloud.Options(tee = true, composeManager = true, gpuPayload = true, signer = signer(6, debug = hardwareFails)),
                onQuote = { who -> if (managerFails && who.startsWith("manager:")) throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED) },
                verdict = "wrong-signature",
            )
            val f = w.reports()
            return failure { w.verifier.verifyModelAttestation(f.attestations[0], f.clientBinding) }.code
        }
        assertEquals(ErrorCode.POLICY_DEBUG_ENABLED, code(hardwareFails = true, managerFails = true))
        assertEquals(ErrorCode.QUOTE_VERIFICATION_FAILED, code(hardwareFails = false, managerFails = true))
        assertTrue(code(hardwareFails = false, managerFails = false).value.startsWith("gpu."))
        val otherNonce = "6b".repeat(32)
        val slowHardware: suspend (String) -> Unit = { who -> if (who.startsWith("model:")) settle() }
        val gpuMismatch = SideBySideWorld(TestCloud.Options(tee = true, gpuPayload = true, gpuPayloadNonce = otherNonce), onQuote = slowHardware)
        val g = gpuMismatch.reports()
        assertEquals(ErrorCode.BINDING_NONCE_MISMATCH, failure { gpuMismatch.verifier.verifyModelAttestation(g.attestations[0], g.clientBinding) }.code)
        assertTrue(gpuMismatch.began.none { it.startsWith("nvidia") }, "${gpuMismatch.began}")
        val managerMismatch = SideBySideWorld(TestCloud.Options(tee = true, composeManager = true, managerNonce = otherNonce), onQuote = slowHardware)
        val m = managerMismatch.reports()
        assertEquals(ErrorCode.BINDING_NONCE_MISMATCH, failure { managerMismatch.verifier.verifyModelAttestation(m.attestations[0], m.clientBinding) }.code)
        assertTrue(managerMismatch.began.none { it.startsWith("manager:") }, "${managerMismatch.began}")
        callers.cancel()
    }
}

class RecordedReportsTest {
    private class Replay(private val report: ByteArray, private val amd: File, private val http: File) : HttpTransport {
        val missing: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override suspend fun send(request: TransportRequest): TransportResponse {
            if (request.purpose == RequestPurpose.ATTESTATION) return TransportResponse(200, HttpHeaders(), report, null)
            val uri = URI(request.url)
            if (uri.host == "kdsintf.amd.com") {
                val path = uri.path
                val name = when {
                    path.endsWith("/cert_chain") -> "kds_turin_cert_chain_20261217.pem"
                    path.endsWith("/crl") -> "kds_turin_crl_20261217.der"
                    else -> "kds_turin_vcek_" + path.substringAfterLast('/').take(16) + ".der"
                }
                val file = File(amd, name)
                return if (file.isFile) TransportResponse(200, HttpHeaders(), file.readBytes(), null) else TransportResponse(404, HttpHeaders(), ByteArray(0), null)
            }
            val key = Hex.encode(Bytes.sha256("${request.method}\n${request.url}\n".toByteArray(), request.body ?: ByteArray(0)).copyOf(16))
            val file = File(http, "$key.json")
            if (!file.isFile) {
                missing += "${request.method} ${request.url}"
                throw java.io.IOException("not recorded: ${request.method} ${request.url}")
            }
            val entry = Json.parseToJsonElement(file.readText()).jsonObject
            val headers = entry.getValue("headers").jsonObject.map { (name, value) -> name to value.jsonPrimitive.content }
            return TransportResponse(entry.getValue("status").jsonPrimitive.int, HttpHeaders(headers), Base64.getDecoder().decode(entry.getValue("body_b64").jsonPrimitive.content), null)
        }
        override suspend fun stream(request: TransportRequest): TransportStreamingResponse = throw java.io.IOException("no streams")
    }

    private fun flip(text: String, at: Int): String = text.substring(0, at) + (if (text[at] == '0') '1' else '0') + text.substring(at + 1)

    private fun copy(
        a: AttestationReport, nonce: String = a.nonce, signer: SigningIdentity? = a.signer, dstack: String = a.dstackAttestation, quote: String = a.intelQuote,
        compose: String = a.appCompose, publicKey: String = a.signingPublicKey, gpu: String? = a.nvidiaPayload,
        manager: ComposeManagerAttestation? = a.composeManagerAttestation,
    ) = AttestationReport(
        vmConfig = a.vmConfig, composeManagerAttestation = manager, nonce = nonce, signer = signer, dstackAttestation = dstack, intelQuote = quote,
        eventLog = a.eventLog, appCompose = compose, reportedQuoteData = a.reportedQuoteData, signingPublicKey = publicKey, nvidiaPayload = gpu,
        spkiFingerprint = a.spkiFingerprint, modelName = a.modelName, keyMode = a.keyMode, instanceId = a.instanceId,
    )

    private fun tamper(a: AttestationReport, how: String): AttestationReport = when (how) {
        "nonce" -> copy(a, nonce = flip(a.nonce, 0))
        "key" -> {
            val address = flip(a.signer!!.signingAddress, 0)
            copy(a, signer = SigningIdentity(a.signer!!.signingAlgorithm, address), publicKey = if (a.signingPublicKey.isEmpty()) "" else address)
        }
        "quote" -> if (a.dstackAttestation.isEmpty()) copy(a, quote = flip(a.intelQuote, 1300)) else copy(a, dstack = flip(a.dstackAttestation, 200))
        "envelope" -> if (a.dstackAttestation.isEmpty()) a else copy(a, dstack = flip(a.dstackAttestation, a.dstackAttestation.length / 2))
        "compose" -> copy(a, compose = a.appCompose + " ")
        "gpu" -> a.nvidiaPayload?.let { payload ->
            val found = payload.indexOf("\"evidence\"")
            val at = (if (found < 0) payload.toByteArray().size / 2 else found) + 40
            copy(a, gpu = payload.substring(0, at) + (if (payload[at] == 'A') 'B' else 'A') + payload.substring(at + 1))
        } ?: a
        "nogpu" -> copy(a, gpu = null)
        "manager" -> a.composeManagerAttestation?.let { m ->
            copy(a, manager = ComposeManagerAttestation((m.actions ?: emptyList()).dropLast(1), m.actionsHash, m.nonce, m.intelQuote, m.eventLog, m.reportedQuoteData))
        } ?: a
        else -> a
    }

    private suspend fun record(run: suspend () -> VerifiedAttestation): JsonObject = try {
        val v = run()
        val m = v.deployment.runtimeMeasurements
        buildJsonObject {
            put("ok", true); put("tcb_status", v.tcbStatus.value); put("advisory_ids", JsonArray(v.advisoryIds.sorted().map { JsonPrimitive(it) }))
            put("gpu_evidence", v.gpuEvidence?.value ?: ""); put("signer", v.signer.signingAddress); put("signing_public_key", v.signingPublicKey ?: "")
            put("model_name", v.modelName)
            put(
                "measurements",
                buildJsonObject {
                    put("app_id", m.appId ?: ""); put("mr_kms", m.mrKms ?: ""); put("instance_id", m.instanceId ?: "")
                    put("snp_launch_measurement", m.snpLaunchMeasurement ?: ""); put("os_image_hash", m.osImageHash ?: ""); put("compose_hash", m.composeHash ?: "")
                },
            )
            put("compose_sha256", Hex.encode(Bytes.sha256(v.deployment.appCompose.toByteArray())))
            put("compose_manager", v.deployment.composeManager?.let { c -> buildJsonObject { put("actions", c.actions.size); put("tcb_status", c.tcbStatus.value) } } ?: JsonNull)
            put("boot_mrtd", v.bootMeasurements?.mrTd ?: "")
        }
    } catch (e: NearAIException) {
        buildJsonObject {
            put("ok", false); put("code", e.code.value); put("retryable", e.isRetryable); put("could_not_check", e.couldNotCheck)
            put("error", "$e ${e.details} ${e.cause}")
        }
    }

    @Test fun recordedReportsVerifyAsUpstreamVerifiesThem() = runBlocking<Unit> {
        val root = File(System.getenv("NEARAI_RECORDED_REPORTS") ?: return@runBlocking)
        val http = File(System.getenv("NEARAI_RECORDED_HTTP") ?: return@runBlocking)
        val now = Instant.parse(System.getenv("NEARAI_RECORDED_NOW") ?: return@runBlocking)
        val how = System.getenv("NEARAI_RECORDED_TAMPER") ?: ""
        val only = System.getenv("NEARAI_RECORDED_ONLY") ?: ""
        val calls = Json.parseToJsonElement(File(root, "calls.json").readText()).jsonArray.map { it.jsonObject }
        val results = sortedMapOf<String, JsonElement>()
        val missing = mutableListOf<String>()
        for (file in File(root, "reports").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }) {
            val name = file.name.removeSuffix(".json")
            if (only.isNotEmpty() && only.split(",").none { name.startsWith(it) }) continue
            val query = calls.first { it.getValue("n").jsonPrimitive.int == name.take(2).toInt() }.getValue("query").jsonPrimitive.content.split("&")
            val nonce = query.first { it.startsWith("nonce=") }.removePrefix("nonce=")
            val body = file.readBytes()
            val transport = Replay(body, File(root, "amd"), http)
            val environment = KdsWorld(start = now).environment(transport)
            val verifier = AttestationVerifier(environment)
            if ("gateway_attestation" in Json.parseToJsonElement(String(body)).jsonObject) {
                val entropy = Hex.decode(nonce + nonce)!!
                val client = AttestationClient.withEntropy("test", AttestationClient.DEFAULT_BASE_URL, HttpHeaders(), environment, FixedEntropy(entropy))
                val gateway = client.fetchGatewayAttestation(SigningAlgorithm.ED25519, tlsBinding = false)
                assertEquals(nonce, gateway.clientBinding.nonce)
                results["$name/gateway"] = record { verifier.verifyGatewayAttestation(tamper(gateway.attestation, how), gateway.clientBinding) }
                val model = URLDecoder.decode(query.first { it.startsWith("model=") }.removePrefix("model="), "UTF-8")
                val fetched = client.fetchModelAttestations(model, signingAlgorithm = SigningAlgorithm.ED25519)
                fetched.attestations.forEachIndexed { i, report ->
                    results["$name/model$i"] = record { verifier.verifyModelAttestation(tamper(report, how), fetched.clientBinding, requireGpuEvidence = true) }
                }
            } else {
                val report = AttestationDecoding.decode(GoJson.read(body), model = true)
                results["$name/model"] = record { verifier.verifyModelAttestation(tamper(report, how), ClientBinding(nonce), requireGpuEvidence = true) }
            }
            missing += transport.missing
        }
        System.getenv("NEARAI_RECORDED_OUT")?.let { File(it).writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), JsonObject(results)) + "\n") }
        if (how.isEmpty()) {
            assertTrue(missing.isEmpty(), "requests with no recorded reply: $missing")
            for ((name, result) in results) assertEquals(JsonPrimitive(true), result.jsonObject["ok"], "$name: $result")
        }
    }
}
