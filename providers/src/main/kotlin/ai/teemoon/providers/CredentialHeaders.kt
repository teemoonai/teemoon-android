// android-only file: the header names keys were actually sent under. A provider configured with its own header name had
// its key copied in full from a debug card on both (the local audit, an INFO since 3910, 2026-10-13). iOS took the same
// rule into DebugHeaderRedaction.swift at 6094a24 (audit gardener #3); conformance/redaction.json holds both to it.
package ai.teemoon.providers

import java.util.concurrent.ConcurrentHashMap

/** A stored or typed key that is not one key. Never says what it is. */
class UnsendableKey : java.io.IOException("not one key: nothing was sent")

/**
 * Every header name a transport has put a key under, lowercased. [OpenAiTransport] registers its custom
 * `authHeaderName` when it is built with a key; the debug copy path masks any registered name as well as the standard
 * four. Names only — never a value. Process-lifetime: a card copied later in the session still masks it.
 */
object CredentialHeaders {
    private val names: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun register(name: String) { if (name.isNotBlank()) names += name.trim().lowercase() }

    /**
     * The one way a key goes into request headers: under [authHeaderName] as-is (registered), else as
     * `Authorization: Bearer`. Every key-sending site calls this, so nothing sends a key under a name the redirect
     * filter and the copy mask do not know — only the chat transport registered at first, and the /models fetch, the
     * probes and OpenRouter's lists did not (the local audit of c0ed24c, 2026-10-13).
     */
    fun attach(headers: MutableMap<String, String>, apiKey: String, authHeaderName: String?, to: String? = null) {
        val key = checked(apiKey, to)
        if (key.isEmpty()) return
        if (authHeaderName != null) { register(authHeaderName); headers[authHeaderName] = key } else headers["Authorization"] = "Bearer $key"
    }

    /**
     * ONE KEY AND NOTHING ELSE: no space, no line break, no control character, no letter a header can't carry. Two keys on one line, saved as one,
     * went to one provider (2026-12-27). What fails this is never stored ([Keystore.save]) and never put in a header, wherever it came from.
     */
    fun isSendable(key: String): Boolean = key.isNotEmpty() && key.all { it in '!'..'~' }

    /**
     * The same for a key on its way to [url]. A server teemoon knows nothing of ([KeyEntry.Place.isCustom]) may have one with spaces inside, as llama.cpp's
     * --api-key takes (`my secret`): one saved by an earlier version is sent there as it was ([KeyEntry] says who can still enter one). Never with a line break or a control character, and never when a
     * known provider's key is in the text.
     */
    fun isSendable(key: String, url: String?): Boolean = isSendable(key) || url != null && KeyEntry.isPhrase(key) && KeyEntry.Place.at(url).isCustom

    /** Whether [key] may be stored for [url]: one with spaces only for one of the user's own machines. */
    fun mayStore(key: String, url: String?): Boolean = isSendable(key) || isSendable(key, url) && KeyEntry.Place.at(url!!).isOwnMachine

    /** [apiKey] trimmed, for a header. Throws [UnsendableKey] before there is a request. Empty stays empty: no key. */
    fun checked(apiKey: String, to: String? = null): String = apiKey.trim().also { if (it.isNotEmpty() && !isSendable(it, to)) throw UnsendableKey() }

    /** The same rule on a request that is made already: the value under any name a key rides in, "Bearer" and one space before it. */
    fun carriesUnsendable(name: String, value: String, url: String?): Boolean = name.lowercase() in all() && value.isNotEmpty() && !isSendable(value.removePrefix("Bearer "), url)

    fun isCredential(name: String): Boolean = name.trim().lowercase() in names

    /** The standard key-carrying names, which every transport may use without registering. */
    val STANDARD = setOf("authorization", "x-subscription-token", "x-api-key", "api-key")

    /** Every name a key may ride under right now: the standard ones and the registered ones. */
    fun all(): Set<String> = STANDARD + names
}
