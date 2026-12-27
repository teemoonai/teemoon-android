// backlog #108 round 4 (1.2.2, kit sendgate 0.9.11 unboundCasesRule; the iOS repo, an earlier commit AS handoff/108/108-android.md DESCRIBES IT: iOS
//        KnownMismatches, `settle(_:everyLogSeen:)`, the store of 200 contexts. The Swift was not read here, so no port sha is claimed (ports.json note).
//
// What a comparison already found NOT to match, for one provider and model: the block that must outlive a refresh AND a restart.
package ai.teemoon.confidential

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * A running file at its pinned commit and the sha256 the log pinned for it: what was found not to match. [bound]: the log that found it
 * was bound by hardware ((a) bound). Kept with the file (kit 0.9.11 `foundUnder`; Android audit round 3, L3) because the evidence that
 * ends a mismatch must be as strong as the evidence that found it, and because the block is worded by the log that found it: failed for a
 * bound log, unconfirmed for any other.
 */
@Serializable
data class KnownFile(val commit: String, val file: String, val fileSHA256: String, val bound: Boolean = false)

/** The model recipe was found not to hash to the action log's pin. [bound]: under a log (a) bound; only a match under a bound log ends that one. */
@Serializable
data class KnownRecipe(val bound: Boolean = false)

/** Everything known not to match for one provider id and model. */
@Serializable
data class KnownMismatches(val files: Set<KnownFile> = emptySet(), val recipe: KnownRecipe? = null,
    /**
     * More mismatching files than [MAX_FILES] were found: the rest are not listed, but the block stays. The value is whether any of them
     * sat under a bound log. Never drop files to make room: that would end a block (iOS KnownMismatches.overflow, round 5 of backlog
     * #108). Optional, so entries stored before it still decode.
     */
    val overflow: Boolean? = null) {
    val isEmpty: Boolean get() = files.isEmpty() && recipe == null && overflow == null

    companion object {
        /** The files listed per provider and model (iOS maxRunning): the log supplies the keys, so the list is bounded. */
        const val MAX_FILES = 64

        /**
         * [stillKnown] over a whole entry, with its bound (round 5 of backlog #108, M1; iOS KnownMismatches.note and settle): at most
         * [MAX_FILES] files are listed, those already listed first. What doesn't fit is never dropped: it becomes [overflow], and the
         * unlisted rest can't be matched file by file, so only every log seen and every row read and matching ends it (and, for a rest
         * found under a bound log, every one of those logs bound).
         */
        fun settled(known: KnownMismatches, scopes: List<NearTrustScope>, everyLogSeen: Boolean): KnownMismatches {
            var overflow = known.overflow
            if (overflow != null) {
                val rows = scopes.flatMap { it.composeFiles }
                val clean = everyLogSeen && scopes.none { it.logAbsent } && rows.isNotEmpty() && rows.all { it.check == ComposeFileCheck.Matches }
                val everyLogBound = scopes.isNotEmpty() && scopes.all { it.deployLogBinding == DeployLogBinding.Bound }
                if (clean && (!overflow || everyLogBound)) overflow = null
            }
            return bounded(known.files, stillKnown(known.files, scopes, everyLogSeen), overflow).copy(recipe = known.recipe)
        }

        /** [files] cut to [MAX_FILES], the ones [listed] before kept first; the rest folded into [overflow]. */
        fun bounded(listed: Set<KnownFile>, files: Set<KnownFile>, overflow: Boolean?): KnownMismatches {
            if (files.size <= MAX_FILES) return KnownMismatches(files, overflow = overflow)
            fun key(f: KnownFile) = Triple(f.commit, f.file, f.fileSHA256)
            val before = listed.map(::key).toSet()
            val ordered = files.sortedBy { if (key(it) in before) 0 else 1 }
            val rest = ordered.drop(MAX_FILES)
            return KnownMismatches(ordered.take(MAX_FILES).toSet(), overflow = (overflow ?: false) || rest.any { it.bound })
        }

        /** One entry per (commit, file, sha): found under a bound log once is bound for good, whatever weaker log shows it later. */
        fun merged(files: Iterable<KnownFile>): Set<KnownFile> =
            files.groupBy { Triple(it.commit, it.file, it.fileSHA256) }.map { (k, same) -> KnownFile(k.first, k.second, k.third, same.any { it.bound }) }.toSet()

        /**
         * What is still known not to match after the comparison [scopes] carry (kit sendgate 0.9.10 `after`, 0.9.11 "Ending needs evidence as
         * strong as the finding"): every mismatch they show, and every file of [known] that no fresh comparison has ended. Two things end one:
         *
         * (a) that same file, fetched now, matches: every log that names it now reads it as matching, and for a file a BOUND log found,
         *     either the same pin is met (the bytes at that commit now hash to what the bound log said) or the log naming it is bound too.
         *     An unbound log that pins another hash for the same commit and file proves nothing about the bound log's pin.
         * (b) no log names it any more, every log was seen ([everyLogSeen]) and everything they name that was fetched was read and matched;
         *     and for a file a bound log found, every one of those logs is bound: a record with no quote never ends a mismatch found under a
         *     hardware-bound log (`refresh/weaker-log-does-not-end`).
         *
         * Rows past the 10-source cap ([ComposeFileCheck.NotFetched]) neither end a block nor create one: they are not counted among what
         * matched (`refresh/not-named-past-cap-ends`), and a known file still named past the cap is still named, so it stays
         * (`refresh/named-past-cap-stays`). A comparison still out, a failed or unpublished fetch and logs that name nothing end nothing. A
         * list of enclaves that failed or is absent is not every log seen (item 0, `refresh/list-failed-does-not-end`): the file may be pinned
         * by a listed enclave's log that was not read, so only (a) ends it then. The same when an enclave in the comparison, the read one
         * or a listed one, served no action log or an unreadable one ([NearTrustScope.logAbsent]; kit 0.9.13 `beside: logAbsent`, round 5 H1,
         * `refresh/log-absent-does-not-end`): whoever serves the logs chooses to serve none, and a log not served names nothing.
         */
        fun stillKnown(known: Set<KnownFile>, scopes: List<NearTrustScope>, everyLogSeen: Boolean): Set<KnownFile> {
            class Row(val pair: ComposeFilePair, val bound: Boolean)
            val rows = scopes.flatMap { sc -> sc.composeFiles.map { Row(it, sc.deployLogBinding == DeployLogBinding.Bound) } }
            val found = rows.filter { it.pair.check is ComposeFileCheck.Mismatch }.map { KnownFile(it.pair.commit, it.pair.file, it.pair.fileSHA256, it.bound) }
            if (known.isEmpty()) return merged(found)
            val fetched = rows.filter { it.pair.check != ComposeFileCheck.NotFetched }
            val everythingMatched = everyLogSeen && scopes.none { it.logAbsent } && fetched.isNotEmpty() && fetched.all { it.pair.check == ComposeFileCheck.Matches }
            val everyLogBound = scopes.isNotEmpty() && scopes.all { it.deployLogBinding == DeployLogBinding.Bound }
            val kept = known.filter { k ->
                val now = rows.filter { it.pair.commit == k.commit && it.pair.file == k.file }
                if (now.isEmpty()) !(everythingMatched && (!k.bound || everyLogBound))
                else !now.all { it.pair.check == ComposeFileCheck.Matches && (!k.bound || it.bound || it.pair.fileSHA256.equals(k.fileSHA256, ignoreCase = true)) }
            }
            return merged(kept + found)
        }
    }
}

