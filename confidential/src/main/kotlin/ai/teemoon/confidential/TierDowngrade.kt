// ports: teemoonTests/ProviderTests.swift (iOS v1.3.0; SealedModels.carry: a heal off a sealed id keeps the downgrade ask; iOS red only, fix not landed)
// ports: teemoon/Confidential/TierDowngrade.swift (iOS v1.3.0; 1.1.1 item 1, docs/TIER_DOWNGRADE.md; the sheet itself is app's SendChoices.kt E2EEAsk.tierDowngrade)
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
    /**
     * `nearai.sealedSetups`: "<setup id> <model id>" for each sealed request, beside the ids (1.2.2, backlog #23). Extra data since round 2
     * (D1): a mark can add a downgrade ask, never turn one off; the gate is keyed by model ([SealedModels.KEY]). A setup id
     * is the app's own UUID for a saved place: no content, key or chat. null removes the key. Default: nothing held.
     */
    fun readSetups(): Set<String>? = null
    fun writeSetups(entries: Set<String>?) {}
    /**
     * `nearai.acceptedSetups`: "<setup id> <model id>" for each "send without encryption" answered on a near.ai Messages setup (R1, the
     * maintainer's process: pm's call, 2026-12-18). The consent is that setup's own, so the model stays armed for every other setup.
     * Ids only, as [readSetups]. null removes the key. Default: nothing held.
     */
    fun readAccepted(): Set<String>? = null
    fun writeAccepted(entries: Set<String>?) {}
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
    @Synchronized fun arm(modelID: String, setupID: String? = null) {
        update { it + modelID.lowercase() }
        setupID?.let { s -> updateSetups { it + entry(s, modelID) } }
        // R1: a sealed send through a setup withdraws that setup's own "send without encryption" for the model, so a later move of it
        // to /v1/messages asks again. Another setup's sealed send leaves it alone: B doesn't re-ask each time A sends sealed.
        setupID?.let { s -> updateAccepted { it - entry(s, modelID) } }
    }

    /** Which setup each sealed request went through ([SealedModelStore.readSetups]); unreadable is never "nothing was sealed". */
    val setupsRead: Read get() = runCatching { store.readSetups() }.fold({ Read.Ids(it ?: emptySet()) }, { Read.Unreadable })

    /** Which setups answered "send without encryption" on the Messages wire ([SealedModelStore.readAccepted]); unreadable is never "accepted". */
    val acceptedRead: Read get() = runCatching { store.readAccepted() }.fold({ Read.Ids(it ?: emptySet()) }, { Read.Unreadable })

    /**
     * The downgrade ask's "send without encryption" for [provider]. R1 (review round 3, MEDIUM; the maintainer's process: pm's call,
     * 2026-12-18: per-setup consent): on a near.ai Messages setup the plain send comes from that setup's ROUTE, so the consent is that
     * setup's own — an accepted "<setup id> <model>" entry that [TierDowngrade.owed] honours for that setup only — and the model stays
     * armed. Until round 3 it removed the model for every setup: a chat setup that sealed it then went plain with no ask once near.ai
     * moved it out of its enclaves, and that setup's next sealed send re-armed it, so the Messages setup re-asked every time.
     * On the chat wire the consent is still the model's removal (rule 3).
     */
    @Synchronized fun accept(provider: Provider) {
        if (provider.wireFormat == Provider.WireFormat.ANTHROPIC_MESSAGES) updateAccepted { it + entry(provider.id, provider.model) }
        else accept(provider.model)
    }

    /**
     * "send without encryption" on the chat wire: the consent is the removal, so later plain sends to it don't ask (rule 3). By design it
     * leaves every Messages setup's own acceptance of [modelID] (`nearai.acceptedSetups`) where it is: each answered for its own route,
     * and a later re-arm of the model by another setup's sealed send doesn't re-ask them (pinned by
     * MessagesWireSecurityTest.aChatWireAcceptLeavesMessagesAcceptancesBehind).
     */
    @Synchronized fun accept(modelID: String) {
        update { it - modelID.lowercase() }
        updateSetups { entries -> entries.filterNot { it.substringAfter(' ') == modelID.lowercase() }.toSet() }
    }

    /**
     * An unreadable list is left as it is: rewriting it would drop the ids it holds, and while it stays unreadable every plain near.ai send asks.
     * Each helper is a read-modify-write of one preference string set, and arm runs from the transport while accept runs from the UI:
     * all of them (and [clear]) hold this instance's lock, so two concurrent updates never lose one (re-review follow-up, 2026-12-18).
     * Each public operation ([arm], both [accept]s, [carry], [setupRemoved], [clear]) also holds it for its whole run, so its two or three
     * updates land together: a sealed send's arm interleaved with the last near.ai delete's clear, or with a chat-wire accept, could leave
     * a setup mark with no model id (trust review LOW, 2026-12-18). The JVM lock is reentrant, so the nested helpers take it again freely.
     */
    @Synchronized private fun update(change: (Set<String>) -> Set<String>) { (read as? Read.Ids)?.let { write(change(it.ids)) } }
    @Synchronized private fun updateSetups(change: (Set<String>) -> Set<String>) {
        (setupsRead as? Read.Ids)?.let { r -> change(r.ids).takeIf { it != r.ids }?.let { store.writeSetups(it.ifEmpty { null }) } }
    }
    @Synchronized private fun updateAccepted(change: (Set<String>) -> Set<String>) {
        (acceptedRead as? Read.Ids)?.let { r -> change(r.ids).takeIf { it != r.ids }?.let { store.writeAccepted(it.ifEmpty { null }) } }
    }

    /**
     * A launch heal moved setups off retired near.ai ids ([replaced]: retired id → the id the setup now uses). A retired id a
     * send went to sealed arms its replacement, so a replacement that runs outside near.ai's enclaves still asks before the
     * first plain send (rule 2). An id never sent sealed adds nothing (audit 1.2.0 whole-cut LOW, 2026-12-09).
     */
    @Synchronized fun carry(replaced: Map<String, String>) {
        update { ids -> ids + replaced.filterKeys { it.lowercase() in ids }.values.map { it.lowercase() } }
        val moved = replaced.entries.associate { (k, v) -> k.lowercase() to v }
        updateSetups { entries -> entries + entries.mapNotNull { e -> moved[e.substringAfter(' ')]?.let { entry(e.substringBefore(' '), it) } } }
    }

    /** "delete provider" for near.ai. */
    @Synchronized fun clear() { store.write(null); store.writeSetups(null); store.writeAccepted(null) }

    /**
     * A setup was deleted (AppState.remove). D2 (the maintainer's process: pm's call, 2026-12-18; review N3): deleting a setup never wipes
     * another setup's seal record. The record is keyed by model (D1), so while any near.ai setup remains — on the chat wire or on
     * /v1/messages, both owe the ask — only the deleted setup's own marks go. The last near.ai setup gone clears it, as iOS's "delete
     * provider" does (ProviderStore.removeProvider, d2d70d45). Until round 2 ANY near.ai delete cleared it, so deleting a second near.ai
     * setup let the first one's sealed model go plain with no ask.
     */
    @Synchronized fun setupRemoved(removed: Provider, remaining: List<Provider>) {
        // The deleted id's own marks and acceptances go first, whatever host it points at now: a setup edited off near.ai before its
        // delete keeps the id its entries were written under, and the preset near.ai setup's id is fixed (Provider.nearAI), so a re-add
        // from the preset edited back to /v1/messages would inherit the old "send without encryption" and send plain with no ask
        // (re-review follow-up, 2026-12-18). R1: only its own entries.
        updateSetups { entries -> entries.filterNot { it.substringBefore(' ') == removed.id }.toSet() }
        updateAccepted { entries -> entries.filterNot { it.substringBefore(' ') == removed.id }.toSet() }
        if (!removed.isNearAI) return
        if (remaining.none { it.id != removed.id && it.isNearAI }) clear()
    }

    private fun write(set: Set<String>) = store.write(set.ifEmpty { null })

    companion object {
        const val KEY = "nearai.sealedModels"
        const val SETUPS_KEY = "nearai.sealedSetups"
        const val ACCEPTED_KEY = "nearai.acceptedSetups"
        fun entry(setupID: String, modelID: String) = "$setupID ${modelID.lowercase()}"
    }
}

