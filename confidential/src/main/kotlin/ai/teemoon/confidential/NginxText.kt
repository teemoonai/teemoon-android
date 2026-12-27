// android leads (security review, 2026-12-23); iOS port pending (1.2.2): teemoon/Confidential/ChatPath.swift's Nginx has the same rules and the same gaps.
package ai.teemoon.confidential

/**
 * Which program nginx passes a chat to, read from the attested configuration by nginx's own rules. The reader before this one looked for
 * `location / {` and `proxy_pass` with patterns, so words inside a quoted text were taken for the path, and an `if`, a second `set`, an
 * `upstream` or another port could send the chat elsewhere while teemoon named a program that never saw it.
 *
 * Two steps. The text is split as nginx splits it ([Words], from `ngx_conf_read_token`). Then the servers that take the host are read
 * directive by directive, and only directives known to leave the path alone ([NEUTRAL]) are passed over: anything else in them is
 * [Read.Unread], which the walk shows as a path teemoon couldn't trace, never as a good one. So a new nginx feature is refused, not missed.
 * near.ai's recorded configurations use none of what is refused (NginxRecordedTest). Each rule was compared with nginx itself: the table is
 * fixtures/nginx/paths.json, the comparison tools/nginx_paths.py.
 *
 * What the file can't say: which of the machine's published ports the host's connections reach (near.ai's balancer decides). Every port with a
 * server that names the host must lead to one program. A port where none does is taken for another model's: near.ai's DeepSeek machines
 * give each model a TLS port of its own in one file. If the balancer sent the host there, its default server would take the chat unseen.
 */
object NginxText {
    sealed interface Read {
        /** No server's name matches the host. A default server might take it; that is never assumed. */
        data object NotServed : Read
        /** The one address every server that takes the host passes chats to. */
        data class To(val target: String) : Read
        data class Unread(val why: String) : Read
    }

    /**
     * nginx takes one dot off the end of a host before it looks for the server; whether what stands before it (the balancer, the certificate check) does too isn't known
     * here, so such a host isn't read.
     */
    fun read(conf: String, host: String): Read = if (host.endsWith(".")) Read.Unread("a host that ends in a dot") else try { served(conf, lower(host)) } catch (e: Refused) { Read.Unread(e.why) }

    /** Stands before a `$` that Compose replaces with a variable's value before nginx sees the text ([ChatPath]): teemoon doesn't know the value. */
    const val FILLED_IN = '\uE000'

    private class Refused(val why: String) : Exception(why)
    private fun refuse(why: String): Nothing = throw Refused(why)

    // MARK: words, as nginx splits them

    private class Directive(val words: List<String>, val block: List<Directive>?) {
        val name get() = words[0]
        fun everything(): Sequence<Directive> = sequence { yield(this@Directive); for (d in block.orEmpty()) yieldAll(d.everything()) }
    }

    /**
     * nginx's `ngx_conf_read_token`: a space is one of four characters; a quote or a `#` counts only where a word starts; a backslash takes the
     * next character with it, inside quotes and outside; `${` opens no block; a `}` inside a word is a letter; what follows a closing quote must
     * be a space, `;`, `{` or `)`.
     */
    private class Words(private val text: String) {
        private var at = 0

        /** The words up to the next `;`, `{` or `}`, and which it was; null in its place at the end of the text. */
        fun next(): Pair<List<String>, Char?> {
            val words = ArrayList<String>()
            while (true) {
                val c = text.getOrNull(at)
                when {
                    c == null -> if (words.isEmpty()) return words to null else refuse("nginx text that ends in a directive")
                    c in SPACES -> at++
                    c == '#' -> at = text.indexOf('\n', at).let { if (it < 0) text.length else it }
                    c == ';' || c == '{' || c == '}' -> {
                        if (words.isEmpty() != (c == '}')) refuse("an nginx directive in a form that isn't read")
                        at++
                        return words to c
                    }
                    c == '"' || c == '\'' -> words += quoted(c)
                    else -> words += plain()
                }
            }
        }

        private fun quoted(quote: Char): String {
            val start = ++at
            while (true) when (text.getOrNull(at)) {
                null -> refuse("nginx text that ends in a quoted word")
                '\\' -> at += 2
                quote -> break
                else -> at++
            }
            val word = unescaped(text.substring(start, at))
            at++
            if (text.getOrNull(at).let { it == null || it !in SPACES && it !in ";{)" }) refuse("nginx text right behind a quoted word")
            return word
        }

