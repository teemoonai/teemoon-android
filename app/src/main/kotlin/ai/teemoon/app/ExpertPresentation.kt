// android leads: iOS ports this file from the commit that adds it.
// 2A's expert-view data (ExpertView, MessageReaders, ExpertViewCopy) was removed with the 1.1.1 expert rung's restore.
// What is left is the exposure filter's confirmed delete.
package ai.teemoon.app

/**
 * "delete these chats", confirmed (4A): each open turn is told first (on the caller's thread, the main one), then every store
 * delete runs on [io], never the main thread (audit 2026-11-26: the first build ran them under runBlocking there). The caller does
 * what follows (forget kept conversations, replace an open deleted chat) after this returns, back on its own thread.
 */
object ExposureDelete {
    /**
     * A delete that throws mid-list (lows2): [survived] gets the chats still stored — the failed one, unless it landed
     * anyway, and every one after it — before the error goes on, so the caller can lift their "being deleted" mark.
     * [deleted] gets the chats that went, on success (all of them) and on a failure too (lows3): what follows a delete —
     * their holds forgotten, an open deleted chat replaced — still runs for those, before the error goes on. A cancelled run
     * (lows4) hands back the chats whose delete returned before the cancellation goes on.
     */
    suspend fun run(ids: Collection<String>, tellOpen: (String) -> Unit, delete: suspend (String) -> Unit, io: kotlinx.coroutines.CoroutineDispatcher,
                    stillStored: suspend (String) -> Boolean = { true }, survived: (Set<String>) -> Unit = {}, deleted: (Set<String>) -> Unit = {}) {
        ids.forEach(tellOpen)
        val landed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        try {
            kotlinx.coroutines.withContext(io) { ids.forEach { delete(it); landed += it } }
        } catch (e: Exception) {
            // cancelled mid-list (lows4): the chats whose delete returned are gone — what follows a delete runs for them
            // too (holds and marks forgotten), then the cancellation goes on. No store read here: the scope is cancelled.
            if (e is kotlinx.coroutines.CancellationException) { deleted(ids.filterTo(LinkedHashSet()) { it in landed }); throw e }
            val left = kotlinx.coroutines.withContext(io) { ids.filter { it !in landed && runCatching { stillStored(it) }.getOrDefault(true) } }.toSet()
            survived(left)
            deleted(ids.filterTo(LinkedHashSet()) { it !in left })
            throw e
        }
        deleted(ids.toSet())
    }
}
