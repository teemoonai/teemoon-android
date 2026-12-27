// android-first: iOS port pending (1.2.2)
package ai.teemoon.providers

/**
 * The first-run screens' strings that 1.2.2 adds or changes: the provider list, the key form, connect a computer, custom
 * server, the "send with nothing set up" alert and the downloading chip. Approved 2026-12-26: the lines the iPhone's SetupCopy and
 * KeyAddCopy name as approved; the rest is DRAFT until the maintainer sets it. This is the one place to change it (docs/flows/194-first-run/STRINGS.md lists each with the one it replaces).
 * Lowercase, plain. Nothing here makes a trust claim beyond where a key is stored and the one host it is sent to.
 */
object FirstRunScreensCopy {
    // the provider list
    const val AUTODETECT = "autodetect keys"
    /** The card's words, on both phones the same, approved 2026-12-26. */
    const val PASTE_A_KEY = "paste a key, or any text containing keys, like a .env file. teemoon detects each provider from the key's name or prefix."
    /** The card's one button, spelled as the iPhone's own paste button is. */
    const val PASTE_BUTTON = "Paste"
    const val CHECKS_KEYS = "teemoon checks keys with their provider. nothing else leaves your phone."
    /** The other way in, on places & keys, and the same list's heading under the card on "add cloud key". */
    const val PICK_INSTEAD = "pick a provider instead"
    const val PICK_INSTEAD_CAPTION = "then type or paste its key"
    const val OR_PICK = "or pick a provider"
    const val CUSTOM_SERVER = "custom server"
    const val CUSTOM_CAPTION = "any server with an OpenAI-style or Anthropic-style API"
    /** First run's two rows under "other places". */
    const val COMPUTER_ROW_CAPTION = "ollama, lm studio, llama.cpp or any llm engine"
    const val CLOUD_ROW_CAPTION = "near.ai, grok, openrouter and more"

    // autodetect keys: a paste that brings nothing, or no key, said in the card
    /** DRAFT: TalkBack's, on the button while the clipboard is read (a ring on the screen). */
    const val PASTE_READING = "reading"
    const val NOTHING_ARRIVED = "nothing arrived"
    const val NOTHING_ARRIVED_BODY = "copy the text again, then tap paste. from another device it can take a moment."
    const val NO_KEYS_FOUND = "no keys found"
    const val NO_KEYS_FOUND_BODY = "nothing here looks like an API key. copy the full key and paste again."
    const val SHOW_ALL = "show all"
    const val HIDE_ALL = "hide"

    // the key form
    const val KEY_PLACEHOLDER = "paste your key"
    fun getKey(provider: String) = "get ${aKey(provider)}"
    /** "a near.ai key", "an nvidia key" (it is said en-vidia). */
    private fun aKey(provider: String) = "${article(provider)} $provider key"
    /** "a", "an openai", "an nvidia" (it is said en-vidia). */
    fun article(provider: String) = if (provider.first() in "aeio" || provider == "nvidia") "an" else "a"
    /** A provider's name inside an approved line (2026-12-26): as the app writes it, except NVIDIA's own spelling. */
    fun named(provider: String) = if (provider.equals("nvidia", ignoreCase = true)) "NVIDIA" else provider
    fun keyStored(host: String?) = "encrypted by the Android keystore." + (host?.takeIf { it.isNotEmpty() }?.let { " sent only to $it." } ?: "")
    const val STARTING_MODEL = "the model you'll start with. switch any time."
    const val ADVANCED = "advanced"
    const val LABEL = "label"
    const val ADDRESS = "address"
    fun changeAddress(provider: String) = "change the address only if $provider gave you another one."

    // a rejected key, and one that couldn't be checked
    fun rejectedTips(provider: String) = "check that you copied the full ${named(provider)} key and that it's still active."
    const val REJECTED_TIPS_CUSTOM = "check that you copied all of it, and that it's for this server."
    /** The footer under a refused key, or one that couldn't be checked: it was sent to its own host, and kept nowhere. */
    fun nothingSaved(host: String?) = "nothing was saved." + (host?.takeIf { it.isNotEmpty() }?.let { " this key was sent only to $it." } ?: "")
    fun couldNotCheck(provider: String) = "couldn't reach ${named(provider)}"
    const val COULD_NOT_CHECK_BODY = "your key is still here. try again, or save it unchecked."
    const val TRY_AGAIN = "try again"
    const val SAVE_WITHOUT_CHECKING = "save without checking"

    // connect a computer, custom server
    const val CONNECT = "connect"
    const val CONNECTING = "connecting"
    const val HTTP_WARNING = "HTTP isn't encrypted. use it only on a trusted network."
    const val USE_HTTPS = "use https"
    const val USE_HTTP = "use http"
    const val API_KEY = "api key"
    const val OPTIONAL = "optional"
    const val IF_IT_NEEDS_ONE = "if it needs one"
    const val CUSTOM_FOOTER = "$CUSTOM_CAPTION."
    const val SERVER_NEEDS_A_KEY = "this server needs a key"
    fun isRunning(engine: String) = "is $engine running?"
    const val SAME_WIFI = "is this phone on the same Wi-Fi?"
    const val OLLAMA_HOST = "Ollama needs OLLAMA_HOST=0.0.0.0 to answer other devices."
    const val LM_STUDIO_NETWORK = "lm studio also needs \"serve on local network\" on."
    const val SAVE_NEEDS_A_MODEL = "add a model first, then save."

    // what "advanced" holds, said while it is closed
    const val IN_ADVANCED_KEY = "label, address"
    const val IN_ADVANCED_COMPUTER = "label, https, api key"
    const val IN_ADVANCED_CUSTOM = "label, http, api"

    // custom server › advanced: which api it speaks (ServerApi), found by "connect" unless one is chosen
    const val API = "api"
    const val API_AUTOMATIC = "automatic"
    const val API_CHAT_COMPLETIONS = "chat completions"
    const val API_MESSAGES = "messages"

    // send with nothing set up
    const val CHOOSE_WHERE_TITLE = "pick where models run"
    const val CHOOSE_WHERE_BODY = "pick your phone, computer, or a cloud key. your message stays here."
    const val CHOOSE_WHERE = "choose where"
}

/**
 * How a key is drawn at rest: enough of it to tell two keys apart, never enough to matter. The first six and the last four
 * characters only from [FULL_FROM]; only the last four from [TAIL_FROM]; a shorter key shows none of itself. It was ten characters
 * of anything from 20: half of a 20-character key on the screen (security review, 2026-12-22).
 */
object KeyMask {
    const val FULL_FROM = 24
    const val TAIL_FROM = 16
    fun masked(key: String): String = when {
        key.length >= FULL_FROM -> key.take(6) + "…" + key.takeLast(4)
        else -> ending(key)
    }

    /** The last four alone, to tell two keys apart in a sentence: the one way to draw a key's end. */
    fun ending(key: String): String = if (key.length >= TAIL_FROM) "…" + key.takeLast(4) else "•".repeat(minOf(key.length, 8))
}
