package ai.teemoon.nearai

import ai.teemoon.nearai.testing.BlockingTransport
import ai.teemoon.nearai.testing.FixtureTransport
import ai.teemoon.nearai.verifier.*
import java.util.Collections
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

internal object MadeResults {
    private val baseline = Json.parseToJsonElement(TestFiles.file("verifier-fixtures/go/internal/dcap/testdata/native_verified_report.json").readText()).jsonObject

    fun intel(
        tcbStatus: String, reportData: String, mrConfigId: String, rtmr3: String, advisoryIds: List<String> = emptyList(), debug: Boolean = false,
        type: String = "TD10", boot: JsonObject? = null,
    ): QuoteVerificationResult {
        val fields = baseline.getValue("report").jsonObject
        val attributes = (if (debug) "01" else "00") + fields.getValue("td_attributes").jsonPrimitive.content.drop(2)
        val report = JsonObject(
            fields + mapOf(
                "type" to JsonPrimitive(type), "report_data" to JsonPrimitive(reportData), "mr_config_id" to JsonPrimitive(mrConfigId),
                "rt_mr3" to JsonPrimitive(rtmr3), "td_attributes" to JsonPrimitive(attributes),
            ) + (boot?.let(::registers) ?: emptyMap()),
        )
        val module = JsonObject(baseline + mapOf("status" to JsonPrimitive(tcbStatus), "advisory_ids" to JsonArray(advisoryIds.map(::JsonPrimitive)), "report" to report))
        return QuoteVerificationResult.of(TestReports.verifiedTdx(module.toString()))
    }

    private fun registers(boot: JsonObject): Map<String, JsonElement> =
        mapOf("mr_td" to "mr_td", "rt_mr0" to "rtmr0", "rt_mr1" to "rtmr1", "rt_mr2" to "rtmr2").mapValues { (_, name) -> boot[name] ?: JsonNull }

    fun boot(named: JsonObject): TdxBootMeasurements = intel("UpToDate", "", "", "", boot = named).bootMeasurements

    fun intelOfCloud(quote: String): QuoteVerificationResult {
        val q = Json.parseToJsonElement(quote).jsonObject
        fun text(name: String) = q.getValue(name).jsonPrimitive.content
        return intel(text("tcb_status"), text("report_data"), text("mr_config_id"), text("rtmr3"), debug = q["debug"]?.jsonPrimitive?.boolean ?: false)
    }

    fun amd(reportData: String, hostData: String, measurement: String): SnpReportVerificationResult = SnpReportVerificationResult.of(
        TestReports.claims(
            buildJsonObject { put("kind", "sev-snp"); put("report_data", reportData); put("host_data", hostData); put("measurement", measurement) }.toString(),
        ),
    )
}

class VerifierCallbacksTest {
    private class Plain(text: String) : Exception(text)
    private fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun environment(transport: HttpTransport = BlockingTransport()) = KdsWorld(start = IntelFixture.now).environment(transport)

    private fun attestation(f: JsonObject): AttestationReport {
        fun log(fields: JsonObject) = fields["event_log"]?.let { EventLog.fromJson(it.toString().toByteArray()) }
        return AttestationReport(
            composeManagerAttestation = f["compose_manager"]?.jsonObject?.let { m ->
                ComposeManagerAttestation(emptyList(), m.text("actions_hash") ?: "", m.text("nonce") ?: "", m.text("quote") ?: "", log(m), "")
            },
            nonce = f.text("nonce") ?: "", signer = SigningIdentity(SigningAlgorithm.fromWireName(f.text("signing_algo")!!)!!, f.text("signing_address")!!),
            dstackAttestation = f.text("dstack")?.let { hex(CrossCheck.repoFile(it)) } ?: "", intelQuote = f.text("intel_quote") ?: "", eventLog = log(f),
            appCompose = f.text("app_compose") ?: "", signingPublicKey = f.text("signing_public_key") ?: "", nvidiaPayload = f.text("nvidia_payload"),
        )
    }

    private fun thrown(spec: JsonObject): Exception? = spec["throws"]?.jsonObject?.let { t ->
        t.text("code")?.let { NearAIException(ErrorCode(it), isRetryable = t["retryable"]?.jsonPrimitive?.boolean ?: false) } ?: Plain(t.text("text")!!)
    }

    private fun strings(list: List<String>) = JsonArray(list.map(::JsonPrimitive))
    private val emptyReply = IntelPcsResponse(ByteArray(0))
    private val emptyCollateral = IntelTdxCollateral(emptyReply, emptyReply, emptyReply, ByteArray(0))

