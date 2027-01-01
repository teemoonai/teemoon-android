package ai.near.inference.verifier

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class VerifierGlue private constructor() {
    internal companion object {
        @get:JvmSynthetic val SHA256 = "20186954911c285126b39cce0f71ed7961ad45e3bcaa5c9fba95b0c5687c4ca1"

        @get:JvmSynthetic val READY = "verifier-glue-ready"

        @get:JvmSynthetic val PROBE = "__verifier.probe()"

        @JvmSynthetic
        fun shippedBytes(): ByteArray = VerifierGlue::class.java.getResourceAsStream("/ai/near/inference/verifier/verifier-glue.js")?.use { it.readBytes() }
            ?: throw VerifierException.EngineUnavailable("verifier-glue.js is missing from the library resources", EngineUnavailableReason.ASSET_HASH_MISMATCH)

        @JvmSynthetic
        fun kind(shape: ModuleShape) = when (shape) {
            ModuleShape.ALLOC_RUN -> "snp"
            ModuleShape.WASI_COMMAND -> "dcap"
        }

        private fun named(name: String) = """android.consumeNamedDataAsArrayBuffer("$name")"""

        @JvmSynthetic
        fun load(shape: ModuleShape) = """__verifier.load("${kind(shape)}", ${named("module:" + kind(shape))})"""

        @JvmSynthetic
        fun call(shape: ModuleShape, n: Long, limits: VerifierLimits): String {
            val entropy = if (shape == ModuleShape.WASI_COMMAND) named("entropy:$n") else "null"
            return """__verifier.call("${kind(shape)}", ${named("request:$n")}, $entropy, ${limits.maxOutputBytes}, ${limits.maxMemoryPages})"""
        }

        private val CODES = setOf("exit", "output_too_large", "memory_limit", "entropy_exhausted", "unexpected_imports", "bad_exports", "trap")

        @get:JvmSynthetic val FAULTS = listOf("exit", "output_too_large", "memory_limit", "entropy_exhausted", "unexpected_imports", "bad_exports",
            "trap", "no_webassembly", "compile_failed", "wrong_answer")

        private val MORE = Regex("""^\+(\d{1,9}) more$""")

        private fun unexpectedImports(detail: String): VerifierException.UnexpectedImports {
            val parts = detail.split(',')
            val more = MORE.matchEntire(parts.last())?.groupValues?.get(1)?.toInt()
            return if (more == null) VerifierException.UnexpectedImports(parts) else VerifierException.UnexpectedImports(parts.dropLast(1), more)
        }

        private val BASE64 = Regex("""^(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?$""")

        @JvmSynthetic
        fun decode(envelope: String, maxOutputBytes: Int): ByteArray {
            val obj = try {
                json.parseToJsonElement(envelope) as? JsonObject
            } catch (e: IllegalArgumentException) {
                null
            } ?: throw VerifierException.InvalidOutput("the engine's reply is not the glue's envelope")
            val ok = obj["ok"]
            if (ok != null) {
                if (obj.size != 1) throw VerifierException.InvalidOutput("the glue's envelope has more than ok")
                val text = (ok as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw VerifierException.InvalidOutput("ok is not a string")
                if (!BASE64.matches(text)) throw VerifierException.InvalidOutput("ok is not padded base64")
                if (text.length / 4 * 3 - text.takeLast(2).count { it == '=' } > maxOutputBytes) throw VerifierException.OutputTooLarge(maxOutputBytes)
                val bytes = java.util.Base64.getDecoder().decode(text)
                if (java.util.Base64.getEncoder().encodeToString(bytes) != text) throw VerifierException.InvalidOutput("ok is not canonical base64")
                return bytes
            }
            val code = (obj["fail"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val detail = (obj["detail"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (code == null || detail == null || obj.size != 2 || code !in CODES) throw VerifierException.InvalidOutput("the glue's envelope is not ok or a known fail")
            throw when (code) {
                "exit" -> VerifierException.Trap(detail)
                "output_too_large" -> VerifierException.OutputTooLarge(maxOutputBytes)
                "memory_limit" -> VerifierException.MemoryLimitExceeded()
                "unexpected_imports" -> unexpectedImports(detail)
                "bad_exports" -> VerifierException.Trap(detail)
                "entropy_exhausted" -> VerifierException.Trap("entropy exhausted: $detail")
                else -> VerifierException.Trap(detail)
            }
        }
    }
}
