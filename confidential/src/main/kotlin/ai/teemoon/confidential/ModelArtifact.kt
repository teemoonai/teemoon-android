// ports: teemoon/Confidential/ModelArtifact.swift (iOS v1.3.0; canonicalRepo: the HF-cache path names the repo, not the snapshot)
package ai.teemoon.confidential

import ai.teemoon.providers.NearAIModelCatalog

/**
 * The pinned model artifact, parsed from the hash-verified model-layer compose
 * YAML (the inner `*.yaml` the compose-manager launches inside the model
 * enclave). This is the difference between what the app is *told* it's talking
 * to — the served alias, which the provider controls and can misstate — and
 * what is *actually* loaded: a specific HuggingFace repo at an immutable
 * revision, with a real quantization.
 *
 * The payoff is drift detection: when the served alias advertises a different
 * quantization than the pinned weights actually are (e.g. served as `…-FP8`
 * while the pinned path is `QuantTrio/GLM-5.1-AWQ`), the alias understates the
 * quantization — honest disclosure the user would otherwise have to read the
 * compose to discover.
 *
 * Pure and testable: [parse] takes text, returns a value.
 */
data class ModelArtifact(
    /** The pinned weights: a HuggingFace repo path, e.g. "QuantTrio/GLM-5.1-AWQ". */
    val modelPath: String,
    /** The immutable revision the weights are pinned to (HF commit), if given. */
    val revision: String?,
    /** The alias the provider serves this model under — the string apps see. Provider-controlled; may mislead. */
    val servedName: String?,
    /** Quantization derived from the *pinned model path* (never the alias), e.g. "AWQ". null when the path carries no recognizable tag. */
    val quant: String?,
) {
    /** The clean model name for display — the pinned path with its vendor prefix and quant suffix stripped: "QuantTrio/GLM-5.1-AWQ" → "GLM-5.1". */
    val baseModelName: String
        get() {
            val afterSlash = modelPath.split('/').lastOrNull { it.isNotEmpty() } ?: modelPath
            val q = quant ?: return afterSlash
            for (sep in listOf("-", "_")) {
                val suffix = "$sep$q"
                if (afterSlash.uppercase().endsWith(suffix.uppercase())) return afterSlash.dropLast(suffix.length)
            }
            return afterSlash
        }

    /** The quantization tag the *served alias* implies (may differ from the real one — that difference is the drift). */
    val servedQuant: String? get() = servedName?.let { quantTag(it) }

    /** True when the served alias advertises a different quantization than the pinned weights actually are. Informational, not a failure. */
    val quantDrift: Boolean
        get() {
            val q = quant ?: return false
            val served = servedQuant ?: return false
            return q.uppercase() != served.uppercase()
        }

    /** One-line disclosure of the drift, for display. */
    val driftNote: String?
        get() {
            if (!quantDrift) return null
            val q = quant ?: return null
            val served = servedName ?: return null
            return "served as `$served`, but the pinned weights are `$modelPath` ($q)."
        }

    companion object {
        /**
         * Known quantization tags, matched on token boundaries so "FP8" never
         * matches inside "FP16". Longer, more specific tokens are listed so a
         * boundary hit is unambiguous.
         */
        private val quantTokens = setOf(
            "AWQ", "GPTQ", "GGUF", "EETQ", "MXFP4",
            "FP8", "FP16", "FP4", "BF16",
            "INT8", "INT4", "W4A16", "W8A8", "W4A8",
        )

        // MARK: Parsing

        /**
         * Every model server's launch: near.ai runs several models through one reused node via COMBINED files. Weights are declared in one of
         * two forms, `--model-path <repo>` (sglang, older vLLM) or `vllm serve <repo>`, and each is paired with the `--served-model-name` /
         * `--revision` behind it in the SAME service's command: a download job beside the engine has a `--revision` of its own.
         * Empty for a file that isn't read: no model is named from one.
         */
        fun parseAll(composeYaml: String): List<ModelArtifact> = ComposeFile.of(composeYaml)?.services.orEmpty().flatMap { launches(it.flags) }

        private fun launches(flags: List<String>): List<ModelArtifact> {
            val found = flags.indices.mapNotNull { i ->
                val f = flags[i]
                when {
                    f == "--model-path" -> flags.getOrNull(i + 1)
                    f.startsWith("--model-path=") -> f.removePrefix("--model-path=")
                    f == "serve" && flags.getOrNull(i - 1) == "vllm" -> flags.getOrNull(i + 1)?.takeIf { !it.startsWith("-") }
                    else -> null
                }?.let { i to it }
            }
            return found.mapIndexed { k, (start, path) ->
                val own = flags.subList(start, found.getOrNull(k + 1)?.first ?: flags.size)
                val (modelPath, snapshot) = canonicalRepo(path)
                ModelArtifact(modelPath, ComposeFile.flag("--revision", own) ?: snapshot, ComposeFile.flag("--served-model-name", own), quantTag(modelPath))
            }
        }

        /**
         * The artifact for the REQUESTED model on a (possibly multi-model) node: the
         * server whose `--served-model-name` is [requested] — exact first, then
         * same-vendor to tolerate alias spellings (`z-ai` vs `zai-org`). Falls back
         * to the first server when nothing matches or [requested] is null.
         */
        fun parse(composeYaml: String, servingModel: String? = null): ModelArtifact? {
            val all = parseAll(composeYaml)
            if (all.isEmpty()) return null
            val requested = servingModel ?: return all.first()
            all.firstOrNull { it.servedName?.equals(requested, ignoreCase = true) == true }?.let { return it }
            all.firstOrNull { a -> a.servedName?.let { !NearAIModelCatalog.differentVendor(it, requested) } ?: false }?.let { return it }
            return all.first()
        }

        /**
         * A model server may be pointed at a local Hugging Face cache instead of
         * a repo id: `…/hub/models--zai-org--GLM-5.3-Flash/snapshots/84c6a6aa…`.
         * The repo is the `models--<org>--<name>` component and the snapshot is
         * its revision; the last path component is a commit hash, which is what
         * the trust ladder named the model by (GLM-5.3 flash, 2026-09-09 on iOS;
         * the Android sheet still read "encrypted to 84c6a6aa…" on 2026-09-23).
         */
        fun canonicalRepo(path: String): Pair<String, String?> {
            val parts = path.split('/').filter { it.isNotEmpty() }
            val i = parts.indexOfFirst { it.startsWith("models--") }
            if (i < 0) return path to null
            val idParts = parts[i].removePrefix("models--").split("--")
            if (idParts.size < 2) return path to null
            val repo = idParts[0] + "/" + idParts.drop(1).joinToString("--")
            val s = parts.indexOf("snapshots")
            return repo to (if (s >= 0 && s + 1 < parts.size) parts[s + 1] else null)
        }

        /** The recognized quantization tag inside a repo/alias string, matched on non-alphanumeric boundaries so "FP8" won't match inside "FP16". */
        fun quantTag(s: String): String? {
            val parts = s.uppercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
            // Prefer a deterministic order so multi-tag strings resolve stably.
            return quantTokens.sorted().firstOrNull { it in parts }
        }
    }
}
