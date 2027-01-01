package ai.near.inference.verifier

/**
 * Engines for this app's own tests (not vendored). The SDK's engine type is opaque: nothing outside this module can make one, which
 * is the point of it, so what a test plants is made here, on the test classpath only.
 */
object TeemoonTestEngines {
    /** An engine on which every call fails with [failure]; [onWarmUp] sees each warm-up. It never answers. */
    fun failing(failure: () -> VerifierException, onWarmUp: () -> Unit = {}): VerifierEngine = VerifierEngine.of(object : WasmEngine {
        override fun load(module: VerifierModule): LoadedModule = object : LoadedModule {
            override fun callAllocRun(input: ByteArray, limits: VerifierLimits): ByteArray = throw failure()
            override fun runCommand(stdin: ByteArray, limits: VerifierLimits): ByteArray = throw failure()
            override fun close() {}
        }
        override fun warmUp() = onWarmUp()
        override fun close() {}
    })

    /**
     * The real modules over node, with [around] about each call: it is told the module's operation (`parse_quote`, `verify`, `prepare`,
     * `verify_snp_report`…) and runs the call or throws in its place, or changes the reply.
     */
    fun around(around: (operation: String, call: () -> ByteArray) -> ByteArray): VerifierEngine = VerifierEngine.of(object : WasmEngine {
        override fun load(module: VerifierModule): LoadedModule = real.load(module).let { loaded -> object : LoadedModule {
            override fun callAllocRun(input: ByteArray, limits: VerifierLimits): ByteArray = around(operation(input)) { loaded.callAllocRun(input, limits) }
            override fun runCommand(stdin: ByteArray, limits: VerifierLimits): ByteArray = around(operation(stdin)) { loaded.runCommand(stdin, limits) }
            override fun close() = loaded.close()
        } }
        override fun warmUp() = real.warmUp()
        override fun close() {}
    })

    private val real: NodeEngine by lazy { NodeEngine().also { Runtime.getRuntime().addShutdownHook(Thread({ it.close() }, "around-engine-close")) } }
    private fun operation(request: ByteArray): String =
        Regex(""""(?:op|operation)":"([a-z_]+)"""").find(String(request, 0, minOf(request.size, 200), Charsets.UTF_8))?.groupValues?.get(1) ?: ""

    /** The real modules, and [each] request they are handed, whole. */
    fun seeing(each: (operation: String, request: ByteArray) -> Unit): VerifierEngine = VerifierEngine.of(object : WasmEngine {
        override fun load(module: VerifierModule): LoadedModule = real.load(module).let { loaded -> object : LoadedModule {
            override fun callAllocRun(input: ByteArray, limits: VerifierLimits): ByteArray { each(operation(input), input); return loaded.callAllocRun(input, limits) }
            override fun runCommand(stdin: ByteArray, limits: VerifierLimits): ByteArray { each(operation(stdin), stdin); return loaded.runCommand(stdin, limits) }
            override fun close() = loaded.close()
        } }
        override fun warmUp() = real.warmUp()
        override fun close() {}
    })

    /** The real engine over node (NodeEngine), whose process a test can kill while it evaluates a request. */
    class Dying : AutoCloseable {
        private val node = NodeEngine()
        val engine: VerifierEngine = node.asVerifierEngine()
        fun dieWhileEvaluating(request: ((ByteArray) -> Boolean)?) = node.dieWhileEvaluating(request)
        val deathsWhileEvaluating: Int get() = node.deathsWhileEvaluating
        override fun close() = node.close()
    }
}