    @Test fun crossCheckCasesGiveTheExpectedResults() = runBlocking<Unit> {
        val name = "verifier-callbacks"
        val cases = CrossCheck.cases(name)
        val results = cases.map { c ->
            val id = c.text("id")!!
            val intelCalls = Collections.synchronizedList(ArrayList<String>())
            val amdCalls = Collections.synchronizedList(ArrayList<String>())
            val gpuCalls = Collections.synchronizedList(ArrayList<String>())
            val intel = c["intel"]?.jsonObject?.let { answers ->
                IntelCpuVerifier { quote ->
                    intelCalls += quote
                    val q = answers.getValue(quote).jsonObject
                    thrown(q)?.let { throw it }
                    MadeResults.intel(
                        q.text("tcb_status")!!, q.text("report_data")!!, q.text("mr_config_id")!!, q.text("rtmr3")!!,
                        q.getValue("advisory_ids").jsonArray.map { it.jsonPrimitive.content }, q.getValue("debug_enabled").jsonPrimitive.boolean,
                        boot = q["boot"]?.jsonObject,
                    )
                }
            }
            val amd = c["amd"]?.jsonObject?.let { a ->
                AmdCpuVerifier { report ->
                    amdCalls += (listOf(report.report) + report.certChain).joinToString(",") { hex(it) }
                    thrown(a)?.let { throw it }
                    MadeResults.amd(a.text("report_data")!!, a.text("host_data")!!, a.text("measurement")!!)
                }
            }
            val gpu = c["gpu"]?.jsonObject?.let { g ->
                NvidiaGpuVerifier { payload ->
                    gpuCalls += payload
                    thrown(g)?.let { throw it }
                }
            }
            val transport = FixtureTransport(emptyList())
            val verifier = AttestationVerifier(environment(transport))
            val report = attestation(c.getValue("attestation").jsonObject)
            val binding = ClientBinding(c.getValue("binding").jsonObject.text("nonce")!!)
            val policy = c["policy"]?.jsonObject ?: JsonObject(emptyMap())
            val accepted = policy["accepted_tcb_statuses"]?.jsonArray?.map { TcbStatus(it.jsonPrimitive.content) } ?: AttestationVerifier.DEFAULT_ACCEPTED_TCB_STATUSES
            val requireGpu = policy["require_gpu_evidence"]?.jsonPrimitive?.boolean ?: false
            val deployment = when (c.text("deployment_verifier")) {
                "accept" -> DeploymentVerifier { }
                "reject" -> DeploymentVerifier { throw Plain("denied") }
                else -> null
            }
            val collateral = c["collateral"]?.let { ModelCollateral(CpuCollateral.Intel(emptyCollateral)) }
            val cpu = CpuVerifiers(intel, amd)
            val fields = LinkedHashMap<String, JsonElement>()
            fields["id"] = JsonPrimitive(id)
            try {
                val v = when (val call = c.text("call")) {
                    "verify_gateway_attestation" -> verifier.verifyGatewayAttestation(
                        report, binding, acceptedTcbStatuses = accepted, collateral = collateral?.let { emptyCollateral }, cpu = cpu, deploymentVerifier = deployment,
                    )
                    "verify_model_attestation" -> verifier.verifyModelAttestation(
                        report, binding, acceptedTcbStatuses = accepted, requireGpuEvidence = requireGpu, collateral = collateral, cpu = cpu, gpu = GpuVerifiers(gpu),
                        deploymentVerifier = deployment,
                    )
                    else -> fail("$id: unknown call $call")
                }
                fields["ok"] = JsonPrimitive(true)
                fields["result"] = buildJsonObject {
                    put("tcb_status", v.tcbStatus.value); put("advisory_ids", strings(v.advisoryIds)); put("gpu_evidence", v.gpuEvidence?.value ?: "")
                    put("deployment_provenance", v.deploymentProvenance.value)
                    put("snp_launch_measurement", v.deployment.runtimeMeasurements.snpLaunchMeasurement ?: "")
                    put("compose_manager", v.deployment.composeManager?.let { JsonPrimitive(it.tcbStatus.value) } ?: JsonNull)
                }
            } catch (e: Exception) {
                fields["ok"] = JsonPrimitive(false)
                fields["code"] = JsonPrimitive((e as? NearAIException)?.code?.value ?: if (e is Plain) "" else fail("$id: $e", e))
                fields["retryable"] = JsonPrimitive((e as? NearAIException)?.isRetryable ?: false)
            }
            fields["calls"] = buildJsonObject { put("intel", strings(intelCalls.sorted())); put("amd", strings(amdCalls)); put("gpu", strings(gpuCalls)) }
            assertTrue(transport.requests.isEmpty() && transport.unexpected.isEmpty(), "$id: ${transport.unexpected.map { it.url }}")
            JsonObject(fields)
        }
        assertEquals(51, results.size)
        CrossCheck.compare(cases, results)
        CrossCheck.write(name, results)
    }

