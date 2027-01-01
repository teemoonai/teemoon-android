// ports: teemoon/Confidential/PlaintextExposure.swift (iOS v1.3.2)
package ai.teemoon.confidential

import ai.teemoon.providers.NearAIModelCatalog

/**
 * Identifies which images in the model enclave's compose ever see the user's
 * message *decrypted* — the confidentiality question, distinct from the
 * integrity question (is all the code published) that provenance answers.
 *
 * There is no attested "sees plaintext" field, so this reads it off the
 * compose the model quote measured, using two grounded signals:
 *   • the E2EE / OHTTP terminator — the service that decrypts the request
 *     sealed to the model key, identified by `OHTTP_ENABLED` / `TLS_CERT_PATH`.
 *   • the model server — the service that runs the model over plaintext
 *     tokens, identified by the inference-engine launch command
 *     (`--model-path` / `launch_server`).
 * Everything else (gateway relay, ingress, telemetry sidecars) only ever
 * handles ciphertext or content-free metrics and is deliberately NOT named.
 *
 * Fail-soft: if the compose can't be parsed into these roles, callers fall
 * back to honest generic copy rather than naming the wrong images. Pure and
 * testable.
 */
data class PlaintextExposure(
    /** The images that ever see plaintext, terminator first. Empty when the compose didn't yield a confident answer. */
    val touchers: List<Toucher>,
    /**
     * Capability-based accessors from BOTH attested documents (the harness
     * carries most of them: deployer, watchdog, telemetry). Independent of
     * [touchers] — an image is never listed in both.
     */
    val accessors: List<Accessor> = emptyList(),
    /** False when a program that decrypts messages names an address that isn't read, or that is no service of the file: what is there sees them too, and is not among [touchers]. */
    val isWhole: Boolean = true,
) {
    enum class Role(
        val rawValue: String,
        /** Short human phrase for what this component does with plaintext. */
        val whatItDoes: String,
        /** Capsule label for the known-code list — working-as-intended, not a warning: these images seeing your message is the design. */
        val capsule: String,
    ) {
        E2EE_TERMINATOR("e2eeTerminator", "decrypts the request sealed to the model key", "decrypts your request"),
        MODEL_SERVER("modelServer", "runs the model over your plaintext tokens", "runs the model"),
    }

    /** [image] is the short image name, e.g. "vllm-proxy-rs". */
    data class Toucher(val image: String, val role: Role)

    /**
     * Plaintext access *by capability* rather than by role: images whose
     * attested privileges could reach the touchers' plaintext even though
     * they never handle the data path. The scope rule of the audits repo,
     * derived live from the same composes the hardware attests.
     */
    enum class Capability(val rawValue: String, val capsule: String, val whatItDoes: String) {
        /**
         * Control of the machine — a docker socket (any mount mode: the API is full-duplex over an :ro socket), its processes, any place of its
         * disk, `privileged`. Could read plaintext straight out of process memory. The words are DRAFT (2026-12-24: the machine's files).
         */
        PROCESS_ACCESS("processAccess", "can reach enclave processes",
            "holds privileges (the docker socket, the host’s files or processes, or leave to read other processes) that could reach plaintext in process memory — control-plane by design, and why it's in audit scope"),
        /**
         * dstack's socket, or tappd's, its older name: the hardware signs a proof over any data the caller chooses, and dstack hands out the keys it
         * derives for this enclave. With both, a program could vouch for a key that is not the model's. DRAFT words (2026-12-24).
         */
        PROOF_ACCESS("proofAccess", "can ask for hardware proofs",
            "holds dstack's socket — it can have the hardware sign a proof over data of its choice, and ask for this enclave's keys, which is why it's in audit scope"),
        /**
         * Elevated device privileges — `cap_add: SYS_ADMIN` on a GPU's service,
         * or the nvidia runtime with GPU device reservations (the dcgm-exporter
         * shape). Not on the data path and no container control, but real
         * kernel/device-level privilege inside the enclave — which is exactly
         * why it must carry a tag rather than read as "safe to ignore".
         */
        DEVICE_PRIVILEGE("devicePrivilege", "GPU-privileged",
            "runs with SYS_ADMIN and GPU device access to scrape hardware metrics — an elevated privilege, which is why it's in audit scope"),
        /** Container-log mounts — sees whatever the plaintext handlers choose to log (content-free at the audited flags). */
        LOG_ACCESS("logAccess", "reads container logs",
            "tails other containers' logs — sees whatever the plaintext handlers log (content-free at the attested flags)"),
    }

    /** [image] is the short image name, e.g. "compose-manager". */
    data class Accessor(val image: String, val capability: Capability)

    /**
     * The role of the named image, matched on the short image name — so
     * "nearaidev/vllm-proxy-rs@sha256:…" (a provenance ref) matches the toucher
     * "vllm-proxy-rs" (parsed from the compose). null = this image was not
     * identified as seeing plaintext.
     */
    fun role(forImage: String): Role? = touchers.firstOrNull { it.image == shortName(forImage) }?.role

    /** The capability of the named image, matched like [role]. null = no attested privilege that reaches plaintext (or unanalyzed). */
    fun capability(forImage: String): Capability? = accessors.firstOrNull { it.image == shortName(forImage) }?.capability

    /**
     * The one caption under the model-enclave group's image list. It states
     * the counterpart of the role tags *positively* when the toucher set is
     * known — and MUST flip to "nothing is tagged…" when it's empty.
     *
     * INVARIANT: absence-of-badge must never read as "safe". An untagged image
     * is only known-ciphertext-only when the analysis actually produced the
     * toucher set; an empty set is an analysis gap, not an all-clear.
     */
    val groupCaption: String
        get() = if (!isWhole) {
            // DRAFT (2026-12-24)
            "couldn't determine every image that sees your message — a program that decrypts it sends it to an address teemoon can't match to one of these images. an image without a tag may see it too: that's an analysis gap, not an all-clear."
        } else if (touchers.isEmpty()) {
            "nothing is tagged, which isn't an all-clear. teemoon couldn't tell from the attested compose which images see your plaintext."
        } else {
            "images without a tag only handle encrypted data or content-free telemetry, per the attested compose."
        }

    companion object {
        private fun shortName(name: String): String {
            var short = name.split('/').lastOrNull { it.isNotEmpty() } ?: name
            short = short.substringBefore('@')
            short = short.substringBefore(':')
            return short
        }

        /**
         * Analyzes plaintext exposure across the two attested documents.
         *
         * In production the engine and proxy live in the **inner** model-layer
         * compose (the YAML compose-manager fetches at the attested commit, whose
         * SHA256 matches the attested `file_sha256`) — the outer measured
         * `app_compose` is the management harness only and carries NO toucher
         * signals (verified live against glm-5-2.completions.near.ai,
         * 2026-07-18). So the inner document is authoritative when it yields an
         * answer; the outer manifest remains a fallback for older deployments
         * that inlined the engine services there.
         *
         * [isCut]: the inner text is what [scoped] left of a longer one. Other models' proxies stay in it and their engines are gone, so an address
         * may name nothing there; it was cut only because every address of the whole file named one of its services.
         */
        fun analyze(innerComposeYaml: String?, outerComposeYaml: String?, isCut: Boolean = false): PlaintextExposure =
            analyzeMemo.get(Triple(innerComposeYaml ?: "\u0000none", outerComposeYaml ?: "\u0000none", isCut)) { analyzeUncached(innerComposeYaml, outerComposeYaml, isCut) }

        /** The analysis by its two texts ([TextMemo]): the snapshot asks for it on every change of the session. */
        private val analyzeMemo = TextMemo<Triple<String, String, Boolean>, PlaintextExposure>()
        /** How many analyses ran (cache misses): the send-glide tests read it. */
        val analyses: Int get() = analyzeMemo.computed

        private fun analyzeUncached(innerComposeYaml: String?, outerComposeYaml: String?, isCut: Boolean): PlaintextExposure {
            // A file that isn't read ([ComposeFile.refusal]) leaves the whole answer open, the other file's half included: under a toucher set the
            // caption says every untagged image handles encrypted data only.
            if (listOfNotNull(innerComposeYaml, outerComposeYaml).any { ComposeFile.refusal(it) != null }) return PlaintextExposure(emptyList())
            // Capability accessors live mostly in the OUTER harness (deployer,
            // watchdog, telemetry), touchers in the inner stack — so accessors are
            // the union of BOTH documents, while touchers keep inner-first
            // precedence (the outer is a fallback for legacy inlined deployments).
            val accessors = ArrayList<Accessor>()
            val seen = HashSet<String>()
            for (doc in listOfNotNull(innerComposeYaml, outerComposeYaml)) {
                for (a in accessors(doc)) if (seen.add(a.image)) accessors.add(a)
            }
            fun without(touchers: List<Toucher>) = accessors.filter { acc -> touchers.none { it.image == acc.image } }
            if (innerComposeYaml != null) {
                val x = analyze(innerComposeYaml)
                if (x.touchers.isNotEmpty()) return PlaintextExposure(x.touchers, without(x.touchers), x.isWhole || isCut)
            }
            if (outerComposeYaml != null) {
                val x = analyze(outerComposeYaml)
                return PlaintextExposure(x.touchers, without(x.touchers), x.isWhole)
            }
            return PlaintextExposure(emptyList(), accessors)
        }

        /**
         * The images of one file whose attested privileges could reach plaintext: control of the machine, dstack's socket, elevated device
         * privileges, or container-log mounts. Empty for a file that isn't read.
         */
        fun accessors(rawYaml: String): List<Accessor> {
            val file = ComposeFile.of(rawYaml) ?: return emptyList()
            val capabilities = capabilities(file)
            return file.services.mapNotNull { s -> Accessor(shortImage(s) ?: return@mapNotNull null, capabilities[s.name] ?: return@mapNotNull null) }
            .distinctBy { it.image }
            // Severity order (process → proof → device → log), stable within each band.
            .sortedBy { it.capability.ordinal }
        }

        /** Each service's own privileges ([capability]), and what it shares with another. */
        internal fun capabilities(file: ComposeFile): Map<String, Capability> {
            val sharers = sharers(file)
            return file.services.mapNotNull { s -> (if (s.name in sharers) Capability.PROCESS_ACCESS else capability(s, file))?.let { s.name to it } }.toMap()
        }

        /**
         * The services that share a network, processes or memory (`network_mode`, `pid`, `ipc`) with another one or with the machine: each can listen to, read or stop the
         * others there, whichever of them named the other.
         */
        private fun sharers(file: ComposeFile): Set<String> {
            val out = HashSet<String>()
            for (s in file.services) for (mode in listOfNotNull(s.networkMode, s.pid, s.ipc).map { it.text ?: "host" }) {
                if (mode in setOf("", "bridge", "none", "default", "private", "shareable")) continue
                out += s.name
                val other = if (':' in mode) mode.substringAfter(':') else continue
                file.services.filter { it.name == other || it.containerName?.text == other }.mapTo(out) { it.name }
            }
            return out
        }

        /**
         * Severity-ordered: control of the machine subsumes the rest (compose-manager holds the docker socket, dstack's *and* SYS_ADMIN: it must
         * classify as process access, the strongest claim), and dstack's socket outranks device privilege and a log mount. A value that isn't known is
         * the strongest it can be.
         *  - control: the docker socket (any mode — the API is full-duplex over an :ro socket), the machine's process namespace or its devices, any place
         *    of its disk that has no reason to be left out ([PLACES]), `privileged`, SYS_ADMIN away from a GPU, or a right that reaches other
         *    processes, the kernel or the network ([REACHING]);
         *  - proof: dstack's socket;
         *  - device: `cap_add: SYS_ADMIN` or the nvidia runtime, with a GPU (the dcgm-exporter shape);
         *  - logs: the docker container-log directory or journald.
         */
        internal fun capability(s: ComposeFile.Service, file: ComposeFile): Capability? {
            val places = file.machinePlaces(s).map(::place)
            val hasGpu = s.runtime?.let { it.text ?: "nvidia" } == "nvidia"
            return when {
                s.says("docker.sock") || s.pid?.let { it.text ?: "host" } == "host" || Capability.PROCESS_ACCESS in places || s.isPrivileged || s.capabilities.any(::reaches) || s.devices.any(::mayBeADisk) ||
                    s.says("sys_admin") && !hasGpu -> Capability.PROCESS_ACCESS
                s.says("dstack.sock", "tappd.sock") || Capability.PROOF_ACCESS in places -> Capability.PROOF_ACCESS
                s.says("sys_admin") || hasGpu && s.hasDevices -> Capability.DEVICE_PRIVILEGE
                s.says("/var/lib/docker/containers", "/run/log/journal") || Capability.LOG_ACCESS in places -> Capability.LOG_ACCESS
                else -> null
            }
        }

        /** Read other processes, load a kernel module, open any file; run a program in the kernel, watch it, reach its ports, or change the network. */
        private val REACHING = setOf(null, "ALL", "SYS_PTRACE", "SYS_MODULE", "DAC_READ_SEARCH", "BPF", "PERFMON", "SYS_RAWIO", "NET_ADMIN")
        private fun reaches(capability: Said) = capability.text?.uppercase()?.removePrefix("CAP_") in REACHING

        /** Every device of the machine but those a GPU, an attestation or a private mount needs. */
        private fun mayBeADisk(device: Said): Boolean {
            val text = device.text ?: return true
            if (!text.startsWith("/")) return '=' !in text   // `nvidia.com/gpu=all`
            val name = text.substringBefore(':').drop("/dev/".length)
            return !text.startsWith("/dev/") || ".." in name || listOf("nvidia", "dri/", "kfd", "infiniband/", "tdx_guest", "tdx-guest", "sev-guest", "fuse", "net/tun").none(name::startsWith)
        }

        /**
         * The places of the machine that are less than control of it, each with what holding it is. Any other place is control, whatever it is called: the
         * list of dangerous ones could never be whole (`/run/containerd`, `/etc`, `/root`, `/usr/bin`, `/lib/modules`, `/boot`, `/var/lib/kubelet`, `/mnt`).
         */
        private val PLACES: Map<List<String>, Capability> = mapOf(
            // what the containers print, and no other file of theirs
            "var/lib/docker/containers" to Capability.LOG_ACCESS,
            // the same for the machine's journal
            "run/log/journal" to Capability.LOG_ACCESS, "var/log/journal" to Capability.LOG_ACCESS,
            // dstack's socket, which has a tag of its own
            "var/run/dstack.sock" to Capability.PROOF_ACCESS, "run/dstack.sock" to Capability.PROOF_ACCESS, "var/run/tappd.sock" to Capability.PROOF_ACCESS, "run/tappd.sock" to Capability.PROOF_ACCESS,
            // near.ai's folder for that socket passed on: a program of its own puts it there and nothing else
            "var/run/sage-dstack" to Capability.PROOF_ACCESS,
        ).mapKeys { it.key.split('/') }

        /** What holding [source], a place of the machine, is. One that isn't known, or that isn't written from the root, may be any. */
        private fun place(source: Said): Capability {
            val text = source.text?.takeIf { it.startsWith("/") } ?: return Capability.PROCESS_ACCESS
            val at = ArrayList<String>()
            for (step in text.split('/')) if (step == "..") at.removeLastOrNull() else if (step.isNotEmpty() && step != ".") at += step
            return PLACES.entries.firstOrNull { at.take(it.key.size) == it.key }?.value ?: Capability.PROCESS_ACCESS
        }

        /** Whether it could see another model's messages: it ends the encryption, or holds more than the GPU every engine has. */
        private fun reachesOthers(s: ComposeFile.Service, file: ComposeFile) = s.isTerminator || s.says("sys_admin") || capability(s, file).let { it != null && it != Capability.DEVICE_PRIVILEGE }

        /** The services of one file that see plaintext. An empty set (not a guess) for a file that isn't read. */
        fun analyze(modelComposeYaml: String): PlaintextExposure {
            val file = ComposeFile.of(modelComposeYaml) ?: return PlaintextExposure(emptyList())
            val services = file.services
            // The terminators name the containers they hand decrypted plaintext to.
            // That is a stronger signal than matching engine image names, and it is
            // the only one that catches an engine which is neither vLLM nor sglang:
            // production `small-models.yaml` runs `model-privacy-filter`, an
            // in-enclave build `FROM pytorch/pytorch:…` serving `openai/privacy-filter`
            // over a FastAPI server, with no engine image name and no otel labels.
            // Every image-shaped heuristic missed it, so it rendered untagged — under
            // a group caption that says untagged images only handle encrypted data.
            val backends = backends(file)
            // Replicas (r1/r2 of the same model image) collapse.
            val found = services.mapNotNull { s ->
                val role = when {
                    s.isTerminator -> Role.E2EE_TERMINATOR
                    // a terminator's URL may name the service or its container
                    s.isModelServer || s in backends -> Role.MODEL_SERVER
                    else -> return@mapNotNull null
                }
                Toucher(shortImage(s) ?: return@mapNotNull null, role)
            }.distinct()
            // Terminator before model server, for a natural read.
            return PlaintextExposure(found.sortedBy { if (it.role == Role.E2EE_TERMINATOR) 0 else 1 }, isWhole = backends.isWhole)
        }

        /** The services the terminators hand messages to; [isWhole]: every address was read, and is one of the file's. */
        private class Backends(private val services: Set<ComposeFile.Service>, val isWhole: Boolean) {
            operator fun contains(s: ComposeFile.Service): Boolean = s in services
        }
        private fun backends(file: ComposeFile): Backends {
            val found = file.services.filter { it.isTerminator }.flatMap { s -> backendHosts(s).map { host -> host?.let { answering(it, s, file) } ?: Backends(emptySet(), false) } }
            return Backends(file.services.filterTo(HashSet()) { s -> found.any { s in it } }, found.all { it.isWhole })
        }

        /**
         * Who answers [asker] at [host], as Docker has it: its own list of addresses first (`extra_hosts`), then itself and what shares its network (a loopback address), then the
         * services with that name, `container_name`, `hostname` or alias, or linked under it. More than one may answer; all of them count. Not whole when none does, or when one the
         * file doesn't show may.
         */
        private fun answering(host: String, asker: ComposeFile.Service, file: ComposeFile): Backends {
            fun isHost(name: Said) = name.text?.equals(host, ignoreCase = true) ?: true
            fun names(s: ComposeFile.Service) = listOfNotNull(Said(s.name, s.name), s.containerName, s.hostname) + s.networks.values.flatten()
            val home = file.networkOf(asker)
            val shared = Backends(file.services.filterTo(HashSet()) { it !== asker && home != null && file.networkOf(it) === home }, home != null && file.services.none { it.networkMode?.text == null && it.networkMode != null })
            val askers = setOfNotNull(asker, home)
            val named = file.services.filterTo(HashSet()) { s -> names(s).any { it.text != null && isHost(it) } }
            val addresses = askers.flatMap { it.hosts }.filter { it.name.equals(host, ignoreCase = true) }.map { it.address.text }
            if (addresses.isNotEmpty()) return when {
                addresses.all { it != null && ChatPath.isLoopback(it) } -> shared
                // the machine's own network, where near.ai's engines of that name listen
                addresses.all { it == "host-gateway" } && named.isNotEmpty() && named.all { it.networkMode?.text == "host" } -> Backends(named, true)
                else -> Backends(named, false)
            }
            if (ChatPath.isLoopback(host)) return shared
            val links = askers.flatMap { it.links }.map { link -> link.text?.split(':', limit = 2) }
            val linked = links.filter { it != null && it.last().equals(host, ignoreCase = true) }.map { link -> file.services.filter { it.name == link!![0] || it.containerName?.text == link[0] } }
            return Backends(named + linked.flatten(), home != null && named.size + linked.size > 0 && linked.none { it.isEmpty() } && null !in links && file.services.none { s -> names(s).any { it.text == null } })
        }

        // MARK: What a service is

        /** The short name of the image it runs: "…/vllm-proxy-rs@sha256:…" → "vllm-proxy-rs"; "glm51-sgl-awq-tp4-patched:local" → same, tag dropped. */
        internal fun shortImage(s: ComposeFile.Service): String? = s.image?.text?.let(::shortName)

        /**
         * Every container a terminator forwards decrypted requests to, from its `VLLM_BASE_URL` / `VLLM_BACKEND_URLS` (comma-separated
         * `http://<service>:<port>`). This is the data path stated by the component that holds the plaintext. A null is one that isn't read.
         */
        private fun backendHosts(s: ComposeFile.Service): List<String?> = listOf("VLLM_BASE_URL", "VLLM_BACKEND_URLS").filter { it in s.environment }
            .flatMap { s.environment[it]?.text?.split(',') ?: listOf(null) }
            .map { url -> url?.trim(' ', '"', '\'')?.let { ChatPath.host(if ("://" in it) it else "http://$it") } } + if (s.hasEnvFile) listOf(null) else emptyList()

        /**
         * The model id a service serves, for cutting a COMBINED node's file. Priority: `--served-model-name`, then `--model-path` (weights
         * repo; its vendor matches the served id), then the `nearai.otel.model` label (servers whose model is a bare positional, e.g. gpt-oss).
         */
        internal fun servedModel(s: ComposeFile.Service): String? = s.flag("--served-model-name") ?: s.flag("--model-path") ?: s.labels["nearai.otel.model"]?.text

        /** Whether it says it serves [model]: under any of its names (a server may have several, and one per adapter: `--lora-paths name=place`), or by its label. */
        private fun serves(s: ComposeFile.Service, model: String): Boolean =
            s.flags.any { it.substringBefore('=').equals(model, ignoreCase = true) } || servedModel(s).equals(model, ignoreCase = true)

        /**
         * A COMBINED multi-model node's file cut to the REQUESTED model: without the inference servers of OTHER vendors' models. Left standing:
         * the requested model's server plus ALL shared infrastructure (E2EE proxy, compose-manager, telemetry, mesh). So the plaintext tiers and
         * the image list reflect only the model you're talking to — the co-located servers never receive your plaintext (the proxy routes by
         * `model`). A server that could see more than its own model's messages stays, whatever model it names ([reachesOthers]). What stays is whole: a merge is written out in the service that has it. Returned unchanged: a single-model file, a null
         * request, and a file that isn't read, so that whoever reads it next sees that it isn't. Nothing is taken out either unless a server that stays says it
         * serves the requested model: its own engine could be the one under a name the vendor table doesn't know. Nor when an address of a proxy isn't read or names no service: any
         * server could be behind it.
         */
        fun scoped(rawYaml: String, toModel: String?): String {
            val requested = toModel?.takeIf { it.isNotEmpty() } ?: return rawYaml
            val file = ComposeFile.of(rawYaml) ?: return rawYaml
            fun isOthers(s: ComposeFile.Service) = s.isModelServer && !reachesOthers(s, file) && servedModel(s)?.let { NearAIModelCatalog.differentVendor(it, requested) } == true
            val backends = backends(file)
            if (!backends.isWhole || file.services.none(::isOthers) || file.services.none { !isOthers(it) && (it.isModelServer || it in backends) && serves(it, requested) }) return rawYaml
            return file.text { !isOthers(it) }.takeIf { ComposeFile.refusal(it) == null } ?: rawYaml
        }
    }
}
