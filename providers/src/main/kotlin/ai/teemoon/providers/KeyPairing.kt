// ports: teemoon/Providers/KeyPairing.swift @ iOS port pending (1.2.2)
package ai.teemoon.providers

/**
 * Where a key goes when an address was pasted under the same stem. The pasted address wins over the table, except against a prefix
 * only another provider uses. Only an address that is the key's own provider's is one of ours; every other one waits for the save tap.
 */
internal object KeyPairing {

    /** A provider teemoon knows: one with a compiled setup (a preset), or the table's. */
    private sealed interface Known {
        data class Service(val service: KeyService) : Known
        data class Server(val server: KeyServer) : Known

        val bases: List<String>
            get() = when (this) {
                is Service -> listOfNotNull(service.preset?.openAIBaseUrl)
                is Server -> server.addresses.map { it.base }
            }
    }

    private val byHost: Map<String, Known> by lazy {
        buildMap { (KeyService.entries.map { Known.Service(it) } + KeyProviderTable.servers.map { Known.Server(it) }).forEach { k -> k.bases.forEach { putIfAbsent(PastedAddress.host(it), k) } } }
    }

    /** null when the address says nothing about where this key goes. */
    fun verdict(name: String, meaning: KeyPaste.NameMeaning?, guess: KeyPrefix.Guess?, address: PastedAddress): KeyPaste.Found.Verdict? {
        val problem = (address as? PastedAddress.Bad)?.problem
        val namedOwner: Known? = when (meaning) {
            // Not a chat key: an address of Brave's own changes nothing, and no other one can take it.
            KeyPaste.NameMeaning.AskBrave, KeyPaste.NameMeaning.Service(KeyService.BRAVE_SEARCH) ->
                return if ((address as? PastedAddress.Url)?.authority == KeyService.BRAVE_SEARCH.host) null
                else KeyPaste.Found.Verdict.BadAddress(problem ?: PastedAddress.Problem.Unreadable)
            is KeyPaste.NameMeaning.Service -> Known.Service(meaning.service)
            is KeyPaste.NameMeaning.Server -> Known.Server(meaning.server)
            null -> null
        }
        val keyOwner: Known? = when (guess) {
            is KeyPrefix.Guess.Service -> Known.Service(guess.service)
            is KeyPrefix.Guess.Server -> Known.Server(guess.server)
            else -> null
        }

        val url = when (address) {
            // CATALOG_API_KEY beside CATALOG_ENDPOINT=/v2/items is no server of the user's.
            is PastedAddress.Bad -> return if (namedOwner == null && keyOwner == null && problem == PastedAddress.Problem.Unreadable) null
                else KeyPaste.Found.Verdict.BadAddress(address.problem)
            is PastedAddress.Url -> address
        }

        val hostOwner = byHost[url.authority]
        if (guess != null && keyOwner != null && hostOwner != keyOwner && (hostOwner != null || (namedOwner != null && namedOwner != keyOwner)))
            return KeyPaste.Found.Verdict.Mismatch(guess)

        val ours = hostOwner?.bases?.firstOrNull { PastedAddress.isSame(url, it) }
        if (ours != null && (hostOwner == keyOwner || hostOwner == namedOwner)) when (hostOwner) {
            is Known.Service -> return KeyPaste.Found.Verdict.Service(hostOwner.service)
            // with two regions the text picked one, so it waits for the tap
            is Known.Server -> if (!hostOwner.server.asksRegion) return KeyPaste.Found.Verdict.Server(hostOwner.server)
        }

        val anthropics = Known.Server(KeyServer.anthropic)
        var (base, api) = PastedAddress.base(url, messages = namedOwner == anthropics || keyOwner == anthropics)
        if (ours != null) {
            base = ours
            api = when (hostOwner) {
                is Known.Server -> if (hostOwner.server.messages) Provider.WireFormat.ANTHROPIC_MESSAGES else Provider.WireFormat.OPENAI_CHAT
                is Known.Service -> hostOwner.service.preset?.wireFormat
            }
        }
        // The host, never a name from the text: a paste could call a stranger's server "openai prod".
        return KeyPaste.Found.Verdict.Pasted(KeyDestination(url.authority, base, api, fromPaste = true))
    }
}
