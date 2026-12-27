// ports: teemoon/Providers/KeyFixModel.swift @ iOS port pending (1.3)
// ports: teemoon/Presentation/ModelStars.swift @ iOS port pending (1.3)
package ai.teemoon.providers

/**
 * The fix-it card for a key at send time (#65 F1/F2): which card, its words, and the key's save through the shipped
 * save check ([SaveKeyProbe]). The chat keeps the message and resends once [save] returns true.
 */
class KeyFixModel(
    val kind: Kind,
    val provider: Provider,
    private val catalog: EndpointProbe.Catalog = AddEditProviderModel.liveCatalog(),
) {
    enum class Kind {
        /** The provider answered 401/403 to the saved key: a card under the unsent message. */
        REJECTED,
        /** No key saved: a panel over the composer, with "send with something else". */
        MISSING,
    }

    /** What the card needs from the store. */
    interface Store {
        /** Throws on a Keystore failure. */
        fun setCredential(apiKey: String, providerID: String)
        val currentProviderID: String?
        /** Whether [provider]'s setup is still there, at the address the card names. */
        fun stands(provider: Provider): Boolean
        /** The active setup asks again with the key just stored, as the key form's save does. */
        fun activeKeyChanged()
    }

    companion object {
        /**
         * Which card an error calls for, if any. Only a cloud provider's own key: not web search, not a computer.
         * [fromProvider] is LlmError.source == Provider (the inference module's type, read by the caller).
         */
        fun kind(failed: Boolean, fromProvider: Boolean, httpStatus: Int?, provider: Provider?, hasKey: Boolean): Kind? {
            if (!failed || provider == null || !fromProvider) return null
            if (!provider.requiresAPIKey || provider.isLocal || provider.isSelfHosted) return null
            if (!hasKey) return Kind.MISSING
            if (httpStatus == 401 || httpStatus == 403) return Kind.REJECTED
            return null
        }
    }

    var key: String = ""
        set(value) { if (value != field) { rejected = false; refusal = null }; field = value; onChange() }
    /** The text last given was not this provider's one key ([KeyEntry]): not taken, or, typed, not saved. */
    var refusal: KeyEntry.Read.Refused? = null; private set
    private val place = KeyEntry.Place.at(provider.endpoint)

    /** Every edit of the field; many letters at once are the keyboard's own paste. */
    fun enter(text: String) { if (text.length - key.length >= 8) paste(text) else key = text }

    /** The paste chip: this provider's one key out of the text, or nothing, and what the field held stays. */
    fun paste(text: String) = when (val read = KeyEntry.read(text, place)) {
        is KeyEntry.Read.Key -> key = read.key
        is KeyEntry.Read.Refused -> refuse(read)
        KeyEntry.Read.Empty -> {}
    }
    private fun refuse(read: KeyEntry.Read.Refused) { refusal = read; rejections += 1; onChange() }

    var checking = false; private set
    /** The provider said no to the key in the field. */
    var rejected = false; private set
    /** The key it said no to: not stored because the provider says nothing the next time. */
    private var refusedKey: String? = null
    /** One success / one error signal per attempt, for the card's haptics. */
    var saves = 0; private set
    var rejections = 0; private set
    /** The keystore refused the key: said in the key form's words ([KeyAddCopy.COULD_NOT_SAVE_KEY]). The key stays in the field and the message in the chat. */
    var notStored = false; private set
    fun dismissNotStored() { notStored = false; onChange() }
    var onChange: () -> Unit = {}

    private val name: String get() = provider.consoleDisplayName.lowercase()

    val title: String get() = if (kind == Kind.REJECTED) KeyAddCopy.rejectedAtSend(name) else KeyAddCopy.missingAtSend(name)
    val body: String get() = if (kind == Kind.REJECTED) KeyAddCopy.NOT_SENT else KeyAddCopy.MISSING_BODY
    val offersSomethingElse: Boolean get() = kind == Kind.MISSING
    val keyPage: String? get() = provider.consoleURL
    val keyPageLabel: String get() = KeyAddCopy.getKey(name)
    val trustLine: String get() = KeyTrustLine.text(Provider.parsedHost(provider.endpoint))
    val rejectedLine: String get() = KeyAddCopy.rejectedTitle(name)

    private val trimmedKey: String get() = KeyText.trimWhitespaceAndNewlines(key)
    val canSave: Boolean get() = trimmedKey.isNotEmpty() && !checking

    /**
     * Checks the key with this provider only, then stores it. False keeps the card: empty, rejected, or the keystore
     * refused. Offline or a 5xx says nothing about the key, so it saves as typed; one refused before stays refused, as in the key form.
     */
    suspend fun save(store: Store): Boolean {
        if (trimmedKey.isEmpty() || checking) return false
        when (val read = KeyEntry.read(key, place)) {
            is KeyEntry.Read.Key -> if (read.key != trimmedKey) key = read.key
            is KeyEntry.Read.Refused -> { refuse(read); return false }
            KeyEntry.Read.Empty -> return false
        }
        val typed = trimmedKey
        if (SaveKeyProbe.checkable(provider.endpoint)) {
            checking = true; onChange()
            val verdict = try { SaveKeyProbe.check(provider, typed, catalog, refusedBefore = typed == refusedKey) } finally { checking = false; onChange() }
            if (trimmedKey != typed) return false
            if (verdict == AddEditProviderModel.SaveKeyCheck.REJECTED) {
                refusedKey = typed; rejected = true; rejections += 1; onChange()
                return false
            }
        }
        // A key is stored under its setup's address as it is NOW: one typed for this address, with the setup moved to another in a form
        // meanwhile, was saved for the new one, and the next send took it there (1.2.2).
        if (!store.stands(provider)) return false
        try { store.setCredential(typed, provider.id) } catch (_: Exception) { notStored = true; onChange(); return false }
        if (provider.id == store.currentProviderID) store.activeKeyChanged()
        saves += 1; onChange()
        return true
    }
}

/**
 * The model browser's star (#65 E2) is the shipped equipped set, nothing new: a starred model shows in where.
 * Starring never switches the model in use, and the model in use cannot be unstarred.
 */
object ModelStars {
    fun isStarred(modelID: String, provider: Provider): Boolean = modelID in provider.equipped

    fun canToggle(modelID: String, provider: Provider): Boolean = modelID != provider.model

    /** Starring gets a light tick; unstarring is quieter. */
    fun ticks(wasStarred: Boolean, isStarred: Boolean): Boolean = !wasStarred && isStarred

    fun toggled(modelID: String, provider: Provider): Provider {
        if (!canToggle(modelID, provider)) return provider
        return if (isStarred(modelID, provider)) provider.copy(equippedModels = provider.equipped - modelID)
        else provider.copy(equippedModels = provider.equipped + modelID)
    }

    /** What the browser's rows ask and do. Reads the store each time, so a star tapped twice sees its own write. */
    class Hooks(val isStarred: (String) -> Boolean, val canToggle: (String) -> Boolean, val toggle: (String) -> Unit)

    fun hooks(providerID: String, providers: () -> List<Provider>, update: (Provider) -> Unit): Hooks {
        fun current() = providers().firstOrNull { it.id == providerID }
        return Hooks(
            isStarred = { id -> current()?.let { isStarred(id, it) } ?: false },
            canToggle = { id -> current()?.let { canToggle(id, it) } ?: false },
            toggle = { id -> current()?.let { update(toggled(id, it)) } },
        )
    }
}
