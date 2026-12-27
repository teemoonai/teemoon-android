package ai.teemoon.nearai.verifier

import java.security.SecureRandom
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

public enum class SandboxFeature {
    WASM_COMPILATION,
    PROVIDE_CONSUME_ARRAY_BUFFER,
    PROMISE_RETURN,
    ISOLATE_MAX_HEAP_SIZE,
    ISOLATE_TERMINATION,
    EVALUATE_WITHOUT_TRANSACTION_LIMIT,
}

public class SandboxFacts @JvmOverloads constructor(
    public val sandboxSupported: Boolean,
    public val webViewPackage: String?,
    public val webViewVersion: String?,
    public val features: Set<SandboxFeature>? = null,
)

public enum class SandboxFailure {
    SANDBOX_DEAD,

    ISOLATE_TERMINATED,

    MEMORY_LIMIT,

    RESULT_TOO_LARGE,

    EVALUATION_FAILED,

    UNKNOWN,
}

internal interface SandboxConnector {
    fun facts(): SandboxFacts

    fun connect(): PendingSandbox

    fun isMainThread(): Boolean
}

internal fun interface PendingSandbox {
    fun await(timeoutMillis: Long): Sandbox
}

internal interface Sandbox {
    val features: Set<SandboxFeature>

    fun createIsolate(maxHeapBytes: Long, maxEvaluationReturnBytes: Int): SandboxIsolate

    fun classify(failure: Throwable): SandboxFailure

    fun close()
}

internal interface SandboxIsolate {
    fun provide(name: String, bytes: ByteArray)

    fun evaluate(source: String): Future<String>

    fun close()
}

public object EngineSupport {
    @JvmStatic
    public fun check(facts: SandboxFacts, minWebViewMajor: Int): VerifierException.EngineUnavailable? {
        val webView = "${facts.webViewPackage} ${facts.webViewVersion}"
        val major = webViewMajor(facts.webViewVersion)
        fun miss(text: String, detail: EngineUnavailableDetail) =
            VerifierException.EngineUnavailable(text, EngineUnavailableReason.NO_SANDBOX, detail, minWebViewMajor, major)
        if (facts.webViewPackage == null) return miss("no WebView package", EngineUnavailableDetail.WEBVIEW_MISSING)
        if (!facts.sandboxSupported) return miss("no JavaScript sandbox in $webView", EngineUnavailableDetail.SANDBOX_MISSING)
        if (major == null || major < minWebViewMajor) return miss("WebView $webView is below $minWebViewMajor", EngineUnavailableDetail.WEBVIEW_OLD)
        val missing = facts.features?.let { SandboxFeature.entries - it }.orEmpty()
        if (missing.isNotEmpty()) return miss("WebView $webView lacks ${missing.joinToString()}", EngineUnavailableDetail.SANDBOX_FEATURES_MISSING)
        return null
    }

    @JvmStatic
    public fun webViewMajor(version: String?): Int? = version?.let { Regex("""^(\d{1,6})(\.|$)""").find(it) }?.groupValues?.get(1)?.toInt()
}

internal class EngineHooks private constructor(
    @get:JvmSynthetic val glue: () -> ByteArray,
    @get:JvmSynthetic val gluePin: String,
    @get:JvmSynthetic val moduleBytes: (VerifierModule) -> ByteArray,
    @get:JvmSynthetic val selfTest: (VerifierModule) -> List<SelfTestVector>,
    @get:JvmSynthetic val selfTestRequest: (SelfTestVector) -> ByteArray,
    @get:JvmSynthetic val entropy: (Int) -> ByteArray,
    @get:JvmSynthetic val buildBudget: Duration,
    @get:JvmSynthetic val warmUpStarted: () -> Unit,
) {
    companion object {
        private val random = SecureRandom()

        @JvmSynthetic
        operator fun invoke(
            glue: () -> ByteArray = VerifierGlue::shippedBytes,
            gluePin: String = VerifierGlue.SHA256,
            moduleBytes: (VerifierModule) -> ByteArray = { it.shippedBytes() },
            selfTest: (VerifierModule) -> List<SelfTestVector> = { it.selfTest },
            selfTestRequest: (SelfTestVector) -> ByteArray = { it.shippedRequest() },
            entropy: (Int) -> ByteArray = { n -> ByteArray(n).also { random.nextBytes(it) } },
            buildBudget: Duration = JsSandboxEngine.BUILD_BUDGET,
            warmUpStarted: () -> Unit = {},
        ) = EngineHooks(glue, gluePin, moduleBytes, selfTest, selfTestRequest, entropy, buildBudget, warmUpStarted)
    }
}

