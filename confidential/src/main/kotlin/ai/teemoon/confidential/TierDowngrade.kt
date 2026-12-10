// ports: teemoonTests/ProviderTests.swift (iOS v1.2.0; SealedModels.carry: a heal off a sealed id keeps the downgrade ask; iOS red only, fix not landed)
// ports: teemoon/Confidential/TierDowngrade.swift (iOS v1.2.0; 1.1.1 item 1, docs/TIER_DOWNGRADE.md; the sheet itself is app's SendChoices.kt E2EEAsk.tierDowngrade)
//
// Ask before the first plain send to a near.ai model a send once went to sealed (1.1.0 audit LOW: near.ai's unauthenticated
// /v1/models can move a model to third-party/proxied; it then fell out of the gate at the capability guard and the next turn
// went plain over TLS with no ask). The maintainer approved 2026-11-18: ids only, in the app's key-value preferences (iOS UserDefaults
// `nearai.sealedModels`), NOT Room: no schema change.
package ai.teemoon.confidential

import ai.teemoon.providers.ModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderCapability

/** Where the ids live: a string set that is removed when empty. The app backs it with SharedPreferences; tests with memory. */
interface SealedModelStore {
    fun read(): Set<String>?
    /** null removes the key. */
    fun write(ids: Set<String>?)
}

/** The near.ai model ids a request went out sealed to (`nearai.sealedModels`). Ids only: no content, key or chat. */
class SealedModels(val store: SealedModelStore) {
    /**
     * What the gate reads. [Read.Unreadable] is never "nothing was sealed": the gate asks (pm 2026-11-20, iOS's
     * SealedModels.Read). On Android the list is a SharedPreferences string set; a key of another type throws on read.
     */
    sealed interface Read { data class Ids(val ids: Set<String>) : Read; data object Unreadable : Read }

    val read: Read get() = runCatching { store.read() }.fold({ Read.Ids(it ?: emptySet()) }, { Read.Unreadable })

    /** Best known ids, for tests and logs; the gate reads [read]. */
    val ids: Set<String> get() = (read as? Read.Ids)?.ids ?: emptySet()

    /** A sealed request to [modelID] reached the wire (rule 1); a later downgrade asks again (rule 4). */
    fun arm(modelID: String) = update { it + modelID.lowercase() }

    /** "send without encryption": the consent is the removal, so later plain sends to it don't ask (rule 3). */
    fun accept(modelID: String) = update { it - modelID.lowercase() }

    /** An unreadable list is left as it is: rewriting it would drop the ids it holds, and while it stays unreadable every plain near.ai send asks. */
    private fun update(change: (Set<String>) -> Set<String>) { (read as? Read.Ids)?.let { write(change(it.ids)) } }

    /**
     * A launch heal moved setups off retired near.ai ids ([replaced]: retired id → the id the setup now uses). A retired id a
     * send went to sealed arms its replacement, so a replacement that runs outside near.ai's enclaves still asks before the
     * first plain send (rule 2). An id never sent sealed adds nothing (audit 1.2.0 whole-cut LOW, 2026-12-09).
     */
    fun carry(replaced: Map<String, String>) = update { ids ->
        ids + replaced.filterKeys { it.lowercase() in ids }.values.map { it.lowercase() }
    }

    /** "delete provider" for near.ai. */
    fun clear() = store.write(null)

    private fun write(set: Set<String>) = store.write(set.ifEmpty { null })

    companion object { const val KEY = "nearai.sealedModels" }
}

object TierDowngrade {
    /** Rule 2: near.ai, no ATTESTATION now, and once sealed. Never for any other provider. */
    fun owed(provider: Provider?, sealed: Set<String>): Boolean = owed(provider, SealedModels.Read.Ids(sealed))

    /** An unreadable list owes the ask for the active plain near.ai model, never "not owed". */
    fun owed(provider: Provider?, sealed: SealedModels.Read): Boolean {
        if (provider == null || !provider.isNearAI || ProviderCapability.ATTESTATION in provider.capabilities) return false
        return when (sealed) { is SealedModels.Read.Unreadable -> true; is SealedModels.Read.Ids -> provider.model.lowercase() in sealed.ids }
    }

    /** Card tier-downgrade-ask v4, approved 2026-11-19 (iOS): the model is named once, in the title. Don't reword without the maintainer. */
    fun title(model: String) = "$model isn't end-to-end encrypted anymore"
    const val MESSAGE = "near.ai now lists it as running outside its own enclaves, so this message would reach near.ai over ordinary TLS. your earlier messages to it were sealed."
}

data class TierDowngradeAsk(val title: String, val message: String)

/** Rule 2: the active near.ai model was sent to sealed and now reads third-party or proxied. */
val ConfidentialSession.sealedModelWentPlain: Boolean get() = TierDowngrade.owed(activeProvider, sealedModels.read)

/** The approved words, or null when no downgrade ask is owed. The app shows this before `E2EEAsk.make`. */
val ConfidentialSession.tierDowngradeAsk: TierDowngradeAsk?
    get() {
        val provider = activeProvider?.takeIf { sealedModelWentPlain } ?: return null
        val name = ModelCatalog.compactName(provider.model)
        return TierDowngradeAsk(TierDowngrade.title(name), TierDowngrade.MESSAGE)
    }

