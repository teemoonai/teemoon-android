package ai.teemoon.nearai.verifier

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertIs
import kotlin.test.fail
import kotlinx.serialization.json.*

internal class NodeEngine internal constructor(nodeArgs: List<String>, hooks: EngineHooks) : WasmEngine {
    constructor(nodeArgs: List<String> = emptyList()) : this(nodeArgs, EngineHooks())
    fun asVerifierEngine(): VerifierEngine = VerifierEngine.of(this)
    private val connector = NodeConnector(nodeArgs)
    private val engine = JsSandboxEngine.withHooks(connector, MIN_NODE_MAJOR, hooks)
    override fun load(module: VerifierModule): LoadedModule = engine.load(module)
    fun call(module: VerifierModule, request: ByteArray, limits: VerifierLimits): ByteArray = engine.call(module, request, limits)
    override fun warmUp() = engine.warmUp()

    @JvmSynthetic
    internal fun callUnpinned(moduleBytes: ByteArray, shape: ModuleShape, request: ByteArray, limits: VerifierLimits): ByteArray =
        engine.callUnpinned(moduleBytes, shape, request, limits)

    override fun close() = connector.closeAll()
    fun dieWhileEvaluating(request: ((ByteArray) -> Boolean)?) { connector.dieOn = request }
    val deathsWhileEvaluating: Int get() = connector.deaths.get()

    companion object {
        const val MIN_NODE_MAJOR = 22
        @JvmStatic
        fun requireNode(): String {
            val node = System.getenv("NODE") ?: "node"
            val version = try {
                val p = ProcessBuilder(node, "--version").redirectErrorStream(true).start()
                p.inputStream.bufferedReader().readText().trim().also { p.waitFor(30, TimeUnit.SECONDS) }
            } catch (e: Exception) {
                throw IllegalStateException("NodeEngine needs node $MIN_NODE_MAJOR or newer on the PATH (or NODE=/path/to/node): $e")
            }
            val major = Regex("""^v(\d+)\.""").find(version)?.groupValues?.get(1)?.toInt()
            check(major != null && major >= MIN_NODE_MAJOR) { "NodeEngine needs node $MIN_NODE_MAJOR or newer; found '$version'" }
            return version.removePrefix("v")
        }
    }
}

private class NodeConnector(private val nodeArgs: List<String>) : SandboxConnector {
    private val node = System.getenv("NODE") ?: "node"
    private val version = NodeEngine.requireNode()

    private val runner: File by lazy {
        val bytes = NodeEngine::class.java.getResourceAsStream("/ai/teemoon/nearai/verifier/node-isolate.js")!!.use { it.readBytes() }
        File.createTempFile("node-isolate", ".js").apply { writeBytes(bytes); deleteOnExit() }
    }

    private val sandboxes = ConcurrentHashMap.newKeySet<NodeSandbox>()
    @Volatile var dieOn: ((ByteArray) -> Boolean)? = null
    val deaths = java.util.concurrent.atomic.AtomicInteger()
    override fun facts() = SandboxFacts(true, "node", version)
    override fun connect(): PendingSandbox = PendingSandbox { NodeSandbox(this).also { sandboxes += it } }
    override fun isMainThread() = false

    fun spawn(maxHeapBytes: Long): Process =
        ProcessBuilder(listOf(node, "--max-old-space-size=${maxHeapBytes shr 20}") + nodeArgs + runner.path).start()

    fun closeAll() = sandboxes.toList().forEach { it.close() }
}

private class NodeFailure(val kind: SandboxFailure, message: String) : RuntimeException(message)

private class NodeSandbox(private val connector: NodeConnector) : Sandbox {
    private val isolates = ConcurrentHashMap.newKeySet<NodeIsolate>()
    override val features: Set<SandboxFeature> = SandboxFeature.entries.toSet()

    override fun createIsolate(maxHeapBytes: Long, maxEvaluationReturnBytes: Int): SandboxIsolate =
        NodeIsolate(connector.spawn(maxHeapBytes), maxEvaluationReturnBytes, connector).also { isolates += it }