object TierDowngrade {
    /** Rule 2: near.ai, no ATTESTATION now, and once sealed. Never for any other provider. */
    fun owed(provider: Provider?, sealed: Set<String>): Boolean = owed(provider, SealedModels.Read.Ids(sealed))

    /** [owed] with no setup marks: the sealed-models record alone decides (D1), on either wire. */
    fun owed(provider: Provider?, sealed: SealedModels.Read): Boolean = owed(provider, sealed, SealedModels.Read.Ids(emptySet()))

    /**
     * An unreadable list owes the ask for the active plain near.ai model, never "not owed".
     *
     * D1 (the maintainer's process: pm's call, 2026-12-18; review N1): the seal rule is keyed by MODEL, not by setup. Never send plain to a
     * model the user had sealed without asking first. So ANY near.ai setup that will send plain — the /v1/messages route, or a chat-wire
     * model that left the enclaves — owes the ask when the model is in the sealed-models record, whether or not this setup ever sealed
     * it. Round 1 keyed a Messages setup by its own mark ([setups]), and after an upgrade from 1.2.1 (which wrote no marks) a sealed model
     * went plain on a setup edited to /v1/messages with no ask. The marks stay as extra data: one can add an ask (and an unreadable mark
     * list asks), never turn one off. Answered once on the chat wire ([SealedModels.accept] removes the model), it is not asked again;
     * answered on a Messages setup, only that setup stops asking (R1, the four-read overload below).
     */
    fun owed(provider: Provider?, sealed: SealedModels.Read, setups: SealedModels.Read): Boolean =
        owed(provider, sealed, setups, SealedModels.Read.Ids(emptySet()))