        private fun plain(): String {
            val start = at
            var variable = false
            while (true) {
                val c = text.getOrNull(at) ?: refuse("nginx text that ends in a word")
                if (c == '{' && variable) { at++; continue }
                variable = c == '$'
                if (c in SPACES || c == ';' || c == '{') break
                at += if (c == '\\') 2 else 1
            }
            return unescaped(text.substring(start, at))
        }

        private fun unescaped(word: String): String {
            if ('\\' !in word) return word
            val out = StringBuilder(word.length)
            var i = 0
            while (i < word.length) {
                val next = if (word[i] == '\\') word.getOrNull(i + 1) else null
                val c = when (next) { '"', '\'', '\\' -> next; 't' -> '\t'; 'r' -> '\r'; 'n' -> '\n'; else -> null }
                if (c == null) out.append(word[i++]) else { out.append(c); i += 2 }
            }
            return out.toString()
        }
    }

    private const val SPACES = " \t\r\n"
    private const val MAX_DEPTH = 16

    private fun parsed(words: Words, depth: Int): List<Directive> {
        if (depth > MAX_DEPTH) refuse("nginx blocks too deep")
        val out = ArrayList<Directive>()
        while (true) {
            val (line, end) = words.next()
            when (end) {
                ';' -> out += Directive(line, null)
                '{' -> {
                    // its body is Lua, which nginx splits by other rules
                    if (line[0].endsWith("_by_lua_block")) refuse("a program inside the nginx configuration")
                    out += Directive(line, parsed(words, depth + 1))
                }
                else -> if ((end == null) == (depth == 0)) return out else refuse("nginx braces that don't pair")
            }
        }
    }

    // MARK: which server takes the host

    private class Server(val directives: List<Directive>) {
        val names = directives.filter { it.name == "server_name" }.flatMap { it.words.drop(1) }
        /** The names as nginx compares them, each with its server. A pattern keeps its capitals: they say how it is read ([namePattern]). */
        val written = names.map { (if (it.startsWith("~")) it else lower(it)) to this }
    }

    /** More names than any file of near.ai's asks about by a factor of a hundred, over all ports; past it a file is one made to keep the phone busy. */
    private const val MAX_NAMES = 200_000

    private fun served(conf: String, host: String): Read {
        // Compose writes the value in before nginx splits the text, and a value may have braces and line ends in it: wherever it stands, a comment or a
        // word of a `map` included, it can be a server for the host. Never "not served" either.
        if (FILLED_IN in conf) refuse("an nginx configuration with a variable of Compose's")
        val root = parsed(Words(conf), 0)
        val all = root.flatMap { it.everything() }
        if (all.any { it.name == "include" }) refuse("an nginx include")
        // the main file has an `http` block; a file of conf.d is what stands inside one
        val https = root.filter { it.name == "http" }
        if (https.size > 1 || https.isNotEmpty() && root.any { it.name == "server" }) refuse("an nginx file in a form that isn't read")
        val level = if (https.isEmpty()) root else https[0].block.orEmpty()
        val servers = level.filter { it.name == "server" }.map { Server(it.block ?: refuse("an nginx server in a form that isn't read")) }

        val listeners = LinkedHashMap<String, LinkedHashSet<Server>>()   // a port, of IPv4 or IPv6, and its servers in the file's order
        for (server in servers) for (port in ports(server)) listeners.getOrPut(port) { LinkedHashSet() } += server
        // Ports with the same servers choose alike: never choose again for each, or many ports and many names take minutes (iOS the same).
        val asked = listeners.values.distinctBy { it.toList() }
        if (asked.sumOf { l -> l.sumOf { it.names.size.toLong() } } > MAX_NAMES) refuse("an nginx configuration with too many names")
        val matched = HashMap<String, Boolean>()   // a pattern is made and asked once, whatever the number of ports
        val takes = asked.mapNotNull { pick(it, host, matched) }.distinct()
        if (takes.isEmpty()) return Read.NotServed

        for (d in root) if (https.isNotEmpty() && d !== https[0] && d.name !in MAIN) refuse("an nginx directive that isn't read: ${d.name.take(40)}")
        for (d in level) if (d.name != "server" && d.name !in DEFINES) neutral(d)
        val around = Around(level)
        val targets = takes.map { target(it.directives, around, host) }
        if (targets.distinctBy { ChatPath.serviceName(it) }.size > 1) refuse("ports that lead to different programs for $host")
        return Read.To(targets[0])
    }

