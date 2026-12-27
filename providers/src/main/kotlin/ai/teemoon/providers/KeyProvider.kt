// ports: teemoon/Providers/KeyProvider.swift @ iOS port pending (1.2.2)
package ai.teemoon.providers

/*
 * Where a pasted key can go beside the app's presets: a provider in KeyProviderTable, or an address pasted with it.
 * A key goes to one host only. Never add a fallback host, and never guess a region.
 */

/** Swift's `isASCII && (isLetter || isNumber)`: the characters a key is made of, less `-` and `_`. */
internal fun Char.isKeyAlnum(): Boolean = this in '0'..'9' || this in 'A'..'Z' || this in 'a'..'z'

/** How a provider's keys start, and what must follow for it to be a key and not a word. */
data class KeyStart(val prefix: String, val body: Body) {
    enum class Body { ANY, ALNUM, ALNUM_WITH_DIGIT }

    fun matches(value: String): Boolean {
        if (!value.startsWith(prefix)) return false
        val rest = value.substring(prefix.length)
        return when (body) {
            Body.ANY -> true
            Body.ALNUM -> rest.all { it.isKeyAlnum() }
            Body.ALNUM_WITH_DIGIT -> rest.all { it.isKeyAlnum() } && rest.any { it in '0'..'9' }
        }
    }
}

/** A provider that is not a preset: its key is saved as a custom server. */
data class KeyServer(
    val label: String,
    val names: List<String>,
    /** How people write it, lower case. For a hint only ([KeyHint]). */
    val spoken: List<String>,
    val prefixes: List<KeyStart> = emptyList(),
    val addresses: List<Address>,
    /** Speaks Anthropic's Messages API. */
    val messages: Boolean = false,
    /** Its keys all start with one of [prefixes]: a bare sk- under its name is a mismatch, and its name is no hint for one (anthropic). */
    val onlyItsPrefixes: Boolean = false,
) {
    /** [region]: "international" / "china"; null for a provider with one address. */
    data class Address(val region: String?, val base: String) {
        val host: String get() = PastedAddress.host(base)
    }

    /** Two addresses: the user picks, and the key goes only there. */
    val asksRegion: Boolean get() = addresses.size > 1

    fun destination(address: Address): KeyDestination = KeyDestination(label, address.base,
        if (messages) Provider.WireFormat.ANTHROPIC_MESSAGES else Provider.WireFormat.OPENAI_CHAT, fromPaste = false)

    override fun toString() = "KeyServer($label)"

    companion object {
        private val byName: Map<String, KeyServer> by lazy { buildMap { KeyProviderTable.servers.forEach { s -> s.names.forEach { putIfAbsent(it, s) } } } }
        private val bases: Set<String> by lazy { KeyProviderTable.servers.flatMap { s -> s.addresses.map { it.base } }.toSet() }

        private val hosts: Set<String> by lazy { KeyProviderTable.servers.flatMap { s -> s.addresses.map { it.host } }.toSet() }

        fun named(upperName: String): KeyServer? = byName[upperName]

        /** Anthropic's own: the one entry whose name or key makes a pasted address a Messages one ([KeyPairing]). Its setup is [Provider.anthropic]. */
        val anthropic: KeyServer by lazy { byName.getValue("ANTHROPIC_API_KEY") }

        /** One of the table's own addresses, exactly: some have no path, and theirs is not missing a `/v1` ([ServerApi.base]). */
        fun isOwnAddress(base: String): Boolean = base.lowercase() in bases

        /** The table says which API this host speaks: its `/models` is there, and which header it reads a key from. */
        fun knows(host: String?): Boolean = host != null && host.lowercase() in hosts

        fun atHost(host: String): KeyServer? = KeyProviderTable.servers.firstOrNull { s -> s.addresses.any { it.host == host } }
    }
}

/** A key that can't chat: named, never sent, never saved. */
data class NeverChatKey(val prefix: KeyStart, val label: String, val why: Why) {
    override fun toString() = "NeverChatKey($label)"
    enum class Why(val word: String) {
        ADMIN("admin"), NO_CHAT_API("no_chat_api"), NOT_AI("not_ai"), ACCOUNT("account"),
        NEEDS_WORKSPACE_ADDRESS("needs_workspace_address"), ORGANIZATION("organization"),
    }
}

/** The one place a key that has no preset goes. */
data class KeyDestination(
    /** The fixture's name for it: a table entry's, or the pasted address's host. Never a name out of the text. */
    val label: String,
    /** No trailing slash, no /chat/completions. */
    val base: String,
    /** What the table or the pasted address says it speaks; null leaves it to the server's own list ([ServerApi.ask]). */
    val api: Provider.WireFormat?,
    /** The address came from the pasted text: show [host], and send nothing there until the user taps save. */
    val fromPaste: Boolean,
) {
    /** Host, and the port when one is written. */
    val host: String get() = base.substringAfter("://").substringBefore('/')

    /**
     * What the row is titled. For an address out of the paste always its host: the text also chose the variable's name, and
     * `OPENAI_PROD_BASE_URL` beside a stranger's address would have titled that server "openai prod".
     */
    val name: String get() = if (fromPaste) host else label

    /** What is saved: the wire is read back from this path ([Provider.wireFormat]). [found] is what the server's own list said. */
    fun endpoint(found: Provider.WireFormat? = null): String = ServerApi.endpoint(base, api ?: found ?: Provider.WireFormat.OPENAI_CHAT)

    /**
     * The setup it is saved as: the app's own when this is its address (a preset, or Anthropic's, which is a custom server too), else
     * a custom server. No model: the key's own list names one ([AddKeysModel]). A pasted address teemoon knows is named by the table.
     */
    fun provider(found: Provider.WireFormat? = null, authHeaderName: String? = null): Provider {
        val endpoint = endpoint(found)
        val key = Provider.presetMatchKey(endpoint)
        return Provider.known.firstOrNull { it.presetMatchKey == key }
            ?: Provider(id = "autodetected:$base", name = if (fromPaste) KeyServer.atHost(host)?.label ?: host else label,
                endpoint = endpoint, model = "", authHeaderName = authHeaderName)
    }
}
