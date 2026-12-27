// ports: conformance/vendor/keyentry.json (the iPhone's kit, 2026-12-27)
package ai.teemoon.providers

/**
 * What a field that takes one provider's key makes of its text, pasted or typed: that provider's one key, or nothing. Every place a key enters asks
 * here (the forms, the key card at send, web search), with autodetect's own detector ([KeyPaste]): a field that only trimmed its ends took two keys
 * on one line for one, and both went to that provider (2026-12-27). The cases are the kit's (KeyEntryKitTest).
 */
object KeyEntry {

    /** Whose key a field takes: an app's own provider, one of [KeyProviderTable]'s at its own address, or, with neither, any other server's. */
    data class Place(val service: KeyService? = null, val server: KeyServer? = null, /** One of the user's own machines: this phone's network, a tailnet, a private address. */ val isOwnMachine: Boolean = false) {
        /** A server teemoon knows nothing of: it has no rule for its keys, so any one word is taken; at an own machine also one line with spaces in it. */
        val isCustom: Boolean get() = service == null && server == null

        companion object {
            val webSearch = Place(KeyService.BRAVE_SEARCH)

            fun at(endpoint: String): Place {
                // no address yet: nothing is asked or saved before there is one, and it is looked at again then
                val host = Provider.parsedHost(endpoint)?.lowercase() ?: return Place(isOwnMachine = true)
                if (Provider.isPrivateHost(host)) return Place(isOwnMachine = true)
                KeyService.entries.firstOrNull { it.preset != null && it.host == host }?.let { return Place(it) }
                if (Provider.isNearAIHost(host)) return Place(KeyService.NEAR_AI)
                return Place(server = KeyServer.atHost(host) ?: KeyServer.anthropic.takeIf { Provider.isAnthropicHost(host) })
            }
        }
    }

    sealed interface Read {
        data object Empty : Read
        data class Key(val key: String) : Read { override fun toString() = "Key(${KeyMask.ending(key)})" }
        /** Nothing is filled, saved or sent. [line]: what the app already says of such a text; null where it has no words for it. */
        data class Refused(val why: Why, val line: String?) : Read
    }

    enum class Why(val word: String) {
        NO_KEY("no key"),
        /** More than one key, and not exactly one of them this provider's. */
        SEVERAL("several"),
        /** One key, and some other provider's: by its start, its name or the words beside it. */
        ANOTHERS("another"),
        /** [NeverChatKey]. */
        NEVER("never"),
    }

    fun read(text: String, place: Place): Read {
        val all = KeyText.trimWhitespaceAndNewlines(text)
        if (all.isEmpty()) return Read.Empty
        val found = KeyPaste.parse(all).found
        if (place.isCustom) return readAny(all, found, spaces = place.isOwnMachine)
        if (found.size > 1) return found.filter { whose(it, place, all, alone = false) == Whose.OURS }.map { it.key }.distinct().singleOrNull()?.let(::taken) ?: Read.Refused(Why.SEVERAL, null)
        val row = found.singleOrNull() ?: return word(all, place)?.let(::taken) ?: noKey
        return when (whose(row, place, all, alone = true)) {
            Whose.OURS, Whose.UNKNOWN -> taken(row.key)
            Whose.NEVER -> Read.Refused(Why.NEVER, (row.verdict as? KeyPaste.Found.Verdict.NotAChatKey)?.let { KeyAddCopy.notAChatKey(it.never) })
            Whose.ANOTHERS -> Read.Refused(Why.ANOTHERS, lineFor(row, place))
        }
    }

    /**
     * A server teemoon knows nothing of: one word as it is (`user_1:pass`, `changeme`), unless it is a key variable or a known provider's key stands
     * among its words. [spaces]: one of the user's own machines, where one line with spaces in it is a key too (`my secret`), as it was in 1.2.1.
     */
    private fun readAny(text: String, found: List<KeyPaste.Found>, spaces: Boolean): Read {
        val keys = found.filter { it.key.isNotEmpty() }
        if (keys.size > 1) return Read.Refused(Why.SEVERAL, null)
        val assigned = assignment(text)
        if (assigned != null && isKeyVariable(assigned.first)) {
            val value = assigned.second.substringBefore(" #").trim(); val inside = unquoted(value)
            if (value.isEmpty()) return noKey
            if (CredentialHeaders.isSendable(inside) || spaces && inside != value && isPhrase(inside)) return Read.Key(inside)
        }
        val word = unquoted(bearers(text) ?: text)
        if (CredentialHeaders.isSendable(word)) return Read.Key(word)
        assigned?.second?.let { v -> unquoted(bearers(v) ?: v) }?.takeIf(CredentialHeaders::isSendable)?.let { return Read.Key(it) }
        keys.singleOrNull()?.let { return taken(it.key) }
        return if (spaces && isPhrase(word)) Read.Key(word) else noKey
    }

