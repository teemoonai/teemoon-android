// ports: teemoon/Confidential/MeasuredConfig.swift (iOS v1.3.2)
package ai.teemoon.confidential

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The measured-configuration panel for each plaintext-touching image: the
 * safety-relevant launch flags / env, live-parsed from the hash-verified INNER
 * model-layer compose (the document compose-manager actually launched; its
 * SHA256 equals the attested `file_sha256` from the compose-manager action
 * log). Per the audit's principle that "sight is context, not a finding", the
 * payload here is what the measured config *forbids*.
 *
 * Copy rules (from the plaintext-surfacing audit):
 *  • never "can't log" — sglang exposes an unauthenticated /configure_logging
 *    endpoint, so "can't" would be false. The true claim is "not configured to
 *    log — and the operator can't reconfigure it without a measurement change
 *    or a signed action-log trace."
 *  • the binding is "pinned by the attested action log and hash-checked" —
 *    NOT a hardware measurement (mr_config measures the outer harness compose;
 *    the inner document is bound via the compose-manager action log, which
 *    teemoon verifies by hash).
 *
 * Every line renders only what was actually parsed: a "holds" line requires
 * the flag's absence to be established in a recognized service block, and
 * anything found instead is named literally. Pure and testable.
 *
 * TODO(digest-gated audit links): cross-check the measured config against
 * published per-component audits once available. The seam is [Line.links]
 * (populated only with the compose YAML link today — do not fabricate audit URLs).
 */
data class MeasuredConfig(val lines: List<Line>) {

    /** One parsed fact about the toucher's measured configuration. */
    data class Line(
        val id: String,
        val state: State,
        val title: String,
        /** Sentence with backtick-marked literal tokens. */
        val detail: String,
        val links: List<RunLink> = emptyList(),
    ) {
        enum class State {
            /** The safety property holds as configured — soft verified tint. */
            HOLDS,
            /** Something is present that the reader should see named. */
            ATTENTION,
        }
    }