    private val portNumber = Regex("[0-9]{1,5}")
    private val listenOption = Regex("(?:backlog|rcvbuf|sndbuf|so_keepalive)=[A-Za-z0-9:]+")

    /** Where a server listens. An address only this machine reaches (loopback, a socket file) is no way in; any other single address isn't read. */
    private fun ports(server: Server): List<String> {
        val listens = server.directives.filter { it.name == "listen" }
        if (listens.isEmpty()) return listOf("80")
        return listens.mapNotNull { d ->
            val address = d.words.getOrNull(1) ?: refuse("an nginx listen that isn't read")
            val options = d.words.drop(2)
            if (options.any { it !in LISTEN && !listenOption.matches(it) }) refuse("an nginx listen that isn't read")
            if (address.startsWith("unix:") || onlyThisMachine(address)) return@mapNotNull null
            val v6 = address.startsWith("[::]")
            val port = if (v6) address.removePrefix("[::]").let { if (it.isEmpty()) "80" else if (it[0] == ':') it.drop(1) else "" }
                else when (val at = address.lastIndexOf(':')) { -1 -> if (address in ANY) "80" else address; else -> if (address.substring(0, at) in ANY) address.substring(at + 1) else "" }
            val number = if (portNumber.matches(port)) port.toInt() else refuse("an nginx listen that isn't read")
            (if (v6) "v6 " else "") + number
        }
    }
    private val ANY = setOf("*", "0.0.0.0")
    private val loopback = Regex("(?:127((?:\\.[0-9]{1,3}){3})|\\[::1\\])(?::[0-9]{1,5})?")
    /** `127.0.0.1` in numbers and whole, or `[::1]`: `127.box` is a name, which a hosts file may give any address. */
    private fun onlyThisMachine(address: String) = loopback.matchEntire(address)?.let { m -> m.groupValues[1].split('.').drop(1).all { it.toInt() <= 255 } } == true
    private val LISTEN = setOf("ssl", "http2", "default_server", "default", "deferred", "reuseport", "proxy_protocol")

    /**
     * nginx's choice on one port: an exact name, then the longest `*.x` or `.x`, then the longest `x.*`, then the first regular expression in the
     * file's order; of two equal names the first. `.x` is both `x` and `*.x`, and nginx drops it whole when either was taken before it, though
     * `x` then counts as taken (`ngx_hash_add_key`). null when none matches.
     */
    private fun pick(servers: Collection<Server>, host: String, matched: HashMap<String, Boolean>): Server? {
        val written = servers.flatMap { it.written }
        if (written.any { it.first == "\$hostname" }) refuse("an nginx server named by its machine")
        fun odd(n: String) = '*' in n && (n.count { it == '*' } > 1 || !(n.startsWith("*.") || n.endsWith(".*") && !n.startsWith(".")))
        if (written.any { !it.first.startsWith("~") && odd(it.first) }) refuse("an nginx name in a form that isn't read")
        val plain = HashSet<String>(); val wild = HashSet<String>()
        val names = written.filter { (n, _) -> when {
            n.startsWith(".") -> plain.add(n.drop(1)) && wild.add(n.drop(1))
            n.startsWith("*.") -> wild.add(n.drop(2))
            else -> n.startsWith("~") || plain.add(n)
        } }
        names.firstOrNull { it.first == host || it.first == ".$host" }?.let { return it.second }
        fun longest(length: (String) -> Int?) = names.mapNotNull { (n, s) -> length(n)?.let { it to s } }.maxByOrNull { it.first }?.second
        longest { n -> n.removePrefix("*").let { tail -> tail.length.takeIf { tail.startsWith(".") && host.endsWith(tail) && host.length > tail.length } } }?.let { return it }
        longest { n -> (n.length - 1).takeIf { n.endsWith(".*") && host.startsWith(n.dropLast(1)) && host.length > n.length - 1 } }?.let { return it }
        for (s in servers) for (n in s.names) if (n.startsWith("~") && matched.getOrPut(n) { namePattern(n.drop(1)).containsMatchIn(host) }) return s
        return null
    }

