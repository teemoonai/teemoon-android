package ai.teemoon.confidential

import ai.teemoon.providers.Provider

fun permitForTests(place: Provider, apiKey: String?, context: TeeContext?): SendPermit {
    require(context == null || context.e2eePeer != null) { "a context without a key has no permit" }
    val protection = Protection.Sealed.of(context) ?: Protection.OnDevice.of(place)
        ?: checkNotNull(Protection.Plain.of(SendRequest(Provider("", "", "", ""), "", Asker.CHAT, 0, false, false)))
    return SendPermit(place, apiKey, protection, ageAnswered = false)
}

fun protectionFor(place: Provider, context: TeeContext?): Protection? =
    Protection.Sealed.of(context) ?: Protection.Plain.of(SendRequest(place, "k", Asker.CHAT, 0, false, false))
