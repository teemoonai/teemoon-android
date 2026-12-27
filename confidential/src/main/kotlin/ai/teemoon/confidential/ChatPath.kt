// ports: teemoon/Confidential/ChatPath.swift (iOS v1.3.0; 1.2.1 audit FIX 2: PathTrace pending / untraceable / traced)
//        before: (iOS v1.3.0; backlog #7, kit exposurescope 0.3.0: a pd router's engines are hops, named on its command
//        line and matched against its own file's services too; nginx's server_name as nginx reads it — quoted regex, wildcards, precedence,
//        comments and quoted text not syntax; the unattributed-ingress reason; and what 1913a690 already had that Android lacked: Hop.named /
//        namedImages, Nginx.locations / otherLocationProxies and resolve's other-location check. Ported from the full file, pm's input/121-ios7 full/)
//        before: (iOS v1.3.0; routers followed breadth-first to the engine, depth 4)
//        android leads (security review, 2026-12-23); iOS port pending (1.2.2): nginx's configuration is read by NginxText, and which config a service
//        mounts by [ingress]; the Nginx object ported from iOS is gone.
package ai.teemoon.confidential

/**
 * Where a record's chat-path trace stands (iOS PathTrace, ChatPath.swift (iOS v1.3.0); 1.2.1 audit FIX 2). [Pending] only while this attempt
 * will still walk it; a record it can't be walked from is [Untraceable], never pending, and a path-scoped finding then applies (pm 2026-12-16).
 */
sealed interface PathTrace {
    data object Pending : PathTrace
    data object Untraceable : PathTrace
    data class Traced(val result: ChatPath.Result) : PathTrace

    val path: ChatPath.Result? get() = (this as? Traced)?.result
}

/**
 * Which running services a chat's request passes through on a CVM, per the HOST the app connected to (audit
 * 2026-11-06, conformance/nearai-trust expected.json chat_path): nginx's server_name → its `location /` proxy_pass →
 * the proxy's VLLM_BACKEND_URLS / VLLM_BASE_URL → a pd router's engines, named on its command line (kit exposurescope walkRule). Never
 * per model id: two proxies on one node can declare the same MODEL_NAME. Anything it can't pin down is [Result.Ambiguous], and the caller then counts every LEAKS page on the CVM.
 */
object ChatPath {
    data class Hop(
        val service: String,
        val source: DeployLog.Source,
        /** The image the service runs: its own `image:`, or a build's last FROM. */
        val image: ImageRef?,
        /**
         * Running services OFF the path that this hop's block names outside a command line the walk followed (an environment hint), with the
         * image each runs; null when it can't be read. A drop by image needs these.
         */
        val named: List<ImageRef?> = emptyList(),
    )

    sealed interface Result {
        data class Path(val hops: List<Hop>) : Result
        data class Ambiguous(val why: String) : Result

        val services: Set<String>? get() = (this as? Path)?.hops?.map { it.service }?.toSet()
    }

