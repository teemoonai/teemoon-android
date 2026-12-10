// android leads (1.1.2, the maintainer's pick 4A, 2026-11-26): iOS ports this file from the commit that adds it.
// 2A's expert-view data (ExpertView, MessageReaders, ExpertViewCopy) was removed 2026-11-28 with the 1.1.1 expert rung's restore
// (private notes); what is left is the exposure filter's confirmed delete.
package ai.teemoon.app

/**
 * "delete these chats", confirmed (4A): each open turn is told first (on the caller's thread, the main one), then every store
 * delete runs on [io], never the main thread (audit 2026-11-26: the first build ran them under runBlocking there). The caller does
 * what follows (forget kept conversations, replace an open deleted chat) after this returns, back on its own thread.
 */
object ExposureDelete {
    suspend fun run(ids: Collection<String>, tellOpen: (String) -> Unit, delete: suspend (String) -> Unit, io: kotlinx.coroutines.CoroutineDispatcher) {
        ids.forEach(tellOpen)
        kotlinx.coroutines.withContext(io) { ids.forEach { delete(it) } }
    }
}
