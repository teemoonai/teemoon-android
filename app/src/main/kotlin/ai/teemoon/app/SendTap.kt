// android-only: what one tap chose, held across a wait and compared when the wait ends. iOS port pending (1.2.2).
//
// The rule (the maintainer's call, 2026-12-22): a tap sends one message, as it was at the tap, to the place chosen at the tap.
// Every send that starts later than its tap (the refetch before the ask, a re-verify, a home model's image recheck, the key
// card's save) re-entered the screen's send, which reads the composer and the place as they are THEN: a draft went to a place
// picked meanwhile, in plain to a plain-TLS one, or left half typed. One comparison for all of them, here, so it is tested on the
// JVM and no path has a copy of its own.
package ai.teemoon.app

import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Where a tap sends: the setup, its model, its address, and which key it had ([ai.teemoon.providers.ProviderCredentials.keyRevision]; never the key). */
data class TapPlace(val id: String, val model: String, val endpoint: String, val key: Int = 0) {
    companion object {
        fun of(place: Provider, key: Int = 0) = TapPlace(place.id, place.model, place.endpoint, key)
    }
}

/** The question a retry or a Think Harder asks again. */
data class TapQuestion(val id: String?, val thinkHarder: Boolean = false)

/** One tap: its [place] (null: none was selected) and its [message], the composer's [GatedSend] or a [TapQuestion]. */
data class SendTap(val place: TapPlace?, val message: Any?) {
    fun samePlace(now: SendTap, keyMayChange: Boolean = false): Boolean =
        if (keyMayChange) place?.copy(key = 0) == now.place?.copy(key = 0) else place == now.place

    /**
     * Whether the tap may still act: the place, its model, its key and the message are the tap's. Otherwise nothing is sent
     * and the composer stays as it is. [keyMayChange]: the key card's own save, whose point is a new key.
     */
    fun stands(now: SendTap, keyMayChange: Boolean = false): Boolean = samePlace(now, keyMayChange) && message == now.message
}

/** The key card's "save and send": the save asks the provider first, so the send runs later than the tap. */
class KeyFixTap {
    private var tap: SendTap? = null

    /** "save and send" was tapped on the card for [card]. A place other than the card's has nothing to send again. */
    fun tapped(now: SendTap, card: Provider) { tap = now.takeIf { it.place?.id == card.id && it.place.endpoint == card.endpoint } }

    /** The key is stored: whether the tap's message goes now. Once per tap. */
    fun saved(now: SendTap): Boolean { val t = tap; tap = null; return t != null && t.stands(now, keyMayChange = true) }
}

/** Before a photo is refused, a home model's own machine is asked whether it reads images ([ChatViewModel.recheckImages]). */
class ImageRecheckGate {
    /** A recheck is out; a second tap meanwhile goes straight to the alert, never a loop. */
    var running = false
        private set

    /** Asks [recheck], then runs [then] with its answer, only while the tap still stands: the send, or the refusal's alert. */
    fun ask(scope: CoroutineScope, tap: () -> SendTap, recheck: suspend () -> Boolean, then: (sees: Boolean) -> Unit) {
        val tapped = tap()
        running = true
        scope.launch {
            val sees = try { recheck() } finally { running = false }
            if (tapped.stands(tap())) then(sees)
        }
    }
}