    fun resolve(host: String, running: List<RunningService>, body: (DeployLog.Source) -> String?): Result {
        val bySource = HashMap<String, DeployLog.Source>()
        for (r in running) if (r.service.isNotEmpty()) sourceOf(r)?.let { bySource[r.service] = it }
        val h = host.lowercase()

        // (1) Ingress: a running service with published ports whose mounted nginx config serves HOST.
        val matches = ArrayList<Pair<String, String>>()   // ingress → target
        for (source in bySource.values.toSet()) {
            val compose = body(source)?.let(ComposeFile::of) ?: return Result.Ambiguous("a running revision's file is unread")
            for (service in compose.services) {
                val name = service.name
                if (bySource[name] != source || !isReached(service)) continue
                when (val read = ingress(compose, service, h)) {
                    NginxText.Read.NotServed -> Unit
                    is NginxText.Read.To -> matches += name to read.target
                    is NginxText.Read.Unread -> return Result.Ambiguous(read.why)
                }
            }
        }
        val first = matches.firstOrNull() ?: return Result.Ambiguous(
            unattributedIngress(h, bySource.values.toSet(), bySource, body)?.let { "$it serves $h but the log attributes no revision to it" }
                ?: "no server_name matches $h")
        if (!matches.all { it == first }) return Result.Ambiguous("several server blocks match $h")
        val proxy = serviceName(first.second)?.let { called(it, bySource.keys) } ?: return Result.Ambiguous("unresolvable proxy_pass")

        // (2) Engines: each hop's backend list (a literal or a ${VAR:-literal} default), followed through routers (3) to
        // an engine, breadth-first; every hop wears its OWN attributing revision and the image it runs (iOS).
        val (ingress, _) = hop(first.first, bySource, body) ?: return Result.Ambiguous("${first.first} has no attributed revision")
        val hops = arrayListOf(ingress)
        val names = Names(bySource, body)
        names.trouble(first.first, listOf(proxy))?.let { return Result.Ambiguous(it) }
        val seen = hashSetOf(first.first, proxy)
        var frontier = listOf(proxy)
        var depth = 1
        while (frontier.isNotEmpty()) {
            val next = ArrayList<String>()
            for (name in frontier) {
                val (h, service) = hop(name, bySource, body) ?: return Result.Ambiguous("$name has no attributed revision")
                hops += h
                // what it is told there could be another program, or another file with one
                if (!service.start.isRead) return Result.Ambiguous("$name's command has a value that isn't known")
                when (val backends = backends(service)) {
                    Backends.None -> {
                        if (name == proxy) return Result.Ambiguous("the proxy has no backend list")
                        // A router: the services its command line names are hops. Match its own file's services too, never only attributed
                        // ones: an engine the log doesn't attribute must make the path ambiguous.
                        val declared = body(h.source)?.let(ComposeFile::of)?.services.orEmpty().map { it.name }
                        val named = commandNamed(service, bySource.keys + declared)
                        names.trouble(name, named)?.let { return Result.Ambiguous(it) }
                        next += named.filter { seen.add(it) }
                    }
                    Backends.Unreadable -> return Result.Ambiguous("$name's backend list isn't a literal")
                    is Backends.Urls -> {
                        val upstream = backends.urls.mapNotNull { url -> serviceName(url)?.let { called(it, bySource.keys) } }
                        if (upstream.isEmpty() || upstream.size != backends.urls.size) return Result.Ambiguous("unreadable backend URL")
                        names.trouble(name, upstream)?.let { return Result.Ambiguous(it) }
                        next += upstream.filter { seen.add(it) }
                    }
                }
            }
            if (next.isNotEmpty()) depth += 1
            if (depth > MAX_DEPTH) return Result.Ambiguous("more than $MAX_DEPTH hops")
            frontier = next
        }
        // Services a hop names but the walk didn't follow (outside a router's command line): their images.
        val onPath = hops.map { it.service }.toSet()
        return Result.Path(hops.map { it.copy(named = namedImages(it.service, onPath, bySource, body)) })
    }

    /** The files the official nginx image reads: its main file, and what that one includes. */
    private val nginxFile = Regex("/etc/nginx/(?:nginx|conf\\.d/[A-Za-z0-9_-]+)\\.conf")

    /**
     * Where [service]'s nginx passes a chat for [host] ([NginxText]). Its configuration is the one config mounted where nginx reads it: a second
     * one beside it, or one the service doesn't show in full, could be the one that decides, so then the path isn't read.
     */
    private fun ingress(file: ComposeFile, service: ComposeFile.Service, host: String): NginxText.Read {
        if (service.configs.any { it.target.text == null || it.source?.text == null }) return NginxText.Read.Unread("a service's configs in a form that isn't read")
        fun content(mount: ComposeFile.Mount) = file.configs[mount.source!!.text!!]?.raw
        val (read, others) = service.configs.partition { nginxFile.matches(it.target.text!!) }
        if (others.any { "nginx" in it.target.text!! || content(it)?.contains("server_name") == true }) return NginxText.Read.Unread("an nginx configuration in a place that isn't read")
        if (read.isEmpty()) {
            val mayBeNginx = PlaintextExposure.shortImage(service) == "nginx" || service.texts.any { "/etc/nginx" in it }
            return if (mayBeNginx) NginxText.Read.Unread("an nginx whose configuration isn't in the file") else NginxText.Read.NotServed
        }
        if (read.size > 1) return NginxText.Read.Unread("several nginx configurations in one service")
        val conf = content(read[0]) ?: return NginxText.Read.Unread("an nginx configuration whose text isn't in the file")
        otherFiles(service, others)?.let { return NginxText.Read.Unread(it) }
        return NginxText.read(filledIn(conf), host)
    }