    /**
     * [owed] with the Messages-wire acceptances (R1): a near.ai Messages setup that answered "send without encryption" for its model is
     * not asked again, on that setup only; the model stays in the record, so every other setup still owes the ask. An acceptance never
     * reaches the chat wire, and an unreadable acceptance list is never "accepted".
     */
    fun owed(provider: Provider?, sealed: SealedModels.Read, setups: SealedModels.Read, accepted: SealedModels.Read): Boolean {
        if (!owedBySeal(provider, sealed, setups)) return false
        if (provider!!.wireFormat != Provider.WireFormat.ANTHROPIC_MESSAGES) return true
        return when (accepted) { is SealedModels.Read.Unreadable -> true; is SealedModels.Read.Ids -> SealedModels.entry(provider.id, provider.model) !in accepted.ids }
    }

    /** R2: whether a readable record names a sealed send for [provider]'s model (the model's id, or this setup's mark). */
    fun sealedBeforeIsKnown(provider: Provider, sealed: SealedModels.Read, setups: SealedModels.Read): Boolean =
        (sealed as? SealedModels.Read.Ids)?.ids?.contains(provider.model.lowercase()) == true ||
            (provider.wireFormat == Provider.WireFormat.ANTHROPIC_MESSAGES && (setups as? SealedModels.Read.Ids)?.ids?.contains(SealedModels.entry(provider.id, provider.model)) == true)

    private fun owedBySeal(provider: Provider?, sealed: SealedModels.Read, setups: SealedModels.Read): Boolean {
        if (provider == null || !provider.isNearAI || ProviderCapability.ATTESTATION in provider.capabilities) return false
        val byModel = when (sealed) { is SealedModels.Read.Unreadable -> true; is SealedModels.Read.Ids -> provider.model.lowercase() in sealed.ids }
        if (byModel || provider.wireFormat != Provider.WireFormat.ANTHROPIC_MESSAGES) return byModel
        return when (setups) { is SealedModels.Read.Unreadable -> true; is SealedModels.Read.Ids -> SealedModels.entry(provider.id, provider.model) in setups.ids }
    }

