// ports: teemoon/Inference/SearchKeyRetry.swift (iOS v1.2.1; iOS fix/121-search-retry-place: this class, its place rule and
//        the endpoint pin — PendingSearchRetry.endpoint is ProviderStore.endpointKey, the whole address, pm 2026-12-16)
//        teemoon/Views/Chat/ChatView.swift (iOS v1.2.1; runPendingSearchRetryIfReady: the rule it applies, moved app-wide)
//        teemoon/Inference/ChatGeneration+SearchOffer.swift (iOS v1.2.1; PendingSearchRetry, "consumed even keyless")
//        ANDROID LEADS (issue #67, 1.2.1): iOS sets pendingSearchRetry only from the offer card's set-it-up, so a key added in
//        Settings › search never re-asks. iOS is to mirror this class; the receipt is the ports-map sha bump when it lands.
package ai.teemoon.app

import ai.teemoon.providers.ProviderAccounts

/**
 * The question a keyless reply raised the web-search offer for, re-asked ONCE when a key Brave accepted arrives by ANY
 * route — the offer card (which re-asks at once, through ChatViewModel.acceptSearchKey) or Settings › search (re-asked
 * when the user is back on the chat). Issue #67: a key added in Settings left the question unanswered until it was asked
 * again by hand.
 *
 * App-wide, not a chat's: Settings is a sheet over the chat, but the chat's view model is not what accepts the key, and
 * only one offer can be the one the user is answering — the newest. Pure: no store, no network, no clock.
 *
 * The rules, each a test in SearchKeyRetryTest:
 *  - armed only by [keyAccepted], which only Brave's VALID calls. Settings saves a rejected (or unchecked) key all the
 *    same — an unreachable Brave is not a bad key — and turns search on with it; that must not re-ask.
 *  - due only while the key in use is the very key Brave accepted: removed, replaced by an unchecked one, or search
 *    switched off before the user is back, and nothing is re-asked.
 *  - handed out once, and CONSUMED whether or not it could run (the card's "consumed even keyless" rule): a retry must
 *    never fire on a later, unrelated visit.
 *  - settled (dismissed, answered through the card, its thread deleted) offers are no longer pending.
 *  - whether the question may still be asked is [stillAskable]: the chat's own check, at the moment it would re-ask.
 *  - asked again only of the place and model it was asked of (1.2.1 audit F1). The user's promise is that a question
 *    asked on the device stays on the device unless THEY send it elsewhere; a key accepted in Settings is not that. A
 *    place added, switched or given another model before the user is back refuses the retry, and a refused retry is
 *    consumed like any other: it is never sent anywhere, now or later.
 *  - and only at the address it was asked at (pm 2026-12-16): the edit form changes a place's address and keeps its id
 *    and its model, so "the same place" by id was a server the question was never asked of. The address is the whole
 *    endpoint as the provider store keys it ([endpointOf]) — the path too; a different one refuses, and is consumed,
 *    like any other.
 */
class SearchKeyRetry {
    private var offered: ChatGeneration.PendingSearchRetry? = null
    private var acceptedKey: String? = null

    /**
     * A keyless turn's reply carries an offer: its question is the pending one (the newest offer wins). [placeID],
     * [model] and [endpoint] (the provider's address, as saved) are the provider that turn was sent to — the only place
     * it may be asked of again.
     */
    @Synchronized fun offerRaised(threadID: String, userMessageID: String, placeID: String, model: String, endpoint: String) {
        offered = ChatGeneration.PendingSearchRetry(threadID, userMessageID, placeID, model, endpointOf(endpoint)); acceptedKey = null
    }

    /** The offer in [threadID] was dismissed, or answered through the card (which re-asks itself): nothing is pending there. */
    @Synchronized fun offerSettled(threadID: String) {
        if (offered?.threadID == threadID) { offered = null; acceptedKey = null }
    }

    @Synchronized fun threadDeleted(threadID: String) = offerSettled(threadID)

