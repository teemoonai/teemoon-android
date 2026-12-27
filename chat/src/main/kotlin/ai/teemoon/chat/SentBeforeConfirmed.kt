// ports: teemoon/Confidential/SentBeforeConfirmed.swift (iOS v1.3.0)
//
// MessageEntity.sentBeforeConfirmed: a sealed send that left before its attestation record was confirmed. The reply
// machine writes it once; only [settle] rewrites it, when that record's verdict settles (reply-machine.json
// sentBeforeConfirmedResolution). The mark words live with the view that shows them (ReplyMarkerCopy).
package ai.teemoon.chat

object SentBeforeConfirmed {
    enum class Outcome(val rawValue: String) { PASS("pass"), HARD_FAIL("hardFail"), UNSETTLED("unsettled") }

    /** Mark ids; their words are decided elsewhere. */
    enum class Mark(val rawValue: String) {
        SENT_WHILE_CHECKING("mark.sentWhileChecking"), CHECK_FAILED_AFTER_SEND("mark.checkFailedAfterSend"),
        SENT_UNCONFIRMED("mark.sentUnconfirmed")
    }

    /** `<fetchedAt, epoch ms>|<nonce>`, the record a send went out on. */
    fun recordKey(fetchedAtMs: Long, nonce: String) = "$fetchedAtMs|$nonce"

    fun pending(recordKey: String) = "pending|$recordKey"
    fun failed(recordKey: String) = "failed|$recordKey"
    /** Sent with "send anyway" over a check that ended without an answer. A version that doesn't know the word shows no mark. */
    fun unconfirmed(recordKey: String) = "unconfirmed|$recordKey"
    /** What the record's verdict can still rewrite. */
    fun open(recordKey: String) = listOf(pending(recordKey), unconfirmed(recordKey))

    /** The value after [recordKey]'s verdict settles. Rows of other records, null and failed rows never change. */
    fun resolved(value: String?, recordKey: String, outcome: Outcome): String? {
        if (value !in open(recordKey)) return value
        return when (outcome) {
            Outcome.PASS -> null
            Outcome.HARD_FAIL -> failed(recordKey)
            Outcome.UNSETTLED -> value
        }
    }

    fun mark(value: String?): Mark? = when {
        value == null -> null
        value.startsWith("pending|") -> Mark.SENT_WHILE_CHECKING
        value.startsWith("failed|") -> Mark.CHECK_FAILED_AFTER_SEND
        value.startsWith("unconfirmed|") -> Mark.SENT_UNCONFIRMED
        else -> null
    }

    /** The report and counters count a message as end-to-end encrypted only when this is null. */
    fun countsAsE2EE(value: String?) = value == null
}