    companion object {
        // MARK: Pinned copy (tested — the two rules the design fixes)

        /** The operator-reconfiguration qualifier. Never "can't log": the honest claim is about configuration + the cost of changing it. */
        const val RECONFIGURE_QUALIFIER =
            "not configured to log — and the operator can't reconfigure it without a measurement change or a signed action-log trace."

        /** How the parsed document is bound. Deliberately not "hardware-measured": the CPU's measurement covers the outer harness compose only. */
        const val BINDING_NOTE =
            "parsed live from the inner compose — pinned by the attested action log and hash-checked on this device. the CPU's boot measurement alone does not cover this file."

        // MARK: Building the panel

        /**
         * The measured configuration for one toucher role, parsed from the
         * hash-verified inner compose. [yamlLink] (the compose YAML at the attested
         * commit) is attached to the engine's logging line so the reader can check
         * the flags themselves. null when the compose has no block matching the
         * role — the panel simply doesn't render rather than claiming anything.
         */
        fun forRole(role: PlaintextExposure.Role, innerComposeYaml: String, model: String? = null, yamlLink: RunLink? = null): MeasuredConfig? =
            forRoleMemo.get(listOf(role, innerComposeYaml, model, yamlLink)) {
                when (role) {
                    PlaintextExposure.Role.MODEL_SERVER -> engineConfig(innerComposeYaml, model, yamlLink)
                    PlaintextExposure.Role.E2EE_TERMINATOR -> proxyConfig(innerComposeYaml, model)
                }
            }
        /** By role, text, model and link ([TextMemo]): the snapshot builds each toucher's panel on every change of the session. */
        private val forRoleMemo = TextMemo<List<Any?>, MeasuredConfig?>()

        /**
         * Those of [services] that may answer for [model]: all but the ones that name another. When none names it, all of them: near.ai may
         * spell an id in another way. Never the first one: a service that only mentions an engine may stand before it.
         */
        private fun asked(services: List<ComposeFile.Service>, model: String?, name: (ComposeFile.Service) -> String?): List<ComposeFile.Service> {
            fun isAsked(s: ComposeFile.Service): Boolean? = if (s.start.isRead) name(s)?.equals(model, ignoreCase = true) else null
            return if (services.any { isAsked(it) == true }) services.filter { isAsked(it) != false } else services
        }

        /** One panel for several services: a property holds when it holds in each. */
        private fun together(panels: List<List<Line>>): MeasuredConfig? {
            val first = panels.firstOrNull() ?: return null
            return MeasuredConfig(first.mapIndexed { i, line -> panels.map { it[i] }.firstOrNull { it.state == Line.State.ATTENTION } ?: line })
        }

        /** sglang: request logging off, no crash/disk-dump flags, weights pinned. */
        fun engineConfig(innerComposeYaml: String, model: String? = null, yamlLink: RunLink? = null): MeasuredConfig? =
            together(asked(ComposeFile.of(innerComposeYaml)?.services.orEmpty().filter { it.isModelServer }, model, PlaintextExposure::servedModel).map { engineLines(it, yamlLink) })

        private fun engineLines(engine: ComposeFile.Service, yamlLink: RunLink?): List<Line> {
            val tokens = engine.flags
            val isRead = engine.start.isRead
            val lines = ArrayList<Line>()
            val links = listOfNotNull(yamlLink)
            /** Never "holds" of a command that isn't known whole. */
            fun open(id: String, title: String, what: String) = Line(id, Line.State.ATTENTION, title,
                "part of the launch command comes from a value this compose doesn't show — teemoon can't say $what.", if (id == "logging") links else emptyList())

            // Request logging. `--log-requests` must be matched as an exact flag —
            // `--log-requests-level` shares the prefix and means something else.
            val logRequestsOn = tokens.any { it == "--log-requests" || it.startsWith("--log-requests=") }
            val level = engine.flag("--log-requests-level")
            if (!isRead && !logRequestsOn && (level == null || level == "0")) {
                lines.add(open("logging", "request logging not known", "whether requests are logged"))
            } else if (!logRequestsOn && (level == null || level == "0")) {
                val evidence = if (level == "0") "`--log-requests` absent, `--log-requests-level 0` (the minimum)" else "`--log-requests` absent"
                lines.add(Line("logging", Line.State.HOLDS, "request logging off", "$evidence — $RECONFIGURE_QUALIFIER", links))
            } else {
                val found = listOfNotNull(if (logRequestsOn) "--log-requests" else null, level?.let { "--log-requests-level $it" }).joinToString(", ")
                lines.add(Line("logging", Line.State.ATTENTION, "request-logging flags present",
                    "the launch command carries `$found` — request logging is configured on.", links))
            }

            // Crash / disk dump flags — named literally when present.
            val dumpFlags = tokens.filter { t -> t.startsWith("--") && (t.lowercase().contains("dump") || t.lowercase().contains("crash")) }
            if (!isRead && dumpFlags.isEmpty()) {
                lines.add(open("dumps", "dump flags not known", "whether requests or crash state are written to disk"))
            } else if (dumpFlags.isEmpty()) {
                lines.add(Line("dumps", Line.State.HOLDS, "no crash or disk-dump flags",
                    "no launch flag writes requests or crash state to disk (`dump`/`crash` flags absent from the command)."))
            } else {
                lines.add(Line("dumps", Line.State.ATTENTION, "dump flags present", "the launch command carries `${dumpFlags.joinToString(" ")}`."))
            }

            // Weights pinned to an immutable revision.
            val rev = engine.flag("--revision")
            if (!isRead) {
                lines.add(open("revision", "weights pin not known", "which weights are loaded"))
            } else if (rev != null) {
                lines.add(Line("revision", Line.State.HOLDS, "weights pinned to an immutable revision",
                    "`--revision ${rev.take(12)}…` — the exact weight files are fixed; a swapped model is a different document hash."))
            } else {
                lines.add(Line("revision", Line.State.ATTENTION, "weights not revision-pinned",
                    "the launch command carries no `--revision` — the model path could serve moving weights."))
            }
            return lines
        }

        /** vllm-proxy-rs: OHTTP on — E2EE terminates here, by literal env. */
        fun proxyConfig(innerComposeYaml: String, model: String? = null): MeasuredConfig? =
            together(asked(ComposeFile.of(innerComposeYaml)?.services.orEmpty().filter { it.isTerminator }, model) { it.environment["MODEL_NAME"]?.text }.map(::proxyLines))

        private fun proxyLines(proxy: ComposeFile.Service): List<Line> {
            // as written: a default the operator can override is no literal
            val ohttp = proxy.environment["OHTTP_ENABLED"]?.raw
            val line = when {
                ohttp?.lowercase() == "true" -> Line("ohttp", Line.State.HOLDS, "end-to-end encryption terminates here",
                    "`OHTTP_ENABLED=true` is literal in this compose — your sealed request is decrypted only inside this service, next to the model.")
                ohttp != null -> Line("ohttp", Line.State.ATTENTION, "OHTTP not enabled",
                    "this block sets `OHTTP_ENABLED=$ohttp` — the E2EE terminator role isn't backed by this value.")
                // Terminator signal came from TLS_CERT only; say what's known.
                else -> Line("ohttp", Line.State.ATTENTION, "OHTTP flag not found",
                    "this block terminates TLS but sets no `OHTTP_ENABLED` — the E2EE claim rests on the key-binding check above, not this compose.")
            }
            return listOf(line)
        }

        // MARK: Group-level invariant — allowed_envs (outer measured compose)

        /**
         * Env names the operator can set without a new measurement, parsed from the
         * outer app_compose's `allowed_envs`. null when it has none — no claim then.
         */
        fun allowedEnvs(outerManifest: String): List<String>? {
            if (ComposeFile.refusal(outerManifest) != null) return null
            // A manifest is JSON and is read as dstack reads it. Never take its list from the text: another key can hold the first
            // "allowed_envs", and a name can be written with an escape (the iPhone's security review, 2026-12-23).
            val manifest = StrictJson.parse(outerManifest) as? JsonObject ?: return null
            return (manifest["allowed_envs"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }
        }

        /** The allowed envs that look like logging/debug switches — the invariant is that this comes back empty. */
        fun loggingSuspects(allowedEnvs: List<String>): List<String> = allowedEnvs.filter { name ->
            val u = name.uppercase()
            listOf("LOG", "DEBUG", "TRACE", "DUMP", "VERBOSE").any { u.contains(it) }
        }

        /**
         * The group-level caption for the model enclave: whether any operator-
         * settable env (no measurement change needed) is a logging/debug switch.
         * null when the outer manifest exposes no allowed_envs to check — teemoon
         * then makes no claim.
         */
        fun allowedEnvsCaption(outerManifest: String): String? = captionMemo.get(outerManifest) { allowedEnvsCaptionUncached(outerManifest) }
        private val captionMemo = TextMemo<String, String?>()

        private fun allowedEnvsCaptionUncached(outerManifest: String): String? {
            val envs = allowedEnvs(outerManifest) ?: return null
            val suspects = loggingSuspects(envs)
            if (suspects.isEmpty()) {
                return "none of the ${envs.size} operator-settable env vars (`allowed_envs`, outer measured compose) is a logging or debug switch — every log knob in the launch config is a literal the operator can't reach without a new measurement or a signed action-log trace." +
                    if (StartScript.runsIn(outerManifest)) " ${StartScriptCopy.NOT_COVERED}" else ""
            }
            return "operator-settable env vars include ${suspects.joinToString(", ") { "`$it`" }} — a logging/debug-shaped switch reachable without a measurement change."
        }

        // MARK: Egress (disclosed limit)

        /**
         * Whether the compose shows NO network-layer egress confinement: no
         * `internal: true` network anywhere in the document. true = the absence is
         * established (disclose it); false = some confinement is declared. This
         * derives a *disclosed limit*, not a finding — confinement of the
         * plaintext-handling containers rests on their audited code behavior.
         */
        fun lacksEgressConfinement(composeYaml: String): Boolean = ComposeFile.of(composeYaml)?.internalNetworks.isNullOrEmpty()
    }
}