    /** A key was accepted and not yet acted on: the only time [takeDue] needs the current key (a keystore read). */
    val armed: Boolean @Synchronized get() = acceptedKey != null

    /** Brave answered VALID for [key] (Settings › search's check). Arms the pending question, if there is one. */
    @Synchronized fun keyAccepted(key: String) {
        if (offered != null) acceptedKey = key.trim()
    }

    /**
     * The user is back on the chat: the pending question when a key was accepted for it and [currentKey] — the key a turn
     * would ground with now (AppState.groundingKey: null when removed or search is off) — is still that key. Consumed
     * either way once armed.
     */
    @Synchronized fun takeDue(currentKey: String?): ChatGeneration.PendingSearchRetry? {
        val accepted = acceptedKey ?: return null
        val pending = offered
        offered = null; acceptedKey = null
        return pending?.takeIf { currentKey?.trim() == accepted }
    }

    /** [takeDue], handed to the chat that asked it ([retryIn] returns whether it re-asked). False when nothing ran. */
    fun returnedToChat(currentKey: String?, retryIn: (ChatGeneration.PendingSearchRetry) -> Boolean): Boolean =
        takeDue(currentKey)?.let(retryIn) ?: false

    companion object {
        /**
         * The chat's check before it re-asks: it is the thread the question was asked in, that thread still exists, and
         * the question is still its latest (only the reply that raised the offer may follow it). A thread that moved on
         * is never rewound — the retry drops everything after the question.
         *
         * And [currentPlaceID] / [currentModel] / [currentEndpoint] — the place a turn would go to now — are the place,
         * model and address the question was asked of (audit F1). No current place, or any one different: refused. The retry sends the question, its
         * photos (#70) and the chat's history, so "the same thread" was never enough to say where they may go.
         */
        fun stillAskable(pending: ChatGeneration.PendingSearchRetry, threadID: String?, threadExists: Boolean, latestQuestionID: String?,
                         currentPlaceID: String?, currentModel: String?, currentEndpoint: String?): Boolean =
            threadExists && pending.threadID == (threadID ?: "") && latestQuestionID != null && latestQuestionID == pending.userMessageID &&
                samePlace(pending, currentPlaceID, currentModel, currentEndpoint)

        /**
         * The place, model and address a turn would go to now are the ones [pending] was asked of. An unknown place is a
         * different one. [currentEndpoint] is the provider's address as saved; it is read through [endpointOf] here, so
         * no caller compares spellings.
         */
        fun samePlace(pending: ChatGeneration.PendingSearchRetry, currentPlaceID: String?, currentModel: String?, currentEndpoint: String?): Boolean =
            currentPlaceID != null && currentModel != null && currentEndpoint != null &&
                pending.placeID == currentPlaceID && pending.model == currentModel && pending.endpoint == endpointOf(currentEndpoint)

        /**
         * The address a place is compared by: the provider store's own key for it (ProviderAccounts.endpointKey, iOS
         * ProviderStore.endpointKey) — the WHOLE endpoint, trimmed, lowercased, trailing slashes dropped. One spelling
         * on both platforms, and no second one here.
         *
         * The path is part of it (pm 2026-12-16). Two servers can share a scheme, host and port and differ only by
         * path — a proxy's "/v1" and "/v2" — so a path-only edit is a server the question was never asked of. This
         * compared scheme, host and port as OkHttp parses them, and "/v2" passed as the same place. The costs are not
         * alike: refusing a respelling of one server (the default port written out, "/v1" against
         * "/v1/chat/completions") costs the user one re-ask by hand; sending to the wrong server leaks the question,
         * its photos and the chat's history.
         *
         * Nothing is parsed, so nothing can be misread: a userinfo prefix, a query or a lookalike host is simply a
         * different string. An address that is not a URL (the on-device place's "on-device") equals only itself.
         */
        fun endpointOf(endpoint: String): String = ProviderAccounts.endpointKey(endpoint)
    }
}
