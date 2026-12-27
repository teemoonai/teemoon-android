// ports: teemoon/Presentation/AddKeyEntry.swift @ iOS port pending (1.3)
// ports: teemoon/Presentation/CloudProviderSearch.swift @ iOS port pending (1.3)
package ai.teemoon.providers

/**
 * The one "add a key" field (#65 C1/C2/C3): the provider is guessed from the key's prefix on the phone, never by
 * sending the key anywhere. sk- and BSA ask instead of guessing. A new key drops an earlier "change".
 */
class AddKeyEntry {
    sealed interface Choice {
        data class Service(val service: KeyService) : Choice
        /** Another openai-compatible server: its address is typed on the next screen. */
        data object OtherCompatible : Choice
    }

    sealed interface State {
        data object Empty : State
        data class LooksLike(val service: KeyService) : State
        data object AskSK : State
        data object AskBrave : State
        data class Chosen(val choice: Choice) : State
        data object Unrecognised : State
    }

    var key: String = ""
        set(value) {
            val old = KeyText.trimWhitespaceAndNewlines(field)
            field = value
            if (trimmedKey != old) choice = null
        }

    var choice: Choice? = null
        private set

    /** Ignores a choice [changeChoices] doesn't offer: a definite prefix is never sent elsewhere by hand. */
    fun choose(choice: Choice) { if (choice in changeChoices) this.choice = choice }

    val trimmedKey: String get() = KeyText.trimWhitespaceAndNewlines(key)

    val state: State
        get() {
            if (trimmedKey.isEmpty()) return State.Empty
            choice?.let { return State.Chosen(it) }
            return when (val g = KeyPrefix.guess(trimmedKey)) {
                is KeyPrefix.Guess.Service -> State.LooksLike(g.service)
                KeyPrefix.Guess.AskSK -> State.AskSK
                KeyPrefix.Guess.AskBrave -> State.AskBrave
                // This field knows the presets only; "autodetect keys" (AddKeysModel) knows these.
                is KeyPrefix.Guess.Server, is KeyPrefix.Guess.NotAChatKey, null -> State.Unrecognised
            }
        }

    /** Where "next" goes; null while the field is empty, unrecognised, or asking. */
    val destination: Choice?
        get() = when (val s = state) {
            is State.LooksLike -> Choice.Service(s.service)
            is State.Chosen -> s.choice
            else -> null
        }

    val destinationHost: String? get() = (destination as? Choice.Service)?.service?.host

    /** The shipped footer with this destination; null until a host can be named. */
    val trustLine: String? get() = destinationHost?.let { KeyTrustLine.text(it) }

    /** Changes only when the guess or the choice does, not per keystroke: the trigger for C1's selection tick. */
    val guessIdentity: String?
        get() = when (val s = state) {
            State.Empty, State.Unrecognised -> null
            is State.LooksLike -> "looks:${s.service.word}"
            State.AskSK -> "ask:sk"
            State.AskBrave -> "ask:brave"
            is State.Chosen -> when (val c = s.choice) {
                is Choice.Service -> "chosen:${c.service.word}"
                Choice.OtherCompatible -> "chosen:other"
            }
        }

    /**
     * What "change" offers. A definite prefix (sk-or-v1-, xai-, nvapi-, fw_) offers only its own service and another
     * server whose address the user types: never another named provider or the web-search key, or a hand "change" sent an
     * sk-ant- key to near.ai's attestation check, another provider's key probe or the Brave key (security review M1, the
     * maintainer's call, 2026-12-20). A bare sk- or BSA, which asks, keeps every service.
     */
    val changeChoices: List<Choice>
        get() = when (val g = KeyPrefix.guess(trimmedKey)) {
            is KeyPrefix.Guess.Service -> listOf(Choice.Service(g.service), Choice.OtherCompatible)
            is KeyPrefix.Guess.Server, is KeyPrefix.Guess.NotAChatKey -> listOf(Choice.OtherCompatible)
            else -> allChoices
        }

    companion object {
        /** Every service, then another server: what an undecided key's "change" offers. */
        val allChoices: List<Choice> = KeyService.entries.map { Choice.Service(it) } + Choice.OtherCompatible
    }
}

/** The add-a-cloud-key picker's search (#65 A1/A2): the offered presets that match, then custom, always last. */
object CloudProviderSearch {
    sealed interface Row {
        data class Preset(val provider: Provider) : Row
        data object Custom : Row
        val id: String get() = when (this) { is Preset -> provider.id; Custom -> "custom" }
    }

    /** Names a person may type that the preset's own name doesn't contain. */
    val aliases: Map<String, List<String>> = mapOf(Provider.grok.id to listOf("xai", "x.ai"))

    fun rows(offered: List<Provider>, query: String): List<Row> = offered.filter { matches(it, query) }.map { Row.Preset(it) } + Row.Custom

    /** A typed search that finds no preset: A2's line, with the custom row still offered under it. */
    fun isNoMatch(offered: List<Provider>, query: String): Boolean = normalized(query).isNotEmpty() && offered.none { matches(it, query) }

    private fun normalized(s: String) = KeyText.trimWhitespaceAndNewlines(s).lowercase()

    private fun matches(preset: Provider, query: String): Boolean {
        val q = normalized(query)
        if (q.isEmpty()) return true
        return (listOf(preset.name) + (aliases[preset.id] ?: emptyList())).any { it.lowercase().contains(q) }
    }
}
