// IMAGES.md §1 (iOS): Android keeps an attachment's bytes as a FILE beside the store, where iOS uses SwiftData's
// external storage. Room's transaction covers rows, not files, so the order is what keeps them in step: a file is
// written under pending/, the rows commit, then it is moved into place; a sweep removes any file no row names.
package ai.teemoon.chat

import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * The attachments directory (app-private, outside backups: the manifest's allowBackup=false and data_extraction_rules
 * cover the whole data dir). Files hold only re-encoded pixels — never bytes as they arrived.
 */
class AttachmentFiles(val dir: File,
    /** Where [sweep] walks and deletes (1.2.2): the app passes Dispatchers.IO; null keeps it on the caller's context, as before, which tests on a test dispatcher need. */
    private val io: kotlin.coroutines.CoroutineContext? = null,
    /**
     * True while something the sweep cannot see is putting files here (a dev build's restore, until its journal is settled):
     * the sweep removes nothing then. The store build passes nothing.
     */
    private val held: () -> Boolean = { false }) {
    private val pending = File(dir, "pending")

    /** A fresh pending file for bytes about to be stored; its name is not a path anyone else chose. [name]: the path its row will name, chosen here in the app. */
    fun newPending(extension: String, name: String? = null): File {
        pending.mkdirs()
        return File(pending, name ?: (UUID.randomUUID().toString() + "." + extension.filter { it.isLetterOrDigit() }.take(4)))
            .also { writing += it.canonicalPath }
    }

    /** After the rows commit: the pending file moves to [relativePath] (the row's `path`). */
    fun commit(file: File, relativePath: String): Boolean {
        val target = resolve(relativePath) ?: return false
        target.parentFile?.mkdirs()
        return file.renameTo(target).also { writing -= file.canonicalPath }
    }

    /** A pending file whose rows were never written: it goes, and is no longer counted as being written. */
    fun discard(file: File) { file.delete(); writing -= file.canonicalPath }

    /** The file a row names, or null for a path that would leave the directory. */
    fun resolve(relativePath: String): File? {
        val f = File(dir, relativePath).canonicalFile
        return f.takeIf { it.path.startsWith(dir.canonicalFile.path + File.separator) }
    }

    /**
     * The bytes of the file a row names, or null when it is gone. Read on [io] when the app gives one, the caller waiting
     * (1.2.2): a retry of a question with photos, a held one included, and a history with photos read them on the main thread.
     */
    fun read(relativePath: String): ByteArray? {
        val read = { resolve(relativePath)?.takeIf { it.isFile }?.readBytes() }
        return if (io != null) runBlocking(io) { read() } else read()
    }

    /**
     * File work of a send or a hold with photos ([ChatRepository.addAttachments]), on [io] when the app gives one: it ran on the
     * main thread (1.2.2). Never cut off by the chat closing meanwhile, as it could not be there; the whole of addAttachments is
     * not, so a row's file always lands.
     */
    suspend fun <T> work(block: () -> T): T = if (io != null) withContext(io + kotlinx.coroutines.NonCancellable) { block() } else block()

    /**
     * Every file no row names goes: after any delete (the rows cascaded with their messages), and at launch, when
     * [includePending] also clears what an interrupted import or send left under pending/.
     *
     * The files are listed BEFORE [keep] reads the rows. A writer inserts its rows and only then moves its file into
     * place, so any file in the listing has its row committed before the read — if it is live, [keep] names it. Read the
     * rows first and an import committing on the application's scope while a chat is deleted (its rows after the read,
     * its file before the walk) loses an image it has just stored.
     *
     * A pending file this process is still writing is never "left by an interrupted import": the import runs on the
     * application's scope and outlives the activity, and a new activity (back, then the launcher, the process alive)
     * runs the launch sweep again. Only a pending file no live writer in this process made goes.
     *
     * The walk and the deletes run on [io] when the app gives one, whatever thread asks (1.2.2): a delete awaited from the
     * main thread (a seeded launch's fresh store, a chat deleted from its screen) walked this directory there. The caller
     * still waits for the sweep to end, as it did, so nothing after it sees a file the sweep was about to remove.
     */
    suspend fun sweep(includePending: Boolean = false, keep: suspend () -> Collection<String>): Int =
        if (io != null) withContext(io) { sweepHere(includePending, keep) } else sweepHere(includePending, keep)

    private suspend fun sweepHere(includePending: Boolean, keep: suspend () -> Collection<String>): Int {
        if (held()) return 0
        val listed = dir.walkTopDown().filter { it.isFile }.toList()
        val kept = keep().mapNotNull { resolve(it)?.path }.toSet()
        var removed = 0
        listed.forEach { f ->
            val isPending = f.parentFile?.canonicalPath == pending.canonicalPath
            if (isPending && (!includePending || f.canonicalPath in writing)) return@forEach
            // a question's photo killed between its row and its move (its pending name is its row's path): finished, not removed
            if (isPending) resolve(f.name)?.let { t -> if (t.path in kept && !t.exists() && f.renameTo(t)) return@forEach }
            if (isPending || f.canonicalPath !in kept) { if (f.delete()) removed++ }
        }
        return removed
    }

    private companion object {
        /** Pending files made in this process and not yet committed: per process, because each activity has its own instance. */
        val writing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    }
}
