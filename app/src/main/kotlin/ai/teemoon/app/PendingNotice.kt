// ports: teemoon/Providers/ProviderStore+Healing.swift (iOS v1.2.0; announceRetirements, pendingNoticeURL: the "tidied up" notice waits on disk until dismissed; iOS)
package ai.teemoon.app

/**
 * The notice text the Where sheet's "tidied up" banner shows, kept in the app's settings store ([Prefs], "teemoon-settings") until the user
 * dismisses it. Plain text, no secrets: the retired model's and its successor's names. An empty string is "nothing pending".
 */
class PendingNotice(private val prefs: Prefs) {
    fun read(): String? = prefs.getString(KEY)?.takeIf { it.isNotEmpty() }
    fun write(text: String?) = prefs.putString(KEY, text.orEmpty())

    companion object { const val KEY = "pending-retirement-notice" }
}