    /** Words with plain spaces between, on one line, and no key the detector knows. */
    internal fun isPhrase(text: String): Boolean = ' ' in text && text.trim() == text && CredentialHeaders.isSendable(text.replace(" ", "")) && KeyPaste.parse(text).found.all { it.verdict == KeyPaste.Found.Verdict.Unknown && it.hint == null }

    private fun isKeyVariable(name: String): Boolean = name.uppercase().let { it.endsWith("_KEY") || it.endsWith("_TOKEN") || it == "KEY" || it == "TOKEN" || it == "APIKEY" }
    private fun unquoted(s: String): String = if (s.length > 2 && s.first() == s.last() && s.first() in "\"'`") s.drop(1).dropLast(1) else s
    private fun bearers(s: String): String? = if (s.startsWith("Bearer ", ignoreCase = true)) s.substring(7).trim() else null

    /** The whole text as NAME=value or NAME: value, whatever the value; `export` before it. */
    private fun assignment(text: String): Pair<String, String>? {
        if (text.any { it == '\n' || it == '\r' }) return null
        val s = text.removePrefix("export ").removePrefix("set ").trim()
        val at = s.indexOfFirst { it == '=' || it == ':' }.takeIf { it > 0 } ?: return null
        val name = s.take(at).trim().trim('"', '\'')
        return if (name.isNotEmpty() && name[0] !in '0'..'9' && name.all { it == '_' || it == '-' || it.isKeyAlnum() }) name to s.substring(at + 1).trim() else null
    }

    private val noKey = Read.Refused(Why.NO_KEY, FirstRunScreensCopy.NO_KEYS_FOUND_BODY)
    private fun taken(key: String): Read = if (CredentialHeaders.isSendable(key) && !KeyPaste.isPlaceholder(key)) Read.Key(key) else noKey

    // Whose a found key is

    /** [UNKNOWN]: nothing says. Alone in a provider's own field it is taken; among others it is nobody's. */
    private enum class Whose { OURS, UNKNOWN, ANOTHERS, NEVER }

    /**
     * [alone]: the only key in the text, so the field it was put into says whose it is where nothing else does. Among others a bare sk- or Brave key is
     * nobody's until its variable or a word beside it names this provider.
     */
    private fun whose(row: KeyPaste.Found, place: Place, text: String, alone: Boolean): Whose {
        fun own(yes: Boolean) = if (yes) Whose.OURS else Whose.ANOTHERS
        return when (val v = row.verdict) {
            is KeyPaste.Found.Verdict.Service -> own(v.service == place.service)
            is KeyPaste.Found.Verdict.Server -> own(place.server == v.server)
            is KeyPaste.Found.Verdict.AskRegion -> own(place.server == v.server)
            is KeyPaste.Found.Verdict.Pasted -> own(at(v.to.base) == place && !place.isCustom)
            KeyPaste.Found.Verdict.AskBrave -> own((place.service == KeyService.BRAVE_SEARCH || place.service == KeyService.BRAVE_ANSWERS) && (alone || row.name != null || saysBrave(row.key, text, place)))
            is KeyPaste.Found.Verdict.Mismatch, is KeyPaste.Found.Verdict.BadAddress -> Whose.ANOTHERS
            is KeyPaste.Found.Verdict.NotAChatKey -> Whose.NEVER
            KeyPaste.Found.Verdict.AskSK, KeyPaste.Found.Verdict.Unknown ->
                if (row.hint?.let { !names(it, place) } == true) Whose.ANOTHERS
                // near.ai's keys start so, and many of the table's; the app's other providers' never do
                else if (v == KeyPaste.Found.Verdict.AskSK && place.service != KeyService.NEAR_AI && place.server?.onlyItsPrefixes != false) Whose.ANOTHERS
                else if (v == KeyPaste.Found.Verdict.AskSK && row.hint != null) Whose.OURS
                // words that name a provider whose keys never start so are no hint, but they say it is not this one's either
                else if (v == KeyPaste.Found.Verdict.AskSK && isAnyoneNamed(row.key, text)) Whose.ANOTHERS
                else Whose.UNKNOWN
        }
    }

    private fun isAnyoneNamed(key: String, text: String): Boolean {
        val lines = text.lines().map(::PasteLine)
        val at = lines.indexOfFirst { key in it.folded }
        return at >= 0 && PastedNames(lines).hint(at) != null
    }