    /**
     * Whether anything in [s] can make nginx read another file than its one config: null when nothing can. Its keys are the ones known to leave
     * that alone; its command is one near.ai's recorded files have, whole; every place something is mounted is written out and away from nginx.
     */
    private fun otherFiles(s: ComposeFile.Service, configs: List<ComposeFile.Mount>): String? {
        val changes = "a service that changes its nginx files"
        val started = "an nginx started in a way that isn't read"
        if (s.keys.keys.any { it !in NGINX_KEYS }) return changes
        if (s.command != null && s.command.map { it.text } !in COMMANDS) return started
        // near.ai's relay has the same words as its entrypoint; any other is refused
        if (s.entrypoint != null && s.entrypoint.map { it.text } != NGINX_ALONE) return started
        // a volume without a source is an empty one Docker makes over what is there
        if (s.volumes.any { it.source == null }) return changes
        val places = (configs + s.volumes).map { it.target.text } + s.tmpfs.map { it.text?.substringBefore(':') }
        if (!places.all { it != null && awayFromNginx(it) } || !s.secrets.all { it.target.text?.let(secret::matches) == true }) return changes
        return if (s.environment.keys.any { !variableName.matches(it) || it in setOf("PATH", "ENV") || it.startsWith("NGINX") || it.startsWith("LD_") }) changes else null
    }

    private val secret = Regex("/run/secrets/[A-Za-z0-9_-]+")
    private val variableName = Regex("[A-Z][A-Z0-9_]*")
    private val place = Regex("(?:/[A-Za-z0-9_][A-Za-z0-9_.-]*)+/?")
    private fun awayFromNginx(target: String): Boolean = place.matches(target) &&
        (listOf("/etc/letsencrypt/", "/etc/ssl/").any { "$target/".startsWith(it) } ||
            target.split('/')[1].let { it !in setOf("etc", "usr", "bin", "sbin", "lib", "lib32", "lib64", "libx32", "proc", "sys", "dev") && !it.startsWith("docker-entrypoint") })

    /** Keys of an nginx service that change neither what it runs nor what it reads, and those [otherFiles] reads. One that isn't here is refused, so a new one is not missed. */
    private val NGINX_KEYS = setOf("image", "ports", "expose", "container_name", "restart", "labels", "logging", "depends_on", "profiles", "runtime", "platform", "pull_policy", "init",
        "cap_add", "cap_drop", "security_opt", "read_only", "ulimits", "cpus", "cpuset", "mem_limit", "memswap_limit", "pids_limit", "shm_size", "deploy", "stop_grace_period", "stop_signal",
        "configs", "command", "entrypoint", "volumes", "tmpfs", "secrets", "networks", "environment")
    private val NGINX_ALONE = listOf("nginx", "-g", "daemon off;")
    private const val RELOADS = "while :; do sleep 6h; nginx -s reload; done & nginx -g \"daemon off;\""
    private const val WATCHES = "while :; do sleep 60; cur="
    private const val CHANGED = "if [ -n \"\$cur\" ] && [ \"\$cur\" != \"\$last\" ]; then last=\$cur; echo \""
    private const val CERT = "/etc/letsencrypt/live/completions.near.ai/fullchain.pem"
    /** The commands of near.ai's recorded files: nginx on its own files, told to read them again when the certificate changes. */
    private val COMMANDS = setOf(NGINX_ALONE) + listOf(
        RELOADS,
        "cert=$CERT; last=\$(stat -L -c %Y \"\$cert\" 2>/dev/null); $WATCHES\$(stat -L -c %Y \"\$cert\" 2>/dev/null); $CHANGED\$cert changed, reloading nginx\"; nginx -s reload; fi; done & $RELOADS",
        "certs=\"$CERT\"; last=\$(stat -L -c %Y \$certs 2>/dev/null); $WATCHES\$(stat -L -c %Y \$certs 2>/dev/null); ${CHANGED}certs changed, reloading nginx\"; nginx -s reload; fi; done & $RELOADS",
    ).map { listOf("/bin/sh", "-c", it) }

    /**
     * Whether a program's name leads to that program from another service. Docker answers a name with the service of that name, and with any
     * container that has it as its own name or as an alias; a service may also be told another address for it, or not ask Docker at all.
     */
    private class Names(private val bySource: Map<String, DeployLog.Source>, body: (DeployLog.Source) -> String?) {
        private val files = bySource.values.toSet().associateWith { body(it)?.let(ComposeFile::of) }
        private fun service(name: String) = bySource[name]?.let { files[it]?.service(name) }