/** Runs the pinned modules in the WebView's JavaScript sandbox. */
internal class JsSandboxEngine private constructor(
    private val connector: SandboxConnector,
    private val minWebViewMajor: Int,
    private val hooks: EngineHooks,
) : WasmEngine {
    private class Live(val isolate: SandboxIsolate, val shape: ModuleShape, val maxOutputBytes: Int) {
        var next = 1L
    }

    private class Spec(val shape: ModuleShape, val key: String, val bytes: () -> ByteArray, val selfTest: List<SelfTestVector>)

    private val lock = ReentrantLock()
    private var sandbox: Sandbox? = null
    private var connecting: PendingSandbox? = null

    private class Closing(val closed: Future<*>, val blocker: Future<*>?)

    private val closes = ArrayList<Closing>()
    private val seamThreads: ExecutorService = Executors.newCachedThreadPool { r -> Thread(r, "nearai-verifier-engine-seam").apply { isDaemon = true } }
    private val isolates = HashMap<String, Live>()

    private val buildBudgetNanos = hooks.buildBudget.inWholeNanoseconds
    @Volatile private var building = false
    @Volatile private var lastBuildEnd = System.nanoTime()

    private val warming = AtomicBoolean()
    private val warmUpThread = ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
        Thread(r, "nearai-verifier-engine-warmup").apply { isDaemon = true }
    }

    private class SandboxDied : Exception(null, null, false, false)

    override fun load(module: VerifierModule): LoadedModule = Loaded(module)

    private inner class Loaded(private val module: VerifierModule) : LoadedModule {
        override fun callAllocRun(input: ByteArray, limits: VerifierLimits): ByteArray = shaped(ModuleShape.ALLOC_RUN, input, limits)

        override fun runCommand(stdin: ByteArray, limits: VerifierLimits): ByteArray = shaped(ModuleShape.WASI_COMMAND, stdin, limits)

        private fun shaped(shape: ModuleShape, request: ByteArray, limits: VerifierLimits): ByteArray {
            if (module.shape != shape) throw VerifierException.Trap("${module.fileName} is not called as $shape")
            return call(pinned(module), request, limits)
        }

        override fun close() {}
    }

    private fun pinned(module: VerifierModule) =
        Spec(module.shape, module.name, { hooks.moduleBytes(module).also(module::checkPin) }, hooks.selfTest(module))

    @JvmSynthetic
    internal fun call(module: VerifierModule, request: ByteArray, limits: VerifierLimits): ByteArray = load(module).callIn(module.shape, request, limits)

    override fun close() {}

    @JvmSynthetic
    internal fun callUnpinned(moduleBytes: ByteArray, shape: ModuleShape, request: ByteArray, limits: VerifierLimits): ByteArray =
        call(Spec(shape, "unpinned:" + sha256Hex(moduleBytes), { moduleBytes }, emptyList()), request, limits)

    override fun warmUp() {
        if (!warming.compareAndSet(false, true)) return
        try {
            warmUpThread.execute {
                try { warmUpNow() } finally { warming.set(false) }
            }
        } catch (e: RejectedExecutionException) {
            warming.set(false)
        }
    }

    @JvmSynthetic
    internal fun warmUpNow() {
        hooks.warmUpStarted()
        for (module in VerifierModule.entries) {
            try {
                if (!lock.tryLock(hooks.buildBudget.inWholeMilliseconds, TimeUnit.MILLISECONDS)) return
            } catch (e: InterruptedException) {
                return
            }
            val buildBy = System.nanoTime() + buildBudgetNanos
            try {
                live(pinned(module), VerifierLimits.MOBILE, buildBy, onMainThread())
            } catch (e: SandboxDied) {
                // Drop it under the lock, or a sandbox connected in between would be lost.
                dropSandbox(buildBy)
                return
            } catch (e: Exception) {
                return
            } finally {
                lock.unlock()
            }
        }
    }

    private fun call(spec: Spec, request: ByteArray, limits: VerifierLimits): ByteArray {
        if (Thread.currentThread().isInterrupted) throw VerifierException.Cancelled()
        if (request.size > limits.maxInputBytes) throw VerifierException.InputTooLarge(limits.maxInputBytes, request.size)
        val main = onMainThread()
        if (main && building) throw VerifierException.CalledOnMainThread()
        val entry = System.nanoTime()
        awaitTurn(entry, limits, main)
        try {
            val buildBy = System.nanoTime() + buildBudgetNanos
            for (attempt in 1..2) {
                val live = try {
                    live(spec, limits, buildBy, main)
                } catch (e: SandboxDied) {
                    dropSandbox(buildBy)
                    continue
                }
                val built = lastBuildEnd
                val deadline = (if (built - entry > 0) built else entry) + limits.deadline.inWholeNanoseconds
                // The deadline passed in the queue. Nothing ran.
                if (deadline - System.nanoTime() <= 0) throw VerifierException.DeadlineExceeded()
                try {
                    return run(live, request, limits, deadline)
                } catch (e: SandboxDied) {
                    // Do not run the request again: it may be what killed the process.
                    dropSandbox(deadline)
                    throw VerifierException.Unavailable("the JavaScript sandbox died while it ran the request (not run again)")
                }
            }
            throw VerifierException.Unavailable("sandbox died twice")
        } catch (e: VerifierException) {
            throw e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw VerifierException.Cancelled()
        } catch (e: Exception) {
            // An engine failure must not read as a refusal of the evidence.
            throw VerifierException.Unavailable("the engine failed: ${e.toString().take(200)}")
        } finally {
            lock.unlock()
        }
    }

    private fun onMainThread(): Boolean = try {
        connector.isMainThread()
    } catch (e: Exception) {
        throw VerifierException.Unavailable("the platform could not say which thread this is: ${e.toString().take(200)}")
    }

    private fun awaitTurn(entry: Long, limits: VerifierLimits, main: Boolean) {
        val own = entry + limits.deadline.inWholeNanoseconds
        try {
            if (main) {
                while (true) {
                    if (building) throw VerifierException.CalledOnMainThread()
                    val left = remaining(own)
                    if (lock.tryLock(minOf(left, MAIN_THREAD_SLICE_MILLIS), TimeUnit.MILLISECONDS)) return
                    if (left == 0L) throw VerifierException.DeadlineExceeded()
                }
            }
            if (lock.tryLock(remaining(own), TimeUnit.MILLISECONDS)) return
            val behindABuild = building || lastBuildEnd - entry > 0
            if (behindABuild && lock.tryLock(remaining(own + buildBudgetNanos), TimeUnit.MILLISECONDS)) return
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw VerifierException.Cancelled()
        }
        throw VerifierException.DeadlineExceeded()
    }

    private fun remaining(deadline: Long) = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(0)

    private fun sandbox(deadline: Long): Sandbox {
        sandbox?.let { return it }
        val facts = try {
            connector.facts()
        } catch (e: Exception) {
            throw VerifierException.Unavailable("the platform could not say whether it has a sandbox: ${e.toString().take(200)}")
        }
        EngineSupport.check(facts, minWebViewMajor)?.let { throw it }
        // Only one connection may be open. Wait for the pending one.
        val pending = connecting ?: try {
            awaitCloses(deadline)
            connector.connect()
        } catch (e: VerifierException) {
            throw e
        } catch (e: Exception) {
            throw connectFailure(e)
        }.also { connecting = it }
        val connected = try {
            pending.await(remaining(deadline))
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw VerifierException.Cancelled()
        } catch (e: TimeoutException) {
            throw VerifierException.DeadlineExceeded()
        } catch (e: Exception) {
            connecting = null
            throw connectFailure(e)
        }
        connecting = null
        val checked = EngineSupport.check(SandboxFacts(facts.sandboxSupported, facts.webViewPackage, facts.webViewVersion, connected.features), minWebViewMajor)
        if (checked != null) {
            closeOutsideLock(emptyList(), connected, deadline)
            throw checked
        }
        sandbox = connected
        return connected
    }

    private fun awaitCloses(deadline: Long) {
        closes.removeAll { it.closed.isDone }
        for (closing in closes.toList()) {
            try {
                closing.blocker?.let { blocker ->
                    try {
                        blocker.get(remaining(deadline), TimeUnit.MILLISECONDS)
                    } catch (e: TimeoutException) {
                        throw stillClosing()
                    } catch (e: ExecutionException) {
                    }
                }
                val grace = minOf(remaining(deadline), RELEASE_GRACE_MILLIS)
                try {
                    closing.closed.get(grace, TimeUnit.MILLISECONDS)
                } catch (e: TimeoutException) {
                    if (remaining(deadline) == 0L) throw stillClosing()
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw VerifierException.Cancelled()
            } catch (e: ExecutionException) {
            }
        }
        closes.removeAll { it.closed.isDone }
    }

    private fun stillClosing() =
        VerifierException.Unavailable("the last JavaScript sandbox is still closing (a call into it has not returned)")

    private fun connectFailure(e: Exception): VerifierException {
        val refused = e !is IllegalStateException && (e is SecurityException || e.message?.startsWith("bindService() returned false") == true)
        val detail = "the JavaScript sandbox did not connect: ${e.toString().take(200)}"
        if (!refused) return VerifierException.Unavailable(detail)
        return VerifierException.EngineUnavailable(detail, EngineUnavailableReason.NO_SANDBOX, EngineUnavailableDetail.SANDBOX_BIND_REFUSED)
    }

    private fun dropSandbox(deadline: Long?) {
        val closing = isolates.values.map { it.isolate }
        isolates.clear()
        val dropped = sandbox
        sandbox = null
        closeOutsideLock(closing, dropped, deadline)
    }

    private fun retire(spec: Spec, deadline: Long) {
        isolates.remove(spec.key)?.let { live -> closeOutsideLock(listOf(live.isolate), null, deadline) }
    }

    private fun closeOutsideLock(closing: List<SandboxIsolate>, sandbox: Sandbox?, deadline: Long?, blocker: Future<*>? = null) {
        if (closing.isEmpty() && sandbox == null) return
        val task = try {
            seamThreads.submit {
                sandbox?.let { closeQuietly { it.close() } }
                closing.forEach { isolate -> closeQuietly { isolate.close() } }
            }
        } catch (e: RejectedExecutionException) {
            return
        }
        if (sandbox != null) closes += Closing(task, blocker?.takeUnless { it.isDone })
        if (deadline == null) return
        try {
            task.get(remaining(deadline), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: ExecutionException) {
        }
    }

    private fun live(spec: Spec, limits: VerifierLimits, buildBy: Long, main: Boolean): Live {
        isolates[spec.key]?.let { if (it.maxOutputBytes >= limits.maxOutputBytes) return it }
        // The main thread must not wait for a build.
        if (main) throw VerifierException.CalledOnMainThread()
        building = true
        try {
            return build(spec, limits, buildBy)
        } finally {
            lastBuildEnd = System.nanoTime()
            building = false
        }
    }

    private fun build(spec: Spec, limits: VerifierLimits, deadline: Long): Live {
        retire(spec, deadline)
        val sandbox = sandbox(deadline)
        val glue = hooks.glue()
        if (sha256Hex(glue) != hooks.gluePin) throw VerifierException.EngineUnavailable("verifier-glue.js is not its pin", EngineUnavailableReason.ASSET_HASH_MISMATCH)
        val maxOutput = maxOf(limits.maxOutputBytes, SELF_TEST_LIMITS.maxOutputBytes)
        val isolate = seam(sandbox, null, deadline) { sandbox.createIsolate(MAX_HEAP_BYTES, 2 * maxOutput + 64) }
        val live = Live(isolate, spec.shape, maxOutput)
        isolates[spec.key] = live
        try {
            val ready = evaluate(sandbox, live, glue.decodeToString(), deadline)
            if (ready != VerifierGlue.READY) throw VerifierException.Unavailable("the glue did not start: ${ready.take(100)}")
            val probe = evaluate(sandbox, live, VerifierGlue.PROBE, deadline)
            if (probe != "ok") throw VerifierException.EngineUnavailable("this engine cannot run WebAssembly: ${probe.take(100)}", EngineUnavailableReason.WASM_UNSUPPORTED)
            // Hand over the same array that was hashed.
            val bytes = spec.bytes()
            seam(sandbox, live, deadline) { isolate.provide("module:" + VerifierGlue.kind(spec.shape), bytes) }
            try {
                VerifierGlue.decode(evaluate(sandbox, live, VerifierGlue.load(spec.shape), deadline), 0)
            } catch (e: VerifierException.Trap) {
                if (spec.selfTest.isNotEmpty()) throw VerifierException.EngineUnavailable("the engine could not compile the module: ${e.detail}", EngineUnavailableReason.SELF_TEST_FAILED)
                throw VerifierException.Trap("invalid module: ${e.detail}")
            }
            for (vector in spec.selfTest) {
                val reply = try {
                    run(live, hooks.selfTestRequest(vector), SELF_TEST_LIMITS, deadline, retireOnFailure = false)
                } catch (e: VerifierException.DeadlineExceeded) {
                    throw e
                } catch (e: VerifierException.Cancelled) {
                    throw e
                } catch (e: VerifierException.Unavailable) {
                    throw e
                } catch (e: VerifierException.EngineUnavailable) {
                    throw e
                } catch (e: VerifierException.MemoryLimitExceeded) {
                    // A dead process is a memory fault, not a wrong answer.
                    if (this.sandbox !== sandbox) throw e
                    throw VerifierException.EngineUnavailable("engine self-test mismatch: ${vector.name} ($e)", EngineUnavailableReason.SELF_TEST_FAILED)
                } catch (e: VerifierException) {
                    throw VerifierException.EngineUnavailable("engine self-test mismatch: ${vector.name} ($e)", EngineUnavailableReason.SELF_TEST_FAILED)
                }
                if (sha256Hex(reply) != vector.replySha256) {
                    throw VerifierException.EngineUnavailable("engine self-test mismatch: ${vector.name}", EngineUnavailableReason.SELF_TEST_FAILED)
                }
            }
            return live
        } catch (e: Throwable) {
            if (isolates[spec.key] === live) retire(spec, deadline)
            throw e
        }
    }

    private fun run(live: Live, request: ByteArray, limits: VerifierLimits, deadline: Long, retireOnFailure: Boolean = true): ByteArray {
        val sandbox = sandbox ?: throw SandboxDied()
        val n = live.next++
        try {
            seam(sandbox, live, deadline) { live.isolate.provide("request:$n", request) }
            if (live.shape == ModuleShape.WASI_COMMAND) {
                val entropy = hooks.entropy(ENTROPY_BYTES)
                seam(sandbox, live, deadline) { live.isolate.provide("entropy:$n", entropy) }
            }
            return VerifierGlue.decode(evaluate(sandbox, live, VerifierGlue.call(live.shape, n, limits), deadline), limits.maxOutputBytes)
        } catch (e: Throwable) {
            if (retireOnFailure && isolates.entries.removeIf { (_, v) -> v === live }) closeOutsideLock(listOf(live.isolate), null, deadline)
            throw e
        }
    }

    private fun <T> seam(sandbox: Sandbox, live: Live?, deadline: Long, body: () -> T): T {
        val task = seamThreads.submit(Callable { body() })
        try {
            return task.get(remaining(deadline), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            kill(sandbox, live, if (live == null) task else null)
            throw VerifierException.DeadlineExceeded()
        } catch (e: InterruptedException) {
            kill(sandbox, live, if (live == null) task else null)
            Thread.currentThread().interrupt()
            throw VerifierException.Cancelled()
        } catch (e: ExecutionException) {
            val cause = e.cause ?: e
            if (cause is VerifierException) throw cause
            throw failure(sandbox, cause, deadline, evaluated = false)
        }
    }

    private fun evaluate(sandbox: Sandbox, live: Live, source: String, deadline: Long): String {
        val future = seam(sandbox, live, deadline) { live.isolate.evaluate(source) }
        try {
            return future.get(remaining(deadline), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            kill(sandbox, live)
            throw VerifierException.DeadlineExceeded()
        } catch (e: InterruptedException) {
            kill(sandbox, live)
            Thread.currentThread().interrupt()
            throw VerifierException.Cancelled()
        } catch (e: ExecutionException) {
            throw failure(sandbox, e.cause ?: e, deadline, evaluated = true, live.maxOutputBytes)
        } catch (e: CancellationException) {
            throw failure(sandbox, e, deadline, evaluated = true, live.maxOutputBytes)
        }
    }

    private fun kill(sandbox: Sandbox, live: Live?, blocker: Future<*>? = null) {
        val closing = ArrayList<SandboxIsolate>()
        if (live != null) {
            isolates.entries.removeIf { (_, v) -> v === live }
            closing += live.isolate
        }
        if (this.sandbox === sandbox) {
            closing += isolates.values.map { it.isolate }
            isolates.clear()
            this.sandbox = null
        }
        closeOutsideLock(closing, sandbox, null, blocker)
    }

    private fun failure(sandbox: Sandbox, e: Throwable, deadline: Long, evaluated: Boolean, maxOutputBytes: Int = 0): Throwable {
        val kind = try { sandbox.classify(e) } catch (x: Exception) { SandboxFailure.UNKNOWN }
        return when {
            // An isolate that ends before its deadline means that the sandbox is dying.
            kind == SandboxFailure.SANDBOX_DEAD || kind == SandboxFailure.ISOLATE_TERMINATED -> SandboxDied()
            kind == SandboxFailure.MEMORY_LIMIT -> {
                if (this.sandbox === sandbox) dropSandbox(deadline)
                VerifierException.MemoryLimitExceeded()
            }
            kind == SandboxFailure.RESULT_TOO_LARGE && evaluated -> VerifierException.OutputTooLarge(maxOutputBytes)
            kind == SandboxFailure.EVALUATION_FAILED && evaluated -> VerifierException.Trap("the engine failed: ${e.message?.take(200)}")
            else -> {
                if (this.sandbox === sandbox) dropSandbox(deadline) else closeOutsideLock(emptyList(), sandbox, deadline)
                VerifierException.Unavailable("the JavaScript sandbox failed: ${e.toString().take(200)}")
            }
        }
    }

    private inline fun closeQuietly(body: () -> Unit) {
        try { body() } catch (e: Exception) {  }
    }

    companion object {
        const val MIN_WEBVIEW_MAJOR = 120

        @get:JvmSynthetic
        internal val BUILD_BUDGET: Duration = 60.seconds

        const val MAX_HEAP_BYTES = 128L shl 20

        const val ENTROPY_BYTES = 64

        private const val RELEASE_GRACE_MILLIS = 1000L

        private const val MAIN_THREAD_SLICE_MILLIS = 20L

        @JvmSynthetic
        internal fun create(connector: SandboxConnector): JsSandboxEngine = JsSandboxEngine(connector, MIN_WEBVIEW_MAJOR, EngineHooks())

        @JvmSynthetic
        internal fun withHooks(connector: SandboxConnector, minWebViewMajor: Int, hooks: EngineHooks) = JsSandboxEngine(connector, minWebViewMajor, hooks)

        private val SELF_TEST_LIMITS = VerifierLimits()
    }
}
