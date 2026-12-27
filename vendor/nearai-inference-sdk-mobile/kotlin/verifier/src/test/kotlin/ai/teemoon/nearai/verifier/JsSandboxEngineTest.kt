package ai.teemoon.nearai.verifier

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class JsSandboxEngineTest {
    private val request = "a request".toByteArray()

    private fun engine(connector: SandboxConnector, hooks: EngineHooks = FakeConnector.hooks()) =
        JsSandboxEngine.withHooks(connector, JsSandboxEngine.MIN_WEBVIEW_MAJOR, hooks)

    private fun eventually(what: String, condition: () -> Boolean) {
        val waiting = TimeSource.Monotonic.markNow()
        while (!condition()) {
            assertTrue(waiting.elapsedNow() < 5.seconds, what)
            Thread.sleep(5)
        }
    }

    private fun budget(of: kotlin.time.Duration) = FakeConnector.hooks(buildBudget = of)

    private fun timedCall(engine: JsSandboxEngine, limits: VerifierLimits, patience: kotlin.time.Duration = 3.seconds): Pair<Throwable?, kotlin.time.Duration> {
        var thrown: Throwable? = null
        val started = TimeSource.Monotonic.markNow()
        val caller = Thread { thrown = runCatching { engine.call(VerifierModule.DCAP, request, limits) }.exceptionOrNull() }.apply { start() }
        caller.join(patience.inWholeMilliseconds)
        return thrown to started.elapsedNow()
    }

    @Test fun eachMissingPieceIsUnavailableWithItsReason() {
        val all = SandboxFeature.entries.toSet()
        fun facts(supported: Boolean = true, pkg: String? = "com.google.android.webview", version: String? = "159.0.1", features: Set<SandboxFeature>? = all) =
            SandboxFacts(supported, pkg, version, features)
        assertNull(EngineSupport.check(facts(), 120))
        assertNull(EngineSupport.check(facts(version = "120.0.0.0"), 120))
        assertNull(EngineSupport.check(facts(features = null), 120), "before the connect the features are not known yet")
        class Row(val name: String, val facts: SandboxFacts, val detail: EngineUnavailableDetail, val token: String, val major: Int?)
        val rows = listOf(
            Row("no WebView package", facts(pkg = null, version = null), EngineUnavailableDetail.WEBVIEW_MISSING, "webview_missing", null),
            Row("no sandbox in this WebView", facts(supported = false), EngineUnavailableDetail.SANDBOX_MISSING, "sandbox_missing", 159),
            Row("a WebView below the floor", facts(version = "119.0.6045.1"), EngineUnavailableDetail.WEBVIEW_OLD, "webview_old", 119),
            Row("a version that is not one", facts(version = "not a version"), EngineUnavailableDetail.WEBVIEW_OLD, "webview_old", null),
            Row("no version", facts(version = null), EngineUnavailableDetail.WEBVIEW_OLD, "webview_old", null),
        ) + SandboxFeature.entries.map {
            Row("lacks $it", facts(features = all - it), EngineUnavailableDetail.SANDBOX_FEATURES_MISSING, "sandbox_features_missing", 159)
        }
        for (row in rows) {
            val miss = EngineSupport.check(row.facts, 120)
            assertEquals(EngineUnavailableReason.NO_SANDBOX, miss?.reason, row.name)
            assertEquals(row.detail, miss!!.detailCode, row.name)
            assertEquals(row.token, miss.detailCode!!.code, row.name)
            assertEquals(120, miss.minWebViewMajor, row.name)
            assertEquals(row.major, miss.webViewMajor, row.name)
            assertTrue(miss.message!!.endsWith("(no_sandbox, ${row.token})"), miss.message)
        }
        for (missing in SandboxFeature.entries) assertTrue(EngineSupport.check(facts(features = all - missing), 120)!!.detail.contains(missing.name))
        assertTrue(EngineSupport.check(facts(version = "100.1"), 120)!!.detail.contains("com.google.android.webview 100.1"))
        assertEquals(119, EngineSupport.webViewMajor("119.0.6045.1"))
        assertNull(EngineSupport.webViewMajor("x119"))
    }

    @Test fun theDetailCodesAreStableAndOnlyTheSandboxMissesCarryOne() {
        assertEquals(listOf("webview_missing", "sandbox_missing", "webview_old", "sandbox_features_missing", "sandbox_bind_refused"),
            EngineUnavailableDetail.entries.map { it.code })
        val plain = VerifierException.EngineUnavailable("verifier-glue.js is not its pin", EngineUnavailableReason.ASSET_HASH_MISMATCH)
        assertNull(plain.detailCode); assertNull(plain.minWebViewMajor); assertNull(plain.webViewMajor)
        assertEquals("verifier-glue.js is not its pin (asset_hash_mismatch)", plain.message)
    }

    @Test fun anUnsupportedPhoneIsNeverConnectedAndNothingIsEvaluated() {
        for ((facts, detail) in listOf(
            SandboxFacts(false, "com.google.android.webview", "159.0") to EngineUnavailableDetail.SANDBOX_MISSING,
            SandboxFacts(true, null, null) to EngineUnavailableDetail.WEBVIEW_MISSING,
            SandboxFacts(true, "com.google.android.webview", "90.0") to EngineUnavailableDetail.WEBVIEW_OLD,
        )) {
            val connector = FakeConnector(facts)
            val e = assertIs<VerifierException.EngineUnavailable>(failure { engine(connector).call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits()) })
            assertEquals(EngineUnavailableReason.NO_SANDBOX, e.reason)
            assertEquals(detail, e.detailCode)
            assertEquals(0, connector.connects)
        }
    }

    @Test fun aMissingFeatureAfterConnectMakesNoIsolate() {
        val connector = FakeConnector(features = SandboxFeature.entries.toSet() - SandboxFeature.ISOLATE_TERMINATION)
        val e = assertIs<VerifierException.EngineUnavailable>(failure { engine(connector).call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertEquals(EngineUnavailableReason.NO_SANDBOX, e.reason)
        assertEquals(EngineUnavailableDetail.SANDBOX_FEATURES_MISSING, e.detailCode)
        assertTrue(connector.isolates.isEmpty())
    }

    @Test fun aConnectThatFailsIsTheSandboxMissing() {
        val connector = FakeConnector().apply { connectFailure = RuntimeException("bindService() returned false") }
        val atStart = assertIs<VerifierException.EngineUnavailable>(failure { engine(connector).call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertEquals(EngineUnavailableReason.NO_SANDBOX, atStart.reason)
        assertEquals(EngineUnavailableDetail.SANDBOX_BIND_REFUSED, atStart.detailCode)
        for (refusal in listOf(RuntimeException("bindService() returned false Intent { cmp=com.google.android.webview/.Sandbox }"), SecurityException("work profile"))) {
            val platform = OneConnectionPlatform().apply { refuseNext = refusal }
            val refused = FakeConnector().apply { this.platform = platform }
            val e = assertIs<VerifierException.EngineUnavailable>(failure { engine(refused).call(VerifierModule.DCAP, request, VerifierLimits()) }, "$refusal")
            assertEquals(EngineUnavailableReason.NO_SANDBOX, e.reason, "$refusal")
            assertEquals(EngineUnavailableDetail.SANDBOX_BIND_REFUSED, e.detailCode, "$refusal")
        }
    }

    @Test fun aDeathWhileTheKeptConnectIsInFlightIsAFaultAndTheNextCallReconnects() {
        val deaths = listOf("JavaScriptSandbox internal error: onBindingDied()", "JavaScriptSandbox internal error: onServiceDisconnected()",
            "JavaScriptSandbox internal error: onNullBinding()", "anything else the platform throws")
        for (death in deaths) {
            val platform = OneConnectionPlatform()
            val connector = FakeConnector().apply { this.platform = platform }
            val engine = engine(connector, budget(100.milliseconds))
            assertIs<VerifierException.DeadlineExceeded>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) })
            platform.fail(RuntimeException(death))
            val e = assertIs<VerifierException.Unavailable>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }, death)
            platform.arriveAtOnce = true
            assertContentEquals("reply:".toByteArray() + request, engine.call(VerifierModule.DCAP, request, VerifierLimits()), death)
            assertEquals(2, platform.connectsAsked, death)
        }
        val platform = OneConnectionPlatform()
        val connector = FakeConnector().apply { this.platform = platform }
        val engine = engine(connector)
        var thrown: Throwable? = null
        val caller = Thread { thrown = runCatching { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }.exceptionOrNull() }.apply { start() }
        eventually("the call did not start its connect") { platform.bound }
        Thread.sleep(50)
        platform.fail(RuntimeException(deaths.first()))
        caller.join(5_000)
        assertIs<VerifierException.Unavailable>(thrown)
    }

    @Test fun aConnectInterruptedIsKeptAndTheNextCallUsesIt() {
        val platform = OneConnectionPlatform()
        val connector = FakeConnector().apply { this.platform = platform }
        val engine = engine(connector)
        var thrown: Throwable? = null
        val caller = Thread { thrown = failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) } }
        caller.start()
        val waiting = TimeSource.Monotonic.markNow()
        while (!platform.bound && waiting.elapsedNow() < 5.seconds) Thread.sleep(5)
        Thread.sleep(50)
        caller.interrupt()
        caller.join(5_000)
        assertIs<VerifierException.Cancelled>(thrown)
        platform.arrive()
        assertContentEquals("reply:".toByteArray() + request, engine.call(VerifierModule.DCAP, request, VerifierLimits()))
        assertEquals(1, platform.connectsAsked, "a second connect was asked of the platform")
        assertEquals(1, connector.sandboxes.size)
    }

    @Test fun aConnectPastTheBuildBudgetIsTheDeadlineAndTheNextCallWaitsOnTheSameConnect() {
        val platform = OneConnectionPlatform()
        val connector = FakeConnector().apply { this.platform = platform }
        val engine = engine(connector, budget(300.milliseconds))
        assertIs<VerifierException.DeadlineExceeded>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertIs<VerifierException.DeadlineExceeded>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertEquals(1, platform.connectsAsked, "a second connect was asked of the platform while the first was in flight")
        var reply: ByteArray? = null
        val caller = Thread { reply = engine.call(VerifierModule.DCAP, request, VerifierLimits()) }.apply { start() }
        Thread.sleep(100)
        platform.arrive()
        caller.join(5_000)
        assertContentEquals("reply:".toByteArray() + request, reply)
        assertEquals(1, platform.connectsAsked)
    }

    @Test fun aBudgetSpentConnectingIsNeverTheSandboxMissing() {
        for (spent in listOf(1.milliseconds, 50.milliseconds)) {
            val platform = OneConnectionPlatform()
            val connector = FakeConnector().apply { this.platform = platform }
            val e = failure { engine(connector, budget(spent)).call(VerifierModule.DCAP, request, VerifierLimits(deadline = 1.milliseconds)) }
            assertIs<VerifierException.DeadlineExceeded>(e, "$spent: $e")
        }
    }

    @Test fun aGoodSandboxRunsTheRequestAfterTheSelfTest() {
        val connector = FakeConnector()
        assertContentEquals("reply:".toByteArray() + request, engine(connector).call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits()))
        val isolate = connector.isolates.single()
        fun named(name: String) = """android.consumeNamedDataAsArrayBuffer("$name")"""
        assertEquals(listOf("fake glue", "__verifier.probe()", """__verifier.load("snp", ${named("module:snp")})""",
            """__verifier.call("snp", ${named("request:1")}, null, 4194304, 512)""", """__verifier.call("snp", ${named("request:2")}, null, 4194304, 512)""",
            """__verifier.call("snp", ${named("request:3")}, null, 4194304, 512)"""), isolate.evaluated)
        assertEquals(setOf("module:snp", "request:1", "request:2", "request:3"), isolate.provided.keys)
        assertEquals(JsSandboxEngine.MAX_HEAP_BYTES, isolate.maxHeapBytes)
    }

    @Test fun anIsolateIsReusedAfterAnAnswerAndTheSelfTestRunsOnce() {
        val connector = FakeConnector()
        val engine = engine(connector)
        repeat(3) { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }
        assertEquals(1, connector.isolates.size)
        assertEquals("""__verifier.call("dcap", android.consumeNamedDataAsArrayBuffer("request:5"), android.consumeNamedDataAsArrayBuffer("entropy:5"), 4194304, 512)""",
            connector.isolates.single().evaluated.last())
        assertEquals(3, connector.isolates.single().realRequests.size)
        assertEquals(64, connector.isolates.single().provided["entropy:5"]!!.size)
    }

    @Test fun aDeadlineDropsTheSandboxAndTheNextCallReconnectsAndSelfTests() {
        val connector = FakeConnector().apply { onRun = { FakeReply.Never() } }
        val engine = engine(connector)
        val start = TimeSource.Monotonic.markNow()
        assertIs<VerifierException.DeadlineExceeded>(failure { engine.call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits(deadline = 200.milliseconds)) })
        assertTrue(start.elapsedNow() < 1.seconds, "${start.elapsedNow()}")
        val killed = connector.isolates.single()
        eventually("the killed isolate was not closed") { killed.closed }
        eventually("the sandbox is dropped after a kill") { connector.sandboxes.single().closedByEngine }
        connector.onRun = { FakeReply.ok("fine".toByteArray()) }
        assertContentEquals("fine".toByteArray(), engine.call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits()))
        assertEquals(2, connector.isolates.size)
        val fresh = connector.isolates.last()
        assertEquals(listOf("accept", "refuse", String(request)), fresh.provided.filterKeys { it.startsWith("request:") }.values.map { String(it) })
        assertEquals(2, connector.connects)
    }

    @Test fun anEvaluationThatOutlivesCloseClosesTheSandbox() {
        val connector = FakeConnector().apply { onRun = { FakeReply.Never(stuck = true) } }
        val engine = engine(connector)
        assertIs<VerifierException.DeadlineExceeded>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits(deadline = 100.milliseconds)) })
        eventually("the sandbox was not closed") { connector.sandboxes.single().closed }
        connector.onRun = { FakeReply.ok("fine".toByteArray()) }
        engine.call(VerifierModule.DCAP, request, VerifierLimits())
        assertEquals(2, connector.connects)
    }

    @Test fun anInterruptedCallerGetsCancelledAndTheIsolateIsRetired() {
        val connector = FakeConnector().apply { onRun = { FakeReply.Never() } }
        val engine = engine(connector)
        var error: Throwable? = null
        var stillInterrupted = false
        val caller = Thread {
            error = runCatching { engine.call(VerifierModule.DCAP, request, VerifierLimits(deadline = 10.seconds)) }.exceptionOrNull()
            stillInterrupted = Thread.currentThread().isInterrupted
        }
        caller.start()
        Thread.sleep(300)
        caller.interrupt()
        caller.join(5000)
        assertIs<VerifierException.Cancelled>(error)
        assertTrue(stillInterrupted)
        eventually("the isolate was not closed") { connector.isolates.single().closed }
        eventually("the sandbox is dropped after a cancel") { connector.sandboxes.single().closedByEngine }
    }

    private fun slowButFine(millis: Long) = FakeConnector().apply { createIsolateMillis = millis }

    @Test fun aBuildSlowerThanTheCallsDeadlineSucceedsInsideItsOwnBudget() {
        val connector = slowButFine(400)
        val engine = engine(connector, FakeConnector.hooks(buildBudget = 10.seconds))
        assertContentEquals("reply:".toByteArray() + request, engine.call(VerifierModule.DCAP, request, VerifierLimits(deadline = 150.milliseconds)))
        assertEquals(1, connector.connects)
    }

    @Test fun theRequestsDeadlineCountsFromTheEndOfTheBuildAndStillKills() {
        val connector = slowButFine(400).apply { onRun = { FakeReply.Never() } }
        val engine = engine(connector, FakeConnector.hooks(buildBudget = 10.seconds))
        val (thrown, took) = timedCall(engine, VerifierLimits(deadline = 300.milliseconds))
        assertIs<VerifierException.DeadlineExceeded>(thrown, "$thrown after $took")
        assertEquals(1, connector.isolates.single().realRequests.size, "the request never ran: the deadline was spent by the build")
        assertTrue(took >= 700.milliseconds && took < 2.seconds, "$took")
        eventually("a runaway request was not killed") { connector.sandboxes.single().closedByEngine && connector.isolates.single().closed }
    }

    @Test fun aBuildPastItsBudgetKillsTheEngineAndTheNextCallRebuilds() {
        val runaways = listOf<Pair<String, (FakeConnector) -> Unit>>(
            "a createIsolate that never returns" to { it.createIsolateBlock = java.util.concurrent.CountDownLatch(1) },
            "a self-test that never answers" to { c -> c.selfTestAnswers.clear(); c.onRun = { FakeReply.Never(stuck = true) } },
            "a connect that never arrives" to { it.platform = OneConnectionPlatform() },
        )
        for ((name, breakIt) in runaways) {
            val connector = FakeConnector().apply(breakIt)
            val engine = engine(connector, FakeConnector.hooks(buildBudget = 300.milliseconds))
            val (thrown, took) = timedCall(engine, VerifierLimits(deadline = 30.seconds))
            assertIs<VerifierException.DeadlineExceeded>(thrown, "$name: $thrown after $took")
            assertTrue(took < 2.seconds, "$name: $took")
            assertTrue(connector.isolates.all { it.realRequests.isEmpty() }, "$name: the request was handed over")
            if (connector.platform == null) {
                eventually("$name: the sandbox was kept") { connector.sandboxes.single().closedByEngine }
                eventually("$name: an isolate was kept") { connector.isolates.all { it.closed } }
            }
            connector.createIsolateBlock?.countDown()
            connector.createIsolateBlock = null
            connector.platform?.let { it.arriveAtOnce = true; it.arrive() }
            val healthy = FakeConnector()
            connector.onRun = healthy.onRun
            connector.selfTestAnswers.putAll(healthy.selfTestAnswers)
            assertContentEquals("reply:".toByteArray() + request, engine.call(VerifierModule.DCAP, request, VerifierLimits()), name)
            assertEquals(if (connector.platform == null) 2 else 1, connector.connects, name)
        }
    }

    @Test fun anInterruptDuringTheBuildIsCancelledAndKillsTheEngine() {
        val stuck = java.util.concurrent.CountDownLatch(1)
        val connector = FakeConnector().apply { createIsolateBlock = stuck }
        val engine = engine(connector)
        var thrown: Throwable? = null
        val caller = Thread { thrown = runCatching { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }.exceptionOrNull() }.apply { start() }
        eventually("the build did not start") { connector.connects == 1 }
        Thread.sleep(50)
        caller.interrupt()
        caller.join(3_000)
        stuck.countDown()
        assertIs<VerifierException.Cancelled>(thrown, "$thrown")
        eventually("the sandbox was kept after a cancelled build") { connector.sandboxes.single().closedByEngine }
    }

    @Test fun aCallBehindASlowWarmUpWaitsForItAndAnswers() {
        val connector = slowButFine(400)
        val engine = engine(connector, FakeConnector.hooks(buildBudget = 10.seconds))
        engine.warmUp()
        eventually("the warm-up did not start") { connector.connects == 1 }
        val (thrown, took) = timedCall(engine, VerifierLimits(deadline = 150.milliseconds))
        assertNull(thrown, "behind a slow warm-up: $thrown after $took")
        assertEquals(1, connector.connects)
        eventually("the warm-up did not finish") { connector.isolates.size == 2 }
    }

    @Test fun aWarmCallQueuedBehindAnotherCallStillEndsAtItsOwnDeadline() {
        val connector = FakeConnector()
        val engine = engine(connector)
        engine.call(VerifierModule.DCAP, request, VerifierLimits())
        connector.onRun = { FakeReply.Never() }
        val front = Thread { runCatching { engine.call(VerifierModule.DCAP, request, VerifierLimits(deadline = 1.seconds)) } }.apply { start() }
        eventually("the call in front did not start") { connector.isolates.single().realRequests.size == 2 }
        val (thrown, took) = timedCall(engine, VerifierLimits(deadline = 200.milliseconds))
        assertIs<VerifierException.DeadlineExceeded>(thrown, "$thrown after $took")
        assertTrue(took < 700.milliseconds, "$took")
        front.join(5_000)
    }

    @Test fun aCallWhoseDeadlineRanOutInTheQueueBehindABuildKillsNothing() {
        val connector = slowButFine(200).apply { onRun = { Thread.sleep(700); FakeReply.ok("slow".toByteArray()) } }
        val engine = engine(connector, FakeConnector.hooks(buildBudget = 10.seconds))
        val front = Thread { runCatching { engine.call(VerifierModule.DCAP, request, VerifierLimits()) } }.apply { start() }
        eventually("the call in front did not start its build") { connector.connects == 1 }
        val (thrown, took) = timedCall(engine, VerifierLimits(deadline = 150.milliseconds))
        front.join(5_000)
        assertIs<VerifierException.DeadlineExceeded>(thrown, "$thrown after $took")
        assertTrue(took > 500.milliseconds, "it did not wait for the build in front: $took")
        Thread.sleep(100)
        assertTrue(!connector.sandboxes.single().closedByEngine && !connector.isolates.single().closed, "a call that never ran killed the engine")
        assertEquals(1, connector.isolates.single().realRequests.size)
    }

    private fun onMain(connector: FakeConnector = FakeConnector()) = connector.apply { mainThread = Thread.currentThread() }

    private fun fromAWorker(engine: JsSandboxEngine, module: VerifierModule = VerifierModule.DCAP, limits: VerifierLimits = VerifierLimits()) {
        var thrown: Throwable? = null
        Thread { thrown = runCatching { engine.call(module, request, limits) }.exceptionOrNull() }.apply { start(); join(5_000) }
        assertNull(thrown)
    }

    @Test fun aCallThatMustBuildOnTheMainThreadIsRefusedBeforeTheSandboxIsTouched() {
        val connector = onMain()
        val engine = engine(connector)
        val started = TimeSource.Monotonic.markNow()
        val e = failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }
        assertEquals(VerifierException.CalledOnMainThread::class, e::class, "$e")
        assertEquals("verifier called on the main thread while its engine is not ready; call it from a background thread", e.message)
        assertTrue(started.elapsedNow() < 1.seconds)
        assertEquals(0, connector.factsAsked, "the platform was asked for its sandbox")
        assertEquals(0, connector.connects)
        assertTrue(connector.sandboxes.isEmpty())
        fromAWorker(engine)
        assertContentEquals("reply:".toByteArray() + request, engine.call(VerifierModule.DCAP, request, VerifierLimits()))
    }

    @Test fun aWarmCallOnTheMainThreadIsAnsweredAndWarmUpMayBeCalledThere() {
        val connector = onMain()
        val engine = engine(connector)
        engine.warmUp()
        eventually("the warm-up did not build from the main thread") { connector.isolates.size == 2 && connector.isolates.all { it.provided.keys.any { k -> k.startsWith("request:2") } } }
        eventually("the warm-up did not end") { runCatching { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }.isSuccess }
        assertContentEquals("reply:".toByteArray() + request, engine.call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits()))
        assertEquals(1, connector.connects)
    }

    @Test fun onlyTheModuleThatIsReadyIsAnsweredOnTheMainThread() {
        val connector = onMain()
        val engine = engine(connector)
        fromAWorker(engine, VerifierModule.DCAP)
        assertIs<VerifierException.CalledOnMainThread>(failure { engine.call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits()) })
        assertIs<VerifierException.CalledOnMainThread>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits(maxOutputBytes = 8 shl 20)) })
        assertEquals(1, connector.isolates.size)
        assertTrue(!connector.isolates.single().closed, "a refused call retired the ready isolate")
        engine.call(VerifierModule.DCAP, request, VerifierLimits())
        connector.onRun = { FakeReply.Result("""{"fail":"trap","detail":"unreachable"}""") }
        assertIs<VerifierException.Trap>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) })
        connector.onRun = FakeConnector().onRun
        assertIs<VerifierException.CalledOnMainThread>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertEquals(1, connector.connects)
    }

    @Test fun aMainThreadCallDoesNotWaitBehindABuild() {
        val stuck = java.util.concurrent.CountDownLatch(1)
        val connector = onMain().apply { createIsolateBlock = stuck }
        val engine = engine(connector)
        try {
            engine.warmUp()
            eventually("the warm-up did not start its build") { connector.connects == 1 }
            val started = TimeSource.Monotonic.markNow()
            assertIs<VerifierException.CalledOnMainThread>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) })
            assertTrue(started.elapsedNow() < 1.seconds, "it waited ${started.elapsedNow()} on the main thread")
        } finally {
            stuck.countDown()
        }
    }

    @Test fun aMainThreadCallAlreadyWaitingWhenABuildBeginsIsRefusedToo() {
        val connector = onMain()
        val engine = engine(connector)
        fromAWorker(engine, VerifierModule.DCAP)
        val answering = java.util.concurrent.CountDownLatch(1)
        connector.onRun = { answering.countDown(); Thread.sleep(400); FakeReply.ok("slow".toByteArray()) }
        val inFront = Thread { runCatching { engine.call(VerifierModule.DCAP, request, VerifierLimits()) } }.apply { start() }
        assertTrue(answering.await(5, java.util.concurrent.TimeUnit.SECONDS), "the call in front did not start its request")
        connector.createIsolateMillis = 2_000
        val builder = Thread { runCatching { engine.call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits()) } }.apply { start() }
        Thread.sleep(100)
        val started = TimeSource.Monotonic.markNow()
        val e = failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }
        val took = started.elapsedNow()
        assertIs<VerifierException.CalledOnMainThread>(e, "$e after $took")
        assertTrue(took < 1.seconds, "it waited $took on the main thread behind a build")
        inFront.join(5_000)
        builder.join(10_000)
        connector.onRun = FakeConnector().onRun
        assertContentEquals("reply:".toByteArray() + request, engine.call(VerifierModule.DCAP, request, VerifierLimits()))
    }

    @Test fun aPlatformThatCannotSayWhichThreadThisIsIsALocalFault() {
        val connector = FakeConnector().apply { mainThreadFailure = RuntimeException("no looper") }
        val e = assertIs<VerifierException.Unavailable>(failure { engine(connector).call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertEquals(0, connector.connects)
    }

    @Test fun warmUpCallsWhileOneRunsAreThatOneAndStartNoThread() {
        val started = java.util.concurrent.atomic.AtomicInteger()
        val stuck = java.util.concurrent.CountDownLatch(1)
        val connector = FakeConnector().apply { createIsolateBlock = stuck }
        val engine = engine(connector, FakeConnector.hooks(warmUpStarted = { started.incrementAndGet() }))
        fun warmUpThreads() = Thread.getAllStackTraces().keys.count { it.name == "nearai-verifier-engine-warmup" && it.isAlive }
        val before = warmUpThreads()
        try {
            val callers = (1..8).map { Thread { repeat(25) { engine.warmUp() } }.apply { start() } }
            callers.forEach { it.join(5_000) }
            eventually("no warm-up started") { started.get() == 1 }
            Thread.sleep(100)
            assertEquals(1, started.get(), "warm-ups started by 200 calls")
            assertEquals(before + 1, warmUpThreads(), "warm-up threads")
        } finally {
            stuck.countDown()
        }
        connector.createIsolateBlock = null
        eventually("the warm-up did not finish") { connector.isolates.size == 2 && connector.isolates.none { it.closed } }
        Thread.sleep(100)
        assertEquals(1, started.get(), "the calls made while it ran were queued behind it")
        eventually("a warm-up after the first was dropped") { engine.warmUp(); started.get() >= 2 }
        assertTrue(warmUpThreads() <= before + 1, "warm-up threads")
        assertEquals(2, connector.isolates.size)
    }

    @Test fun aSelfTestReplyOneByteOffIsUnavailableAndTheRequestIsNeverSent() {
        for (vector in listOf("accept", "refuse")) {
            val connector = FakeConnector()
            connector.selfTestAnswers[vector] = (if (vector == "accept") "B" else "S").toByteArray()
            val e = assertIs<VerifierException.EngineUnavailable>(failure { engine(connector).call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits()) })
            assertEquals(EngineUnavailableReason.SELF_TEST_FAILED, e.reason)
            assertTrue(e.detail.contains("engine self-test mismatch: $vector"), e.detail)
            assertTrue(connector.isolates.all { it.realRequests.isEmpty() && it.closed })
        }
    }

    @Test fun afterAMismatchTheNextCallTestsANewIsolate() {
        val connector = FakeConnector()
        connector.selfTestAnswers["accept"] = "B".toByteArray()
        val engine = engine(connector)
        failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }
        connector.selfTestAnswers["accept"] = "A".toByteArray()
        engine.call(VerifierModule.DCAP, request, VerifierLimits())
        assertEquals(2, connector.isolates.size)
    }

    @Test fun aModuleOffItsPinIsNeverHandedOver() {
        val connector = FakeConnector()
        val hooks = FakeConnector.hooks(moduleBytes = { it.shippedBytes().also { b -> b[b.size / 2] = (b[b.size / 2].toInt() xor 1).toByte() } })
        assertIs<VerifierException.ModuleHashMismatch>(failure { engine(connector, hooks).call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertTrue(connector.isolates.all { it.provided.keys.none { k -> k.startsWith("module:") } && it.evaluated.none { s -> s.startsWith("__verifier.load") } })
    }

    @Test fun theWarmUpNeverHandsOverAModuleOffItsPinEither() {
        val connector = FakeConnector()
        val hooks = FakeConnector.hooks(moduleBytes = { it.shippedBytes().also { b -> b[b.size / 2] = (b[b.size / 2].toInt() xor 1).toByte() } })
        val engine = engine(connector, hooks)
        engine.warmUpNow()
        assertTrue(connector.isolates.isNotEmpty(), "the warm-up did not get as far as an isolate")
        assertTrue(connector.isolates.all { it.provided.keys.none { k -> k.startsWith("module:") } && it.evaluated.none { s -> s.startsWith("__verifier.load") } })
        assertIs<VerifierException.ModuleHashMismatch>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertTrue(connector.isolates.all { it.realRequests.isEmpty() })
    }

    @Test fun aGlueThatDoesNotAnswerReadyGetsNoProbeNoModuleAndNoRequest() {
        val connector = FakeConnector()
        val other = "another glue".toByteArray()
        val hooks = FakeConnector.hooks(glue = other, gluePin = sha256Hex(other))
        val e = assertIs<VerifierException.Unavailable>(failure { engine(connector, hooks).call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertTrue(e.detail.startsWith("the glue did not start"), e.detail)
        assertTrue(connector.isolates.all { it.provided.isEmpty() && it.evaluated == listOf("another glue") }, "${connector.isolates.map { it.evaluated }}")
    }

    @Test fun aPinnedModuleTheEngineCannotCompileIsTheEnginesFailureAndNoRequestIsSent() {
        val connector = FakeConnector()
        connector.loadAnswer = """{"fail":"trap","detail":"CompileError: WebAssembly.Module(): invalid"}"""
        val e = assertIs<VerifierException.EngineUnavailable>(failure { engine(connector).call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertEquals(EngineUnavailableReason.SELF_TEST_FAILED, e.reason)
        assertTrue(connector.isolates.all { it.closed && it.provided.keys.none { k -> k.startsWith("request:") } })
    }

    @Test fun aFailEnvelopeWithAnExtraKeyIsInvalidOutput() {
        val connector = FakeConnector()
        connector.onRun = { FakeReply.Result("""{"fail":"trap","detail":"x","ok2":"eA=="}""") }
        assertIs<VerifierException.InvalidOutput>(failure { engine(connector).call(VerifierModule.DCAP, request, VerifierLimits()) })
    }

    @Test fun aCallWithALargerReplyLimitGetsANewIsolateMadeForIt() {
        val connector = FakeConnector()
        val engine = engine(connector)
        engine.call(VerifierModule.DCAP, request, VerifierLimits())
        engine.call(VerifierModule.DCAP, request, VerifierLimits())
        assertEquals(1, connector.isolates.size)
        engine.call(VerifierModule.DCAP, request, VerifierLimits(maxOutputBytes = 8 shl 20))
        assertEquals(2, connector.isolates.size)
        assertTrue(connector.isolates[0].closed)
        assertEquals(1, connector.sandboxes.size)
    }

    @Test fun aGlueOffItsPinIsNeverEvaluated() {
        val connector = FakeConnector()
        val hooks = FakeConnector.hooks(glue = "fake glue!".toByteArray())
        val e = assertIs<VerifierException.EngineUnavailable>(failure { engine(connector, hooks).call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertEquals(EngineUnavailableReason.ASSET_HASH_MISMATCH, e.reason)
        assertTrue(connector.isolates.all { it.evaluated.isEmpty() })
    }

    @Test fun aSelfTestRequestOffItsPinIsUnavailable() {
        val connector = FakeConnector()
        val vectors = VerifierModule.DCAP.selfTest.map { SelfTestVector.of(it.name, "00".repeat(32), it.replySha256) }
        val hooks = FakeConnector.hooks(selfTest = { vectors }, selfTestRequest = { it.shippedRequest() })
        val e = assertIs<VerifierException.EngineUnavailable>(failure { engine(connector, hooks).call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertEquals(EngineUnavailableReason.ASSET_HASH_MISMATCH, e.reason)
        assertTrue(connector.isolates.all { it.realRequests.isEmpty() })
    }

    @Test fun theShippedGlueIsItsPin() {
        assertEquals(VerifierGlue.SHA256, sha256Hex(VerifierGlue.shippedBytes()))
    }

    @Test fun theShippedSelfTestRequestsAreTheirPins() {
        for (module in VerifierModule.entries) {
            assertEquals(if (module == VerifierModule.SNP_TDX_VERIFIER) 4 else 2, module.selfTest.size)
            for (vector in module.selfTest) assertEquals(vector.requestSha256, sha256Hex(vector.shippedRequest()))
        }
    }

    @Test fun aSandboxThatDiesDuringTheSelfTestIsReconnectedRecheckedAndAnswers() {
        val connector = FakeConnector().apply { selfTestDeaths = 1; onRun = { FakeReply.ok("same".toByteArray()) } }
        assertContentEquals("same".toByteArray(), engine(connector).call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits()))
        assertEquals(2, connector.connects)
        assertEquals(2, connector.factsAsked, "the feature check runs again on reconnect")
        assertEquals(listOf("accept", "refuse", String(request)), connector.isolates.last().provided.filterKeys { it.startsWith("request:") }.values.map { String(it) })
    }

    @Test fun aSandboxThatDiesDuringTheGlueIsReconnected() {
        for (kind in listOf(SandboxFailure.SANDBOX_DEAD, SandboxFailure.ISOLATE_TERMINATED)) {
            val connector = FakeConnector().apply { failNextEvaluation = kind; onRun = { FakeReply.ok("same".toByteArray()) } }
            assertContentEquals("same".toByteArray(), engine(connector).call(VerifierModule.DCAP, request, VerifierLimits()), "$kind")
            assertEquals(2, connector.connects, "$kind")
        }
    }

    @Test fun aDeathWhileTheRealRequestRunsIsALocalFaultAndNotRetried() {
        for (kind in listOf(SandboxFailure.SANDBOX_DEAD, SandboxFailure.ISOLATE_TERMINATED)) {
            var runs = 0
            val connector = FakeConnector().apply { onRun = { runs++; FakeReply.Fail(kind) } }
            val engine = engine(connector)
            val e = assertIs<VerifierException.Unavailable>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }, "$kind")
            assertEquals(1, runs, "$kind: the request ran again")
            assertEquals(1, connector.connects, "$kind")
            assertTrue(connector.sandboxes.single().closedByEngine, "$kind: the dead sandbox is dropped")
            connector.onRun = { FakeReply.ok("later".toByteArray()) }
            assertContentEquals("later".toByteArray(), engine.call(VerifierModule.DCAP, request, VerifierLimits()), "$kind")
            assertEquals(2, connector.connects, "$kind: the next call reconnects")
        }
    }

    @Test fun aSandboxThatDiesTwiceWhileItIsMadeReadyIsUnavailable() {
        val connector = FakeConnector().apply { selfTestDeaths = 2 }
        val e = assertIs<VerifierException.Unavailable>(failure { engine(connector).call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertEquals("sandbox died twice", e.detail)
        assertEquals(2, connector.connects)
    }

    @Test fun aDeadlineAMemoryLimitAndATrapAreNotRetried() {
        for ((reply, expected) in listOf(
            FakeReply.Never() to VerifierException.DeadlineExceeded::class,
            FakeReply.Fail(SandboxFailure.MEMORY_LIMIT) to VerifierException.MemoryLimitExceeded::class,
            FakeReply.Fail(SandboxFailure.RESULT_TOO_LARGE) to VerifierException.OutputTooLarge::class,
            FakeReply.Fail(SandboxFailure.EVALUATION_FAILED) to VerifierException.Trap::class,
            FakeReply.Result("""{"fail":"trap","detail":"unreachable"}""") to VerifierException.Trap::class,
        )) {
            var runs = 0
            val connector = FakeConnector().apply { onRun = { runs++; reply } }
            val e = failure { engine(connector).call(VerifierModule.DCAP, request, VerifierLimits(deadline = 300.milliseconds)) }
            assertEquals(expected, e::class, "$reply")
            assertEquals(1, runs, "$reply")
            assertEquals(1, connector.connects, "$reply")
            eventually("retired after $reply") { connector.isolates.single().closed }
        }
    }

    @Test fun aHeapLimitHitDropsTheWholeSandboxIsNotRetriedAndTheNextCallReconnects() {
        val connector = FakeConnector()
        val engine = engine(connector)
        engine.warmUpNow()
        assertEquals(2, connector.isolates.size)
        var runs = 0
        connector.onRun = { runs++; FakeReply.Fail(SandboxFailure.MEMORY_LIMIT) }
        assertIs<VerifierException.MemoryLimitExceeded>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertEquals(1, runs)
        assertEquals(1, connector.connects)
        val dead = connector.sandboxes.single()
        assertTrue(dead.closedByEngine, "the dead sandbox is let go at once, with every isolate in it")
        connector.onRun = { FakeReply.ok("fine".toByteArray()) }
        assertContentEquals("fine".toByteArray(), engine.call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits()))
        assertEquals(2, connector.connects)
        assertEquals(2, connector.factsAsked)
        assertEquals(0, dead.usedAfterDeath, "nothing is tried on the dead process, so a real death later still gets its one reconnect")
        assertEquals(listOf("accept", "refuse", String(request)),
            connector.sandboxes.last().isolates.single().provided.filterKeys { it.startsWith("request:") }.values.map { String(it) })
    }

    @Test fun aHeapLimitHitInTheSelfTestIsAMemoryFaultNotDriftAndIsNotRetried() {
        val connector = FakeConnector()
        connector.selfTestAnswers.clear()
        var runs = 0
        connector.onRun = { runs++; FakeReply.Fail(SandboxFailure.MEMORY_LIMIT) }
        assertIs<VerifierException.MemoryLimitExceeded>(failure { engine(connector).call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits()) })
        assertEquals(1, runs, "the first self-test vector died; nothing ran after it")
        assertEquals(1, connector.connects)
        assertTrue(connector.sandboxes.single().closedByEngine)
        assertTrue(connector.isolates.none { it.realRequests.isNotEmpty() }, "the request was never handed over")
    }

    @Test fun aModulesOwnRefusalKeepsTheIsolate() {
        val connector = FakeConnector().apply { onRun = { FakeReply.ok("""{"error":"refused"}""".toByteArray()) } }
        val engine = engine(connector)
        repeat(2) { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }
        assertEquals(1, connector.isolates.size)
        assertTrue(!connector.isolates.single().closed)
    }

    @Test fun nothingNegativeIsCached() {
        val connector = FakeConnector(SandboxFacts(true, null, null))
        val engine = engine(connector)
        failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }
        connector.facts = SandboxFacts(true, "com.google.android.webview", "159.0")
        engine.call(VerifierModule.DCAP, request, VerifierLimits())
    }

    @Test fun anEnvelopeThatIsNotTheGluesIsInvalidOutput() {
        for (text in listOf("not json", "[]", "\"ok\"", """{"ok":"AAr/","fail":"trap"}""", """{"ok":"000aff"}""", """{"ok":"AAr"}""",
            """{"ok":"AAr_"}""", """{"ok":"QR=="}""", """{"ok":"QUJ="}""", """{"ok":"AA r/"}""", """{"ok":"===="}""",
            """{}""", """{"ok":1}""", """{"fail":"something new","detail":"x"}""", """{"ok":"AAr/","extra":1}""")) {
            assertIs<VerifierException.InvalidOutput>(failure { VerifierGlue.decode(text, 100) }, text)
        }
        assertContentEquals(byteArrayOf(0, 10, -1), VerifierGlue.decode("""{"ok":"AAr/"}""", 100))
        assertContentEquals("A".toByteArray(), VerifierGlue.decode("""{"ok":"QQ=="}""", 100))
        assertContentEquals(ByteArray(0), VerifierGlue.decode("""{"ok":""}""", 100))
    }

    @Test fun eachFailCodeIsItsException() {
        fun fail(code: String, detail: String = "d") = failure { VerifierGlue.decode("""{"fail":"$code","detail":"$detail"}""", 100) }
        assertEquals(VerifierException.Trap("exited with status 3"), fail("exit", "exited with status 3"))
        assertEquals(VerifierException.OutputTooLarge(100), fail("output_too_large"))
        assertIs<VerifierException.MemoryLimitExceeded>(fail("memory_limit"))
        assertIs<VerifierException.Trap>(fail("entropy_exhausted"))
        assertEquals(VerifierException.UnexpectedImports(listOf("a.b", "c.d")), fail("unexpected_imports", "a.b,c.d"))
        assertEquals(VerifierException.UnexpectedImports(listOf("a.b", "c.d"), moreCount = 3), fail("unexpected_imports", "a.b,c.d,+3 more"))
        assertEquals(0, assertIs<VerifierException.UnexpectedImports>(fail("unexpected_imports", "a.b,c.d")).moreCount)
        assertIs<VerifierException.Trap>(fail("bad_exports"))
        assertEquals(VerifierException.Trap("RuntimeError: unreachable"), fail("trap", "RuntimeError: unreachable"))
        assertEquals(VerifierException.OutputTooLarge(2), failure { VerifierGlue.decode("""{"ok":"AAAA"}""", 2) })
        assertContentEquals(ByteArray(3), VerifierGlue.decode("""{"ok":"AAAA"}""", 3))
    }

    @Test fun aProbeThatFailsIsWasmOffAndNoModuleIsHandedOver() {
        for (answer in listOf("no_webassembly", "compile_failed", "wrong_answer", "something else")) {
            val connector = FakeConnector().apply { probeAnswer = answer }
            val e = assertIs<VerifierException.EngineUnavailable>(failure { engine(connector).call(VerifierModule.SNP_TDX_VERIFIER, request, VerifierLimits()) })
            assertEquals(EngineUnavailableReason.WASM_UNSUPPORTED, e.reason, answer)
            assertTrue(connector.isolates.all { it.provided.isEmpty() && it.closed }, answer)
        }
    }

    @Test fun theReasonCodesAreTheDesignsFour() {
        assertEquals(listOf("no_sandbox", "wasm_unsupported", "self_test_failed", "asset_hash_mismatch"), EngineUnavailableReason.entries.map { it.code })
    }

    @Test fun aWarmUpDeathConcurrentWithACallDoesNotDropTheCallsSandbox() {
        val connector = FakeConnector().apply { failNextEvaluation = SandboxFailure.SANDBOX_DEAD }
        val engine = engine(connector)
        val warmUpClosing = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        var held = false
        connector.onSandboxClose = { if (!held) { held = true; warmUpClosing.countDown(); release.await(5, java.util.concurrent.TimeUnit.SECONDS) } }
        val warmUp = Thread { engine.warmUpNow() }.apply { start() }
        assertTrue(warmUpClosing.await(5, java.util.concurrent.TimeUnit.SECONDS), "the warm-up did not reach its drop")
        var reply: ByteArray? = null
        val caller = Thread { reply = engine.call(VerifierModule.DCAP, request, VerifierLimits()) }.apply { start() }
        caller.join(300)
        release.countDown()
        warmUp.join(5_000); caller.join(5_000)
        assertContentEquals("reply:".toByteArray() + request, reply)
        val open = connector.sandboxes.filter { !it.closed }
        assertEquals(1, open.size, "open sandboxes: ${open.size} of ${connector.sandboxes.size}")
        val connects = connector.connects
        engine.call(VerifierModule.DCAP, request, VerifierLimits())
        assertEquals(connects, connector.connects, "the engine lost the sandbox it had and connected again")
    }

    @Test fun aRuntimeExceptionAnywhereInTheSeamIsALocalFault() {
        val evidence = setOf(VerifierException.Rejected::class, VerifierException.Check::class)
        val cases = listOf<Pair<String, (FakeConnector) -> Unit>>(
            "isMainThread" to { it.mainThreadFailure = RuntimeException("isMainThread broke") },
            "facts" to { it.factsFailure = RuntimeException("facts broke") },
            "connect" to { it.connectFailure = RuntimeException("connect broke") },
            "createIsolate" to { it.createIsolateFailure = RuntimeException("createIsolate broke") },
            "provide" to { it.provideFailure = RuntimeException("provide broke") },
            "classify" to { c -> c.provideFailure = RuntimeException("provide broke"); c.classifyFailure = RuntimeException("classify broke") },
            "classify, of a failed evaluation" to { c -> c.failNextEvaluation = SandboxFailure.EVALUATION_FAILED; c.classifyFailure = RuntimeException("classify broke") },
        )
        for ((where, breakIt) in cases) {
            val connector = FakeConnector().apply(breakIt)
            val thrown = try {
                engine(connector).call(VerifierModule.DCAP, request, VerifierLimits()); null
            } catch (e: Throwable) {
                e
            }
            assertIs<VerifierException>(thrown, "$where: $thrown")
            assertTrue(evidence.none { it.isInstance(thrown) }, "$where: $thrown reads as evidence")
        }
        val facts = assertIs<VerifierException.Unavailable>(failure { engine(FakeConnector().apply { factsFailure = RuntimeException("x") }).call(VerifierModule.DCAP, request, VerifierLimits()) })
    }

    @Test fun anUnclassifiedSynchronousSeamFailureDropsTheSandboxAndTheNextCallReconnects() {
        for (where in listOf("createIsolate", "provide")) {
            val connector = FakeConnector()
            val engine = engine(connector)
            if (where == "createIsolate") connector.createIsolateFailure = RuntimeException("dead binder") else connector.provideFailure = RuntimeException("dead binder")
            val e = assertIs<VerifierException.Unavailable>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }, where)
            assertTrue(connector.sandboxes.single().closedByEngine, "$where: the sandbox was kept")
            connector.createIsolateFailure = null
            connector.provideFailure = null
            assertContentEquals("reply:".toByteArray() + request, engine.call(VerifierModule.DCAP, request, VerifierLimits()), where)
            assertEquals(2, connector.connects, where)
        }
    }

    @Test fun aFailureTheSeamCannotNameIsTheSameFaultOnBothCallPaths() {
        fun dead() = RuntimeException("dead binder")
        val rows = listOf<Triple<String, Boolean, (FakeConnector) -> Unit>>(
            Triple("the request: a synchronous seam call (provide)", true) { it.provideFailure = dead() },
            Triple("the request: the evaluation's future", true) { it.onRun = { FakeReply.Broken(dead()) } },
            Triple("the request: the evaluation's future, cancelled", true) { it.onRun = { FakeReply.Broken(java.util.concurrent.CancellationException("cancelled")) } },
            Triple("the request: the evaluation's future, an Error", true) { it.onRun = { FakeReply.Broken(AssertionError("the platform's own")) } },
            Triple("the build: a synchronous seam call (createIsolate)", false) { it.createIsolateFailure = dead() },
            Triple("the build: a synchronous seam call (provide)", false) { it.provideFailure = dead() },
            Triple("the build: the glue's evaluation", false) { it.failNextEvaluationWith = dead() },
            Triple("the build: a self-test evaluation", false) { c -> c.selfTestAnswers.clear(); c.onRun = { FakeReply.Broken(dead()) } },
        )
        for (classifyThrows in listOf(false, true)) for ((name, warm, breakIt) in rows) {
            val where = "$name, classify ${if (classifyThrows) "throws" else "answers its catch-all"}"
            val connector = FakeConnector()
            val engine = engine(connector)
            if (warm) engine.call(VerifierModule.DCAP, request, VerifierLimits())
            breakIt(connector)
            if (classifyThrows) connector.classifyFailure = RuntimeException("classify broke")
            val e = assertIs<VerifierException.Unavailable>(failure { engine.call(VerifierModule.DCAP, request, VerifierLimits()) }, where)
            assertTrue(e.detail.startsWith("the JavaScript sandbox failed: "), "$where: ${e.detail}")
            assertTrue(connector.sandboxes.single().closedByEngine, "$where: the sandbox was kept")
            assertTrue(connector.isolates.all { it.closed }, "$where: an isolate was kept")
            val healthy = FakeConnector()
            connector.createIsolateFailure = null; connector.provideFailure = null; connector.classifyFailure = null
            connector.onRun = healthy.onRun
            connector.selfTestAnswers.putAll(healthy.selfTestAnswers)
            assertContentEquals("reply:".toByteArray() + request, engine.call(VerifierModule.DCAP, request, VerifierLimits()), where)
            assertEquals(2, connector.connects, where)
        }
    }

    @Test fun aNamedJavaScriptExceptionIsATrapFromAnEvaluationAndAFaultFromASynchronousCall() {
        val evaluated = FakeConnector().apply { onRun = { FakeReply.Fail(SandboxFailure.EVALUATION_FAILED) } }
        assertIs<VerifierException.Trap>(failure { engine(evaluated).call(VerifierModule.DCAP, request, VerifierLimits()) })
        assertTrue(evaluated.isolates.single().closed)
        assertTrue(!evaluated.sandboxes.single().closedByEngine, "a trap dropped the whole sandbox")
        for (kind in listOf(SandboxFailure.EVALUATION_FAILED, SandboxFailure.RESULT_TOO_LARGE)) {
            val synchronous = FakeConnector().apply { provideFailure = FakeFailure(kind) }
            assertIs<VerifierException.Unavailable>(failure { engine(synchronous).call(VerifierModule.DCAP, request, VerifierLimits()) }, "$kind")
            assertTrue(synchronous.sandboxes.single().closedByEngine, "$kind")
        }
    }

    @Test fun aStuckCreateIsolateOrProvideIsBoundedByTheBudgetOrTheDeadline() {
        for (where in listOf("createIsolate", "provide, of the module", "provide, of the request")) {
            val connector = FakeConnector()
            val building = where != "provide, of the request"
            val engine = engine(connector, budget(if (building) 200.milliseconds else 30.seconds))
            val limits = VerifierLimits(deadline = if (building) 30.seconds else 200.milliseconds)
            if (!building) engine.call(VerifierModule.DCAP, request, VerifierLimits())
            val stuck = java.util.concurrent.CountDownLatch(1)
            if (where == "createIsolate") connector.createIsolateBlock = stuck else connector.provideBlock = stuck
            val (thrown, took) = timedCall(engine, limits)
            stuck.countDown()
            assertIs<VerifierException.DeadlineExceeded>(thrown, "$where: $thrown")
            assertTrue(took < 2.seconds, "$where: the call took $took")
            eventually("$where: the sandbox was kept after a stuck seam call") { connector.sandboxes.first().closedByEngine }
            connector.createIsolateBlock = null
            connector.provideBlock = null
            assertContentEquals("reply:".toByteArray() + request, engine.call(VerifierModule.DCAP, request, VerifierLimits()), where)
        }
    }

    @Test fun aStuckSeamCallWhoseCloseWaitsOnItPinsNeitherTheCallerNorTheEngine() {
        val platform = OneConnectionPlatform().apply { arriveAtOnce = true }
        val connector = FakeConnector().apply { this.platform = platform; closeWaitsOnBlocks = true }
        val engine = engine(connector, budget(300.milliseconds))
        val stuck = java.util.concurrent.CountDownLatch(1)
        connector.createIsolateBlock = stuck
        try {
            val (first, firstTook) = timedCall(engine, VerifierLimits(deadline = 200.milliseconds))
            assertIs<VerifierException.DeadlineExceeded>(first, "$first after $firstTook")
            assertTrue(firstTook < 1.seconds, "the stuck caller took $firstTook")
            val (second, secondTook) = timedCall(engine, VerifierLimits(deadline = 300.milliseconds))
            assertTrue(secondTook < 1.seconds, "the second caller took $secondTook ($second)")
            val e = assertIs<VerifierException.Unavailable>(second, "$second")
            assertEquals(1, platform.connectsAsked, "a connect was asked of the platform while the close held the connection")
        } finally {
            stuck.countDown()
        }
        connector.createIsolateBlock = null
        eventually("the stuck sandbox was never closed") { !platform.bound }
        assertContentEquals("reply:".toByteArray() + request, engine.call(VerifierModule.DCAP, request, VerifierLimits()))
        assertEquals(2, platform.connectsAsked, "connects asked")
    }

    @Test fun aStuckProvideDoesNotHoldTheConnectionAndTheNextCallReconnects() {
        val platform = OneConnectionPlatform().apply { arriveAtOnce = true }
        val connector = FakeConnector().apply { this.platform = platform; closeWaitsOnBlocks = true }
        val engine = engine(connector, budget(2.seconds))
        val stuck = java.util.concurrent.CountDownLatch(1)
        connector.provideBlock = stuck
        try {
            val (first, firstTook) = timedCall(engine, VerifierLimits(deadline = 200.milliseconds), patience = 6.seconds)
            assertIs<VerifierException.DeadlineExceeded>(first, "$first after $firstTook")
            assertTrue(firstTook < 3.seconds, "the stuck caller took $firstTook")
            eventually("the sandbox's close waited on the isolate stuck in provide: the connection is still bound") { !platform.bound }
            connector.provideBlock = null
            val (second, secondTook) = timedCall(engine, VerifierLimits(deadline = 2.seconds), patience = 6.seconds)
            assertNull(second, "the next call after a stuck provide: $second after $secondTook")
            assertEquals(2, platform.connectsAsked, "connects asked")
            assertEquals(2, connector.connects, "sandboxes connected")
        } finally {
            stuck.countDown()
        }
    }

    @Test fun theCallAfterAKillWaitsForItsCloseAndReconnects() {
        val platform = OneConnectionPlatform().apply { arriveAtOnce = true }
        val connector = FakeConnector().apply { this.platform = platform }
        connector.beforeSandboxRelease = { Thread.sleep(300) }
        connector.onRun = { FakeReply.Never() }
        val engine = engine(connector)
        engine.warmUpNow()
        var a: Throwable? = null
        var b: Throwable? = null
        var bReply: ByteArray? = null
        val callerA = Thread { a = runCatching { engine.call(VerifierModule.DCAP, request, VerifierLimits(deadline = 200.milliseconds)) }.exceptionOrNull() }
        val callerB = Thread {
            Thread.sleep(50)
            connector.onRun = { FakeReply.ok("reply:".toByteArray() + it) }
            runCatching { engine.call(VerifierModule.DCAP, request, VerifierLimits(deadline = 3.seconds)) }.onSuccess { bReply = it }.onFailure { b = it }
        }
        callerA.start(); callerB.start()
        callerA.join(5_000); callerB.join(5_000)
        assertIs<VerifierException.DeadlineExceeded>(a, "$a")
        assertNull(b, "the call after a kill: $b")
        assertContentEquals("reply:".toByteArray() + request, bReply)
        assertEquals(2, platform.connectsAsked, "connects asked (a refused one would be a third)")
    }

    @Test fun warmUpPreparesBothModulesAndDecidesNothing() {
        val connector = FakeConnector()
        val engine = engine(connector)
        engine.warmUpNow()
        assertEquals(2, connector.isolates.size)
        assertTrue(connector.isolates.all { it.realRequests.isEmpty() })
        engine.call(VerifierModule.DCAP, request, VerifierLimits())
        assertEquals(2, connector.isolates.size, "the call after a warm-up reuses its isolate")
    }

    @Test fun aFailedWarmUpIsNotKept() {
        val connector = FakeConnector().apply { probeAnswer = "no_webassembly" }
        val engine = engine(connector)
        engine.warmUpNow()
        connector.probeAnswer = "ok"
        engine.call(VerifierModule.DCAP, request, VerifierLimits())
    }
}

class FakeFailure(val kind: SandboxFailure) : RuntimeException(kind.name)

sealed class FakeReply {
    data class Result(val value: String) : FakeReply()
    data class Fail(val kind: SandboxFailure) : FakeReply()
    data class Broken(val error: Throwable) : FakeReply()
    data class Never(val stuck: Boolean = false) : FakeReply()

    companion object {
        fun ok(bytes: ByteArray) = Result("""{"ok":"${java.util.Base64.getEncoder().encodeToString(bytes)}"}""")
    }
}

internal class OneConnectionPlatform {
    @Volatile var bound = false
        private set

    var connectsAsked = 0
        private set

    var arriveAtOnce = false
    var refuseNext: Throwable? = null
    private val pending = mutableListOf<CompletableFuture<Connection>>()

    inner class Connection {
        var closed = false
            private set
        fun close() { if (!closed) { closed = true; bound = false } }
    }

    fun connectAsync(): CompletableFuture<Connection> {
        connectsAsked++
        if (bound) return CompletableFuture.failedFuture(IllegalStateException("Binding to already bound service"))
        refuseNext?.let { refuseNext = null; return CompletableFuture.failedFuture(it) }
        bound = true
        val future = CompletableFuture<Connection>()
        if (arriveAtOnce) future.complete(Connection()) else pending += future
        return future
    }

    fun fail(e: Throwable) {
        pending.toList().forEach { it.completeExceptionally(e) }
        pending.clear()
        bound = false
    }

    fun arrive() {
        pending.toList().forEach { it.complete(Connection()) }
        pending.clear()
    }
}

internal class FakeConnector(
    var facts: SandboxFacts = SandboxFacts(true, "com.google.android.webview", "159.0.7000.1"),
    var features: Set<SandboxFeature> = SandboxFeature.entries.toSet(),
) : SandboxConnector {
    var connectFailure: Throwable? = null
    var selfTestDeaths = 0
    var failNextEvaluation: SandboxFailure? = null
    var failNextEvaluationWith: Throwable? = null
    var onSandboxClose: (FakeSandbox) -> Unit = {}
    var platform: OneConnectionPlatform? = null
    var probeAnswer = "ok"
    var loadAnswer = """{"ok":""}"""
    val selfTestAnswers = mutableMapOf("accept" to "A".toByteArray(), "refuse" to "R".toByteArray())
    var onRun: (ByteArray) -> FakeReply = { FakeReply.ok("reply:".toByteArray() + it) }
    val sandboxes = java.util.concurrent.CopyOnWriteArrayList<FakeSandbox>()
    var connects = 0
    var factsAsked = 0
    val isolates get() = sandboxes.flatMap { it.isolates }
    var factsFailure: RuntimeException? = null
    var createIsolateFailure: RuntimeException? = null
    var provideFailure: RuntimeException? = null
    var classifyFailure: RuntimeException? = null
    @Volatile var createIsolateMillis = 0L
    var createIsolateBlock: java.util.concurrent.CountDownLatch? = null
    var provideBlock: java.util.concurrent.CountDownLatch? = null
    var closeWaitsOnBlocks = false
    var beforeSandboxRelease: (FakeSandbox) -> Unit = {}
    @Volatile var mainThread: Thread? = null
    var mainThreadFailure: RuntimeException? = null
    override fun isMainThread(): Boolean { mainThreadFailure?.let { throw it }; return Thread.currentThread() === mainThread }
    override fun facts(): SandboxFacts { factsAsked++; factsFailure?.let { throw it }; return facts }

    override fun connect(): PendingSandbox {
        connectFailure?.let { throw it }
        val future = platform?.connectAsync()
        return object : PendingSandbox {
            override fun await(timeoutMillis: Long): Sandbox {
                val connection = future?.let {
                    try {
                        it.get(timeoutMillis, TimeUnit.MILLISECONDS)
                    } catch (e: ExecutionException) {
                        throw e.cause ?: e
                    }
                }
                connects++
                return FakeSandbox(this@FakeConnector) { connection?.close() }.also { sandboxes += it }
            }
        }
    }

    companion object {
        const val GLUE = "fake glue"
        val SELF_TEST = listOf(
            SelfTestVector.of("accept", sha256Hex("accept".toByteArray()), sha256Hex("A".toByteArray())),
            SelfTestVector.of("refuse", sha256Hex("refuse".toByteArray()), sha256Hex("R".toByteArray())),
        )
        internal fun hooks(
            moduleBytes: (VerifierModule) -> ByteArray = { it.shippedBytes() },
            glue: ByteArray = GLUE.toByteArray(),
            gluePin: String = sha256Hex(GLUE.toByteArray()),
            selfTest: (VerifierModule) -> List<SelfTestVector> = { SELF_TEST },
            selfTestRequest: (SelfTestVector) -> ByteArray = { it.name.toByteArray() },
            buildBudget: kotlin.time.Duration = JsSandboxEngine.BUILD_BUDGET,
            warmUpStarted: () -> Unit = {},
        ) = EngineHooks(glue = { glue }, gluePin = gluePin, moduleBytes = moduleBytes, selfTest = selfTest,
            selfTestRequest = selfTestRequest, entropy = { ByteArray(it) { 7 } }, buildBudget = buildBudget, warmUpStarted = warmUpStarted)
    }
}

internal class FakeSandbox(private val connector: FakeConnector, private val onClose: () -> Unit = {}) : Sandbox {
    val isolates = java.util.concurrent.CopyOnWriteArrayList<FakeIsolate>()
    @Volatile var closed = false
    @Volatile var closedByEngine = false
    var usedAfterDeath = 0
    override val features get() = connector.features
    @Volatile private var stuckIn: java.util.concurrent.CountDownLatch? = null

    override fun createIsolate(maxHeapBytes: Long, maxEvaluationReturnBytes: Int): SandboxIsolate {
        if (died) usedAfterDeath++
        connector.createIsolateBlock?.let { stuckIn = it; it.await(); stuckIn = null }
        if (connector.createIsolateMillis > 0) Thread.sleep(connector.createIsolateMillis)
        if (closed) throw FakeFailure(SandboxFailure.SANDBOX_DEAD)
        connector.createIsolateFailure?.let { throw it }
        return FakeIsolate(connector, this, maxHeapBytes).also { isolates += it }
    }

    override fun classify(failure: Throwable): SandboxFailure {
        connector.classifyFailure?.let { throw it }
        return (failure as? FakeFailure)?.kind ?: SandboxFailure.UNKNOWN
    }

    override fun close() {
        closedByEngine = true
        if (connector.closeWaitsOnBlocks) stuckIn?.await()
        closed = true
        connector.beforeSandboxRelease(this)
        onClose()
        closeAll()
        connector.onSandboxClose(this)
    }

    private fun closeAll() {
        closed = true
        isolates.forEach { it.close() }
    }

    var died = false

    fun die() {
        died = true
        closeAll()
    }
}

internal class FakeIsolate(private val connector: FakeConnector, private val sandbox: FakeSandbox, val maxHeapBytes: Long) : SandboxIsolate {
    val provided: MutableMap<String, ByteArray> = java.util.Collections.synchronizedMap(LinkedHashMap())
    val evaluated = mutableListOf<String>()
    private val pending = mutableListOf<Pair<CompletableFuture<String>, Boolean>>()
    @Volatile var closed = false
    @Volatile private var stuckIn: java.util.concurrent.CountDownLatch? = null

    override fun provide(name: String, bytes: ByteArray) {
        connector.provideBlock?.let { stuckIn = it; it.await(); stuckIn = null }
        if (sandbox.died) sandbox.usedAfterDeath++
        if (closed || sandbox.closed) throw FakeFailure(SandboxFailure.ISOLATE_TERMINATED)
        connector.provideFailure?.let { throw it }
        check(name !in provided) { "named data used twice: $name" }
        provided[name] = bytes.copyOf()
    }

    override fun evaluate(source: String): Future<String> {
        if (sandbox.died) sandbox.usedAfterDeath++
        if (closed || sandbox.closed) throw FakeFailure(SandboxFailure.ISOLATE_TERMINATED)
        evaluated += source
        connector.failNextEvaluation?.let { kind ->
            connector.failNextEvaluation = null
            if (kind == SandboxFailure.SANDBOX_DEAD || kind == SandboxFailure.MEMORY_LIMIT) sandbox.die()
            return CompletableFuture<String>().apply { completeExceptionally(FakeFailure(kind)) }
        }
        connector.failNextEvaluationWith?.let { error ->
            connector.failNextEvaluationWith = null
            return CompletableFuture<String>().apply { completeExceptionally(error) }
        }
        val run = Regex("""^__verifier\.call\("(snp|dcap)", android\.consumeNamedDataAsArrayBuffer\("request:(\d+)"\), (null|android\.consumeNamedDataAsArrayBuffer\("entropy:\2"\)), (\d+), (\d+)\)$""").find(source)
        val reply = when {
            source == FakeConnector.GLUE -> FakeReply.Result("verifier-glue-ready")
            source == "__verifier.probe()" -> FakeReply.Result(connector.probeAnswer)
            source.startsWith("__verifier.load(") -> FakeReply.Result(connector.loadAnswer)
            run != null -> {
                val request = provided["request:${run.groupValues[2]}"] ?: error("no request for $source")
                val selfTest = connector.selfTestAnswers[String(request)]
                when {
                    selfTest != null && connector.selfTestDeaths > 0 -> { connector.selfTestDeaths--; FakeReply.Fail(SandboxFailure.SANDBOX_DEAD) }
                    selfTest != null -> FakeReply.ok(selfTest)
                    else -> connector.onRun(request)
                }
            }
            else -> FakeReply.Result("""{"fail":"trap","detail":"unknown source"}""")
        }
        return when (reply) {
            is FakeReply.Result -> CompletableFuture.completedFuture(reply.value)
            is FakeReply.Fail -> {
                if (reply.kind == SandboxFailure.MEMORY_LIMIT) sandbox.die()
                CompletableFuture<String>().apply { completeExceptionally(FakeFailure(reply.kind)) }
            }
            is FakeReply.Broken -> CompletableFuture<String>().apply { completeExceptionally(reply.error) }
            is FakeReply.Never -> CompletableFuture<String>().also { pending += it to reply.stuck }
        }
    }

    override fun close() {
        if (connector.closeWaitsOnBlocks) stuckIn?.await()
        closed = true
        for ((future, stuck) in pending) if (!stuck) future.completeExceptionally(FakeFailure(SandboxFailure.ISOLATE_TERMINATED))
    }

    val realRequests get() = synchronized(provided) { provided.toMap() }.filterKeys { it.startsWith("request:") }.values.map { String(it) }.filter { it != "accept" && it != "refuse" }
}