        /** Why one of [names] may be another program to the service [from]; null when none is. A name that can't be read may be any. */
        fun trouble(from: String, names: List<String>): String? {
            val asker = service(from) ?: return null   // the walk says so itself
            if (names.isEmpty()) return null
            val why = "$from may know another program by a name on this path"
            if (asker.links.isNotEmpty() || otherNetwork(asker) != null) return why
            for (name in names) {
                fun isAsked(said: Said) = said.text?.equals(name, ignoreCase = true) ?: true
                val mode = service(name)?.let(::otherNetwork)
                // near.ai's engines on the machine's own network are reached this way, and Docker has no name for them
                if (asker.hosts.any { it.name.equals(name, ignoreCase = true) && !(it.address.text == "host-gateway" && mode == "host") }) return why
                for (other in files.values.flatMap { it?.services.orEmpty() }) {
                    if (other.name == name) continue
                    if (isAsked(Said(other.name, other.name))) return why
                    if (other.containerName?.let(::isAsked) == true || other.hostname?.let(::isAsked) == true) return why
                    // a service inside another's network has no name of its own: the alias on that one is how it is reached
                    if (mode != "service:${other.name}" && other.networks.values.flatten().any(::isAsked)) return why
                }
            }
            return null
        }
    }

    /**
     * A service with ports in a running revision's file whose nginx config serves [host], though the log attributes it to no revision (or another):
     * the walk can't start there, and the reason must say so, not "no server_name matches".
     */
    fun unattributedIngress(host: String, files: Set<DeployLog.Source>, bySource: Map<String, DeployLog.Source>, body: (DeployLog.Source) -> String?): String? {
        for (source in files.sortedBy { it.fileSha256 }) {
            val compose = body(source)?.let(ComposeFile::of) ?: continue
            for (service in compose.services.sortedBy { it.name }) {
                if (bySource[service.name] == source || !isReached(service)) continue
                if (ingress(compose, service, host) is NginxText.Read.To) return service.name
            }
        }
        return null
    }

    /**
     * The images of every off-path service [start] names, and every service those name, until nothing new appears (audit 2026-12-09: a router
     * naming a router, an engine naming a worker). null where a block or image can't be read.
     */
    fun namedImages(start: String, onPath: Set<String>, bySource: Map<String, DeployLog.Source>, body: (DeployLog.Source) -> String?): List<ImageRef?> {
        val images = ArrayList<ImageRef?>()
        val visited = hashSetOf(start)
        val work = arrayListOf(start)
        while (work.isNotEmpty()) {
            val name = work.removeAt(work.lastIndex)
            val block = bySource[name]?.let(body)?.let(ComposeFile::of)?.service(name)
            if (block == null) {
                if (name != start) images += null
                continue
            }
            if (name != start) images += image(block)
            val said = block.texts.joinToString("\n")
            for (other in bySource.keys.sorted()) {
                if (other in onPath || other in visited || !names(other, said)) continue
                visited += other
                work += other
            }
        }
        return images
    }

    /** [name] as a whole token in a service block (a host in a URL or `host:port`, a word in a command). */
    fun names(name: String, text: String): Boolean = firstMention(name, text) != null

    fun firstMention(name: String, text: String): Int? =
        Regex("(?<![A-Za-z0-9_.-])${Regex.escape(name)}(?![A-Za-z0-9_-])").find(text)?.range?.first

    /** The services among [names] that a service's command line names, in the order it names them. */
    private fun commandNamed(s: ComposeFile.Service, names: Set<String>): List<String> =
        names.mapNotNull { n -> firstMention(n, s.commandLine)?.let { n to it } }.sortedBy { it.second }.map { it.first }
    /**
     * The white space nginx and YAML know, for a character class: ASCII's. A pattern's `\s` is that on the JVM and every script's space on a
     * phone (its engine is ICU), so a recipe with U+00A0 in it would be read one way in the tests and another in the app.
     */
    private const val SPACES = " \\t\\r\\n"

    /** Edges from the ingress to the deepest engine; a longer chain is ambiguous. */
    const val MAX_DEPTH = 4

    private fun hop(name: String, bySource: Map<String, DeployLog.Source>, body: (DeployLog.Source) -> String?): Pair<Hop, ComposeFile.Service>? {
        val source = bySource[name] ?: return null
        val service = body(source)?.let(ComposeFile::of)?.service(name) ?: return null
        return Hop(name, source, image(service)) to service
    }

    /** A running row's (commit, file, sha), when the walk attributed it. */
    fun sourceOf(r: RunningService): DeployLog.Source? {
        val commit = r.commit ?: return null; val file = r.file ?: return null
        return DeployLog.Source(commit, file, r.fileSHA256 ?: "")
    }