    /**
     * The regular expressions read: letters, digits, `\d`, `\.`, `.`, plain classes and groups, which PCRE (nginx), the JVM's engine and the phone's
     * all read alike. Others are refused: `[[:alpha:]]` and `\K` are other things to each. Few choices, so no name can keep the phone busy.
     * nginx asks for any case only of a pattern with a capital in it (`ngx_http_core_server_name`): `[9-a]` holds the capitals, and no small letter.
     */
    private fun namePattern(pattern: String): Regex {
        val choices = pattern.replace("(?:", "(").count { it in "?*+|" || it == ',' }
        if (pattern.length > 200 || choices > 4 || ")*" in pattern || ")+" in pattern || "){" in pattern || !readable.matches(pattern)) refuse("an nginx name pattern that isn't read")
        return runCatching { if (pattern.any { it in 'A'..'Z' }) Regex(pattern, RegexOption.IGNORE_CASE) else Regex(pattern) }.getOrNull() ?: refuse("an nginx name pattern that isn't read")
    }
    private val readable = Regex("\\^?(?:[A-Za-z0-9_-]|\\\\[.d-]|\\[\\^?(?:[A-Za-z0-9]-[A-Za-z0-9]|[A-Za-z0-9_.])+-?\\]|[.?*+|)]|\\((?:\\?:)?|\\{[0-9]{1,3}(?:,[0-9]{0,3})?\\})*\\$?")

    /** ASCII's letters alone, as nginx lowers them. Kotlin's `lowercase` also turns the Kelvin sign into a k. */
    private fun lower(s: String) = String(CharArray(s.length) { val c = s[it]; if (c in 'A'..'Z') c + 32 else c })

    // MARK: where that server passes the chat

    /** Directives that neither pass a request on nor send it to another location. Only what is listed is passed over. */
    private val NEUTRAL = setOf(
        "access_log", "error_log", "log_format", "log_not_found", "add_header", "default_type", "types", "charset", "etag", "server_tokens",
        "keepalive_timeout", "keepalive_requests", "keepalive_time", "send_timeout", "sendfile", "tcp_nopush", "tcp_nodelay", "http2",
        "client_max_body_size", "client_body_buffer_size", "client_body_timeout", "client_header_timeout", "client_header_buffer_size", "large_client_header_buffers",
        "gzip", "gzip_types", "gzip_proxied", "gzip_vary", "gzip_min_length", "gzip_comp_level",
        "server_names_hash_bucket_size", "server_names_hash_max_size", "map_hash_bucket_size", "map_hash_max_size", "types_hash_max_size", "types_hash_bucket_size",
        "variables_hash_max_size", "variables_hash_bucket_size", "proxy_headers_hash_max_size", "proxy_headers_hash_bucket_size",
        "proxy_http_version", "proxy_set_header", "proxy_hide_header", "proxy_pass_header", "proxy_redirect", "proxy_buffering", "proxy_request_buffering",
        "proxy_buffer_size", "proxy_buffers", "proxy_busy_buffers_size", "proxy_max_temp_file_size", "proxy_cache", "proxy_socket_keepalive",
        "proxy_connect_timeout", "proxy_read_timeout", "proxy_send_timeout", "proxy_next_upstream", "proxy_next_upstream_tries", "proxy_next_upstream_timeout",
        "limit_req", "limit_req_zone", "limit_req_status", "limit_conn", "limit_conn_zone", "limit_conn_status", "limit_rate", "limit_rate_after",
        "allow", "deny", "satisfy", "internal", "resolver_timeout",
        "ssl_certificate", "ssl_certificate_key", "ssl_protocols", "ssl_ciphers", "ssl_prefer_server_ciphers", "ssl_session_cache", "ssl_session_timeout",
        "ssl_session_tickets", "ssl_dhparam", "ssl_ecdh_curve", "ssl_early_data", "ssl_stapling", "ssl_stapling_verify", "ssl_trusted_certificate", "ssl_buffer_size",
    )
    /** Of the main file, beside `http`. */
    private val MAIN = setOf("user", "worker_processes", "worker_rlimit_nofile", "worker_shutdown_timeout", "pid", "error_log", "events", "daemon", "pcre_jit")
    /** They name something a server may use; [target] looks at what it uses. */
    private val DEFINES = setOf("map", "geo", "split_clients", "upstream")
    private const val DOCKERS_NAMES = "127.0.0.11"

    private fun neutral(d: Directive) {
        val fine = when (d.name) {
            // another resolver may give any address for a program's name
            "resolver" -> d.words.drop(1).all { it == DOCKERS_NAMES || '=' in it }
            "proxy_cache" -> d.words.drop(1) == listOf("off")
            // a log sent to a program may carry the request
            "access_log", "error_log" -> d.words.none { it.startsWith("syslog:") }
            else -> d.name in NEUTRAL
        }
        if (!fine || d.block != null && d.name != "types") refuse("an nginx directive that isn't read: ${d.name.take(40)}")
    }