/**
 * Where the known mismatches outlive the process (kit 0.9.11 `relaunched`; Android audit round 3, M1): per provider id and model
 * ("<provider id>|<model>", the session's context), OUTSIDE the chat database. Until round 4 they were fields of the session, so a process
 * death — routine on Android — ended the block: on relaunch nothing was known, the comparison was out or inconclusive, and the sealed send
 * went out. The session loads its context before its first gate read and writes on every change; a provider or model switch saves the
 * empty set for the context it leaves.
 */
interface KnownMismatchStore {
    fun load(context: String): KnownMismatches
    /** An empty [known] removes the context. */
    fun save(context: String, known: KnownMismatches)
}

class InMemoryKnownMismatchStore : KnownMismatchStore {
    private val byContext = LinkedHashMap<String, KnownMismatches>()
    @Synchronized override fun load(context: String) = byContext[context] ?: KnownMismatches()
    @Synchronized override fun save(context: String, known: KnownMismatches) { if (known.isEmpty) byContext.remove(context) else byContext[context] = known }
}

/**
 * A JSON file beside the app's other state (app: filesDir/known-mismatches.json). Read once per launch, on the first load, so the first gate
 * read finds it; written whole, to a temporary file renamed into place, on the thread that found the change: the gate must never read a
 * block that a crash a moment later would forget.
 *
 * At most [MAX_CONTEXTS] contexts are kept (iOS: 200): over it the one saved longest ago goes, never the one being saved.
 *
 * A file that can't be read is NOT silently an empty one: it is moved aside ([file].corrupt), [log] says so, and from then on nothing is
 * known — a block this file held is lost with it, which is the one thing here that fails open, and it is said out loud rather than hidden.
 * The FIRST such file is the one kept: a later unreadable file never replaces it and no save touches it (round 5 of backlog #108, L1;
 * iOS KnownMismatchStore.undecodableKey).
 * The alternative, blocking every near.ai model until the file is deleted, would turn a damaged file into a dead app.
 */
