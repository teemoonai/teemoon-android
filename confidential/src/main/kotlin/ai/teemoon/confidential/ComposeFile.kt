// written beside iOS's teemoon/Confidential/ComposeFile.swift (1.2.2): the same refusals and the same answers
package ai.teemoon.confidential

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * What teemoon asks of a Compose file, from its one tree ([ComposeTree]): every reader asks here, none reads the text. A form that isn't
 * read refuses the file, and a refused file is no evidence for anything: its images don't verify ([ProvenanceService.verifyManifests]) and
 * nothing is tagged, or left untagged, from it. A missing value would say "there is none".
 */

/** A text as Docker Compose hands it on. [text] is null when it depends on a variable the file doesn't fill in, or on how Docker writes a number. */
internal class Said(val raw: String, val text: String?) {
    companion object {
        private val VARIABLE = Regex("""\$(?:\$|\{[A-Za-z_][A-Za-z0-9_]*:-([^\\\n\{\}$]*)\})?""")

        /**
         * Compose's interpolation: `$$`, and `${NAME:-text}` with a text that has no variable, brace or backslash in it. With any other
         * variable the whole value is unknown.
         */
        fun of(raw: String): Said {
            var isKnown = true
            val text = VARIABLE.replace(raw) { found ->
                if (found.value == "$") isKnown = false
                if (found.value == "$$") "$" else found.groupValues[1]
            }
            return Said(raw, text.takeIf { isKnown })
        }
    }
}