    /** `my brave key: BSA…`: the key's own line says brave. One that says only search, or only answers, as well means that kind. */
    private fun saysBrave(key: String, text: String, place: Place): Boolean {
        val said = text.lines().firstOrNull { key in it }?.replace(key, " ")?.lowercase()?.split { !(it.isKeyAlnum() || it == '_') }.orEmpty()
        val search = "search" in said; val answers = "answers" in said
        return "brave" in said && (search == answers || place.service == if (search) KeyService.BRAVE_SEARCH else KeyService.BRAVE_ANSWERS)
    }
    private inline fun String.split(at: (Char) -> Boolean): Set<String> = map { if (at(it)) ' ' else it }.joinToString("").split(' ').toSet()
    private fun at(address: String) = Place.at(address)
    private fun names(hint: KeyHint, place: Place): Boolean = when (hint) { is KeyHint.Service -> hint.service == place.service; is KeyHint.Server -> hint.server == place.server }

    /** Whose it is, when the app can name it; a key and a name that disagree, as autodetect says it; null for an sk- key nobody can place. */
    private fun lineFor(row: KeyPaste.Found, place: Place): String? {
        fun like(name: String) = KeyAddCopy.looksLike(FirstRunScreensCopy.named(name))
        return when (val v = row.verdict) {
            is KeyPaste.Found.Verdict.Service -> like(v.service.displayName)
            is KeyPaste.Found.Verdict.Server -> like(v.server.label)
            is KeyPaste.Found.Verdict.AskRegion -> like(v.server.label)
            is KeyPaste.Found.Verdict.Pasted -> like(v.to.name)
            KeyPaste.Found.Verdict.AskBrave -> like("brave")
            is KeyPaste.Found.Verdict.Mismatch -> when (val g = v.looksLike) {
                is KeyPrefix.Guess.Service -> if (g.service == place.service) KeyAddCopy.MISMATCH else like(g.service.displayName)
                is KeyPrefix.Guess.Server -> if (g.server == place.server) KeyAddCopy.MISMATCH else like(g.server.label)
                else -> KeyAddCopy.MISMATCH
            }
            else -> when (val h = row.hint) { is KeyHint.Service -> like(h.service.displayName); is KeyHint.Server -> like(h.server.label); null -> null }
        }
    }

    // A text the detector finds nothing in

    private val plainNames = setOf("KEY", "API_KEY", "APIKEY", "TOKEN", "AUTHORIZATION")

    /**
     * The one word [text] is: alone, or the value of a plain name or of this provider's own variable. Null when it is anything more.
     */
    private fun word(text: String, place: Place): String? {
        var s = text.removePrefix("export ").trim()
        if (s.startsWith("{") && s.endsWith("}")) s = s.drop(1).dropLast(1).trim()
        val eq = s.indexOfFirst { it == '=' || it == ':' }
        val name = if (eq > 0) s.take(eq).trim().trim('"', '\'') else ""
        val isName = name.isNotEmpty() && name[0] !in '0'..'9' && name.all { it == '_' || it.isKeyAlnum() }
        val value = if (isName) s.substring(eq + 1) else ""
        // "abc==" is a key's own end, "user:secret" one word
        if (isName && value.isEmpty() && (name.uppercase() in plainNames || KeyPaste.meaning(name) != null)) return null   // a name with nothing behind it
        val assigns = isName && value.any { it != '=' } && (s[eq] == '=' || value[0].isWhitespace() || value[0] == '"')
        if (assigns) {
            val upper = name.uppercase()
            val own = upper in plainNames || KeyPaste.meaning(upper)?.let { m -> m == KeyPaste.NameMeaning.Service(place.service ?: return@let false) ||
                place.server != null && m == KeyPaste.NameMeaning.Server(place.server) || m == KeyPaste.NameMeaning.AskBrave && (place.service == KeyService.BRAVE_SEARCH || place.service == KeyService.BRAVE_ANSWERS) } == true
            if (own) s = value.trim() else return null
        }
        s = s.trimEnd(';', ',').trim().let { q -> if (q.length > 1 && q.first() == q.last() && q.first() in "\"'") q.drop(1).dropLast(1).trim() else q }
        if (s.startsWith("Bearer ", ignoreCase = true)) s = s.substring(7).trim()
        if (!CredentialHeaders.isSendable(s)) return null
        return s.takeIf { it.all { c -> c.isKeyAlnum() || c in "-_.+/=~" } }
    }
}
