// ports: teemoon/Views/Chat/DebugHeaderRedaction.swift (iOS v1.3.0; iOS took this file's rule there: stored keys and a provider's auth header name)
//
// Credentials never leave the device through a copied debug card, and the card on
// the screen shows a key as a saved one is drawn (KeyMask), never whole.
package ai.teemoon.app

import ai.teemoon.providers.KeyMask
import java.net.URLDecoder

object DebugHeaderRedaction {
    /** The UI-test host's display masking: nothing of the key at all, so a capture carries none of it. */
    @Volatile var displayMaskingActive: Boolean = false
    /**
     * The keys the app holds (AppState sets it): a copied header or query value containing one is masked whatever it is
     * called. Names alone missed a provider's own header name, and the catalogue fetch, probes and Brave attach keys
     * outside the chat transport (the local audit, 2026-10-13). Read only when something is copied.
     */
    @Volatile var storedSecrets: () -> Collection<String> = { emptyList() }

    /**
     * Free text as copied — a card's body, message, tool result or error: every stored key in it is masked. A provider
     * that echoes the key in a 401 body put it on the clipboard (the local audit of c0ed24c, 2026-10-13).
     */
    fun scrubStoredSecrets(text: String): String =
        runCatching { storedSecrets() }.getOrDefault(emptyList()).map { it.trim() }.filter { it.length >= 8 }
            .sortedByDescending { it.length }.fold(text) { acc, secret -> if (acc.contains(secret)) acc.replace(secret, mask(secret)) else acc }

    private fun carriesStoredSecret(value: String): Boolean =
        runCatching { storedSecrets() }.getOrDefault(emptyList()).any { it.length >= 8 && value.contains(it.trim()) }
    private val secretHeaders = ai.teemoon.providers.CredentialHeaders.STANDARD
    private val secretQueryParams = setOf("key", "api_key", "apikey", "api-key", "access_token", "accesstoken", "token", "auth", "auth_token", "subscription_token", "password", "secret")

    /**
     * The on-screen value: a credential keeps its scheme, and of the key what [KeyMask] shows of a saved one: the first six and last four of a
     * long key, nothing of a short one (the maintainer's call, 2026-12-23; it was whole). By the header's name alone: [storedSecrets]
     * reads the key store, which a drawing never does.
     */
    fun value(value: String, forName: String): String {
        if (!isCredential(forName)) return value
        val scheme = scheme(value)
        return scheme + if (displayMaskingActive) "••••••••••••••••" else KeyMask.masked(value.drop(scheme.length).trim())
    }

    private fun isCredential(name: String) = name.lowercase() in secretHeaders || ai.teemoon.providers.CredentialHeaders.isCredential(name)

    /**
     * The value as copied: a credential keeps its scheme and its last four characters, nothing else. A credential is one
     * of the standard four names, or a header a transport sent a key under (a provider's own `authHeaderName`).
     */
    fun copyValue(value: String, forName: String): String =
        if (isCredential(forName) || carriesStoredSecret(value)) mask(value) else value

    private val schemes = setOf("bearer", "basic", "token", "key", "apikey", "api-key", "bot")

    /** The value's scheme and its space, or nothing: a first word that is no known scheme can be the start of the key (the shared kit's rule). */
    private fun scheme(value: String): String =
        if (value.contains(' ') && value.substringBefore(' ').lowercase() in schemes) value.substringBefore(' ') + " " else ""

    private fun mask(value: String): String {
        val scheme = scheme(value); val trimmed = value.drop(scheme.length).trim()
        if (trimmed.length < 8) return "$scheme••••"
        return "$scheme••••…${trimmed.takeLast(4)}"
    }

    fun copyHeaderBlock(headers: Map<String, String>): String =
        headers.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}: ${copyValue(it.value, it.key)}" }

    /** A URL as copied: credential-shaped query parameters are masked, everything else byte-identical. */
    fun copyURLString(urlString: String): String {
        val mark = urlString.indexOf('?'); if (mark < 0) return urlString
        val base = urlString.substring(0, mark)
        var query = urlString.substring(mark + 1); var fragment = ""
        val hash = query.indexOf('#'); if (hash >= 0) { fragment = query.substring(hash); query = query.substring(0, hash) }
        var touched = false
        val pairs = query.split('&').map { pair ->
            val eq = pair.indexOf('='); if (eq < 0 || eq == pair.length - 1) return@map pair
            val rawName = pair.substring(0, eq); val rawValue = pair.substring(eq + 1)
            val name = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
            val value = runCatching { URLDecoder.decode(rawValue, "UTF-8") }.getOrDefault(rawValue)
            if (name.lowercase() !in secretQueryParams && !carriesStoredSecret(value)) return@map pair
            touched = true
            "$rawName=${mask(value)}"
        }
        if (!touched) return urlString
        return base + "?" + pairs.joinToString("&") + fragment
    }
}
