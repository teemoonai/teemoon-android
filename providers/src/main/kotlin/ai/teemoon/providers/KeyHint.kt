// ports: teemoon/Providers/KeyHint.swift @ iOS port pending (1.2.2)
package ai.teemoon.providers

/**
 * The one provider a pasted key's own line, or the line above, names in plain words ("DeepSeek 密钥：sk-…").
 * A hint only orders and preselects the answers to a question. Never send, check or save a key on it: the user confirms first.
 */
sealed interface KeyHint {
    data class Service(val service: KeyService) : KeyHint
    data class Server(val server: KeyServer) : KeyHint

    val label: String
        get() = when (this) {
            is Service -> service.displayName
            is Server -> server.label
        }

    /** The provider's two addresses are still to be chosen between after it is confirmed. */
    val regions: KeyServer? get() = (this as? Server)?.server?.takeIf { it.asksRegion }

    /** Whether this provider could have given out a key that starts like this: the rule its variable name follows. */
    fun fits(guess: KeyPrefix.Guess?): Boolean =
        guess == null || (guess == KeyPrefix.Guess.AskSK && (this is Server && !server.onlyItsPrefixes || this == Service(KeyService.NEAR_AI)))
}

/** Who each line of a paste names. */
internal class PastedNames(pasted: List<PasteLine>) {
    private class Entry(val hint: KeyHint, val words: List<String>) : Words(words)
    private open class Words(words: List<String>) {
        /** Names in another script stand anywhere. */
        val local = words.filterNot { w -> w.all { it.code < 0x80 } }
        val latin = words.filter { w -> w.all { it.code < 0x80 } }

        fun isIn(line: String): Boolean = local.any { it in line } || latin.any { holdsWord(line, it) }

        /** A whole word: neighbours not [a-z0-9_]. Plain searching, not a regex: 66 of them a line were most of a long paste's time. */
        private fun holdsWord(line: String, word: String): Boolean {
            var at = line.indexOf(word)
            while (at >= 0) {
                if (!isWordUnit(line.getOrNull(at - 1)) && !isWordUnit(line.getOrNull(at + word.length))) return true
                at = line.indexOf(word, at + 1)
            }
            return false
        }
        private fun isWordUnit(c: Char?) = c != null && (c in 'a'..'z' || c in '0'..'9' || c == '_')
    }

    /** A hint, and the line that said it. */
    data class Said(val hint: KeyHint, val line: Int)

    private val lines: List<String> = pasted.map { it.folded }
    /** Lines whose own key took their name. */
    private val spent = HashSet<Int>()
    private val named = HashMap<Int, List<KeyHint>>()
    private val held = HashMap<String, Boolean>()

    /** Line [i] has a key, or a broken one: what it says is about that key, not the next line's. */
    fun spend(i: Int) { spent += i }

    private fun named(i: Int): List<KeyHint> = named.getOrPut(i) {
        // the line's words, without what is long enough to be a key
        val line = lowered(longWord.replace(lines[i], " "))
        val all = entries.filter { it.isIn(line) }.map { it.hint }
        // "openai compatible" is said of every other provider.
        if (KeyProviderTable.compatibleWords.any { it in line }) all.filter { it != openAI } else all
    }

    /** The provider that line [i], or the line above when it names none, names alone; and which line did. */
    fun hint(i: Int): Said? {
        val own = named(i)
        if (own.isNotEmpty()) return own.singleOrNull()?.let { Said(it, i) }
        if (i == 0 || i - 1 in spent) return null
        return named(i - 1).singleOrNull()?.let { Said(it, i - 1) }
    }

    /**
     * "china", when the paste holds that address of the provider, or its Chinese name stands on the key's line or the one above, and the
     * other address is nowhere in it. Only ever a preselection: the region question still comes. The line is null for an address.
     */
    fun region(server: KeyServer, i: Int): Pair<KeyServer.Address, Int?>? {
        val china = server.addresses.takeIf { server.asksRegion }?.firstOrNull { it.region == "china" } ?: return null
        if (server.addresses.any { it != china && holds(it.host) }) return null
        val local = server.spoken.filterNot { w -> w.all { it.code < 0x80 } }
        listOf(i, i - 1).firstOrNull { l -> l >= 0 && (l == i || l !in spent) && local.any { it in lines[l] } }?.let { return china to it }
        return if (holds(china.host)) china to null else null
    }

    /** Whether the key's line, or the one above, says "china" in words of its own: never read out of an address or a longer word. */
    fun saysChina(i: Int): Boolean = listOf(i, i - 1).any { l ->
        l >= 0 && (l == i || l !in spent) && lowered(withoutAddresses(longWord.replace(lines[l], " "))).let { line -> CHINA.isIn(line) }
    }

    /** Asked once per host: a paste of thousands of keys for one provider would read every line again for each. */
    private fun holds(host: String): Boolean = held.getOrPut(host) {
        val whole = Regex("(?<![A-Za-z0-9.-])" + Regex.escape(host) + "(?![A-Za-z0-9-]|\\.[A-Za-z0-9])")
        lines.any { host in it && whole.containsMatchIn(it) }
    }

    companion object {
        private val entries: List<Entry> by lazy {
            KeyProviderTable.presetSpoken.map { (s, words) -> Entry(KeyHint.Service(s), words) } + KeyProviderTable.servers.map { Entry(KeyHint.Server(it), it.spoken) }
        }
        private val openAI: KeyHint? by lazy { KeyServer.named("OPENAI_API_KEY")?.let { KeyHint.Server(it) } }
        private val CHINA = Words(listOf("china", "中国", "中國"))
        /**
         * A host or a URL: a run of its characters with a dot or a slash between two of them. The run first, then the look inside it: one
         * pattern for both read a line of marks from every one of its characters, for each key (2026-12-23: 160,000 characters did not end).
         */
        private val addressRun = Regex("[A-Za-z0-9._~:/?#@&=%+-]+")
        private val addressMark = Regex("[A-Za-z0-9][./]+[A-Za-z0-9]")
        private fun withoutAddresses(line: String) = addressRun.replace(line) { if (addressMark.containsMatchIn(it.value)) " " else it.value }
        private val longWord = Regex("[A-Za-z0-9_-]{20,}")

        /** ASCII in lower case, everything else as it is. */
        fun lowered(text: String): String = if (text.none { it in 'A'..'Z' }) text else String(CharArray(text.length) { text[it].let { c -> if (c in 'A'..'Z') c + 32 else c } })

        private fun words(hint: KeyHint): List<String> = entries.firstOrNull { it.hint == hint }?.words.orEmpty()

        fun isName(word: String, hint: KeyHint): Boolean = word in words(hint)

        /** Whether [text] ends in one of the provider's own names. */
        fun ends(text: String, hint: KeyHint): Boolean = words(hint).any { text.endsWith(it) }
    }
}