    private fun case(id: String): JsonObject = CrossCheck.cases("verifier-callbacks").first { it.text("id") == id }
    private fun reportOf(id: String) = attestation(case(id).getValue("attestation").jsonObject)
    private fun bindingOf(id: String) = ClientBinding(case(id).getValue("binding").jsonObject.text("nonce")!!)

    private fun quoteOf(id: String, quote: String = "ff"): QuoteVerificationResult = case(id).getValue("intel").jsonObject.getValue(quote).jsonObject.let {
        MadeResults.intel(it.text("tcb_status")!!, it.text("report_data")!!, it.text("mr_config_id")!!, it.text("rtmr3")!!, debug = it.getValue("debug_enabled").jsonPrimitive.boolean)
    }

    private suspend fun model(id: String, cpu: CpuVerifiers = CpuVerifiers(), gpu: GpuVerifiers = GpuVerifiers(), verifier: AttestationVerifier = AttestationVerifier(environment())) =
        verifier.verifyModelAttestation(reportOf(id), bindingOf(id), cpu = cpu, gpu = gpu)

    @Test fun defaultIntelCpuVerifierRejectsMalformedQuote() = runBlocking<Unit> {
        val intel = IntelCpuVerifier.default(environment = environment())
        for (quote in listOf("ff", "", "zz")) assertEquals(ErrorCode.QUOTE_VERIFICATION_FAILED, nearAIError { intel(quote) }.code, quote)
    }

    @Test fun defaultVerifiersRejectBaseUrlQueriesAndAllFragments() = runBlocking<Unit> {
        val e = environment()
        for (suffix in listOf("?route=one", "#section", "?", "#", "?route=one#section")) {
            val target = "https://example.com/proxy/attest$suffix"
            suspend fun check(field: String, call: suspend () -> Any?) {
                val error = nearAIError(call)
                assertTrue(error.code == ErrorCode.INPUT_INVALID && !error.isRetryable && error.details == mapOf("field" to field, "reason" to "invalid_url"), "$field with $suffix: $error")
            }
            check("pccsURL") { IntelCpuVerifier.default(target, e)("") }
            check("kdsURL") { AmdCpuVerifier.default(target, e)(SnpReport(ByteArray(0))) }
            if ('#' in suffix) {
                check("NRASURL") { NvidiaGpuVerifier.default(nrasUrl = target, environment = e).verify("") }
                check("JWKSURL") { NvidiaGpuVerifier.default(jwksUrl = target, environment = e).verify("") }
            }
        }
    }

