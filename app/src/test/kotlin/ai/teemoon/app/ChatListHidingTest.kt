// protects: the chats list draws the store's chats less BOTH hide sets — a delete-all's (ChatStoreWork.wiping) and a
// single delete's (ChatDeletion.hidden) — so a row taken off at the tap by one never comes back because the other
// ended (1.2.2: the two landed on parallel branches and meet in MainActivity's Root through listedChats).
// Android-only (no Swift source). iOS port pending (1.2.2).
package ai.teemoon.app

import ai.teemoon.chat.ThreadEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatListHidingTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val work = ChatStoreWork(scope, Dispatchers.Unconfined)
    private val deletion = ChatDeletion(scope, Dispatchers.Unconfined)
    private val stored = listOf("a", "b", "c").map { ThreadEntity(id = it, title = it, timestamp = 1) }
    private fun listed(from: List<ThreadEntity> = stored) = listedChats(from, work, deletion).map { it.id }

    @After fun close() { scope.cancel() }

    @Test fun nothingHiddenListsTheStore() = assertEquals(listOf("a", "b", "c"), listed())

    @Test fun aSingleDeleteAndADeleteAllBothHideAtTheTap() {
        val deleteGate = CompletableDeferred<Unit>(); val wipeGate = CompletableDeferred<Unit>()
        deletion.delete("b", store = { deleteGate.await() }, gone = {}, after = {})
        assertEquals(listOf("a", "c"), listed())
        work.wipeAll(setOf("a", "b", "c"), store = { wipeGate.await() }, remaining = { emptySet() }, gone = {}, after = {})
        assertEquals(emptyList<String>(), listed())
        deleteGate.complete(Unit); wipeGate.complete(Unit)
    }

    @Test fun aFailedDeleteAllDoesNotBringBackAChatStillBeingDeleted() {
        val deleteGate = CompletableDeferred<Unit>()
        deletion.delete("b", store = { deleteGate.await() }, gone = {}, after = {})
        work.wipeAll(setOf("a", "b", "c"), store = { error("disk") }, remaining = { setOf("a", "b", "c") }, gone = {}, after = {})
        assertEquals(3, work.wipeFailed.value?.remaining)
        assertEquals(listOf("a", "c"), listed())     // the wipe's rows are back; b's own delete still holds its row off
        deleteGate.complete(Unit)
        assertEquals(listOf("a", "c"), listed(stored.filterNot { it.id == "b" }))
    }

    @Test fun aFailedSingleDeleteDoesNotBringBackARowADeleteAllIsTaking() {
        val wipeGate = CompletableDeferred<Unit>()
        work.wipeAll(setOf("a", "b", "c"), store = { wipeGate.await() }, remaining = { emptySet() }, gone = {}, after = {})
        deletion.delete("b", store = { error("disk") }, gone = {}, after = {})
        assertEquals(true, deletion.failed.value)
        assertEquals(emptyList<String>(), listed())
        wipeGate.complete(Unit)
    }
}
