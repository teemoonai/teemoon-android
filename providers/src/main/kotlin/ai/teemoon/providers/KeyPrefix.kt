// ports: teemoon/Providers/KeyPrefix.swift @ iOS port pending (1.3) (#65 onboarding, the iOS play line)
package ai.teemoon.providers

import java.net.URI

/**
 * A service a pasted key can be for. [word] is the conformance fixture's word (conformance/vendor/keypaste.json).
 *
 * Which service a key is for is guessed on the phone from how it starts — never by trying it against providers
 * (#65 brief: "never try one key against several providers").
 */
enum class KeyService(val word: String) {
    NEAR_AI("near.ai"),
    OPEN_ROUTER("openrouter"),
    GROK("grok"),
    FIREWORKS("fireworks"),
    NVIDIA("nvidia"),
    BRAVE_ANSWERS("brave-answers"),
    /** The web-search key (AppSettings' brave grounding key), not a chat provider. */
    BRAVE_SEARCH("brave-search");

    /** The setup this key is saved under; null for the web-search key. */
    val preset: Provider?
        get() = when (this) {
            NEAR_AI -> Provider.nearAI
            OPEN_ROUTER -> Provider.openRouter
            GROK -> Provider.grok
            FIREWORKS -> Provider.fireworks
            NVIDIA -> Provider.nvidia
            BRAVE_ANSWERS -> Provider.braveAnswers
            BRAVE_SEARCH -> null
        }

    /** The name screens show ("openrouter", "web search"). */
    val displayName: String get() = preset?.name?.lowercase() ?: WEB_SEARCH_NAME

    /** The host this key is sent to. The web-search key goes to the web-search tool's host. */
    val host: String?
        get() = when (this) {
            BRAVE_SEARCH -> "api.search.brave.com"
            else -> preset?.let { runCatching { URI(it.endpoint).host?.lowercase() }.getOrNull() }
        }

    companion object {
        /** DRAFT (KeyAddCopy.webSearchName on iOS). */
        const val WEB_SEARCH_NAME = "web search"

        fun forWord(word: String): KeyService? = entries.firstOrNull { it.word == word }

        fun service(forPreset: Provider): KeyService? = entries.firstOrNull { it.preset?.id == forPreset.id }
    }
}

object KeyPrefix {
    sealed interface Guess {
        data class Service(val service: KeyService) : Guess
        /** BSA: Brave gives out look-alike keys for web search and for brave answers. */
        data object AskBrave : Guess
        /** A bare sk-: near.ai, or another openai-compatible server. Never guessed. */
        data object AskSK : Guess
        /** A provider that is not a preset ([KeyProviderTable]). */
        data class Server(val server: KeyServer) : Guess
        data class NotAChatKey(val never: NeverChatKey) : Guess

        val isDefinite: Boolean get() = this is Service || this is Server

        /** The conformance fixture's word. */
        val word: String
            get() = when (this) {
                is Service -> service.word
                AskBrave -> "ask:brave"
                AskSK -> "ask:sk"
                is Server -> server.label
                is NotAChatKey -> "never:${never.label}"
            }
    }

    /**
     * First match wins: sk-or-v1- must stay ahead of sk-, or an OpenRouter key falls through to the bare-sk- ask. (Anthropic's
     * sk-ant- is [KeyProviderTable]'s, tried first.) The table is the
     * kit's `prefixes`; change both or the kit test fails. Providers that are not presets are [KeyProviderTable]'s.
     */
    val table: List<Pair<String, Guess>> = listOf(
        "sk-or-v1-" to Guess.Service(KeyService.OPEN_ROUTER),
        "xai-" to Guess.Service(KeyService.GROK),
        "nvapi-" to Guess.Service(KeyService.NVIDIA),
        "fw_" to Guess.Service(KeyService.FIREWORKS),
        "BSA" to Guess.AskBrave,
        "sk-" to Guess.AskSK,
    )

    /**
     * Case-sensitive, on the value with whitespace and line ends trimmed (Foundation's `.whitespacesAndNewlines`). [KeyProviderTable]
     * first: its sk-ant- and sk-proj- are narrower than this table's sk-.
     */
    fun guess(value: String): Guess? {
        val v = KeyText.trimWhitespaceAndNewlines(value)
        KeyProviderTable.neverChat.firstOrNull { it.prefix.matches(v) }?.let { return Guess.NotAChatKey(it) }
        KeyProviderTable.servers.firstOrNull { s -> s.prefixes.any { it.matches(v) } }?.let { return Guess.Server(it) }
        val guess = table.firstOrNull { v.startsWith(it.first) }?.second
        if (guess == Guess.AskSK && KeyProviderTable.OPEN_AI_MARKER in v) KeyServer.named("OPENAI_API_KEY")?.let { return Guess.Server(it) }
        return guess
    }
}

/** Foundation's character sets, as the Swift parser reads them, on UTF-16 units. */
internal object KeyText {
    /** `CharacterSet.whitespaces`: general category Zs and U+0009. */
    fun isWhitespace(c: Char): Boolean = c == '\t' || Character.getType(c) == Character.SPACE_SEPARATOR.toInt()

    /** `CharacterSet.whitespacesAndNewlines`: the above, U+000A–U+000D, U+0085, U+2028, U+2029. */
    fun isWhitespaceOrNewline(c: Char): Boolean =
        isWhitespace(c) || c in '\u000A'..'\u000D' || c == '\u0085' || c == '\u2028' || c == '\u2029'

    /**
     * The first code point of the last character as Swift counts characters: an accent or a vowel sign belongs to the letter before
     * it, so a word that ends in one still ends in a letter. And where that character starts.
     */
    fun lastCharacter(s: String): Pair<Int, Int>? {
        var end = s.length
        while (end > 0) {
            val cp = s.codePointBefore(end); end -= Character.charCount(cp)
            if (end == 0 || !isMark(cp)) return end to cp
        }
        return null
    }

    private fun isMark(cp: Int): Boolean = when (Character.getType(cp)) {
        Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt() -> true
        else -> false
    }

    /** Swift's `Character.isLetter || isNumber`, on code points (numbers: Nd, Nl, No). */
    fun isLetterOrNumber(cp: Int): Boolean = Character.isAlphabetic(cp) || when (Character.getType(cp)) {
        Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt() -> true
        else -> false
    }

    fun trimWhitespace(s: String): String = s.trim { isWhitespace(it) }
    fun trimWhitespaceAndNewlines(s: String): String = s.trim { isWhitespaceOrNewline(it) }
}