class FileKnownMismatchStore(
    private val file: File,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val log: (String) -> Unit = {},
    /**
     * Where the file is first read (1.2.2, DiskLane): on the app's lane the read starts at construction and whoever asks
     * first waits for it, so the gate still reads what is stored before its first answer, and never from the main thread.
     * [save] is unchanged: it writes on its caller's thread and throws to it when the write fails. The default reads at the first ask.
     */
    disk: ai.teemoon.providers.DiskLane = ai.teemoon.providers.DiskLane.Inline,
) : KnownMismatchStore {
    @Serializable private data class Entry(val context: String, val savedAt: Long, val known: KnownMismatches)
    @Serializable private data class Stored(val version: Int = 1, val contexts: List<Entry> = emptyList())

    private val json = Json { ignoreUnknownKeys = true }
    private var memory: LinkedHashMap<String, Entry>? = null

    private val first = disk.start(::read)
    private fun all(): LinkedHashMap<String, Entry> = memory ?: first.get().also { memory = it }
    private fun read(): LinkedHashMap<String, Entry> = LinkedHashMap<String, Entry>().also { m ->
        if (file.exists()) {
            try { json.decodeFromString(Stored.serializer(), file.readText()).contexts.forEach { m[it.context] = it } }
            catch (e: Exception) {
                val aside = File(file.parentFile, file.name + ".corrupt")
                if (aside.exists()) {
                    log("[known-mismatches] ${file.name} is unreadable (${e.javaClass.simpleName}); an earlier unreadable file is kept as ${aside.name}, so this one is removed. any block it held is lost: nothing is known until a comparison finds it again")
                    file.delete()
                } else {
                    log("[known-mismatches] ${file.name} is unreadable (${e.javaClass.simpleName}); moved to ${aside.name}. any block it held is lost: nothing is known until a comparison finds it again")
                    if (!file.renameTo(aside)) file.delete()
                }
                m.clear()
            }
        }
    }

    @Synchronized override fun load(context: String): KnownMismatches = all()[context]?.known ?: KnownMismatches()

    @Synchronized override fun save(context: String, known: KnownMismatches) {
        val m = all()
        if (known.isEmpty) { if (m.remove(context) == null) return }
        else {
            m[context] = Entry(context, nowMs(), known)
            // the oldest OTHER context goes; the one being saved never does
            while (m.size > MAX_CONTEXTS) m.remove(m.values.filter { it.context != context }.minBy { it.savedAt }.context)
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(Stored.serializer(), Stored(contexts = m.values.toList())))
        if (!tmp.renameTo(file)) { file.delete(); if (!tmp.renameTo(file)) throw java.io.IOException("known-mismatches: could not write ${file.name}") }
    }

    companion object {
        const val MAX_CONTEXTS = 200
        /** The app's file, in its no-backup files folder. */
        const val FILE_NAME = "known-mismatches.json"
    }
}