    @Test fun cpuCallbackErrorsAreUpstreams() = runBlocking<Unit> {
        val original = NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, isRetryable = true)
        suspend fun answer(thrown: Exception) = nearAIError { model("intel-up-to-date", CpuVerifiers(intel = IntelCpuVerifier { throw thrown })) }
        assertSame(original, answer(original))
        assertSame(original, answer(IllegalStateException("wrapped", RuntimeException(original))))
        val plain = Plain("untrusted")
        val failed = answer(plain)
        assertTrue(failed.code == ErrorCode.QUOTE_VERIFICATION_FAILED && failed.cause === plain && !failed.couldNotCheck, "$failed")
        val one = Plain("one")
        one.initCause(Plain("two").initCause(one))
        val began = System.nanoTime()
        assertEquals(ErrorCode.QUOTE_VERIFICATION_FAILED, answer(one).code)
        assertTrue(System.nanoTime() - began < 10_000_000_000, "the circle was gone round for longer than its bound")
    }

    @Test fun aNullResultIsAnInvalidOne() = runBlocking<Unit> {
        val nothing: suspend (Any) -> Any? = { null }
        @Suppress("UNCHECKED_CAST")
        val intel = IntelCpuVerifier(nothing as suspend (String) -> QuoteVerificationResult)
        assertEquals(ErrorCode.QUOTE_INVALID_RESULT, nearAIError { model("intel-up-to-date", CpuVerifiers(intel = intel)) }.code)
        @Suppress("UNCHECKED_CAST")
        val amd = AmdCpuVerifier(nothing as suspend (SnpReport) -> SnpReportVerificationResult)
        assertEquals(ErrorCode.QUOTE_INVALID_RESULT, nearAIError { model("amd-ok", CpuVerifiers(amd = amd)) }.code)
    }

    @Test fun aGpuCallbackIsAskedOnceAndAfterEveryOtherCheck() = runBlocking<Unit> {
        val asked = Collections.synchronizedList(ArrayList<String>())
        val cpu = CpuVerifiers(intel = IntelCpuVerifier { kotlinx.coroutines.delay(50); quoteOf("gpu-returns") })
        val gpu = GpuVerifiers(NvidiaGpuVerifier { asked += it })
        val verifier = AttestationVerifier(environment())
        val error = nearAIError {
            verifier.verifyModelAttestation(
                reportOf("gpu-returns"), bindingOf("gpu-returns"), cpu = cpu, gpu = gpu, deploymentVerifier = DeploymentVerifier { kotlinx.coroutines.delay(50); throw Plain("denied") },
            )
        }
        assertTrue(error.code == ErrorCode.PROVENANCE_VERIFICATION_FAILED && asked.isEmpty(), "$error $asked")
        assertEquals(GpuEvidence.VERIFIED, model("gpu-returns", cpu, gpu).gpuEvidence)
        assertEquals(1, asked.size)
    }

    @Test fun aGatewaysComposeManagerQuoteIsNotLookedAt() = runBlocking<Unit> {
        val asked = Collections.synchronizedList(ArrayList<String>())
        val cpu = CpuVerifiers(intel = IntelCpuVerifier { quote -> asked += quote; quoteOf("manager-by-the-same-callback", quote) })
        val verified = AttestationVerifier(environment()).verifyGatewayAttestation(reportOf("manager-by-the-same-callback"), bindingOf("manager-by-the-same-callback"), cpu = cpu)
        assertNull(verified.deployment.composeManager)
        assertEquals(listOf("ff"), asked)
    }

    @Test fun customAmdCpuVerifierReplacesTheBuiltIn() = runBlocking<Unit> {
        val report = reportOf("amd-ok")
        val verifier = AttestationVerifier(environment())
        assertEquals(ErrorCode.QUOTE_VERIFICATION_FAILED, nearAIError { verifier.verifyModelAttestation(report, bindingOf("amd-ok")) }.code)
        assertEquals(ErrorCode.QUOTE_VERIFICATION_FAILED, nearAIError { verifier.modelCpuCollateralParams(report) }.code)
        val intelOnly = CpuVerifiers(intel = IntelCpuVerifier { fail("an SEV-SNP report has no quote") })
        assertEquals(ErrorCode.QUOTE_VERIFICATION_FAILED, nearAIError { model("amd-ok", intelOnly) }.code)
    }

    @Test fun gpuServiceUrls() = runBlocking<Unit> {
        for ((given, asked) in listOf(null to NvidiaGpuVerifier.DEFAULT_NRAS_URL, "https://attestation.example/attest" to "https://attestation.example/attest")) {
            val transport = OneReplyTransport.reply { r -> (if (r.method == "GET") """{"keys":[]}""" else """[["JWT","invalid-test-token"]]""").toByteArray() }
            val gpu = GpuVerifiers(NvidiaGpuVerifier.default(nrasUrl = given, environment = environment(transport)))
            val error = nearAIError { model("gpu-returns", CpuVerifiers(intel = IntelCpuVerifier { quoteOf("gpu-returns") }), gpu) }
            assertEquals(ErrorCode.GPU_JWT_VERIFICATION_FAILED, error.code)
            assertEquals(listOf("GET ${NvidiaGpuVerifier.DEFAULT_JWKS_URL}", "POST $asked"), transport.requests.map { "${it.method} ${it.url}" }.sorted())
        }
    }

    @Test fun aBareResultSaysWhatTheQuoteSaysAndAppliesNoPolicy() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val result = world.intel(IntelFixture.pccs())(hex(IntelFixture.quote))
        val claims = world.intel(BlockingTransport()).verify(IntelFixture.quote)
        assertEquals(TcbStatus.UP_TO_DATE, result.tcbStatus)
        assertFalse(result.debugEnabled)
        assertEquals(listOf(claims.reportData, claims.mrConfigId, claims.rtmr3), listOf(result.reportData, result.mrConfigId, result.rtmr3).map { hex(it) })
        assertEquals(claims.bootMeasurements, result.bootMeasurements)
        val refused = MadeResults.intel("Revoked", "00".repeat(64), "00".repeat(48), "00".repeat(48), listOf("INTEL-SA-00001"), debug = true)
        val bare = IntelCpuVerifier { refused }
        assertSame(refused, bare("ff"))
        assertTrue(refused.debugEnabled && refused.tcbStatus == TcbStatus.REVOKED && refused.advisoryIds == listOf("INTEL-SA-00001"))
        assertEquals(ErrorCode.POLICY_DEBUG_ENABLED, nearAIError { bare.verify(byteArrayOf(1)) }.code)
        assertEquals(ErrorCode.QUOTE_UNSUPPORTED_REPORT_TYPE, nearAIError { MadeResults.intel("UpToDate", "", "", "", type = "ENCLAVE") }.code)
    }

    @Test fun aBareAmdResultIsTheReportsOwnBytes() = runBlocking<Unit> {
        val world = KdsWorld()
        val transport = FixtureTransport(listOf(Turin.ok(Turin.crlUrl, Turin.crl)))
        val result = world.verifier(transport)(Turin.embeddedReport.report)
        val report = Turin.embeddedReport.report.report
        assertContentEquals(report.copyOfRange(0x50, 0x90), result.reportData)
        assertContentEquals(report.copyOfRange(0x90, 0xc0), result.measurement)
        assertContentEquals(report.copyOfRange(0xc0, 0xe0), result.hostData)
        assertEquals(1, transport.requests.size)
    }

    @Test fun aResultCannotBeChangedThroughItsArrays() = runBlocking<Unit> {
        val result = quoteOf("intel-up-to-date")
        val before = result.reportData.copyOf()
        val cpu = CpuVerifiers(
            intel = IntelCpuVerifier {
                for (bytes in listOf(result.reportData, result.mrConfigId, result.rtmr3)) bytes.fill(0x55)
                result
            },
        )
        assertEquals(TcbStatus.UP_TO_DATE, model("intel-up-to-date", cpu).tcbStatus)
        assertContentEquals(before, result.reportData)
        assertFailsWith<UnsupportedOperationException> { (result.advisoryIds as MutableList<String>).add("none") }
    }

    @Test fun aRecordingWrapperRunsTheDefaultOnce() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val transport = IntelFixture.pccs()
        val own = world.intel(transport)
        val kept = ArrayList<QuoteVerificationResult>()
        val wrapper = IntelCpuVerifier { quote -> own(quote).also { kept += it } }
        val attested = AttestationVerifier(world.environment(BlockingTransport())).attestedTdx(hex(IntelFixture.quote), TcbPolicy(), wrapper)
        assertEquals(1, kept.size)
        assertEquals(hex(kept[0].reportData), attested.reportData)
        assertEquals(transport.requests.size, transport.requests.map { it.url }.distinct().size, "a document was asked for twice")
    }

    @Test fun aCallbacksOwnTimeoutIsAFailureAndNotACancellation() = runBlocking<Unit> {
        val intel = IntelCpuVerifier { withTimeout(1) { awaitCancellation() } }
        val cpu = nearAIError { model("intel-up-to-date", CpuVerifiers(intel = intel)) }
        assertTrue(cpu.code == ErrorCode.QUOTE_VERIFICATION_FAILED && cpu.cause is CancellationException, "$cpu")
        val ok = CpuVerifiers(intel = IntelCpuVerifier { quoteOf("gpu-returns") })
        val gpu = nearAIError { model("gpu-returns", ok, GpuVerifiers(NvidiaGpuVerifier { withTimeout(1) { awaitCancellation() } })) }
        assertTrue(gpu.code == ErrorCode.GPU_NRAS_REQUEST_FAILED && gpu.isRetryable && gpu.cause is CancellationException, "$gpu")
    }

    @Test fun aCancelledCallReturnsNothingWhateverTheCallbackDoes() = runBlocking<Unit> {
        val asked = TestGate()
        val release = TestGate()
        val ok = CpuVerifiers(intel = IntelCpuVerifier { quoteOf("gpu-returns") })
        val gpu = GpuVerifiers(
            NvidiaGpuVerifier {
                asked.open()
                withContext(NonCancellable) { release.wait() }
            },
        )
        val ended = java.util.concurrent.atomic.AtomicReference<Result<VerifiedAttestation>>()
        val running = launch(Dispatchers.Default) { ended.set(runCatching { model("gpu-returns", ok, gpu) }) }
        withTimeout(20_000) { asked.wait() }
        running.cancel()
        release.open()
        running.join()
        assertIs<CancellationException>(ended.get().exceptionOrNull())
    }

    @Test fun anAMDResultIsAcceptedOnlyByAPolicyThatAcceptsUpToDate() = runBlocking<Unit> {
        val result = MadeResults.amd("00".repeat(64), "00".repeat(32), "00".repeat(48))
        assertEquals("sev-snp", result.accepted(TcbPolicy()).kind)
        val error = nearAIError { result.accepted(TcbPolicy(acceptedStatuses = listOf(TcbStatus.OUT_OF_DATE))) }
        assertTrue(error.code == ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED && error.details["actual"] == "UpToDate", "$error")
    }

    @Test fun aCallbackDoesNotReplaceTheEngine() = runBlocking<Unit> {
        val verifier = AttestationVerifier(SdkEnvironment(transport = BlockingTransport()))
        val error = nearAIError { model("intel-up-to-date", CpuVerifiers(intel = IntelCpuVerifier { fail("asked") }), verifier = verifier) }
        assertTrue(error.code == ErrorCode.API_INVALID_INPUT && error.details["field"] == "verifierEngine", "$error")
    }

    @Test fun theCallersCancellationIsNotTheCallbacksFailure() = runBlocking<Unit> {
        val waiting = NvidiaGpuVerifier { awaitCancellation() }
        for (call in listOf<suspend () -> Any>({ VerifierCallback.intel(IntelCpuVerifier { awaitCancellation() }, "ff") }, { VerifierCallback.gpu(waiting, "{}", "00") })) {
            val ended = java.util.concurrent.atomic.AtomicReference<Result<Any>>()
            val running = launch(Dispatchers.Default) { ended.set(runCatching { call() }) }
            kotlinx.coroutines.delay(50)
            running.cancel()
            running.join()
            assertIs<CancellationException>(ended.get().exceptionOrNull())
        }
    }

    private fun clientEnvironment(cloud: TestCloud) = SdkEnvironment(
        transport = cloud, clock = ai.teemoon.nearai.testing.FixedClock(), caches = VerifiedCaches(ai.teemoon.nearai.testing.FixedClock()), verifierEngine = TestEngines.node(),
    )

    @Test fun theInferenceClientUsesTheCallbacksForTheGatewayAndTheModels() = runBlocking<Unit> {
        val cloud = TestCloud(TestCloud.Options(tee = true, gpuPayload = true))
        val gatewayQuotes = Collections.synchronizedList(ArrayList<String>())
        val modelQuotes = Collections.synchronizedList(ArrayList<String>())
        fun recording(into: MutableList<String>) = CpuVerifiers(intel = IntelCpuVerifier { quote -> into += quote; MadeResults.intelOfCloud(quote) })
        val client = InferenceClient(
            apiKey = "test", baseUrl = TestCloud.BASE, cpu = recording(modelQuotes), gpu = GpuVerifiers(NvidiaGpuVerifier { }), gatewayCpu = recording(gatewayQuotes),
            environment = clientEnvironment(cloud),
        )
        val verified = client.verify(TestCloud.MODEL)
        assertTrue(gatewayQuotes.size == 1 && modelQuotes.size == verified.models.size && modelQuotes.isNotEmpty(), "$gatewayQuotes $modelQuotes")
        assertEquals(listOf(GpuEvidence.VERIFIED), verified.models.map { it.gpuEvidence }, "no request may reach NVIDIA: the cloud would not answer it")
        client.verify(TestCloud.MODEL)
        assertEquals(1, gatewayQuotes.size)
        client.closeAndJoin()
        val refusing = TestCloud(TestCloud.Options(tee = true))
        val debug = CpuVerifiers(
            intel = IntelCpuVerifier { quote ->
                val q = Json.parseToJsonElement(quote).jsonObject
                fun text(name: String) = q.getValue(name).jsonPrimitive.content
                MadeResults.intel("UpToDate", text("report_data"), text("mr_config_id"), text("rtmr3"), debug = true)
            },
        )
        val refused = InferenceClient(apiKey = "test", baseUrl = TestCloud.BASE, gatewayCpu = debug, environment = clientEnvironment(refusing))
        expectCode(ErrorCode.POLICY_DEBUG_ENABLED) { refused.verify(TestCloud.MODEL) }
        assertTrue(refusing.requests.none { it.headers["Authorization"] != null }, "a request with the key left for a gateway that was refused")
        refused.closeAndJoin()
    }
}
