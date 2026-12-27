package ai.teemoon.nearai.verifier

/** Runs the pinned modules. */
internal interface WasmEngine : AutoCloseable {
    fun load(module: VerifierModule): LoadedModule

    fun warmUp()

    override fun close()
}

internal interface LoadedModule : AutoCloseable {
    fun callAllocRun(input: ByteArray, limits: VerifierLimits): ByteArray

    fun runCommand(stdin: ByteArray, limits: VerifierLimits): ByteArray

    override fun close()
}

@JvmSynthetic
internal fun LoadedModule.callIn(shape: ModuleShape, request: ByteArray, limits: VerifierLimits): ByteArray = when (shape) {
    ModuleShape.ALLOC_RUN -> callAllocRun(request, limits)
    ModuleShape.WASI_COMMAND -> runCommand(request, limits)
}

@RequiresOptIn(level = RequiresOptIn.Level.ERROR, message = "For the test-support artifact's EngineSelfTest; not part of the API an app calls.")
@Target(AnnotationTarget.FUNCTION)
public annotation class EngineSelfTestApi

public class VerifierEngine private constructor(wasm: WasmEngine) {
    @get:JvmSynthetic
    internal val wasm: WasmEngine = wasm

    public fun warmUp(): Unit = wasm.warmUp()

    @EngineSelfTestApi
    @JvmOverloads
    public fun runSelfTest(limits: VerifierLimits = VerifierLimits()): List<EngineSelfTestResult> =
        VerifierModule.entries.flatMap { module ->
            module.selfTest.map { vector ->
                try {
                    val reply = wasm.load(module).use { it.callIn(module.shape, vector.shippedRequest(), limits) }
                    EngineSelfTestResult(module, vector.name, sha256Hex(reply) == vector.replySha256, null)
                } catch (e: VerifierException) {
                    if (e is VerifierException.Cancelled) throw e
                    EngineSelfTestResult(module, vector.name, false, e)
                }
            }
        }

    internal companion object {
        @JvmSynthetic
        internal fun of(wasm: WasmEngine) = VerifierEngine(wasm)
    }
}

public class EngineSelfTestResult internal constructor(
    public val module: VerifierModule,
    public val name: String,
    public val reproduced: Boolean,
    public val failure: VerifierException?,
) {
    override fun toString(): String = "$name: ${if (reproduced) "reproduced" else failure?.toString() ?: "another reply"}"
}

public enum class ModuleShape {
    ALLOC_RUN,

    WASI_COMMAND,
}

public class SelfTestVector private constructor(public val name: String, public val requestSha256: String, public val replySha256: String) {
    internal companion object {
        @JvmSynthetic
        internal fun of(name: String, requestSha256: String, replySha256: String) = SelfTestVector(name, requestSha256, replySha256)
    }

    @JvmSynthetic
    internal fun shippedRequest(): ByteArray {
        val bytes = SelfTestVector::class.java.getResourceAsStream("/ai/teemoon/nearai/verifier/self-test/$name.json")?.use { it.readBytes() }
            ?: throw VerifierException.EngineUnavailable("self-test request $name is missing from the library resources", EngineUnavailableReason.ASSET_HASH_MISMATCH)
        if (sha256Hex(bytes) != requestSha256) throw VerifierException.EngineUnavailable("self-test request $name is not its pin", EngineUnavailableReason.ASSET_HASH_MISMATCH)
        return bytes
    }

    override fun toString(): String = "SelfTestVector($name)"
}

@JvmSynthetic
internal fun sha256Hex(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
