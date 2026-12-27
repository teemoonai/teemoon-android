package ai.teemoon.nearai.verifier

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class EngineReplyTest {
    private class Scripted(private val reply: String) : WasmEngine {
        val requests = mutableListOf<String>()
        override fun load(module: VerifierModule) = object : LoadedModule {
            override fun callAllocRun(input: ByteArray, limits: VerifierLimits): ByteArray = reply.toByteArray().also { requests += input.decodeToString() }
            override fun runCommand(stdin: ByteArray, limits: VerifierLimits): ByteArray = reply.toByteArray().also { requests += stdin.decodeToString() }
            override fun close() {}
        }
        override fun warmUp() {}
        override fun close() {}
    }

    private fun snp(reply: String) = SnpTdxVerifier(VerifierEngine.of(Scripted(reply)))
    private val report = SnpReport(byteArrayOf(1), listOf(byteArrayOf(2)))
    private val collateral = SnpCollateral(byteArrayOf(3))

    private fun claims(kind: String = "sev-snp", reportData: Int = 64, hostData: Int? = 32, measurement: Int? = 48) = buildString {
        append("""{"result":{"kind":"$kind","report_data":"${"ab".repeat(reportData)}"""")
        hostData?.let { append(""","host_data":"${"cd".repeat(it)}"""") }
        measurement?.let { append(""","measurement":"${"ef".repeat(it)}"""") }
        append("}}")
    }

    @Test fun wellFormedSnpClaimsAreAccepted() {
        val verified = snp(claims()).verifySnpReport(report, collateral, 1)
        assertEquals("sev-snp", verified.kind)
        assertEquals("ab".repeat(64), verified.reportData)
    }

    @Test fun snpClaimsOfTheWrongLengthsAreAnInvalidResult() {
        for (reply in listOf(claims(reportData = 63), claims(reportData = 0), claims(hostData = 31), claims(hostData = 48), claims(measurement = 47), claims(measurement = 32))) {
            assertEquals(VerifierException.Check("quote.invalid_result"), failure { snp(reply).verifySnpReport(report, collateral, 1) }, reply.take(60))
        }
        val notHex = claims().replace("ab".repeat(64), "zz".repeat(64))
        assertEquals(VerifierException.Check("quote.invalid_result"), failure { snp(notHex).verifySnpReport(report, collateral, 1) })
    }

    @Test fun aReplyThatIsNotSnpClaimsIsNeverClaims() {
        for (reply in listOf(claims(kind = "tdx"), claims(hostData = null), claims(measurement = null), """{"result":{}}""", """{"result":"verified"}""", """{"result":null}""",
            """{}""", """[]""", "verified", "", """{"result":{"kind":"sev-snp","report_data":7,"host_data":"00","measurement":"00"}}""")) {
            assertIs<VerifierException.InvalidOutput>(failure { snp(reply).verifySnpReport(report, collateral, 1) }, reply.take(60))
        }
    }

    @Test fun anErrorBesideAResultIsTheError() {
        val both = claims().dropLast(1) + ""","error":"invalid SNP report signature"}"""
        assertEquals(VerifierException.Rejected("invalid SNP report signature"), failure { snp(both).verifySnpReport(report, collateral, 1) })
        val check = claims().dropLast(1) + ""","check":{"code":"binding.report_data_mismatch","reason":"x"}}"""
        assertEquals(VerifierException.Check("binding.report_data_mismatch", "x"), failure { snp(check).verifySnpReport(report, collateral, 1) })
    }

    @Test fun preparedEvidenceIsBuiltOnlyFromAWellFormedReply() {
        val tdx = snp("""{"result":{"kind":"tdx","quote":"0a0b"}}""").prepare("00")
        assertEquals("tdx", tdx.kind); assertEquals("0a0b", tdx.quote); assertEquals(null, tdx.snpReport)
        val sev = snp("""{"result":{"kind":"sev-snp","report":"0102","cert_chain":["03",""]}}""").prepare("00")
        assertEquals(SnpReport(byteArrayOf(1, 2), listOf(byteArrayOf(3), byteArrayOf())), sev.snpReport)
        assertEquals(null, sev.quote)
        for (reply in listOf(
            """{"result":{"kind":"tdx"}}""",
            """{"result":{"kind":"sev-snp","cert_chain":[]}}""",
            """{"result":{"kind":"sev-snp","report":"0102"}}""",
            """{"result":{"kind":"sev-snp","report":"xyz","cert_chain":[]}}""",
            """{"result":{"kind":"sev-snp","report":"0102","cert_chain":["0g"]}}""",
            """{"result":{"kind":"sev-snp","report":"0102","cert_chain":"03"}}""",
            """{"result":{"kind":"sgx","quote":"00"}}""",
            """{"result":{"quote":"00"}}""",
        )) {
            assertIs<VerifierException.InvalidOutput>(failure { snp(reply).prepare("00") }, reply)
        }
    }

    @Test fun collateralPathsNeedACrlPath() {
        assertEquals(SnpCollateralPaths("/crl", null, null), snp("""{"result":{"crl_path":"/crl","vcek_path":null,"chain_path":null}}""").snpCollateralPaths(report))
        for (reply in listOf("""{"result":{"vcek_path":"/v","chain_path":"/c"}}""", """{"result":{"crl_path":null}}""", """{"result":{"crl_path":5}}""")) {
            assertIs<VerifierException.InvalidOutput>(failure { snp(reply).snpCollateralPaths(report) }, reply)
        }
    }

    @Test fun theSnpRequestsAreUpstreams() {
        val engine = Scripted(claims())
        val verifier = SnpTdxVerifier(VerifierEngine.of(engine))
        verifier.verifySnpReport(report, collateral, 1797292800)
        verifier.verifySnpReport(report, SnpCollateral(byteArrayOf(3), byteArrayOf(4), byteArrayOf(5)), 7)
        verifier.verifySnpReport(report, SnpCollateral(byteArrayOf(3), byteArrayOf(4)), 7)
        verifier.verifySnpReport(report, SnpCollateral(byteArrayOf(3), null, byteArrayOf(5)), 7)
        verifier.verifySnpReport(report, SnpCollateral(byteArrayOf(3), ByteArray(0), ByteArray(0)), 7)
        assertEquals(
            listOf(
                """{"op":"verify_snp_report","report":"01","cert_chain":["02"],"now":7,"crl":"03","vcek":"04","chain":""}""",
                """{"op":"verify_snp_report","report":"01","cert_chain":["02"],"now":7,"crl":"03","vcek":"","chain":"05"}""",
                """{"op":"verify_snp_report","report":"01","cert_chain":["02"],"now":7,"crl":"03"}""",
            ),
            engine.requests.drop(2),
        )
        assertEquals(
            listOf(
                """{"op":"verify_snp_report","report":"01","cert_chain":["02"],"now":1797292800,"crl":"03"}""",
                """{"op":"verify_snp_report","report":"01","cert_chain":["02"],"now":7,"crl":"03","vcek":"04","chain":"05"}""",
            ),
            engine.requests.take(2),
        )
        val paths = Scripted("""{"result":{"crl_path":"/crl"}}""")
        SnpTdxVerifier(VerifierEngine.of(paths)).snpCollateralPaths(SnpReport(byteArrayOf(1)))
        assertEquals(listOf("""{"op":"snp_collateral_paths","report":"01","cert_chain":[]}"""), paths.requests)
    }

    @Test fun aPolicyThatRefusesUpToDateAsksTheEngineNothing() {
        val engine = Scripted(claims())
        val error = failure { SnpTdxVerifier(VerifierEngine.of(engine)).verifySnpReport(report, collateral, 1, TcbPolicy(TcbStatus.listOf("OutOfDate"))) }
        assertEquals(VerifierException.Check("policy.tcb_status_not_allowed", details = mapOf("actual" to "UpToDate")), error)
        assertTrue(engine.requests.isEmpty())
    }

    @Test fun aModuleIsNotCalledInTheOtherShape() {
        val snpModule = Fixture.engine.load(VerifierModule.SNP_TDX_VERIFIER)
        val dcapModule = Fixture.engine.load(VerifierModule.DCAP)
        assertIs<VerifierException.Trap>(failure { snpModule.runCommand("{}".toByteArray(), VerifierLimits()) })
        assertIs<VerifierException.Trap>(failure { dcapModule.callAllocRun("{}".toByteArray(), VerifierLimits()) })
    }
}

class BindingRulesTest {
    @Test fun pinnedHashesMatchSha256Sums() {
        val listed = Repo.text("wasm/SHA256SUMS").lines().filter { it.isNotBlank() }
            .associate { line -> line.split(Regex(" +")).let { it[1] to it[0] } }
        assertEquals(VerifierModule.entries.size, listed.size)
        for (module in VerifierModule.entries) assertEquals(listed[module.fileName], module.pinnedSha256)
    }

    @Test fun refusesModuleBytesThatDoNotMatchThePin() {
        fun flipped(path: String) = Repo.bytes(path).also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        val tampered = NodeEngine(emptyList(), EngineHooks(moduleBytes = { m ->
            if (m == VerifierModule.SNP_TDX_VERIFIER) flipped(Fixture.SNP_MODULE) else flipped(Fixture.DCAP_MODULE)
        }))
        val swapped = NodeEngine(emptyList(), EngineHooks(moduleBytes = { Repo.bytes(Fixture.DCAP_MODULE) }))
        try {
            assertIs<VerifierException.ModuleHashMismatch>(failure { SnpTdxVerifier(tampered.asVerifierEngine()).prepare("00") })
            assertIs<VerifierException.ModuleHashMismatch>(failure { DcapVerifier(tampered.asVerifierEngine()).parseQuote(ByteArray(1)) })
            assertIs<VerifierException.ModuleHashMismatch>(failure { SnpTdxVerifier(swapped.asVerifierEngine()).prepare("00") })
        } finally {
            tampered.close(); swapped.close()
        }
    }

    @Test fun everyCallGetsAFreshInstance() {
        val counter = Repo.bytes("test-modules/counter.wasm")
        assertContentEquals("1".toByteArray(), Fixture.engine.callUnpinned(counter, ModuleShape.ALLOC_RUN, ByteArray(0), VerifierLimits()))
        assertContentEquals("1".toByteArray(), Fixture.engine.callUnpinned(counter, ModuleShape.ALLOC_RUN, ByteArray(0), VerifierLimits()))
    }

    @Test fun repeatedCallsOnTheRealModuleAgree() {
        val verifier = Fixture.snpVerifier()
        val attestation = Repo.hexFile(Fixture.TURIN_DETACHED)
        val first = verifier.verifyAttestation(attestation, Fixture.detachedCollateral(), Fixture.TURIN_NOW)
        failure { verifier.verifyAttestation(attestation, SnpCollateral(byteArrayOf(0)), Fixture.TURIN_NOW) }
        assertEquals(first, verifier.verifyAttestation(attestation, Fixture.detachedCollateral(), Fixture.TURIN_NOW))
    }

    @Test fun refusesOversizedInputBeforeRunning() {
        val limits = VerifierLimits(maxInputBytes = 1024)
        assertIs<VerifierException.InputTooLarge>(failure { Fixture.snpVerifier(limits).prepare("00".repeat(1024)) })
        assertIs<VerifierException.InputTooLarge>(failure { Fixture.dcapVerifier(limits).parseQuote(ByteArray(1024)) })
    }

    @Test fun defaultInputAndOutputLimitsAre4MiB() {
        assertEquals(4 shl 20, VerifierLimits().maxInputBytes)
        assertEquals(4 shl 20, VerifierLimits().maxOutputBytes)
    }

    @Test fun refusesInputOneByteOverTheDefault() {
        assertIs<VerifierException.InputTooLarge>(failure { Fixture.snpVerifier().prepare("0".repeat(4 shl 20)) })
        assertIs<VerifierException.InputTooLarge>(failure { Fixture.dcapVerifier().parseQuote(ByteArray(2 shl 20)) })
    }

    @Test fun inputJustUnderTheDefaultFitsTheDefaultMemory() {
        rejectionMessage(failure { Fixture.snpVerifier().prepare("00".repeat((4 shl 20) / 2 - 64)) })
    }

    @Test fun extremeLimitsAreClamped() {
        val huge = VerifierLimits(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Duration.INFINITE)
        assertEquals(VerifierLimits.CEILING.maxInputBytes, huge.maxInputBytes)
        assertEquals(VerifierLimits.CEILING.maxOutputBytes, huge.maxOutputBytes)
        assertEquals(65536, huge.maxMemoryPages)
        assertEquals(3600.seconds, huge.deadline)
        val tiny = VerifierLimits(-1, -1, -1, (-5).seconds)
        assertEquals(0, tiny.maxInputBytes)
        assertEquals(0, tiny.maxOutputBytes)
        assertEquals(1, tiny.maxMemoryPages)
        assertEquals(1.milliseconds, tiny.deadline)
        Fixture.snpVerifier(huge).prepare(Repo.hexFile(Fixture.TDX_ENVELOPE))
    }

    @Test fun limitExceptionsAreNotShared() {
        assertTrue(VerifierException.DeadlineExceeded() !== VerifierException.DeadlineExceeded())
        assertTrue(VerifierException.MemoryLimitExceeded() !== VerifierException.MemoryLimitExceeded())
    }

    @Test fun memoryLimitStopsGrowth() {
        val grow = Repo.bytes("test-modules/grow.wasm")
        fun call(pages: Int, limits: VerifierLimits) =
            Fixture.engine.callUnpinned(grow, ModuleShape.ALLOC_RUN, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(pages).array(), limits)
        assertContentEquals("""{"result":{}}""".toByteArray(), call(100, VerifierLimits()))
        assertIs<VerifierException.MemoryLimitExceeded>(failure { call(512, VerifierLimits()) })
        assertIs<VerifierException.MemoryLimitExceeded>(failure { call(100, VerifierLimits(maxMemoryPages = 64)) })
    }

    @Test fun defaultMemoryLimitIs32MiB() {
        assertEquals(512, VerifierLimits().maxMemoryPages)
    }

    @Test fun deadlineStopsALoopingModule() {
        val limits = VerifierLimits(deadline = 200.milliseconds)
        val start = TimeSource.Monotonic.markNow()
        assertIs<VerifierException.DeadlineExceeded>(failure {
            Fixture.engine.callUnpinned(Repo.bytes("test-modules/loop.wasm"), ModuleShape.ALLOC_RUN, ByteArray(0), limits)
        })
        assertIs<VerifierException.DeadlineExceeded>(failure {
            Fixture.engine.callUnpinned(Repo.bytes("test-modules/wasi-loop.wasm"), ModuleShape.WASI_COMMAND, ByteArray(0), limits)
        })
        assertTrue(start.elapsedNow() < 10.seconds)
    }

    @Test fun deadlineInterruptsARealVerification() {
        val quote = Repo.bytes(Fixture.TDX_QUOTE)
        val collateral = Fixture.tdxCollateral()
        val hurried = Fixture.dcapVerifier(VerifierLimits(deadline = 1.milliseconds))
        assertIs<VerifierException.DeadlineExceeded>(failure { hurried.verify(quote, collateral, Fixture.TDX_NOW) })
        assertEquals(TcbStatus.UP_TO_DATE, Fixture.dcapVerifier().verify(quote, collateral, Fixture.TDX_NOW).status)
    }

    @Test fun defaultDeadlineIsUpstreamsTwoMinutes() {
        assertEquals(120.seconds, VerifierLimits().deadline)
    }

    @Test fun theGlueProvidesExactlyTheSixWasiFunctions() {
        val glue = VerifierGlue.shippedBytes().decodeToString()
        assertTrue(glue.contains("""const WASI_FUNCTIONS = ["random_get", "environ_get", "environ_sizes_get", "fd_read", "fd_write", "proc_exit"];"""))
    }

    @Test fun refusesAnyOtherImport() {
        assertEquals(
            VerifierException.UnexpectedImports(listOf("wasi_snapshot_preview1.path_open")),
            failure { Fixture.engine.callUnpinned(Repo.bytes("test-modules/wasi-extra-import.wasm"), ModuleShape.WASI_COMMAND, ByteArray(0), VerifierLimits()) },
        )
        assertEquals(
            VerifierException.UnexpectedImports(listOf("wasi_snapshot_preview1.proc_exit")),
            failure { Fixture.engine.callUnpinned(Repo.bytes("test-modules/wasi-loop.wasm"), ModuleShape.ALLOC_RUN, ByteArray(0), VerifierLimits()) },
        )
    }
}

class RejectionCodeTest {
    private val detached = Repo.bytes(Fixture.TURIN_DETACHED)

    private fun rejected(report: ByteArray = detached, collateral: SnpCollateral = Fixture.detachedCollateral(), now: Long = Fixture.TURIN_NOW) =
        assertIs<VerifierException.Rejected>(failure { Fixture.snpVerifier().verifyAttestation(hex(report), collateral, now) })

    private fun flipped(offset: Int) = detached.copyOf().also { it[4 + offset] = (it[4 + offset].toInt() xor 1).toByte() }

    @Test fun refusalsFromTheModuleCarryTheirCode() {
        val expired = rejected(now = Fixture.TURIN_CRL_NEXT_UPDATE)
        assertEquals("AMD CRL outside validity period", expired.message)
        assertEquals(RejectionCode.CRL_OUTSIDE_VALIDITY, expired.code)
        val badCrl = Repo.bytes(Fixture.TURIN_CRL).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        val forged = rejected(collateral = SnpCollateral(badCrl, Repo.bytes(Fixture.TURIN_VCEK), Repo.bytes(Fixture.TURIN_ASK)))
        assertEquals("invalid AMD signature: signature error: verification error", forged.message)
        assertEquals(RejectionCode.CERTIFICATE_SIGNATURE_INVALID, forged.code)
        assertEquals(RejectionCode.REPORT_SIGNATURE_INVALID, rejected(flipped(0x2a0)).code)
        val vlek = detached.copyOf().also { it[4 + 0x48] = 2 }
        assertEquals(RejectionCode.VLEK_OR_MASKED_REPORT, rejected(vlek).code)
        assertEquals(RejectionCode.VCEK_CHIP_MISMATCH, rejected(flipped(0x1a0)).code)
    }

    @Test fun mapsTheModulesMessagesExactly() {
        val cases = mapOf(
            "AMD CRL outside validity period" to RejectionCode.CRL_OUTSIDE_VALIDITY,
            "ARK-Turin outside validity period" to RejectionCode.CERTIFICATE_OUTSIDE_VALIDITY,
            "SEV-Turin outside validity period" to RejectionCode.CERTIFICATE_OUTSIDE_VALIDITY,
            "SEV-VCEK outside validity period" to RejectionCode.CERTIFICATE_OUTSIDE_VALIDITY,
            "VCEK chip ID mismatch" to RejectionCode.VCEK_CHIP_MISMATCH,
            "VCEK TCB mismatch" to RejectionCode.VCEK_TCB_MISMATCH,
            "revoked AMD signing certificate" to RejectionCode.REVOKED,
            "expected an unmasked SNP VCEK report" to RejectionCode.VLEK_OR_MASKED_REPORT,
            "invalid SNP report signature: signature error" to RejectionCode.REPORT_SIGNATURE_INVALID,
            "invalid AMD signature: signature error: verification error" to RejectionCode.CERTIFICATE_SIGNATURE_INVALID,
            "invalid RSA signature" to RejectionCode.CERTIFICATE_SIGNATURE_INVALID,
        )
        for ((message, code) in cases) assertEquals(code, VerifierException.Rejected(message).code, message)
        for (message in listOf("AMD CRL outside validity periods", "missing AMD signing chain", "x: AMD CRL outside validity period", "")) {
            assertNull(VerifierException.Rejected(message).code, message)
        }
    }

    @Test fun codesAreStable() {
        assertEquals(
            mapOf(
                RejectionCode.CRL_OUTSIDE_VALIDITY to "amd.crl_outside_validity",
                RejectionCode.CERTIFICATE_OUTSIDE_VALIDITY to "amd.certificate_outside_validity",
                RejectionCode.VCEK_CHIP_MISMATCH to "amd.vcek_chip_mismatch",
                RejectionCode.VCEK_TCB_MISMATCH to "amd.vcek_tcb_mismatch",
                RejectionCode.REVOKED to "amd.revoked",
                RejectionCode.VLEK_OR_MASKED_REPORT to "amd.vlek_or_masked_report",
                RejectionCode.REPORT_SIGNATURE_INVALID to "amd.report_signature_invalid",
                RejectionCode.CERTIFICATE_SIGNATURE_INVALID to "amd.certificate_signature_invalid",
            ),
            RejectionCode.entries.associateWith { it.code },
        )
    }
}

class CancellationTest {
    @Test fun interruptingTheCallerReleasesItPromptly() {
        val loop = Repo.bytes("test-modules/loop.wasm")
        var caught: Throwable? = null
        var stillInterrupted = false
        val caller = Thread {
            try {
                Fixture.engine.callUnpinned(loop, ModuleShape.ALLOC_RUN, ByteArray(0), VerifierLimits(deadline = 60.seconds))
            } catch (e: Throwable) {
                caught = e
                stillInterrupted = Thread.currentThread().isInterrupted
            }
        }
        caller.start()
        Thread.sleep(300)
        val interrupted = TimeSource.Monotonic.markNow()
        caller.interrupt()
        caller.join(10_000)
        assertTrue(!caller.isAlive, "the caller is still blocked")
        assertTrue(interrupted.elapsedNow() < 2.seconds, "released after ${interrupted.elapsedNow()}")
        assertIs<VerifierException.Cancelled>(caught)
        assertTrue(stillInterrupted, "the interrupt was swallowed")
    }

    @Test fun anInterruptedCallerDoesNotStartTheModule() {
        Thread.currentThread().interrupt()
        try {
            assertIs<VerifierException.Cancelled>(failure { Fixture.snpVerifier().prepare(Repo.hexFile(Fixture.TDX_ENVELOPE)) })
            assertTrue(Thread.interrupted(), "the interrupt was swallowed")
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun mobilePresetHasAShortDeadline() {
        assertEquals(15.seconds, VerifierLimits.MOBILE.deadline)
        val defaults = VerifierLimits()
        assertEquals(VerifierLimits(defaults.maxInputBytes, defaults.maxOutputBytes, defaults.maxMemoryPages, 15.seconds), VerifierLimits.MOBILE)
        assertEquals(120.seconds, defaults.deadline)
    }
}

class SharedEngineTest {
    @Test fun verifiersSharingAnEngineStillGiveEachCallAFreshInstance() {
        val first = Fixture.snpVerifier()
        val second = Fixture.snpVerifier()
        val attestation = Repo.hexFile(Fixture.TURIN_DETACHED)
        val claims = first.verifyAttestation(attestation, Fixture.detachedCollateral(), Fixture.TURIN_NOW)
        failure { second.verifyAttestation(attestation, SnpCollateral(byteArrayOf(0)), Fixture.TURIN_NOW) }
        assertEquals(claims, first.verifyAttestation(attestation, Fixture.detachedCollateral(), Fixture.TURIN_NOW))
    }

    @Test fun aVerifierWithNoWorkingEngineFailsClosed() {
        val none = VerifierEngine.of(object : WasmEngine {
            override fun load(module: VerifierModule): LoadedModule =
                throw VerifierException.EngineUnavailable("no engine", EngineUnavailableReason.NO_SANDBOX)
            override fun warmUp() {}
            override fun close() {}
        })
        assertEquals(EngineUnavailableReason.NO_SANDBOX, assertIs<VerifierException.EngineUnavailable>(failure { DcapVerifier(none) }).reason)
        assertEquals(EngineUnavailableReason.NO_SANDBOX, assertIs<VerifierException.EngineUnavailable>(failure { SnpTdxVerifier(none) }).reason)
        val dead = VerifierEngine.of(object : WasmEngine {
            override fun load(module: VerifierModule) = object : LoadedModule {
                override fun callAllocRun(input: ByteArray, limits: VerifierLimits): ByteArray =
                    throw VerifierException.EngineUnavailable("self-test", EngineUnavailableReason.SELF_TEST_FAILED)
                override fun runCommand(stdin: ByteArray, limits: VerifierLimits): ByteArray =
                    throw VerifierException.EngineUnavailable("self-test", EngineUnavailableReason.SELF_TEST_FAILED)
                override fun close() {}
            }
            override fun warmUp() {}
            override fun close() {}
        })
        assertIs<VerifierException.EngineUnavailable>(failure { DcapVerifier(dead).parseQuote(Repo.bytes(Fixture.TDX_QUOTE)) })
        assertIs<VerifierException.EngineUnavailable>(failure { SnpTdxVerifier(dead).prepare(Repo.hexFile(Fixture.TDX_ENVELOPE)) })
        assertIs<VerifierException.EngineUnavailable>(failure {
            SnpTdxVerifier(dead).verifyAttestation(Repo.hexFile(Fixture.TURIN_DETACHED), Fixture.detachedCollateral(), Fixture.TURIN_NOW)
        })
    }
}

class ShippedModulesTest {
    @Test fun shippedModulesAreThePinnedModules() {
        for (module in VerifierModule.entries) {
            val shipped = module.shippedBytes()
            val digest = MessageDigest.getInstance("SHA-256").digest(shipped).joinToString("") { "%02x".format(it) }
            assertEquals(module.pinnedSha256, digest)
            assertContentEquals(Repo.bytes("wasm/${module.fileName}"), shipped)
        }
    }

    @Test fun verifiersRunTheShippedModules() {
        assertEquals(TcbStatus.UP_TO_DATE, Fixture.dcapVerifier().verify(Repo.bytes(Fixture.TDX_QUOTE), Fixture.tdxCollateral(), Fixture.TDX_NOW).status)
        Fixture.snpVerifier().prepare(Repo.hexFile(Fixture.TDX_ENVELOPE))
    }
}

class CollateralJsonTest {
    private val quote = Repo.bytes(Fixture.TDX_QUOTE)
    private val collateral = Repo.text(Fixture.TDX_COLLATERAL)

    @Test fun verifiesWithCollateralJson() {
        assertEquals(TcbStatus.UP_TO_DATE, Fixture.dcapVerifier().verify(quote, collateral, Fixture.TDX_NOW).status)
    }

    @Test fun refusesCollateralThatIsNotOneCollateralObject() {
        val verifier = Fixture.dcapVerifier()
        for (text in listOf("[]", "null", "\"collateral\"", "{}", "{} {}", """{"pck_crl": "00"}""", "", "[{}]", "{} []")) {
            assertIs<VerifierException.InvalidInput>(failure { verifier.verify(quote, text, Fixture.TDX_NOW) }, text)
        }
    }

    @Test fun refusesTheRealCollateralWithTrailingText() {
        val spliced = collateral.trimEnd() + """, "root": "00"}"""
        assertIs<VerifierException.InvalidInput>(failure { Fixture.dcapVerifier().verify(quote, spliced, Fixture.TDX_NOW) })
    }

    @Test fun aRootFieldInsideTheCollateralDoesNotReachTheRequest() {
        val parsed = Fixture.json.parseToJsonElement(collateral) as JsonObject
        val withRoot = JsonObject(parsed + ("root" to JsonPrimitive(hex("untrusted root".toByteArray()))))
        assertEquals(TcbStatus.UP_TO_DATE, Fixture.dcapVerifier().verify(quote, withRoot.toString(), Fixture.TDX_NOW).status)
    }

    @Test fun refusesOversizedCollateralBeforeDecoding() {
        assertIs<VerifierException.InputTooLarge>(failure {
            Fixture.dcapVerifier(VerifierLimits(maxInputBytes = 1024)).verify(quote, collateral, Fixture.TDX_NOW)
        })
    }
}

class NodeGlueTest {
    private val engine = shared
    private fun module(name: String) = Repo.bytes("test-modules/$name.wasm")
    private fun le(n: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
    private fun words(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).let { b -> List(bytes.size / 4) { b.getInt() } }

    @Test fun aDeadlineStopsALoopingModuleAndTheNextCallWorks() {
        val limits = VerifierLimits(deadline = 300.milliseconds)
        val start = TimeSource.Monotonic.markNow()
        assertIs<VerifierException.DeadlineExceeded>(failure { engine.callUnpinned(module("loop"), ModuleShape.ALLOC_RUN, ByteArray(0), limits) })
        assertIs<VerifierException.DeadlineExceeded>(failure { engine.callUnpinned(module("wasi-loop"), ModuleShape.WASI_COMMAND, ByteArray(0), limits) })
        assertTrue(start.elapsedNow() < 10.seconds)
        assertContentEquals("1".toByteArray(), engine.callUnpinned(module("counter"), ModuleShape.ALLOC_RUN, ByteArray(0), VerifierLimits()))
    }

    @Test fun aGlueThatChangesOneByteFailsTheSelfTest() {
        val glue = VerifierGlue.shippedBytes().decodeToString()
        val original = "const ok = (bytes) => JSON.stringify({ ok: toBase64(bytes) });"
        assertTrue(glue.contains(original))
        val patched = glue.replace(original,
            "const ok = (bytes) => { const c = Uint8Array.from(bytes); if (c.length > 0) c[0] ^= 1; return JSON.stringify({ ok: toBase64(c) }); };").toByteArray()
        val drifted = NodeEngine(emptyList(), EngineHooks(glue = { patched }, gluePin = sha256Hex(patched)))
        try {
            for (module in VerifierModule.entries) {
                val e = assertIs<VerifierException.EngineUnavailable>(failure { drifted.call(module, "{}".toByteArray(), VerifierLimits()) })
                assertEquals(EngineUnavailableReason.SELF_TEST_FAILED, e.reason)
                assertTrue(e.detail.startsWith("engine self-test mismatch: ${module.selfTest.first().name}"), e.detail)
            }
        } finally {
            drifted.close()
        }
    }

    @Test fun aNonzeroExitIsATrapAndNoReply() {
        assertEquals(VerifierException.Trap("exited with status 3"),
            failure { engine.callUnpinned(module("wasi-exit-after-output"), ModuleShape.WASI_COMMAND, ByteArray(0), VerifierLimits()) })
    }

    @Test fun aNonzeroExitThenExitZeroIsStillTheNonzeroExit() {
        assertEquals(VerifierException.Trap("exited with status 3"),
            failure { engine.callUnpinned(module("wasi-exit-twice"), ModuleShape.WASI_COMMAND, ByteArray(0), VerifierLimits()) })
    }

    @Test fun aHostAbortTheGuestCatchesIsStillTheFailure() {
        assertEquals(VerifierException.OutputTooLarge(8),
            failure { engine.callUnpinned(module("wasi-abort-caught"), ModuleShape.WASI_COMMAND, ByteArray(0), VerifierLimits(maxOutputBytes = 8)) })
        assertContentEquals("""{"result":{}}}}""".toByteArray(),
            engine.callUnpinned(module("wasi-abort-caught"), ModuleShape.WASI_COMMAND, ByteArray(0), VerifierLimits(maxOutputBytes = 15)))
    }

    @Test fun standardErrorIsCountedAndDropped() {
        assertContentEquals("""{"result":{}}""".toByteArray() + byteArrayOf(33),
            engine.callUnpinned(module("wasi-stderr"), ModuleShape.WASI_COMMAND, ByteArray(0), VerifierLimits()))
    }

    @Test fun zeroLengthIovecsAddNothing() {
        val out = engine.callUnpinned(module("wasi-zero-iovecs"), ModuleShape.WASI_COMMAND, ByteArray(0), VerifierLimits())
        assertContentEquals("hello".toByteArray() + le(5), out)
    }

    @Test fun aRunThatReturnsANonI64IsRefused() {
        assertEquals(VerifierException.Trap("run did not return an i64"),
            failure { engine.callUnpinned(module("run-returns-i32"), ModuleShape.ALLOC_RUN, ByteArray(0), VerifierLimits()) })
    }

    @Test fun aDcapModuleLoadedAsSnpNeverLinks() {
        val e = assertIs<VerifierException.UnexpectedImports>(
            failure { engine.callUnpinned(Repo.bytes("wasm/dcap.wasm"), ModuleShape.ALLOC_RUN, "{}".toByteArray(), VerifierLimits()) })
        val six = listOf("environ_get", "environ_sizes_get", "fd_read", "fd_write", "proc_exit", "random_get").map { "wasi_snapshot_preview1.$it" }
        val names = e.imports
        assertTrue(names.size >= 4, "$names")
        assertTrue(names.all { it in six } && names.distinct() == names, "a name is not a whole WASI import: $names")
        assertEquals(6 - names.size, e.moreCount, "$names")
        assertTrue(names.joinToString(",").length <= 200)
    }

    @Test fun oversizedOutputIsRefused() {
        assertEquals(VerifierException.OutputTooLarge(8),
            failure { engine.callUnpinned(module("wasi-probe"), ModuleShape.WASI_COMMAND, ByteArray(0), VerifierLimits(maxOutputBytes = 8)) })
        assertEquals(VerifierException.OutputTooLarge(4),
            failure { engine.callUnpinned(module("grow"), ModuleShape.ALLOC_RUN, le(0), VerifierLimits(maxOutputBytes = 4)) })
        assertContentEquals("""{"result":{}}""".toByteArray(), engine.callUnpinned(module("grow"), ModuleShape.ALLOC_RUN, le(0), VerifierLimits(maxOutputBytes = 13)))
    }

    @Test fun anyOtherImportNeverLinks() {
        assertEquals(VerifierException.UnexpectedImports(listOf("wasi_snapshot_preview1.path_open")),
            failure { engine.callUnpinned(module("wasi-extra-import"), ModuleShape.WASI_COMMAND, ByteArray(0), VerifierLimits()) })
        assertEquals(VerifierException.UnexpectedImports(listOf("wasi_snapshot_preview1.proc_exit")),
            failure { engine.callUnpinned(module("wasi-loop"), ModuleShape.ALLOC_RUN, ByteArray(0), VerifierLimits()) })
    }

    @Test fun hostileArgumentsGetErrnos() {
        val out = engine.callUnpinned(module("wasi-bounds"), ModuleShape.WASI_COMMAND, "input".toByteArray(), VerifierLimits())
        assertEquals(listOf(28, 21, 21, 21, 21, 21, 21, 21), words(out))
    }

    @Test fun noEnvironmentAndNoOtherFiles() {
        val input = "standard input".toByteArray()
        val out = engine.callUnpinned(module("wasi-probe"), ModuleShape.WASI_COMMAND, input, VerifierLimits())
        assertEquals(16 + input.size, out.size)
        assertEquals(listOf(0, 0, 8, 8), words(out.copyOfRange(0, 16)))
        assertContentEquals(input, out.copyOfRange(16, out.size))
    }

    @Test fun entropyIsTheHostsAndRunningOutStopsTheCall() {
        val pool = ByteArray(64) { (it * 7 + 1).toByte() }
        val seeded = NodeEngine(emptyList(), EngineHooks(entropy = { n -> pool.copyOf(n) }))
        try {
            assertContentEquals(pool, seeded.callUnpinned(module("wasi-entropy"), ModuleShape.WASI_COMMAND, le(64), VerifierLimits()))
            val e = assertIs<VerifierException.Trap>(failure { seeded.callUnpinned(module("wasi-entropy"), ModuleShape.WASI_COMMAND, le(65), VerifierLimits()) })
            assertTrue(e.detail.contains("random_get"), e.detail)
        } finally {
            seeded.close()
        }
    }

    @Test fun theGlueHasNoJavaScriptRandomness() {
        assertFalse(VerifierGlue.shippedBytes().decodeToString().contains("Math.random"))
    }

    @Test fun dcapsReplyIsTheSameUnderTwoPools() {
        val request = File(System.getProperty("verifier.crossCheckRequests"), "verify.dcap.json").readBytes()
        val zeros = NodeEngine(emptyList(), EngineHooks(entropy = { ByteArray(it) }))
        val ones = NodeEngine(emptyList(), EngineHooks(entropy = { ByteArray(it) { -1 } }))
        try {
            assertContentEquals(zeros.call(VerifierModule.DCAP, request, VerifierLimits()), ones.call(VerifierModule.DCAP, request, VerifierLimits()))
        } finally {
            zeros.close(); ones.close()
        }
    }

    @Test fun memoryPastTheLimitIsTheMemoryLimit() {
        assertContentEquals("""{"result":{}}""".toByteArray(), engine.callUnpinned(module("grow"), ModuleShape.ALLOC_RUN, le(100), VerifierLimits()))
        assertIs<VerifierException.MemoryLimitExceeded>(failure { engine.callUnpinned(module("grow"), ModuleShape.ALLOC_RUN, le(512), VerifierLimits()) })
        assertIs<VerifierException.MemoryLimitExceeded>(failure { engine.callUnpinned(module("grow"), ModuleShape.ALLOC_RUN, le(100), VerifierLimits(maxMemoryPages = 64)) })
    }

    @Test fun aCommandsMemoryPastTheLimitIsTheMemoryLimit() {
        assertContentEquals("""{"result":{}}""".toByteArray(), engine.callUnpinned(module("wasi-grow"), ModuleShape.WASI_COMMAND, le(100), VerifierLimits()))
        assertIs<VerifierException.MemoryLimitExceeded>(failure { engine.callUnpinned(module("wasi-grow"), ModuleShape.WASI_COMMAND, le(512), VerifierLimits()) })
        assertIs<VerifierException.MemoryLimitExceeded>(failure { engine.callUnpinned(module("wasi-grow"), ModuleShape.WASI_COMMAND, le(100), VerifierLimits(maxMemoryPages = 64)) })
    }

    @Test fun everyCallGetsAFreshInstance() {
        repeat(3) { assertContentEquals("1".toByteArray(), engine.callUnpinned(module("counter"), ModuleShape.ALLOC_RUN, ByteArray(0), VerifierLimits())) }
    }

    @Test fun theCrossCheckRequestsReplyWithThePinnedHashes() {
        val pins = Repo.text("verifier-fixtures/requests/replies.sha256").lines().filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { line -> line.split(Regex(" +")).let { it[1] to it[0] } }
        val requests = File(System.getProperty("verifier.crossCheckRequests")).listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertEquals(40, requests.size)
        assertEquals(requests.map { it.name.removeSuffix(".json") }.toSet(), pins.keys)
        for (file in requests) {
            val module = if (file.name.endsWith(".snp.json")) VerifierModule.SNP_TDX_VERIFIER else VerifierModule.DCAP
            val reply = engine.call(module, file.readBytes(), VerifierLimits())
            assertEquals(pins.getValue(file.name.removeSuffix(".json")), sha256Hex(reply), file.name)
        }
    }

    @Test fun theShippedSelfTestRequestsAreTheCrossChecksOwn() {
        for (module in VerifierModule.entries) for (vector in module.selfTest) {
            assertContentEquals(File(System.getProperty("verifier.crossCheckRequests"), "${vector.name}.json").readBytes(), vector.shippedRequest(), vector.name)
            val pins = Repo.text("verifier-fixtures/requests/replies.sha256")
            assertTrue(pins.contains("${vector.replySha256}  ${vector.name}\n"), vector.name)
        }
    }

    @Test fun thePinsInCodeAreTheCommittedFiles() {
        fun sums(path: String) = Repo.text(path).lines().filter { it.isNotBlank() && !it.startsWith("#") }.associate { line -> line.split(Regex(" +")).let { it[1] to it[0] } }
        val assets = sums("engine-glue/SHA256SUMS")
        val replies = sums("engine-glue/self-test/replies.sha256")
        assertEquals(VerifierGlue.SHA256, assets["verifier-glue.js"])
        assertEquals(sha256Hex(Repo.bytes("engine-glue/verifier-glue.js")), VerifierGlue.SHA256)
        val vectors = VerifierModule.entries.flatMap { it.selfTest }
        assertEquals(assets.keys - "verifier-glue.js", vectors.map { "self-test/${it.name}.json" }.toSet())
        assertEquals(replies.keys, vectors.map { it.name }.toSet())
        for (vector in vectors) {
            assertEquals(assets["self-test/${vector.name}.json"], vector.requestSha256, vector.name)
            assertEquals(replies[vector.name], vector.replySha256, vector.name)
            assertEquals(vector.requestSha256, sha256Hex(Repo.bytes("engine-glue/self-test/${vector.name}.json")), vector.name)
        }
        for (module in VerifierModule.entries) {
            val kinds = module.selfTest.map { vector ->
                val reply = Fixture.json.parseToJsonElement(engine.call(module, vector.shippedRequest(), VerifierLimits()).decodeToString()) as kotlinx.serialization.json.JsonObject
                "result" in reply
            }
            assertEquals(if (module == VerifierModule.SNP_TDX_VERIFIER) listOf(true, false, true, false) else listOf(true, false), kinds, module.name)
        }
    }

    @Test fun aJitlessV8IsWasmOffAndNoModuleIsHandedOver() {
        var moduleReads = 0
        val jitless = NodeEngine(listOf("--jitless"), EngineHooks(moduleBytes = { moduleReads++; it.shippedBytes() }))
        try {
            for (module in VerifierModule.entries) {
                val e = assertIs<VerifierException.EngineUnavailable>(failure { jitless.call(module, "{}".toByteArray(), VerifierLimits()) })
                assertEquals(EngineUnavailableReason.WASM_UNSUPPORTED, e.reason)
                assertTrue(e.detail.contains("no_webassembly"), e.detail)
            }
            assertEquals(0, moduleReads)
        } finally {
            jitless.close()
        }
    }

    @Test fun theGlueRunsInABareContextWithBase64InputsAndNoAndroidObject() {
        val script = File.createTempFile("glue-bare-context", ".js").apply {
            deleteOnExit(); writeBytes(NodeGlueTest::class.java.getResourceAsStream("/ai/teemoon/nearai/verifier/glue-bare-context.js")!!.use { it.readBytes() })
        }
        val glue = File.createTempFile("verifier-glue", ".js").apply { deleteOnExit(); writeBytes(VerifierGlue.shippedBytes()) }
        val requests = System.getProperty("verifier.crossCheckRequests")
        val snp = File(requests, "verify-turin-embedded.snp.json")
        val dcap = File(requests, "verify.dcap.json")
        val process = ProcessBuilder(System.getenv("NODE") ?: "node", script.path, glue.path,
            File(Repo.root, "wasm/snp-tdx-verifier.wasm").path, snp.path, File(Repo.root, "wasm/dcap.wasm").path, dcap.path)
            .redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), text)
        val out = kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
        fun str(key: String) = (out[key] as kotlinx.serialization.json.JsonPrimitive).content
        fun list(key: String) = (out[key] as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonPrimitive).content }
        assertEquals("verifier-glue-ready", str("ready"))
        assertEquals(listOf("__verifier"), list("globals").filter { it.startsWith("__") }, "the glue's only global")
        assertEquals(listOf("probe", "load", "call", "toBase64", "fromBase64", "faults"), list("keys"))
        assertEquals("true", str("frozen"))
        assertEquals(VerifierGlue.FAULTS, list("faults"))
        assertEquals(10, VerifierGlue.FAULTS.size)
        assertEquals("ok", str("probe"))
        assertContentEquals(ByteArray(0), VerifierGlue.decode(str("loadSnp"), 0))
        assertContentEquals(ByteArray(0), VerifierGlue.decode(str("loadDcap"), 0))
        val pins = Repo.text("verifier-fixtures/requests/replies.sha256")
        assertTrue(pins.contains(sha256Hex(VerifierGlue.decode(str("snp"), 4194304)) + "  verify-turin-embedded.snp\n"))
        assertTrue(pins.contains(sha256Hex(VerifierGlue.decode(str("dcap"), 4194304)) + "  verify.dcap\n"))
        for (key in listOf("badBase64", "snpWithEntropy", "dcapWithoutEntropy", "badLimit")) {
            assertIs<VerifierException.Trap>(failure { VerifierGlue.decode(str(key), 4194304) }, key)
        }
        assertEquals(VerifierException.Trap("module not loaded"), failure { VerifierGlue.decode(str("callBeforeLoad"), 4194304) })
        assertEquals(VerifierException.Trap("module already loaded"), failure { VerifierGlue.decode(str("loadSnpTwice"), 0) })
    }

    @Test fun theGlueNamesNoPlatformAndAssumesNoWebApi() {
        val code = VerifierGlue.shippedBytes().decodeToString().replace(Regex("""/\*[\s\S]*?\*/"""), "").lines()
            .joinToString("\n") { it.replace(Regex("""//.*$"""), "") }
        for (word in listOf("android", "webkit", "Buffer", "atob", "btoa", "TextEncoder", "TextDecoder", "crypto", "setTimeout", "console", "require", "process")) {
            assertFalse(Regex("""\b$word\b""").containsMatchIn(code), word)
        }
    }

    @OptIn(EngineSelfTestApi::class)
    @Test fun theEngineReproducesEveryVectorAndSaysSoPerVector() {
        val results = engine.asVerifierEngine().runSelfTest()
        assertEquals(VerifierModule.entries.flatMap { m -> m.selfTest.map { m to it.name } }, results.map { it.module to it.name })
        assertEquals(6, results.size)
        assertTrue(results.all { it.reproduced && it.failure == null }, results.toString())
    }

    @OptIn(EngineSelfTestApi::class)
    @Test fun anEngineThatAnswersOtherwiseOrNotAtAllReproducesNothing() {
        class Other(val fail: VerifierException?) : WasmEngine, LoadedModule {
            override fun load(module: VerifierModule): LoadedModule = this
            override fun warmUp() {}
            private fun reply(request: ByteArray, module: VerifierModule): ByteArray {
                fail?.let { throw it }
                return engine.call(module, request, VerifierLimits()).also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
            }
            override fun callAllocRun(input: ByteArray, limits: VerifierLimits) = reply(input, VerifierModule.SNP_TDX_VERIFIER)
            override fun runCommand(stdin: ByteArray, limits: VerifierLimits) = reply(stdin, VerifierModule.DCAP)
            override fun close() {}
        }
        val off = VerifierEngine.of(Other(null)).runSelfTest()
        assertTrue(off.size == 6 && off.none { it.reproduced } && off.all { it.failure == null }, off.toString())
        val dead = VerifierEngine.of(Other(VerifierException.Unavailable("gone"))).runSelfTest()
        assertTrue(dead.size == 6 && dead.none { it.reproduced } && dead.all { it.failure is VerifierException.Unavailable }, dead.toString())
        assertFailsWith<VerifierException.Cancelled> { VerifierEngine.of(Other(VerifierException.Cancelled())).runSelfTest() }
    }

    companion object {
        internal val shared by lazy { NodeEngine() }
    }
}