internal class ComposeFile private constructor(
    private val top: Map<String, ComposeValue>,
    val services: List<Service>,
    /** The text of each config that is written in the file. */
    val configs: Map<String, Said>,
    /** The networks without a way out. */
    val internalNetworks: Set<String>,
    /** The named volumes, configs and secrets that are a place of the machine, and which; an unknown text for a volume whose place the file doesn't say. */
    private val places: Map<String, Said>,
) {
    /** [isBind]: the source is a place of the machine, not a volume's name. */
    class Mount(val source: Said?, val target: Said, val isBind: Boolean = false)
    class Host(val name: String, val address: Said)

    /** What the services say, and the configs they are given. Without the image of a service that is built here: Docker runs the build, whatever digest stands beside it. */
    val texts: List<String> get() = services.flatMap { if (it.isBuilt) it.texts(it.keys - "image") else it.texts } + configs.values.map { it.raw }

    /** Every place of the machine [service] is given: its binds, and what its volumes, configs and secrets are made of. */
    fun machinePlaces(service: Service): List<Said> = service.volumes.mapNotNull { if (it.isBind) it.source ?: UNKNOWN else named(it, "volume") } +
        service.configs.mapNotNull { named(it, "config") } + service.secrets.mapNotNull { named(it, "secret") }
    private fun named(mount: Mount, kind: String): Said? = mount.source?.let { places["$kind ${it.text ?: return it}"] }

    /** The service whose network [service] is on: itself, or the one it joins (`network_mode: service:…`). Null on the machine's network, on one of a container outside the file, and when it isn't known. */
    fun networkOf(service: Service): Service? {
        var at = service
        repeat(services.size + 1) {
            val mode = at.networkMode?.let { it.text ?: return null } ?: return at
            if (mode == "host") return null
            if (!mode.startsWith("service:") && !mode.startsWith("container:")) return at
            val other = mode.substringAfter(':')
            at = services.firstOrNull { if (mode.startsWith("service:")) it.name == other else it.containerName?.text == other } ?: return null
        }
        return null
    }

    fun service(name: String): Service? = services.firstOrNull { it.name == name }

    /** The text of the same file with some of its services only. Nothing merges any more, so what stays is whole. */
    fun text(keeps: (Service) -> Boolean): String {
        val kept = services.filter(keeps).associate { it.name to ComposeValue.Keys(it.keys) }
        return ComposeTree.write(top.filterKeys { !it.startsWith("x-") } + ("services" to ComposeValue.Keys(kept)))
    }

    class Service internal constructor(val name: String, val keys: Map<String, ComposeValue>) {
        /** A null is a key that isn't there. */
        private fun given(key: String): ComposeValue? = keys[key]?.takeUnless { it.isNull }
        private fun said(key: String): Said? = given(key)?.let { said(it, key) }
        private fun list(key: String): List<Said> = items(given(key), key).map { said(it, key) }

        init {
            for (key in keys.keys) if (key in REFUSED_KEYS) throw Unread("a key that isn't read: $key")
        }

        val image = said("image")
        val pullPolicy = said("pull_policy")
        val containerName = said("container_name")
        val hostname = said("hostname")
        val networkMode = said("network_mode")
        val pid = said("pid")
        val ipc = said("ipc")
        val runtime = said("runtime")
        val isBuilt = given("build") != null
        val dockerfile: Said? = (given("build") as? ComposeValue.Keys)?.map?.get("dockerfile_inline")?.let { said(it, "a dockerfile") }

        /** Null when the service doesn't say one. */
        val command: List<Said>? = given("command")?.let(::words)
        val entrypoint: List<Said>? = given("entrypoint")?.let(::words)

        /** In the order of the file; a null value is one Compose takes from where it runs. */
        val environment: Map<String, Said?> = variables(given("environment"), "a variable")
        val labels: Map<String, Said?> = variables(given("labels"), "a label")
        val hasPorts = items(given("ports"), "ports").isNotEmpty()
        val hasEnvFile = given("env_file") != null
        val isPrivileged = isTrue(keys["privileged"], "privileged")
        /** The machine's devices it is given by name. */
        val devices: List<Said> = items(given("devices"), "devices").map { item -> said((item as? ComposeValue.Keys)?.map?.get("source") ?: item, "devices") }
        val hasDevices: Boolean
        val volumes: List<Mount> = items(given("volumes"), "volumes").map(::volume).also(::refuseTwice)
        val configs: List<Mount> = mounts(given("configs"), "configs", "/")
        val secrets: List<Mount> = mounts(given("secrets"), "secrets", "/run/secrets/")
        val tmpfs: List<Said> = if (given("tmpfs") is ComposeValue.Scalar) listOfNotNull(said("tmpfs")) else list("tmpfs")
        val links: List<Said> = list("links") + list("external_links")
        val capabilities: List<Said> = list("cap_add")
        val hosts: List<Host> = hosts(given("extra_hosts"))

        /** Each network with the service's other names on it. */
        val networks: Map<String, List<Said>> = when (val value = given("networks")) {
            null -> emptyMap()
            is ComposeValue.Items -> value.list.associate { (said(it, "networks").text ?: throw Unread("a network's name")) to emptyList() }
            is ComposeValue.Keys -> value.map.mapValues { (_, network) ->
                if (network.isNull) return@mapValues emptyList()
                items(keys(network, "a network")["aliases"]?.takeUnless { it.isNull }, "aliases").map { said(it, "aliases") }
            }
            is ComposeValue.Scalar -> throw Unread("networks in a form that isn't read")
        }

        init {
            var reserved = given("deploy")
            for (key in listOf("resources", "reservations", "devices")) reserved = reserved?.let { keys(it, "deploy")[key] }?.takeUnless { it.isNull }
            hasDevices = devices.isNotEmpty() || items(reserved, "devices").isNotEmpty()
            // the one near.ai uses takes a right away; every other one gives one
            if (list("security_opt").any { it.text != "no-new-privileges:true" && it.text != "no-new-privileges" }) throw Unread("a security option that isn't read")
        }

        /** Everything the service says, a variable's default in place. */
        val texts: List<String> = texts(keys)
        internal fun texts(keys: Map<String, ComposeValue>) = keys.flatMap { (key, value) -> listOf(key) + value.texts.map { Said.of(it).text ?: it } }

        /** What the program is started with, the entrypoint's words first. */
        class Start(
            /** The words, a shell's script cut into its pieces. */
            val flags: List<String>,
            val line: String,
            /** False when a value in it isn't known: [flags] then may name a model, and say nothing of what isn't there. */
            val isRead: Boolean,
        )

        /**
         * A word is a word, never cut at a space in it; only the script a shell is given is, with the service's own variables filled in as the
         * shell does. Any other `$` in a script, or a backquote, is a value nobody can read here.
         */
        val start: Start = run {
            val flags = ArrayList<String>()
            val line = ArrayList<String>()
            var isRead = true
            var shell = Shell.NONE
            for (word in entrypoint.orEmpty() + command.orEmpty()) {
                val text = word.text
                if (text == null || shell == Shell.SCRIPT) {
                    val said = if (text == null) word.raw else expanded(text) { isRead = false }
                    if (text == null) isRead = false
                    flags += pieces(said)
                    line += said
                    if (shell == Shell.SCRIPT) shell = Shell.NONE
                    continue
                }
                flags += text
                line += text
                shell = when {
                    text.split('/').lastOrNull { it.isNotEmpty() } in SHELLS || shell == Shell.ARGUMENT -> Shell.OPTIONS
                    shell != Shell.OPTIONS || text.startsWith("--") -> shell
                    !text.startsWith("-") -> Shell.NONE
                    // `-lc`, `-o pipefail`, `-euo pipefail -c`
                    'c' in text -> Shell.SCRIPT
                    text.endsWith("o") -> Shell.ARGUMENT
                    else -> shell
                }
            }
            Start(flags, line.joinToString(" "), isRead)
        }
        val flags: List<String> get() = start.flags
        val commandLine: String get() = start.line

        /** [script] as the shell runs it, as far as the file says; [unread]: a value in it isn't known. */
        private fun expanded(script: String, unread: () -> Unit): String {
            if ('`' in script) unread()
            return SHELL_VARIABLE.replace(script) { found -> environment[found.groupValues[1] + found.groupValues[2]]?.text ?: found.value.also { unread() } }
        }

        private val lowercased = (texts + commandLine).joinToString("\n").lowercase()

        /** Whether the service says one of [needles] anywhere, in lower case. */
        fun says(vararg needles: String): Boolean = needles.any { it in lowercased }

        /** Decrypts what the app sealed: it terminates OHTTP, or TLS with a certificate of its own. */
        val isTerminator: Boolean = says("ohttp_enabled", "tls_cert")

        /**
         * An inference engine, by its launch command or its image. SGLang runs as `launch_server` or `sglang serve … --model-path …`; vLLM as
         * `vllm serve <repo>` or as a bare positional under the `vllm/vllm-openai` entrypoint, without `--model-path`.
         */
        val isModelServer: Boolean = says("launch_server", "--model-path", "vllm serve", "vllm/vllm-openai", "lmsysorg/sglang")

        /** The value behind [flag], as `--flag value` or `--flag=value`. */
        fun flag(flag: String): String? = flag(flag, flags)
    }

    companion object {
        private val TOP_KEYS = setOf("version", "name", "services", "networks", "volumes", "configs", "secrets")

        /** They bring another file's keys, start another program, change a service after it was read, or let it at the machine in a way no near.ai file has used (`cgroup`, `userns_mode`, `device_cgroup_rules`). */
        private val REFUSED_KEYS = setOf(
            "extends", "volumes_from", "develop", "pre_start", "post_start", "pre_stop", "provider", "use_api_socket", "models", "gpus", "credential_spec",
            "cgroup", "userns_mode", "device_cgroup_rules",
        )

        private const val MAX_SERVICES = 256

        /** Where the walk over a command's words stands: behind a shell, its options, an option's own word, and then the script. */
        private enum class Shell { NONE, OPTIONS, ARGUMENT, SCRIPT }
        private val SHELLS = setOf("sh", "bash", "ash", "dash", "zsh")
        private val SHELL_VARIABLE = Regex("""\$(?:([A-Za-z_][A-Za-z0-9_]*)|\{([A-Za-z_][A-Za-z0-9_]*)\})?""")
        private fun pieces(script: String): List<String> =
            script.split { it.isWhitespace() || it in ";&|()<>" }.map { it.trim('"', '\'') }.filter { it.isNotEmpty() }
        private inline fun String.split(isEnd: (Char) -> Boolean): List<String> {
            val out = ArrayList<String>()
            var from = 0
            for (i in indices) if (isEnd(this[i])) { out += substring(from, i); from = i + 1 }
            return out + substring(from)
        }

        /** [manifest], a Compose text or the dstack manifest that carries one; null when it isn't read ([refusal]). */
        fun of(manifest: String): ComposeFile? = memo.get(manifest) { read(manifest) } as? ComposeFile

        /** Why [manifest] isn't read; null when it is. */
        fun refusal(manifest: String): String? = memo.get(manifest) { read(manifest) } as? String

        /** A file or the reason there is none, by text: the trust screen asks on every change of the session. */
        private val memo = TextMemo<String, Any>()
        private fun read(manifest: String): Any = try { opened(manifest) } catch (e: Unread) { e.why }

        /** Whether [text] begins as a JSON object: such a text is dstack's manifest or a Compose file written as JSON, opened as strict JSON or not at all ([StrictJson]). */
        private fun isJson(text: String) = text.trimStart(' ', '\t', '\r', '\n').startsWith("{")
        /** The dstack manifest that names a Compose text; null for a Compose text itself, and for one that isn't read. */
        fun carrier(manifest: String): JsonObject? = if (isJson(manifest)) (StrictJson.parse(manifest) as? JsonObject)?.takeIf { "docker_compose_file" in it } else null
        private fun text(carrier: JsonObject): String? = (carrier["docker_compose_file"] as? JsonPrimitive)?.takeIf { it.isString }?.content

        /** With teemoon's own rules: Docker Compose runs the file, and every service names the image it runs. */
        private fun opened(manifest: String): ComposeFile {
            if (isJson(manifest) && StrictJson.parse(manifest) == null) throw Unread("a manifest that isn't plain JSON")
            val carrier = carrier(manifest)?.takeIf { text(it) != null }
            if (carrier != null) {
                val runner = carrier["runner"]
                if (runner != null && (runner as? JsonPrimitive)?.takeIf { it.isString }?.content != "docker-compose") throw Unread("a manifest that Docker Compose doesn't run")
                // this file's own reader takes one at a text's start; Docker is handed the text as it is
                if ('\uFEFF' in text(carrier).orEmpty()) throw Unread("a byte order mark inside the text")
            }
            val file = parse(carrier?.let(::text) ?: manifest)
            if (file.services.size > MAX_SERVICES) throw Unread("more services than teemoon reads")
            val built = file.services.filter { it.isBuilt }.mapNotNull { it.image?.text }.toSet()
            for (service in file.services) {
                val said = service.image ?: throw Unread(if (service.isBuilt) "a service that is built here and has no name for its image: ${service.name}" else "a service with no image: ${service.name}")
                val image = said.text?.takeIf { it.isNotEmpty() && it.none { c -> c in " \n\"'" } } ?: throw Unread("an image in a form that isn't read: ${service.name}")
                // "Built here" is said of the build's name: Docker must not fetch that name from a registry instead.
                val pull = service.pullPolicy?.let { it.text ?: "?" }
                if (if (service.isBuilt) pull !in setOf(null, "never", "build") else image in built && pull != "never") throw Unread("an image that is built here and may be pulled: ${service.name}")
            }
            return file
        }

        fun parse(content: String): ComposeFile {
            val top = ComposeTree.read(content)
            for (name in top.keys) if (name !in TOP_KEYS && !name.startsWith("x-")) throw Unread("a key of the file that isn't read: $name")
            val all = top["services"] ?: throw Unread("no services")
            val named = (all as? ComposeValue.Keys)?.map ?: throw Unread("services is not a mapping")
            val services = named.map { (name, value) -> Service(name, (value as? ComposeValue.Keys)?.map ?: throw Unread("a service that is no mapping")) }
            fun each(key: String, what: String): Map<String, Map<String, ComposeValue>> {
                val value = top[key]?.takeUnless { it.isNull } ?: return emptyMap()
                return keys(value, key).filterValues { !it.isNull }.mapValues { keys(it.value, what) }
            }
            val configs = LinkedHashMap<String, Said>()
            for ((name, keys) in each("configs", "a config")) keys["content"]?.let { configs[name] = said(it, "a config's content") }
            val internal = each("networks", "a network").filterValues { isTrue(it["internal"], "a network's internal") }.keys
            val places = HashMap<String, Said>()
            for ((kind, all) in listOf("config" to each("configs", "a config"), "secret" to each("secrets", "a secret")))
                for ((name, keys) in all) keys["file"]?.takeUnless { it.isNull }?.let { places["$kind $name"] = said(it, "a $kind's file") }
            for ((name, keys) in each("volumes", "a volume")) placeOf(keys)?.let { places["volume $name"] = it }
            return ComposeFile(top, services, configs, internal, places)
        }

        private val UNKNOWN = Said("", null)

        /** The place a named volume is, when it is no volume of Docker's own: null for one that Docker keeps, and for a `tmpfs` one, which is memory. */
        private fun placeOf(volume: Map<String, ComposeValue>): Said? {
            fun given(keys: Map<String, ComposeValue>, name: String) = keys[name]?.takeUnless { it.isNull }?.let { said(it, "a volume") }
            val driver = given(volume, "driver")
            if (driver != null && driver.text != "local") return UNKNOWN
            val options = volume["driver_opts"]?.takeUnless { it.isNull }?.let { keys(it, "a volume") }.orEmpty()
            if (options.isEmpty()) return null
            val device = given(options, "device")
            // with `bind` among the options the kernel doesn't look at the type
            val isBind = given(options, "o").let { it != null && it.text?.contains("bind") != false }
            if (given(options, "type")?.text == "tmpfs" && !isBind && device?.text?.startsWith("/") == false) return null
            return device?.takeIf { it.text?.startsWith("/") == true } ?: UNKNOWN
        }

        internal fun flag(flag: String, flags: List<String>): String? {
            for ((i, f) in flags.withIndex()) {
                if (f == flag) return flags.getOrNull(i + 1)
                if (f.startsWith("$flag=")) return f.substring(flag.length + 1)
            }
            return null
        }

        // MARK: forms

        private fun keys(value: ComposeValue, what: String) = (value as? ComposeValue.Keys)?.map ?: throw Unread("$what in a form that isn't read")

        private fun items(value: ComposeValue?, what: String): List<ComposeValue> =
            if (value == null) emptyList() else (value as? ComposeValue.Items)?.list ?: throw Unread("$what in a form that isn't read")

        /** A string. A plain number or boolean is one more way to write a string where Docker takes it for one: refused. */
        private fun said(value: ComposeValue, what: String): Said {
            if (value !is ComposeValue.Scalar || !value.isString) throw Unread("$what in a form that isn't read")
            return Said.of(value.text)
        }

        private fun isTrue(value: ComposeValue?, what: String): Boolean {
            if (value == null || value.isNull) return false
            return when ((value as? ComposeValue.Scalar)?.text) {
                "true", "True", "TRUE" -> true
                "false", "False", "FALSE" -> false
                else -> throw Unread("$what in a form that isn't read")
            }
        }

        /** `environment` and `labels`, a mapping or a list; Docker takes the last of a name written twice. */
        private fun variables(value: ComposeValue?, what: String): Map<String, Said?> {
            val out = LinkedHashMap<String, Said?>()
            when (value) {
                null -> {}
                is ComposeValue.Keys -> for ((name, one) in value.map) out[name] = variable(one, what)
                is ComposeValue.Items -> for (item in value.list) {
                    if (item !is ComposeValue.Scalar || !item.isString) throw Unread("$what in a form that isn't read")
                    val name = item.text.substringBefore('=')
                    out.remove(name)
                    out[name] = if (name.length == item.text.length) null else Said.of(item.text.substring(name.length + 1))
                }
                is ComposeValue.Scalar -> throw Unread("$what in a form that isn't read")
            }
            if (out.keys.any { '$' in it }) throw Unread("a variable's name")
            return out
        }

        private fun variable(value: ComposeValue, what: String): Said? {
            if (value !is ComposeValue.Scalar) throw Unread("$what in a form that isn't read")
            if (value.isString) return Said.of(value.text)
            if (value.isNull) return null
            val text = value.text
            val isNumber = text.length <= 9 && text.all { it in '0'..'9' } && (text == "0" || text[0] != '0')
            // Docker writes any other number, boolean or date again in its own way: `1.0` is "1", `0x10` is "16".
            return Said(text, text.takeIf { isNumber || it == "true" || it == "false" })
        }

        /** `command` and `entrypoint`: a list, or one text that Compose splits: quotes and backslashes as in a shell, and nothing else of a shell's. */
        private fun words(value: ComposeValue): List<Said> {
            if (value is ComposeValue.Items) return value.list.map { said(it, "a command") }
            val whole = said(value, "a command")
            return split(whole.text ?: return listOf(whole)).map { Said(it, it) }
        }

        private fun split(text: String): List<String> {
            val out = ArrayList<String>()
            val word = StringBuilder()
            var began = false
            var quote: Char? = null
            var i = 0
            while (i < text.length) {
                val c = text[i++]
                when {
                    c == '\\' && quote != '\'' -> {
                        word.append(text.getOrNull(i++) ?: throw Unread("a command's end"))
                        began = true
                    }
                    quote != null -> if (c == quote) { quote = null; began = true } else word.append(c)
                    c == '"' || c == '\'' -> { quote = c; began = true }
                    c in " \n\r\t" -> if (began || word.isNotEmpty()) { out.add(word.toString()); word.clear(); began = false }
                    c in "`$();<>|&" -> throw Unread("a command that Compose may split another way")
                    else -> word.append(c)
                }
            }
            if (quote != null) throw Unread("a command's quote")
            if (began || word.isNotEmpty()) out.add(word.toString())
            return out
        }

        /** A place in a container: written out from its root, without a step back. */
        private fun place(target: Said): Said {
            val text = target.text ?: return target
            val path = text.trimEnd('/').ifEmpty { text.take(1) }
            if (!path.startsWith("/") || path != "/" && path.split("/").drop(1).any { it in setOf("", ".", "..") }) throw Unread("a place")
            return Said(target.raw, path)
        }

        private fun volume(value: ComposeValue): Mount {
            if (value is ComposeValue.Keys) {
                val target = value.map["target"] ?: throw Unread("a volume in a form that isn't read")
                val type = value.map["type"]?.takeUnless { it.isNull }?.let { said(it, "a volume").text ?: "?" }
                val source = value.map["source"]?.let { said(it, "a volume") }
                // a volume and memory are Docker's; without a word for it, as the short form tells them apart
                return Mount(source, place(said(target, "a volume")), if (type == null) source != null && isPlace(source.text) else type !in setOf("volume", "tmpfs"))
            }
            val whole = said(value, "a volume")
            val parts = (whole.text ?: return Mount(whole, whole, true)).split(":")
            // `C:\x` is one part to Docker, and `é:/x` too: a source of exactly one letter, of any script, is a drive's. Which characters beyond ASCII are letters
            // is a table's to say, so one of those is refused whatever it is
            fun isDrive(text: String) = text.codePointCount(0, text.length) == 1 && (text[0] > '\u007F' || text[0] in 'a'..'z' || text[0] in 'A'..'Z')
            if (parts.size > 3 || "" in parts || parts.size > 1 && isDrive(parts[0])) {
                throw Unread("a volume in a form that isn't read")
            }
            fun known(text: String) = Said(text, text)
            return if (parts.size == 1) Mount(null, place(known(parts[0]))) else Mount(known(parts[0]), place(known(parts[1])), isPlace(parts[0]))
        }

        /** Compose's own rule for a source: a place begins with `/`, `.` or `~`, anything else is a volume's name. */
        private fun isPlace(source: String?) = source == null || source.isNotEmpty() && source[0] in "/.~"

        /** What `configs` and `secrets` put in a container; Docker puts one without a target at `/<source>`, a secret under `/run/secrets`. */
        private fun mounts(value: ComposeValue?, what: String, root: String): List<Mount> = items(value, what).map { item ->
            val keys = (item as? ComposeValue.Keys)?.map
            val source = said(if (keys == null) item else keys["source"] ?: throw Unread("$what in a form that isn't read"), what)
            val target = keys?.get("target")?.let { said(it, what) }
            if (target != null && place(target).text != target.text) throw Unread("a place")
            Mount(source, target ?: Said(source.raw, source.text?.let { root + it }))
        }.also(::refuseTwice)

        /** Docker mounts the last of two at one place. */
        private fun refuseTwice(mounts: List<Mount>) {
            val places = mounts.mapNotNull { it.target.text }
            if (places.toSet().size != places.size || places.size < mounts.size && mounts.size > 1) throw Unread("two mounts that may be at one place")
        }

        private fun hosts(value: ComposeValue?): List<Host> {
            fun address(text: String) = (if (text.length > 2 && text.startsWith("[") && text.endsWith("]")) text.substring(1, text.length - 1) else text).let { Said(it, it) }
            return when (value) {
                null -> emptyList()
                is ComposeValue.Keys -> value.map.map { (name, one) ->
                    val said = said(one, "extra_hosts")
                    if (name.isEmpty() || name.any { it in "$:=" }) throw Unread("a host")
                    Host(name, said.text?.let(::address) ?: said)
                }
                is ComposeValue.Items -> value.list.map { item ->
                    // `name=address`, or `name:address` without a `=` anywhere
                    val text = said(item, "extra_hosts").text ?: throw Unread("a host")
                    val at = text.indexOfFirst { it == ':' || it == '=' }
                    if (at < 1 || ',' in text || text[at] == ':' && '=' in text) throw Unread("a host")
                    Host(text.substring(0, at), address(text.substring(at + 1)))
                }
                is ComposeValue.Scalar -> throw Unread("extra_hosts in a form that isn't read")
            }
        }
    }
}