    /** Approved 2026-12-26. Don't reword without the maintainer. */
    fun title(model: String) = "$model isn't end-to-end encrypted anymore"
    /**
     * D4 (the maintainer's process: pm's call, 2026-12-18; review N6): the ask on a setup whose ROUTE sends plain (near.ai's /v1/messages).
     * [message] says near.ai moved the model out of its enclaves, which is untrue when the cause is the setup's route. String ids
     * `downgrade_ask_messages_route_title` / `downgrade_ask_messages_route_body` (no iOS key yet; iOS port pending (1.2.2)).
     * Approved 2026-12-26. Buttons as the existing ask.
     */
    fun messagesRouteMessage(model: String, recordUnreadable: Boolean = false) =
        // R2 (review round 3): an unreadable record names no earlier sealed send, so the line that claims one is dropped.
        // R3: lowercase, the house rule.
        "this setup uses near.ai's Messages API, which isn't end-to-end encrypted. near.ai can read this message." +
            if (recordUnreadable) "" else " earlier messages to $model were end-to-end encrypted."
    /** `downgrade_ask_messages_route_title`. */
    const val DOWNGRADE_ASK_MESSAGES_ROUTE_TITLE = "send without end-to-end encryption?"
    /**
     * R2 (review round 3): an unreadable record still asks (unreadable is never "nothing was sealed"), but nothing establishes an
     * earlier sealed send, so the last sentence is left off.
     */
    fun message(model: String, recordUnreadable: Boolean = false) =
        "near.ai now lists $model as running outside its secure enclaves, so near.ai could read new messages." +
            if (recordUnreadable) "" else " earlier messages to $model were locked."
}

/** [recordUnreadable]: the ask stands because the seal record could not be read, not because a sealed send is on it (R2). */
data class TierDowngradeAsk(val title: String, val message: String, val recordUnreadable: Boolean = false)

/** Rule 2: the active near.ai model was sent to sealed and now reads third-party or proxied. */
val ConfidentialSession.sealedModelWentPlain: Boolean get() =
    TierDowngrade.owed(activeProvider, sealedModels.read, sealedModels.setupsRead, sealedModels.acceptedRead)

/** The approved words, or null when no downgrade ask is owed. The app shows this before `E2EEAsk.make`. */
val ConfidentialSession.tierDowngradeAsk: TierDowngradeAsk?
    get() {
        val provider = activeProvider?.takeIf { sealedModelWentPlain } ?: return null
        // backlog #108 round 4 (kit sendgate 0.9.11 tier-downgrade/known-mismatch): a known mismatch's block outranks this ask, so
        // "send without encryption" is never offered while it stands ([cannotRecheckAsks])
        if (knownMismatchStands) return null
        val name = ModelCatalog.compactName(provider.model)
        // R2: the reason the ask stands rides on it; an unreadable record never claims an earlier sealed send
        val unreadable = !TierDowngrade.sealedBeforeIsKnown(provider, sealedModels.read, sealedModels.setupsRead)
        // D4: on the Messages wire the plain send comes from the setup's route, not from near.ai moving the model: its own words
        if (provider.wireFormat == Provider.WireFormat.ANTHROPIC_MESSAGES)
            return TierDowngradeAsk(TierDowngrade.DOWNGRADE_ASK_MESSAGES_ROUTE_TITLE, TierDowngrade.messagesRouteMessage(name, unreadable), unreadable)
        return TierDowngradeAsk(TierDowngrade.title(name), TierDowngrade.message(name, unreadable), unreadable)
    }


/**
 * near.ai's tier list demoted the active model (it no longer runs where teemoon can attest it) while a mismatch already found still stands
 * for it, whether or not a send ever went to it sealed (kit sendgate 0.9.13 unboundCasesRule, round 5 M3 and M4: `beside: tierDowngraded |
 * tierDowngradedNeverSealed`, `ask: cannotRecheck`). Any send is blocked, plain included. No comparison can run for a demoted model, so the
 * ask offers no "retry check" (it would do nothing) and never the tier-downgrade ask's "send without encryption": don't send only,
 * and the line names the way out, another model ([TrustScopeText.UnboundRunning.CANNOT_RECHECK_REASON]).
 *
 * It is a framing ([BlockFraming.CANNOT_RECHECK], iOS BlockFraming.cannotRecheck), so the chip, the hero and the refusal say it too.
 * Until 0.9.13 this was standingBlockAsks (0.9.11 `ask: unavailable`): only for a model once sent to sealed, with retry check
 * offered. A demoted model never sent to sealed was not gated at all.
 */
val ConfidentialSession.cannotRecheckAsks: Boolean get() = blockFraming == BlockFraming.CANNOT_RECHECK
