package ai.teemoon.chat

import java.util.concurrent.atomic.AtomicLong

/**
 * The ids of the rows a send writes: a question "m-<ms>" and its reply "a-<ms>" (the turn's [stamp]). Neither holds a colon,
 * which is what tells them from an import row's key "<source>:<chat sourceId>:<message sourceId>"
 * ([IncidentExposure.wasImported]); MessageIdsAreNotImportKeysTest holds that over the real writers.
 */
object MessageIds {
    private val last = AtomicLong(Long.MIN_VALUE)

    /**
     * A send's id stamp: its start time, or one past the last stamp this process handed out when the start time is not
     * later (1.2.2). The id was the start time alone, and two sends that started in one millisecond (a test does it, and a
     * clock set back can) wrote two questions under one id: the store kept one row for two messages. Android-only; iOS
     * port pending (1.2.2).
     */
    fun stamp(startMs: Long): Long = last.updateAndGet { prev -> if (startMs > prev) startMs else prev + 1 }

    fun question(stamp: Long): String = "m-$stamp"
    fun reply(stamp: Long): String = "a-$stamp"

    /**
     * A Think Harder reply's id (#65 lows4): "a-<s>-r<question id, base64url>". The re-asked question keeps its own id, so the
     * shared stamp says nothing about it; the live turn record covered only the live reply, and after a relaunch the stored
     * reply paired by position — a hold sorting between a sealed question (its time kept) and its reply read as answered by
     * it. The id carries the pairing instead of a new column (no store migration). base64url holds no colon, so the id is
     * never an import key ([IncidentExposure.wasImported]) whatever the question's id is.
     */
    fun reaskReply(stamp: Long, questionId: String): String =
        "a-$stamp$REASKED" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(questionId.toByteArray(Charsets.UTF_8))

    /** The stamp a reply id was written with ("a-<s>" or "a-<s>-r…"); null for any other id. */
    fun stampOfReply(replyId: String): Long? =
        replyId.takeIf { it.startsWith("a-") }?.removePrefix("a-")?.substringBefore(REASKED)?.toLongOrNull()

    /**
     * The question id a send wrote beside [replyId] (#65 lows2): a send's question and reply share one stamp, so "a-<s>" pairs
     * with "m-<s>"; a Think Harder reply names the question it re-asked ([reaskReply], #65 lows4). Null for any other id
     * (an import's key, a reply written before lows4 by Think Harder: those pair by position).
     */
    fun questionOfReply(replyId: String): String? {
        val stamp = stampOfReply(replyId) ?: return null
        val rest = replyId.removePrefix("a-$stamp")
        if (rest.isEmpty()) return "m-$stamp"
        if (!rest.startsWith(REASKED)) return null
        return runCatching { String(java.util.Base64.getUrlDecoder().decode(rest.removePrefix(REASKED)), Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private const val REASKED = "-r"
}