    /**
     * A backend URL's host: the compose service it names ("http(s)://<service>:<port>/…" → "<service>"); nothing here
     * is contacted, the URL is read from the signed recipe. The host is the one a client connects to: in `engine:pw@other` it is `other`, where a person
     * reads `engine`. Null without a host, for another scheme, for an address RFC 3986 doesn't have (nothing is repaired), and for a host with a `%`:
     * clients don't agree what it names. Read by pattern, not java.net.URI, which gives no host for a name with an underscore, as service names may carry;
     * iOS's URLComponents finds the same (the shared rows: compose/cases.json). In lower case and without the dot a full name may end in, as a client asks
     * for it and Docker answers. Null for a number or an IPv6 address too: whose it is the file doesn't say.
     */
    fun serviceName(url: String): String? = host(url)?.takeUnless { host -> host.startsWith("[") || host.substringAfterLast('.').let { last -> last.all { it in '0'..'9' } || last.startsWith("0x") } }

    /** The host of [url] as [serviceName] reads it, a number or an IPv6 address in its brackets among them. */
    fun host(url: String): String? = address.matchEntire(url.trim())?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }?.lowercase()?.removeSuffix(".")?.takeUnless { it.isEmpty() || it.endsWith(".") }

    /** Whether [host] is the machine or container that asks. */
    fun isLoopback(host: String): Boolean = host.trim('[', ']').let { it in setOf("localhost", "::1", "::", "0.0.0.0") || loopback.matches(it) }
    private val loopback = Regex("127(?:\\.[0-9]{1,3}){3}")

    /** The service [host] is the name of, as its file writes it: Docker answers in any case. */
    private fun called(host: String, services: Set<String>): String = if (host in services) host else services.firstOrNull { it.equals(host, ignoreCase = true) } ?: host

    private const val PCT = "%[0-9A-Fa-f]{2}"
    private const val PLAIN = "A-Za-z0-9._~!$&'()*+,;=\\-"
    /** The scheme, a user, then an IPv6 address in its brackets or a name, a port, and what may follow. */
    private val address = Regex("[Hh][Tt][Tt][Pp][Ss]?://(?:(?:[$PLAIN:]|$PCT)*@)?(?:(\\[[0-9A-Fa-f:.]+\\])|([$PLAIN]+))(?::[0-9]*)?(?:/(?:[$PLAIN:@/]|$PCT)*)?(?:[?](?:[$PLAIN:@/?]|$PCT)*)?(?:#(?:[$PLAIN:@/?]|$PCT)*)?")

    // MARK: What a service says, as far as the path needs it

    /** A hop's upstreams: none (an engine), an override the log doesn't record, or literal URLs. */
    internal sealed interface Backends {
        data object None : Backends
        data object Unreadable : Backends
        data class Urls(val urls: List<String>) : Backends
    }

    /** VLLM_BACKEND_URLS, else VLLM_BASE_URL; [Backends.Unreadable] when only an unrecorded override. */
    internal fun backends(s: ComposeFile.Service): Backends {
        if (s.hasEnvFile) return Backends.Unreadable
        val name = listOf("VLLM_BACKEND_URLS", "VLLM_BASE_URL").firstOrNull { it in s.environment } ?: return Backends.None
        return Backends.Urls((s.environment[name]?.text ?: return Backends.Unreadable).split(",").map { it.trim(' ', '\t') })
    }

    /** `network_mode:`, as far as it is another network's; what can't be read counts as one. */
    private fun otherNetwork(s: ComposeFile.Service): String? = s.networkMode?.let { it.text ?: "?" }?.takeIf { it != "bridge" && it != "none" }

    /** Published ports, or another network than its own: the machine's, on which every port is open, or another container's. */
    private fun isReached(s: ComposeFile.Service): Boolean = s.hasPorts || otherNetwork(s) != null

    /** The image a service runs: its own by digest, or what its build ends on. A digest beside a build is of nothing that runs. */
    internal fun image(s: ComposeFile.Service): ImageRef? {
        val own = s.image?.text?.let(ProvenanceParsing::imageRef)
        return if (own == null) ProvenanceParsing.baseImage(s) else own.takeUnless { s.isBuilt }
    }

    /** Compose's `$$` is a `$`; any other `$` it replaces with a variable's value, which stays marked ([NginxText.FILLED_IN]). */
    internal fun filledIn(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (c == '$') { if (text.getOrNull(i) == '$') i++ else out.append(NginxText.FILLED_IN) }
            out.append(c)
        }
        return out.toString()
    }
}
