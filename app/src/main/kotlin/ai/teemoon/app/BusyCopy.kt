// android leads (1.2.2, 2026-12-23); iOS port pending (1.2.2). Approved 2026-12-26.
package ai.teemoon.app

import ai.teemoon.confidential.RetryAfter
import ai.teemoon.inference.LlmError

/** What the chat says when a provider is too busy to answer: all of it is here. The provider's own sentence stays in the card's details. */
object BusyCopy {
    /** The activity chip, from near.ai's first "busy" until it answers. */
    const val WAITING = "near.ai is busy. trying again."
    /** The wait ended because its place was switched, edited, deleted or given another key. An earlier request left, so never "nothing was sent". */
    const val PLACE_CHANGED = "near.ai was busy. your setup or key changed while waiting, so teemoon didn't retry."
    /** The wait ended because near.ai's checks no longer let a message out, or were still running. A hard failure says its own line instead. */
    const val CHECKS_CHANGED = "near.ai was busy, and its hardware checks changed meanwhile, so teemoon didn't try again. retry to check and send."

    /**
     * The card's line for a "busy" answer, or null when [error] is none, or says something a wait won't fix: a used-up quota or balance is
     * answered with 429 by several providers, and only their own sentence names it.
     */
    fun line(error: LlmError, provider: String, nearAI: Boolean): String? {
        val status = error.httpStatus ?: return null
        if (status !in setOf(429, 503, 529)) return null
        if (error.responseBody?.lowercase()?.let { body -> ABOUT_MONEY.any { it in body } } == true) return null
        // near.ai's card shows after teemoon's own tries, when a wait of seconds has long passed: a minute at least
        val again = "try again in " + when (val named = error.retryAfter) {
            is RetryAfter.Delay -> if (named.ms > 60_000) "${(named.ms + 59_999) / 60_000} minutes" else if (named.ms > 1_000 && !nearAI) "${(named.ms + 999) / 1_000} seconds" else "a minute"
            RetryAfter.TooLong -> "a few minutes"
            RetryAfter.Absent, RetryAfter.Unreadable -> "a minute"
        } + "."
        // near.ai's 429 is the overloaded service's; another provider's may be the key's own limit, and nothing common to them tells which
        return if (nearAI) "near.ai is busy right now. $again"
        else if (status == 429) "$provider isn't taking more requests right now. $again" else "$provider is busy right now. $again"
    }

    private val ABOUT_MONEY = listOf("quota", "billing", "credit", "balance")
}
