// ports: teemoon/Confidential/ChatPath.swift (iOS v1.2.1; 1.2.1 audit FIX 2: PathTrace pending / untraceable / traced)
//        before: (iOS v1.2.1; backlog #7, kit exposurescope 0.3.0: a pd router's engines are hops, named on its command
//        line and matched against its own file's services too; nginx's server_name as nginx reads it — quoted regex, wildcards, precedence,
//        comments and quoted text not syntax; the unattributed-ingress reason; and what 1913a690 already had that Android lacked: Hop.named /
//        namedImages, Nginx.locations / otherLocationProxies and resolve's other-location check. Ported from the full file, pm's input/121-ios7 full/)
//        before: (iOS v1.2.1; routers followed breadth-first to the engine, depth 4)
package ai.teemoon.confidential

/**
 * Where a record's chat-path trace stands (iOS PathTrace, ChatPath.swift (iOS v1.2.1); 1.2.1 audit FIX 2). [Pending] only while this attempt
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
            val text = body(source) ?: return Result.Ambiguous("a running revision's file is unread")
            val compose = Compose(text)
            for ((name, block) in compose.services) {
                if (bySource[name] != source || !block.hasPorts) continue
                for (config in block.configSources) {
                    val conf = compose.configs[config] ?: continue
                    // Chat may hit a more specific location than `/`: one that proxies anywhere makes `/` unproven.
                    if (Nginx.otherLocationProxies(conf, h)) return Result.Ambiguous("another location in the server block for $h proxies")
                    Nginx.proxyTarget(conf, h)?.let { matches += name to it }
                }
            }
        }
        val first = matches.firstOrNull() ?: return Result.Ambiguous(
            unattributedIngress(h, bySource.values.toSet(), bySource, body)?.let { "$it serves $h but the log attributes no revision to it" }
                ?: "no server_name matches $h")
        if (!matches.all { it == first }) return Result.Ambiguous("several server blocks match $h")
        val proxy = serviceName(first.second) ?: return Result.Ambiguous("unresolvable proxy_pass")

        // (2) Engines: each hop's backend list (a literal or a ${VAR:-literal} default), followed through routers (3) to
        // an engine, breadth-first; every hop wears its OWN attributing revision and the image it runs (iOS).
        val (ingress, _, _) = hop(first.first, bySource, body) ?: return Result.Ambiguous("${first.first} has no attributed revision")
        val hops = arrayListOf(ingress)
        val seen = hashSetOf(first.first, proxy)
        var frontier = listOf(proxy)
        var depth = 1
        while (frontier.isNotEmpty()) {
            val next = ArrayList<String>()
            for (name in frontier) {
                val (h, backends, block) = hop(name, bySource, body) ?: return Result.Ambiguous("$name has no attributed revision")
                hops += h
                when (backends) {
                    Compose.Backends.None -> {
                        if (name == proxy) return Result.Ambiguous("the proxy has no backend list")
                        // A router: the services its command line names are hops. Match its own file's services too, never only attributed
                        // ones: an engine the log doesn't attribute must make the path ambiguous.
                        val declared = body(h.source)?.let { Compose(it).services.keys }.orEmpty()
                        next += commandNamed(block, bySource.keys + declared).filter { seen.add(it) }
                    }
                    Compose.Backends.Unreadable -> return Result.Ambiguous("$name's backend list isn't a literal")
                    is Compose.Backends.Urls -> {
                        val upstream = backends.urls.mapNotNull(::serviceName)
                        if (upstream.isEmpty() || upstream.size != backends.urls.size) return Result.Ambiguous("unreadable backend URL")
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

    /**
     * A service with ports in a running revision's file whose nginx config serves [host], though the log attributes it to no revision (or another):
     * the walk can't start there, and the reason must say so, not "no server_name matches".
     */
    fun unattributedIngress(host: String, files: Set<DeployLog.Source>, bySource: Map<String, DeployLog.Source>, body: (DeployLog.Source) -> String?): String? {
        for (source in files.sortedBy { it.fileSha256 }) {
            val text = body(source) ?: continue
            val compose = Compose(text)
            for ((name, block) in compose.services.entries.sortedBy { it.key }) {
                if (bySource[name] == source || !block.hasPorts) continue
                if (block.configSources.any { c -> compose.configs[c]?.let { Nginx.proxyTarget(it, host) } != null }) return name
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
            val block = bySource[name]?.let(body)?.let { Compose(it).services[name] }
            if (block == null) {
                if (name != start) images += null
                continue
            }
            if (name != start) images += block.image
            for (other in bySource.keys.sorted()) {
                if (other in onPath || other in visited || !names(other, block.text)) continue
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

    /** The services among [names] that a block's command line names, in the order it names them. */
    fun commandNamed(block: Compose.Service, names: Set<String>): List<String> {
        val line = block.commandLine
        return names.mapNotNull { n -> firstMention(n, line)?.let { n to it } }.sortedBy { it.second }.map { it.first }
    }

    /** Edges from the ingress to the deepest engine; a longer chain is ambiguous. */
    const val MAX_DEPTH = 4

    private fun hop(name: String, bySource: Map<String, DeployLog.Source>, body: (DeployLog.Source) -> String?): Triple<Hop, Compose.Backends, Compose.Service>? {
        val source = bySource[name] ?: return null
        val block = body(source)?.let { Compose(it).services[name] } ?: return null
        return Triple(Hop(name, source, block.image), block.backends, block)
    }

    /** A running row's (commit, file, sha), when the walk attributed it. */
    fun sourceOf(r: RunningService): DeployLog.Source? {
        val commit = r.commit ?: return null; val file = r.file ?: return null
        return DeployLog.Source(commit, file, r.fileSHA256 ?: "")
    }

    /**
     * A backend URL's host: the compose service it names ("http(s)://<service>:<port>/…" → "<service>"); nothing here
     * is contacted, the URL is read from the signed recipe. Read by pattern, not java.net.URI: URI gives no host for a
     * name with an underscore, which compose service names may carry and iOS's URLComponents accepts.
     */
    fun serviceName(url: String): String? =
        Regex("^(?:http|https)://([^/:?#\\s]+)").find(url.trim())?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }

    // MARK: Compose, as far as the path needs it

    class Compose(input: String) {
        /** A hop's upstreams: none (an engine), an override the log doesn't record, or literal URLs. */
        sealed interface Backends {
            data object None : Backends
            data object Unreadable : Backends
            data class Urls(val urls: List<String>) : Backends
        }

        class Service(val text: String) {
            val hasPorts: Boolean get() = Regex("(?m)^\\s+ports:").containsMatchIn(text)
            val configSources: List<String> get() = captures("(?m)^\\s*-\\s*source:\\s*([A-Za-z0-9_.-]+)", text)
            /** VLLM_BACKEND_URLS, else VLLM_BASE_URL; [Backends.Unreadable] when only an unrecorded override. */
            val backends: Backends get() {
                for (key in listOf("VLLM_BACKEND_URLS", "VLLM_BASE_URL")) {
                    val raw = envValue(key) ?: continue
                    val value = literal(raw) ?: return Backends.Unreadable
                    return Backends.Urls(value.split(",").map { it.trimSpaces() })
                }
                return Backends.None
            }
            /** `command:` and `entrypoint:`, each with its deeper-indented continuation lines. */
            val commandLine: String get() {
                val out = ArrayList<String>()
                var keyIndent: Int? = null
                for (line in text.split("\n")) {
                    val indent = line.takeWhile { it == ' ' }.length
                    val trimmed = line.trimSpaces()
                    val k = keyIndent
                    if (k != null && (trimmed.isEmpty() || indent > k || (indent == k && trimmed.startsWith("- ")))) { out += line; continue }
                    keyIndent = null
                    if (trimmed.startsWith("command:") || trimmed.startsWith("entrypoint:")) { keyIndent = indent; out += line }
                }
                return out.joinToString("\n")
            }
            val backendURLs: List<String>? get() = (backends as? Backends.Urls)?.urls
            val image: ImageRef? get() {
                val lines = text.split("\n")
                lines.firstOrNull { it.trimSpaces().startsWith("image:") }?.let { line ->
                    ProvenanceParsing.imageRefs(line).firstOrNull()?.let { return it }
                }
                val froms = lines.filter { it.trimSpaces().uppercase().startsWith("FROM ") }
                return froms.lastOrNull()?.let { ProvenanceParsing.imageRefs(it).firstOrNull() }
            }
            /** The MODEL_NAME a proxy declares, when it's a literal. */
            val modelName: String? get() = envValue("MODEL_NAME")?.let(::literal)
            private fun envValue(key: String): String? =
                captures("(?m)^\\s*(?:-\\s*)?$key\\s*[=:]\\s*(.+?)\\s*$", text).firstOrNull()?.trim { it == '"' || it == '\'' }
            /** "x" → x; "${VAR:-x}" → x; "${VAR}" → null (an override the log doesn't record). */
            private fun literal(value: String): String? {
                if ("\${" !in value) return value
                if (!Regex("^\\$\\{[A-Za-z0-9_]+:-(.*)\\}$").matches(value)) return null
                val v = value.substring(value.indexOf(":-") + 2).dropLast(1)
                return if ("\${" in v) null else v
            }
        }

        val services: Map<String, Service>
        val configs: Map<String, String>

        init {
            val yaml = PlaintextExposure.dockerComposeYaml(input)
            val anchors = PlaintextExposure.anchorBlocks(yaml)
            val out = HashMap<String, Service>()
            for (block in PlaintextExposure.serviceBlocks(yaml)) {
                val header = block.substringBefore("\n").trimSpaces()
                if (!header.endsWith(":")) continue
                out[header.dropLast(1)] = Service(expandFully(block, anchors))
            }
            services = out
            configs = configContents(yaml)
        }

        companion object {
            /** Anchors can merge anchors: expand until nothing new appears. */
            fun expandFully(block: String, anchors: Map<String, String>): String {
                var text = block
                repeat(8) {
                    val next = PlaintextExposure.expand(text, anchors)
                    if (next == text) return text
                    text = next
                }
                return text
            }

            /** Top-level `configs:` → name → its `content: |` text, compose's `$$` unescaped. */
            fun configContents(yaml: String): Map<String, String> {
                val lines = yaml.split("\n")
                val start = lines.indexOfFirst { it.startsWith("configs:") }
                if (start < 0) return emptyMap()
                val out = HashMap<String, String>()
                var name: String? = null
                val body = ArrayList<String>()
                var contentIndent: Int? = null
                fun flush() {
                    val n = name
                    if (n != null && body.isNotEmpty()) out[n] = body.joinToString("\n").replace("$$", "$")
                    body.clear(); contentIndent = null
                }
                for (line in lines.drop(start + 1)) {
                    val indent = line.takeWhile { it == ' ' }.length
                    val trimmed = line.trimSpaces()
                    if (trimmed.isNotEmpty() && indent == 0) break
                    if (indent == 2 && trimmed.endsWith(":") && !trimmed.startsWith("#")) {
                        flush(); name = trimmed.dropLast(1); continue
                    }
                    val ci = contentIndent
                    if (ci == null) {
                        if (trimmed.startsWith("content:")) contentIndent = indent + 2
                        continue
                    }
                    if (trimmed.isEmpty() || indent >= ci) body += line.drop(minOf(ci, indent))
                }
                flush()
                return out
            }
        }
    }

    // MARK: nginx, as far as the path needs it

    object Nginx {
        /** The `location /` target of the server block nginx picks for [host], if any. */
        fun proxyTarget(conf: String, host: String): String? {
            val server = server(host, conf) ?: return null
            for (location in blocks("location /", server)) {
                val pass = directive("proxy_pass", location) ?: continue
                if (pass.startsWith("$")) {
                    val set = captures("set\\s+${Regex.escape(pass)}\\s+([^;\\s]+)\\s*;", location + "\n" + server)
                    return set.firstOrNull()
                }
                return pass
            }
            return null
        }

        /**
         * A location other than the bare `/` in HOST's server block that passes requests on (any `*_pass` directive). A `return` or static answer
         * doesn't count (audit 2026-12-09: live recipes have only those).
         */
        fun otherLocationProxies(conf: String, host: String): Boolean {
            val server = server(host, conf) ?: return false
            for ((argument, body) in locations(server)) {
                if (argument == "/") continue
                if (Regex("(?m)(^|[;{\\s])[a-z]+_pass\\s").containsMatchIn(body)) return true
            }
            return false
        }

        /**
         * The server block nginx picks for [host]: an exact name, then the longest leading wildcard, then the longest trailing wildcard, then the
         * first regex in file order. null when none matches: never assume a default_server.
         */
        fun server(host: String, conf: String): String? {
            val h = host.lowercase()
            var best: Triple<Int, Int, String>? = null   // rank, name length, server
            for (server in blocks("server", decommented(conf))) {
                for (name in serverNames(server)) {
                    val rank = rank(name, h) ?: continue
                    val b = best
                    if (b == null) { best = Triple(rank, name.length, server); continue }
                    val longer = (rank == 1 || rank == 2) && rank == b.first && name.length > b.second
                    if (rank < b.first || longer) best = Triple(rank, name.length, server)
                }
            }
            return best?.third
        }

        /** 0 exact, 1 leading wildcard (`*.x`, `.x`), 2 trailing wildcard (`x.*`), 3 regex; null when [name] doesn't match. */
        fun rank(name: String, host: String): Int? {
            val h = host.lowercase()
            if (name.startsWith("~")) {
                val re = runCatching { Regex(name.drop(1).trimSpaces(), RegexOption.IGNORE_CASE) }.getOrNull() ?: return null
                return if (re.containsMatchIn(h)) 3 else null
            }
            val n = name.lowercase()
            if (n.startsWith("*.")) return if (h.endsWith(n.drop(1))) 1 else null
            if (n.startsWith(".")) return if (h == n.drop(1) || h.endsWith(n)) 1 else null
            if (n.endsWith(".*")) {
                val prefix = n.dropLast(1)
                return if (h.startsWith(prefix) && h.length > prefix.length) 2 else null
            }
            return if (n == h) 0 else null
        }

        fun matches(name: String, host: String): Boolean = rank(name, host) != null

        /** Every `location <argument> {…}` in a block: its argument, whitespace-collapsed, and its body. */
        fun locations(text: String): List<Pair<String, String>> {
            val re = Regex("(?m)(^|[;{\\s])location\\s+([^{;]+?)\\s*\\{")
            val out = ArrayList<Pair<String, String>>()
            for (m in re.findAll(text)) {
                val open = m.range.last
                val close = closingBrace(text, open) ?: continue
                val argument = m.groupValues[2].split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
                out += argument to text.substring(open + 1, close)
            }
            return out
        }

        /**
         * The `{…}` bodies of every `name {` at any depth, braces balanced. "location /" matches only the bare prefix
         * location, never `location ^~ /x` or `location = /x`.
         */
        fun blocks(name: String, text: String): List<String> {
            val re = Regex("(?m)(^|[;{\\s])" + name.split(" ").joinToString("\\s+") { Regex.escape(it) } + "\\s*\\{")
            val out = ArrayList<String>()
            for (m in re.findAll(text)) {
                val open = m.range.last
                val close = closingBrace(text, open) ?: continue
                out += text.substring(open + 1, close)
            }
            return out
        }

        /** The `}` closing the `{` at [open]. Braces inside quotes or comments are text, as nginx reads them. */
        fun closingBrace(text: String, open: Int): Int? {
            var depth = 0
            val lexer = Lexer()
            for (i in open until text.length) {
                val c = text[i]
                if (!lexer.isSyntax(c)) continue
                if (c == '{') depth++ else if (c == '}') { depth--; if (depth == 0) return i }
            }
            return null
        }

        /** nginx's lexer, as far as braces and comments need it: a quote or `#` counts only at the start of a token. */
        class Lexer {
            private var quote: Char? = null
            private var escaped = false
            private var comment = false
            private var tokenStart = true
            val inComment: Boolean get() = comment

            /** Feeds one UTF-16 unit; true when it is syntax (not inside a quote or a comment, and not a quote mark). */
            fun isSyntax(c: Char): Boolean {
                if (comment) { if (c == '\n') { comment = false; tokenStart = true }; return false }
                val q = quote
                if (q != null) {
                    if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == q) { quote = null; tokenStart = false }
                    return false
                }
                val starts = tokenStart
                tokenStart = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == ';' || c == '{' || c == '}'
                if (starts && c == '#') { comment = true; return false }
                if (starts && (c == '"' || c == '\'')) { quote = c; return false }
                return true
            }
        }

        /** [text] with nginx comments removed; quoted `#` stays. */
        fun decommented(text: String): String {
            val lexer = Lexer()
            val out = StringBuilder(text.length)
            for (c in text) {
                lexer.isSyntax(c)
                if (!lexer.inComment) out.append(c)
            }
            return out.toString()
        }

        fun serverNames(server: String): List<String> = directive("server_name", server, topLevelOnly = true)?.let(::tokens).orEmpty()

        /** Whitespace-separated words, a quoted one unquoted (`"~^a{12}$"` → `~^a{12}$`). */
        fun tokens(value: String): List<String> {
            val out = ArrayList<String>()
            val word = StringBuilder()
            var quote: Char? = null
            var escaped = false
            for (c in value) {
                val q = quote
                if (q != null) {
                    if (escaped) {
                        if (c == q || c == '\\') word.setLength(word.length - 1)   // nginx unescapes \" \' \\ and keeps \d, \.
                        word.append(c); escaped = false
                    } else if (c == '\\') { word.append(c); escaped = true }
                    else if (c == q) quote = null else word.append(c)
                } else if (c.isWhitespace()) {
                    if (word.isNotEmpty()) { out += word.toString(); word.setLength(0) }
                } else if ((c == '"' || c == '\'') && word.isEmpty()) {
                    quote = c
                } else {
                    word.append(c)
                }
            }
            if (word.isNotEmpty()) out += word.toString()
            return out
        }

        /** A directive's value up to its `;`, comments dropped, across lines; quotes kept. */
        fun directive(name: String, block: String, topLevelOnly: Boolean = false): String? {
            var text = decommented(block)
            if (topLevelOnly) text = stripNestedBlocks(text)
            return captures("(?:^|[;{\\s])$name\\s+([^;]+);", text).firstOrNull()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }?.joinToString(" ")
        }

        private fun stripNestedBlocks(text: String): String {
            val out = StringBuilder(); var depth = 0
            val lexer = Lexer()
            for (c in text) {
                val syntax = lexer.isSyntax(c)
                if (syntax && c == '{') { depth++; continue }
                if (syntax && c == '}') { depth--; continue }
                if (depth == 0) out.append(c)
            }
            return out.toString()
        }
    }

    /** Group 1 of every match of [pattern] in [text]. */
    fun captures(pattern: String, text: String): List<String> {
        val re = runCatching { Regex(pattern) }.getOrNull() ?: return emptyList()
        return re.findAll(text).mapNotNull { it.groups[1]?.value }.toList()
    }

    private fun String.trimSpaces() = trim { it == ' ' || it == '\t' }
}
