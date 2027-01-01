package ai.teemoon.inference

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** The person's "send" on a place held for a wrong reply signature, on the coroutine of the one turn it lets through. */
class SignatureRelease(val ticket: Int?) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SignatureRelease>
}
