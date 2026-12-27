// ports: teemoon/Providers/PastedAddress.swift @ iOS port pending (1.2.2)
package ai.teemoon.providers

/**
 * FOO_BASE_URL, FOO_API_BASE, FOO_ENDPOINT or FOO_API_URL in a paste, for the key of the same stem.
 * The text chose this address, not teemoon. Read it strictly: anything unusual is unreadable, never repaired.
 */
sealed interface PastedAddress {
    /** Why a key's pasted address can't be used. The key is then never sent, not even to the provider its name says. */
    sealed interface Problem {
        /** http to a host that is not on a private network. */
        data class NotHttps(val host: String) : Problem
        /** Not a plain web address: a placeholder, a sign-in name, a query. */
        data object Unreadable : Problem
        /** Two different addresses for one name. */
        data object Several : Problem
    }

    data class Url(val scheme: String, val authority: String, val path: String) : PastedAddress
    data class Bad(val problem: Problem) : PastedAddress

    /** A pasted address as a base, and the API its path (or the key's name) says; null when nothing said. */
    data class Base(val base: String, val api: Provider.WireFormat?)

    companion object {
        val suffixes = listOf("_API_BASE_URL", "_BASE_URL", "_API_BASE", "_API_ENDPOINT", "_ENDPOINT", "_API_URL")
        val keySuffixes = listOf("_API_KEY", "_KEY", "_API_TOKEN", "_TOKEN")

        fun stemOfAddressName(name: String): String? = stem(name, suffixes)
        fun stemOfKeyName(name: String): String? = stem(name, keySuffixes)

        private fun stem(name: String, endings: List<String>): String? {
            val upper = name.uppercase()
            val ending = endings.firstOrNull { upper.endsWith(it) } ?: return null
            return upper.dropLast(ending.length).ifEmpty { null }
        }

        /** Never loosen this to a URL parser: a sign-in name (`user@host`) must not parse. */
        val shape = Regex("""^(https?)://([a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?)(:[0-9]{1,5})?((?:/[a-z0-9._~-]+)*)/*$""", RegexOption.IGNORE_CASE)

        /** Longer is no address: the matcher takes stack for every part of a path. */
        private const val MAX_LENGTH = 2_000

        fun of(raw: String): PastedAddress {
            // ASCII alone: the shape ignores case, and so takes the Kelvin sign and the long s for k and s, and on a phone the dotted capital I for i.
            val m = raw.takeIf { r -> r.length <= MAX_LENGTH && r.all { it.code < 0x80 } }?.let { shape.matchEntire(it) } ?: return Bad(Problem.Unreadable)
            fun part(i: Int) = m.groups[i]?.value.orEmpty()
            val scheme = part(1).lowercase(); val host = part(2).lowercase(); val path = part(4)
            var port = part(3)
            if ((port.isNotEmpty() && port.drop(1).toInt() !in 1..65535) || ".." in host ||
                host.split('.').any { it.startsWith("xn--") || it.length > 63 } ||   // another script's letters, spelled in ASCII; no name has a longer part, and OkHttp refuses one
                path.split('/').any { p -> p.isNotEmpty() && p.all { it == '.' } }) return Bad(Problem.Unreadable)
            if (port == (if (scheme == "https") ":443" else ":80")) port = ""
            if (scheme != "https" && !Provider.isPrivateHost(host)) return Bad(Problem.NotHttps(host + port))
            return Url(scheme, host + port, path)
        }

        /** The table address this one is: the same https host with the same path, none, or a /v1 where the table has none. */
        fun isSame(url: Url, base: String): Boolean {
            if (url.scheme != "https" || url.authority != host(base)) return false
            val known = path(base); val typed = trimmed(url.path).first
            return typed == known || typed.isEmpty() || (known.isEmpty() && typed == "/v1")
        }

        /** The host of an address out of the app's own tables, which are plain (KeyProviderTableTest). */
        fun host(base: String): String = base.substringAfter("://").substringBefore('/').lowercase()
        private fun path(base: String): String = base.substringAfter("://").let { s -> s.indexOf('/').let { if (it < 0) "" else s.substring(it) } }

        /** The path without the request's own ending, and which API that ending is; null when it had none. */
        private fun trimmed(path: String): Pair<String, Provider.WireFormat?> = when {
            path.endsWith("/chat/completions") -> path.removeSuffix("/chat/completions") to Provider.WireFormat.OPENAI_CHAT
            path.endsWith("/v1/messages") -> path.removeSuffix("/messages") to Provider.WireFormat.ANTHROPIC_MESSAGES
            else -> path to null
        }

        /**
         * The base a custom server is saved with, as its own form writes it: /v1 for a bare host. A Messages address ([messages], or a
         * path that ends in /anthropic) always gets its /v1. An address that says nothing stays null, for [ServerApi.ask] to find out.
         */
        fun base(url: Url, messages: Boolean): Base {
            var (path, api) = trimmed(url.path)
            val bare = path.removeSuffix("/v1")
            if (messages || bare.endsWith("/anthropic")) api = Provider.WireFormat.ANTHROPIC_MESSAGES
            if (path.isEmpty() || (api == Provider.WireFormat.ANTHROPIC_MESSAGES && !path.endsWith("/v1"))) path += "/v1"
            return Base("${url.scheme}://${url.authority}$path", api)
        }
    }
}