    /** `return` with an answer of its own. A redirect isn't one: a client may follow it with the chat. */
    private fun answers(d: Directive) = d.name == "return" && d.block == null && d.words.size in 2..3 && d.words[1].let { it.length == 3 && it.all { c -> c in '0'..'9' } && it[0] != '3' }
    private fun onlyRefuses(d: Directive) = d.name == "if" && d.block.orEmpty().all(::answers)
    private fun onlyLimits(d: Directive) = d.name == "limit_except" && d.block.orEmpty().all { it.name == "deny" || it.name == "allow" }

    /** A chat may hit a more specific location than `/`: one that does anything but answer makes `/` unproven. */
    private fun other(location: Directive, host: String) {
        val inside = location.block ?: refuse("an nginx location that isn't read")
        if (location.everything().any { it.name.endsWith("_pass") }) refuse("another location in the server block for $host proxies")
        for (d in inside) when {
            d.name == "location" -> other(d, host)
            answers(d) || onlyRefuses(d) || onlyLimits(d) || d.name == "set" -> Unit
            else -> neutral(d)
        }
    }

    private val variable = Regex("\\$(?:([A-Za-z0-9_]+)|\\{([A-Za-z0-9_]+)\\})")
    private val address = Regex("https?://([A-Za-z0-9_][A-Za-z0-9_.-]*)(?::[0-9]{1,5})?(?:/.*)?")

    /** What stands around a server and can decide where its `proxy_pass` goes, lowered. Read once for all the servers that take the host. */
    private class Around(level: List<Directive>) {
        /** Words of a `map` and the like; one that is a variable is written there. */
        val defined = level.filter { it.name in DEFINES }.flatMap { it.words }.mapTo(HashSet(), ::lower)
        /** Words, anywhere, with a named group in them: it writes a variable too. */
        val grouped = level.asSequence().flatMap { it.everything() }.flatMap { it.words }.map(::lower).filter { w -> GROUPS.any { it in w } }.toList()
        val upstreams = level.filter { it.name == "upstream" }.mapTo(HashSet()) { lower(it.words.getOrElse(1) { "" }).substringBefore(':') }
    }
    private val GROUPS = listOf("(?<", "(?p<", "(?'")

    private fun target(server: List<Directive>, around: Around, host: String): String {
        val (bare, others) = server.filter { it.name == "location" }.partition { it.words == listOf("location", "/") }
        for (l in others) other(l, host)
        for (l in bare) for (d in l.block.orEmpty()) if (d.name == "location") other(d, host)
        val inside = bare.singleOrNull()?.block ?: refuse("no single location / for $host")
        for (d in server) if (d.name !in setOf("server_name", "listen", "location", "set") && !onlyRefuses(d)) neutral(d)
        for (d in inside) if (d.name !in setOf("proxy_pass", "location", "set") && !onlyRefuses(d) && !onlyLimits(d)) neutral(d)
        val pass = inside.singleOrNull { it.name == "proxy_pass" }?.words?.takeIf { it.size == 2 }?.get(1) ?: refuse("no single proxy_pass for $host")

        val set = variable.matchEntire(pass)?.let { lower(it.groupValues[1] + it.groupValues[2]) }
        val to = if (set == null) pass else {
            // `$1` is what the last pattern asked took (an `if`'s, the server's own name), whatever a `set` wrote there
            if (set[0] in '0'..'9') refuse("a proxy_pass variable that a pattern writes")
            // nginx knows a variable's name in any case, takes the last `set`, and lets a map or a named group write it too
            val elsewhere = "$$set" in around.defined || around.grouped.any { w -> GROUPS.any { it + set in w } }
            if (elsewhere) refuse("a proxy_pass variable that is written elsewhere")
            val sets = (server + inside).filter { it.name == "set" && lower(it.words.getOrElse(1) { "" }) == "$$set" }
            sets.singleOrNull()?.words?.takeIf { it.size == 3 }?.get(2) ?: refuse("a proxy_pass variable without a single value")
        }
        val program = address.matchEntire(to)?.takeIf { '$' !in to }?.groupValues?.get(1) ?: refuse("a proxy_pass address that isn't read")
        // an upstream block of that name is what nginx takes, whatever its servers are
        if (lower(program) in around.upstreams) refuse("an nginx upstream named like the program")
        return to
    }
}