    override fun classify(failure: Throwable) = (failure as? NodeFailure)?.kind ?: SandboxFailure.UNKNOWN
    override fun close() = isolates.forEach { it.close() }
}

private class NodeIsolate(private val process: Process, private val maxReturn: Int, private val connector: NodeConnector) : SandboxIsolate {
    @Volatile private var dieOnNextEvaluation = false
    private val pending = ConcurrentHashMap<Long, CompletableFuture<String>>()
    private val ids = AtomicLong()
    private val stdin = OutputStreamWriter(process.outputStream, Charsets.UTF_8)
    private val stderr = StringBuffer()

    init {
        Thread({
            BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).useLines { lines ->
                for (line in lines) {
                    val m = Json.parseToJsonElement(line) as JsonObject
                    val id = m.getValue("id").jsonPrimitive.long
                    val future = pending.remove(id) ?: continue
                    val result = (m["result"] as? JsonPrimitive)?.content
                    when {
                        result == null -> future.completeExceptionally(NodeFailure(SandboxFailure.EVALUATION_FAILED, (m["error"] as? JsonPrimitive)?.content ?: line))
                        result.toByteArray().size > maxReturn -> future.completeExceptionally(NodeFailure(SandboxFailure.RESULT_TOO_LARGE, "result over $maxReturn bytes"))
                        else -> future.complete(result)
                    }
                }
            }
            pending.values.forEach { it.completeExceptionally(NodeFailure(SandboxFailure.ISOLATE_TERMINATED, "node exited: $stderr")) }
            pending.clear()
        }, "node-isolate-out").apply { isDaemon = true; start() }
        Thread({ process.errorStream.bufferedReader().forEachLine { if (stderr.length < 4000) stderr.append(it).append('\n') } }, "node-isolate-err")
            .apply { isDaemon = true; start() }
    }

    @Synchronized
    private fun send(o: JsonObject) {
        if (!process.isAlive) throw NodeFailure(SandboxFailure.ISOLATE_TERMINATED, "node is not running")
        try {
            stdin.write(o.toString()); stdin.write("\n"); stdin.flush()
        } catch (e: java.io.IOException) {
            throw NodeFailure(SandboxFailure.ISOLATE_TERMINATED, "node is not running: $e")
        }
    }

    override fun provide(name: String, bytes: ByteArray) {
        if (name.startsWith("request:") && connector.dieOn?.invoke(bytes) == true) dieOnNextEvaluation = true
        send(buildJsonObject {
            put("provide", name)
            put("base64", Base64.getEncoder().encodeToString(bytes))
        })
    }

    override fun evaluate(source: String): Future<String> {
        val id = ids.incrementAndGet()
        val future = CompletableFuture<String>()
        pending[id] = future
        send(buildJsonObject { put("eval", id); put("source", source) })
        if (dieOnNextEvaluation) {
            dieOnNextEvaluation = false
            connector.deaths.incrementAndGet()
            process.destroyForcibly()
        }
        if (!process.isAlive) pending.remove(id)?.completeExceptionally(NodeFailure(SandboxFailure.ISOLATE_TERMINATED, "node exited"))
        return future
    }

    override fun close() {
        process.destroyForcibly()
    }
}

object TestEngines {
    private val shared: VerifierEngine by lazy {
        val engine = NodeEngine()
        Runtime.getRuntime().addShutdownHook(Thread({ engine.close() }, "test-engine-close"))
        engine.asVerifierEngine()
    }

    @JvmStatic
    fun node(): VerifierEngine = shared
}

object TestReports {
    @JvmStatic
    fun verifiedTdx(moduleJson: String): VerifiedReport = VerifiedReport.fromModuleResult(Json.parseToJsonElement(moduleJson))

    @JvmStatic
    fun claims(moduleJson: String): HardwareClaims = HardwareClaims.fromModuleResult(Json.parseToJsonElement(moduleJson))
}

object Repo {
    val root = File(System.getProperty("repo.root") ?: error("repo.root is not set"))