/** Every pasted address by stem. */
internal class PastedAddresses(lines: List<PasteLine>) {
    private val byStem = HashMap<String, MutableList<Pair<Int, PastedAddress>>>()

    init {
        lines.forEachIndexed { i, line ->
            if (':' !in line.folded && '=' !in line.folded) return@forEachIndexed
            val comment = commentStart(line.folded)
            for (m in assignment.findAll(line.folded)) {
                val stem = PastedAddress.stemOfAddressName(m.groups[1]!!.value) ?: continue
                if (m.range.first >= comment) continue
                byStem.getOrPut(stem) { mutableListOf() } += i to PastedAddress.of(value(line, m.range.last + 1))
            }
        }
    }

    private val resolved = HashMap<String, Pair<PastedAddress, List<Int>>>()
    private val handedOut = HashSet<String>()

    /**
     * The address and the lines it stands on. Worked out once per stem, and its lines handed out once: the same name thousands of times
     * over (a paste of 20,000 `FOO_API_KEY` / `FOO_BASE_URL` pairs) read every one of its address lines again for each key, 20 s on a
     * desktop JVM where it now takes under one (2026-12-22).
     */
    fun address(keyName: String): Pair<PastedAddress, List<Int>>? {
        val stem = PastedAddress.stemOfKeyName(keyName) ?: return null
        val (address, lines) = resolved.getOrPut(stem) {
            val all = byStem[stem] ?: return null
            val first = all.first().second
            (if (all.all { it.second == first }) first else PastedAddress.Bad(PastedAddress.Problem.Several)) to all.map { it.first }
        }
        return address to if (handedOut.add(stem)) lines else emptyList()
    }

    /** A key the address said nothing about gave its lines back: the next key of that name may still use them. */
    fun unused(keyName: String) { PastedAddress.stemOfKeyName(keyName)?.let(handedOut::remove) }

    private companion object {
        val assignment = Regex("""(?<![A-Za-z0-9_-])["']?([A-Za-z_][A-Za-z0-9_]*)["']?[ \t]*[:=][ \t]*["']?(?=[^\s\p{Z}\x85"',;}])""")
        const val ENDS = "\"',;}"

        /**
         * The address as it was typed, to the end of its word. A full-width mark ends it too, but where the host could go on behind one
         * it stays in, and the address is unreadable.
         */
        fun value(line: PasteLine, start: Int): String {
            var i = start
            // the parts between slashes so far: past the second one the host is over. Counted as it goes, never again per mark
            var parts = 0; var inPart = false
            while (i < line.plain.length) {
                val typed = line.plain[i]; val read = line.folded[i]
                if (typed != read || typed in "\u3002\uFF61\uFF08\uFF09") {
                    val next = line.plain.getOrElse(i + 1) { ' ' }
                    if (read == '"' || read == '\'' || next.code > 0x7F || next == ' ' || parts > 2) break
                } else if (read in ENDS || KeyText.isWhitespace(read)) break
                if (typed == '/') inPart = false else if (!inPart) { inPart = true; parts += 1 }
                i += 1
            }
            return line.plain.substring(start, i)
        }

        /** Where the line's comment starts, or its length: `# FOO_BASE_URL=…` is an example, not the address in use. Found once a line, never once an address. */
        fun commentStart(line: String): Int {
            val first = line.indexOfFirst { !KeyText.isWhitespace(it) }.let { if (it < 0) line.length else it }
            if (line.startsWith("#", first) || line.startsWith("//", first)) return first
            return listOf(line.indexOf(" #"), line.indexOf("\t#")).filter { it >= 0 }.minOrNull()?.let { it + 2 } ?: line.length
        }
    }
}
