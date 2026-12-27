// android leads (1.2.2, the maintainer's call 2026-12-17): the chats list sorts by last activity, not by when a chat was made.
// iOS port pending (1.2.2).
package ai.teemoon.chat

/**
 * A thread's `timestamp` is its LAST ACTIVITY (1.2.2). It used to be set once, when the chat was made, so a chat you
 * replied in stayed buried under newer ones. Activity is a reply that ends `complete` or `cutOff`, and nothing else: a
 * reply the user stopped, one that failed, one that could not be decrypted, and `interrupted` (the placeholder a turn
 * writes when it starts and keeps while it streams) are not (iOS moves a chat only on those two; the maintainer's decision,
 * 2026-12-17). Sending the question is not activity (the iOS rule, the maintainer's call 2026-12-17: the list does not reorder at send start or on a
 * streamed token, only when the reply ends), and neither is opening, reading or renaming a chat.
 *
 * The same column, bumped, rather than a new one: no reader needs the creation time (the inventory is in the 1.2.2
 * change), so there is no schema change and no Room migration. The near.ai import already stamped an imported chat
 * with its last message's time, which is this rule.
 */
object ThreadActivity {
    /**
     * The bump: never backwards. A clock that steps back must not bury a chat; MAX keeps the thread at its newest
     * activity.
     */
    const val BUMP_SQL = "UPDATE threads SET timestamp = MAX(timestamp, :at) WHERE id = :id"

    /**
     * The one-time pass for stores written before 1.2.2: each thread's time becomes its newest message's, so the list
     * opens in last-activity order on the first launch after the update. A thread with no message keeps its own time.
     * Touches `threads.timestamp` and nothing else; running it twice gives the same store.
     */
    const val BACKFILL_SQL = "UPDATE threads SET timestamp = (SELECT MAX(m.timestamp) FROM messages m WHERE m.threadId = threads.id) " +
        "WHERE EXISTS (SELECT 1 FROM messages m WHERE m.threadId = threads.id)"

    /**
     * Whether writing this row is activity: a reply that ended complete or cut off. Never a question, never the reply's start
     * placeholder, never a reply that was stopped, failed or could not be decrypted.
     */
    fun isActivity(role: String, status: String?): Boolean =
        role == "assistant" && (status == ReplyStatus.COMPLETE.rawValue || status == ReplyStatus.CUT_OFF.rawValue)

    /** Where the pass records that it ran (the app's settings store). */
    interface Flag { fun isSet(): Boolean; fun set() }

    /**
     * Runs [BACKFILL_SQL] once per install: true when it ran now. The flag is set only after the update has committed, so a
     * pass that throws runs again next launch (the update is one statement, all or nothing); the throw reaches the caller.
     */
    suspend fun backfillOnce(dao: ChatDao, flag: Flag): Boolean {
        if (flag.isSet()) return false
        dao.backfillThreadActivity()
        flag.set()
        return true
    }
}