    fun bytes(path: String): ByteArray = File(root, path).readBytes()

    fun text(path: String): String = File(root, path).readText()

    fun hexFile(path: String): String = hex(bytes(path))
}

fun verifiedReport(json: String): VerifiedReport = VerifiedReport.fromModuleResult(Fixture.json.parseToJsonElement(json))

fun claims(fields: Map<String, String?>): HardwareClaims = HardwareClaims.fromModuleResult(
    kotlinx.serialization.json.JsonObject(fields.filterValues { it != null }.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }),
)

fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

object Fixture {
    const val SNP_MODULE = "wasm/snp-tdx-verifier.wasm"
    const val DCAP_MODULE = "wasm/dcap.wasm"

    const val TURIN_DETACHED = "verifier-fixtures/rs/src/dstack/fixtures/turin.scale"
    const val TURIN_CRL = "verifier-fixtures/rs/src/dstack/fixtures/turin.crl"
    const val TURIN_VCEK = "verifier-fixtures/rs/src/dstack/fixtures/turin-vcek.pem"
    const val TURIN_ASK = "verifier-fixtures/rs/src/snp/turin-ask.der"
    const val TURIN_EMBEDDED = "test-fixtures/turin-with-chain.scale"
    const val CUSTOM_SNP = "test-fixtures/custom-snp.scale"
    const val MILAN = "test-fixtures/milan.scale"
    const val TDX_ENVELOPE = "test-fixtures/tdx-quote.scale"
    const val ENCRYPTED_PPID_QUOTE = "test-fixtures/tdx-quote-encrypted-ppid"

    const val TDX_QUOTE = "verifier-fixtures/go/internal/dcap/testdata/tdx_quote"
    const val TDX_COLLATERAL = "verifier-fixtures/go/internal/dcap/testdata/tdx_quote_collateral.json"
    const val TDX_BASELINE = "verifier-fixtures/go/internal/dcap/testdata/native_verified_report.json"

    const val DEPLOYMENT_VECTOR = "verifier-fixtures/derived/tdx-runtime-events-v2.json"

    const val TURIN_NOW = 1_797_292_800L

    const val TURIN_CRL_NEXT_UPDATE = 1_799_456_400L

    const val TDX_NOW = 1_752_919_234L

    const val TDX_ISSUED = 1_751_328_000L

    const val TDX_LATE = 1_798_761_600L

    val json = Json { ignoreUnknownKeys = true }

    internal val engine: NodeEngine by lazy { NodeEngine() }

    fun snpVerifier(limits: VerifierLimits = VerifierLimits()) = SnpTdxVerifier(engine.asVerifierEngine(), limits)

    fun dcapVerifier(limits: VerifierLimits = VerifierLimits()) = DcapVerifier(engine.asVerifierEngine(), limits)

    fun tdxCollateral(): QuoteCollateralV3 =
        json.decodeFromString(QuoteCollateralV3.serializer(), Repo.text(TDX_COLLATERAL))

    fun detachedCollateral() =
        SnpCollateral(Repo.bytes(TURIN_CRL), Repo.bytes(TURIN_VCEK), Repo.bytes(TURIN_ASK))
}

fun SnpTdxVerifier.verifyAttestation(attestation: String, collateral: SnpCollateral, now: Long, policy: TcbPolicy = TcbPolicy()): HardwareClaims =
    verifySnpReport(kotlin.test.assertNotNull(prepare(attestation).snpReport, "not an SEV-SNP attestation"), collateral, now, policy)

fun SnpTdxVerifier.report(attestation: String): SnpReport = kotlin.test.assertNotNull(prepare(attestation).snpReport, "not an SEV-SNP attestation")

fun failure(body: () -> Any?): VerifierException {
    val result = try {
        body()
    } catch (e: VerifierException) {
        return e
    }
    fail("expected a rejection, got $result")
}

fun rejectionMessage(error: VerifierException): String =
    assertIs<VerifierException.Rejected>(error).message
