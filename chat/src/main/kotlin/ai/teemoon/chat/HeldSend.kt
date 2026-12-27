// ports: teemoon/Chat/HeldSend.swift @ iOS port pending (1.2.2)
// ports: teemoon/Chat/ChatViewModel.swift @ iOS port pending (1.2.2) (#65 4a: the held send's state — heldSends, heldRevision,
//        releasingThreadID, hold / heldLine / takeHeldRelease / heldReleaseSettled, and the clear in a fresh send)
package ai.teemoon.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * THE held send (#65 4a, round 3): a question sent while its phone model is still downloading waits in the chat ("sends
 * when gemma is ready · 37%") and goes by itself when the file lands ("gemma is ready — sending").
 *
 * One state machine, every transition named, so the formal-model check (the maintainer's, separately) has one place to read:
 *
 * ```
 *   state per chat:  NONE ──hold──▶ HELD(messageIDs, modelID) ──release──▶ RELEASING(modelID) ──settled──▶ NONE
 *                      ▲               │  hold, same model (joins: ids += id)              │  unrelease (the place moved) ▲
 *                      │               │◀─────────────────────────────────────────────────┘                             │
 *                      ├──turn─────────┴──────────────────────────────────turn──────────────────────────────────────────┘
 *                      HELD ──its rows' delete durable (forgetRows) / forget / the launch sweep──▶ NONE (nothing sent)
 *                      HELD ──downloadsChanged (no job, no file)──▶ ENDED ──turn / forgetRows / forget──▶ NONE
 *                      RELEASING ──endRelease (a trust gate, or a refusal before the turn)──▶ ENDED (gated)
 *
 *   one such machine per chat AND phone model (F5): a chat may hold for two models, each released to its own. A
 *   "turn" edge is a turn on THAT model that completed (rule 2).
 *   per question, beside it:  hold ──▶ PHONE-ONLY(modelID) ──phoneAnswered (a completed phone turn) / deleted──▶ (the chat's)
 * ```
 *
 * The rules (the maintainer's formal check of the iOS held send, 2026-12-18; HeldSendTest, app HeldSendRulesTest):
 * 1. Never off the phone. [release] hands out a question only when the active place IS the held phone model, and the
 *    caller checks again where the turn reads its provider; a place that moved between the two sends nothing and the
 *    hold comes back ([unrelease]). A release to a cloud place would carry a question the user asked of the phone.
 *    Strict (the maintainer's call, 2026-12-18): the released turn runs with no tools (no web search, no Brave: the question would
 *    leave the phone as a search query), and a turn to any OTHER place leaves a held question out of its wire history
 *    (ChatViewModel.send). The waiting line shows only while the active place is the held model ([line]).
 * 2. Released at most once. A turn ends only the holds for the phone model it ran on, and only when it COMPLETES
 *    ([turnCompleted]; rule 2 as iOS has it, the maintainer's call, 2026-12-18, replacing "any turn ends every hold"): a
 *    cloud turn, a turn on another phone model, or one that failed or was cut off leaves the holds waiting. The user's own
 *    retry of a held question goes to its phone model and takes that model's waiting hold as it starts ([asking]).
 * 3. A stopped download — cancelled, failed, or its file deleted — ENDS its model's holds ([downloadsChanged]): ENDED is
 *    never released, even if the download is restarted and lands (the maintainer's call, 2026-12-18: a failed download ends the hold); the chat
 *    shows the question as not sent, with the ordinary retry. A delete of a landed file starts no job and stops none, so
 *    the downloader's jobs never change: the delete re-checks the holds itself (AppState.deleteWeights), and so does the
 *    release check before it takes a release.
 *
 * "Installed" is ONE predicate for all three questions — may this send hold, may this hold go, did this download stop:
 * the model RUNS on this phone (AppState.heldModelRunnable, LocalModelStorage.ref). Three different ones let the image
 * model's second download (same id, an NPU bundle already there) hold a question and release it at once into the
 * download gate, which ate it. A runnable model never holds; no release is taken while its model is still arriving.
 * 4. One release at a time across every chat, and never while a turn is live in any chat ([release]'s `anyTurnLive`):
 *    a release never stops a live reply, and two chats shown in turn can't pre-empt each other.
 * 5. A hold whose messages are gone is never released, and goes only when their delete is durable ([forgetRows]), with its
 *    chat ([forget]), or at the launch sweep ([dropOrphans]) — never for an absence (the maintainer's design call,
 *    2026-12-19); "is ready — sending" goes when the released send doesn't start ([settled]).
 * 6. Nothing about a held message leaves the phone before its release: HELD keeps ids, never text, and the release is
 *    the only path from a hold to a transport.
 *
 * - [hold]: the composer's send met SendPrep.HOLD_UNTIL_DOWNLOADED. The question is already an ordinary saved user
 *   message with no reply row (ChatViewModel.hold); this remembers that it waits, and for which model.
 * - [release]: returns the question to ask — the newest held one; the earlier ones are its context — at most once, and
 *   the hold is gone before the caller sends. The caller sends it through the ordinary retry and its gate (SendPrep), so
 *   nothing reaches the wire around the send policy. Never sends from here.
 *
 * HELD and ENDED are persisted ([Storage], a settings key). A relaunch does NOT keep a download running: nothing restarts
 * DownloadService (NOT_STICKY), so a new process starts with no job, and a hold whose file had not landed ENDS on the
 * first look at the downloads (HeldSendTest.aRelaunchMidDownloadEndsTheHold). Only a hold whose file landed before the
 * process went survives to be released (HeldSendTest.aHoldWhoseFileLandedSurvivesARelaunch). RELEASING is memory only:
 * after a relaunch the released turn is an ordinary turn of the chat.
 *
 * Android difference: [release] takes the chat being looked at. iOS's takeHeldRelease scans every chat; Android's chat
 * view model is bound to one thread, so a hold in another chat is released when that chat is next shown. [revisions] is
 * app-wide, so the chat on screen re-checks when another chat's turn or release ends.
 */
class HeldSendMachine(
    private val storage: Storage,
    /**
     * Whether a message may wait for its download at all (the app's FirstRunRedesign switch; off since 1.2.2, the maintainer's
     * call, 2026-12-22). Off: [hold] and [release] do nothing, and a hold an earlier beta wrote reads as ENDED (gated): its
     * question shows as not sent, with retry and remove, and never goes by itself. The phone-only marks, the replies' links and
     * the latch work exactly as with it on: they keep questions off the wire whatever happens to the holds.
     */
    val mayHold: Boolean = true,
) {

    /** Where HELD lives across launches. */
    interface Storage {
        fun read(): String?
        /** null removes the key. False: it was not written (nothing that depends on it may go ahead). */
        fun write(json: String?): Boolean
        /**
         * The write-failed LATCH, durable apart from the key (AppState: a file of its own, fsynced): null is off;
         * [LATCH_FAILED] a reported failure (cleared by delete-all, or by a later full write in the same process); [ARM] and a
         * record the ARM: a WRITE-AHEAD record of one write — its id and the whole state it writes — on disk before the key
         * commit, taken down after it. Found at a later look, it ROLLS FORWARD: its state is written to the key (unless the key
         * already carries its id) and it comes down; a roll-forward that fails is a reported failure. Anything else reads as
         * a reported failure. Either call
         * may throw: a latch that can't be read counts as on, one that can't be armed refuses the write. A storage with no
         * durable place keeps nothing (the default): the machine keeps its own copy in memory as well.
         */
        fun readLatch(): String? = null
        fun writeLatch(value: String?) {}
    }

    @Serializable
    data class Held(
        val threadID: String,
        /** Oldest first. Release asks the newest; the others are its context. */
        val messageIDs: List<String>,
        val modelID: String,
        /** ENDED (rule 3): the download stopped. Never released; the chat shows the question as not sent. */
        val ended: Boolean = false,
        /**
         * ENDED between the release and its send ([endRelease]) — a trust gate, or a refusal before the turn (photos the
         * model can't see) — not by the download: the chat shows the neutral "not sent" line, not "the download stopped.".
         */
        val gated: Boolean = false,
    )

    /**
     * What [release] hands the caller: ask [messageID] again in [threadID], on [modelID]. [messageIDs] is the whole released
     * hold (oldest first, [messageID] last): the phone has them all as its context, so a completed release answers every one
     * of them (the maintainer's call, 2026-12-18), not only the newest.
     */
    data class Release(val threadID: String, val messageID: String, val modelID: String, val messageIDs: List<String> = listOf(messageID))

    /**
     * The chat store failed to open and the app runs on its in-memory stand-in (ChatDatabase.Open.Failed): the real chats are
     * not in it, so no cleanup runs against it — forgetRows, forget, forgetAll — no release is taken, and nothing is held
     * (pm's parity round, iOS 14–16, 2026-12-18). The phone-only marks stay as the disk store last had them.
     */
    @Volatile var standIn: Boolean = false

    private var releasingThreadID: String? = null
    private var releasingModelID = ""
    /** The hold a release took, kept until its turn starts or settles: [unrelease] puts it back. */
    private var releasingHeld: Held? = null

    private val _revisions = MutableStateFlow(0)
    /** Bumped on every change, and when any chat's turn ends: every shown chat keys its release check and its line on it. */
    val revisions: StateFlow<Int> = _revisions.asStateFlow()
    val revision: Int get() = _revisions.value
    private fun bump() { _revisions.update { it + 1 } }

    /**
     * What the settings key holds: the holds, the PHONE-ONLY questions per chat, and the phone-only REPLIES per chat (each
     * reply with the phone-only questions its turn carried: it is phone-only while any of them is). The key held a bare
     * list of holds before (round 3 to the phone-only round); that form still reads, as holds with no phone-only set.
     */
    @Serializable
    private data class Stored(val held: List<Held> = emptyList(), val phoneOnly: Map<String, Map<String, String>> = emptyMap(),
                              val replies: Map<String, Map<String, List<String>>> = emptyMap(),
                              /** Phone-only questions a completed phone turn carried without asking (turnCompleted): kept on the phone. */
                              val carried: Map<String, List<String>> = emptyMap(),
                              /**
                               * The id of the write that made this record, random per write: an armed latch names it, so only THAT
                               * write landing takes the latch down — never a later, different one (security check of the latch-generation round, H1:
                               * a generation count was reached by the next launch's own write, and the launch after cleared a latch
                               * whose mark never reached disk).
                               */
                              val wid: String? = null)

    /**
     * The key is there and reads as nothing this machine knows (send-path review of the not-sent round, item 5). It used to read as
     * empty, and the next save overwrote it: every phone-only mark gone, fail-open. Now it FAILS CLOSED: the raw value is
     * kept (no save while it is unreadable), and the app treats every user question with no completed reply, in any chat,
     * as phone-only (ChatViewModel.phoneOnlyIds) until the key is fixed or every chat is deleted ([forgetAll]).
     */
    val unreadable: Boolean get() { confined(); return faulted || latchOn() || read() == null }

    /**
     * The chat store could not take out a row whose phone-only mark was refused (the final check of the hardened-tip round, H1): a
     * question no mark covers may sit in it. For this process the machine reads as [unreadable] — every request
     * history-free, no tools, no release. Memory only, and none is needed: the row there is the question as it was, its mark
     * untouched by the refused write, so the next launch reads it phone-only.
     */
    @Volatile private var faulted = false

    /**
     * See [faulted]. With holding off and nothing held or marked there is nothing to keep off the wire: it is logged, and the process stays as it is
     * (2026-12-27: one delete that failed took the history and the tools from every request until the next launch, in an app that holds nothing).
     */
    fun storeFault() {
        if (nothingHeld()) { runCatching { log("[held] a row's delete failed: nothing is held, so nothing closes") }; return }
        fault()
    }
    private fun fault() { faulted = true; bump() }

    /**
     * Holding is off, and what is stored says plainly that there is no hold and no mark. Reads only, never through [read] or [latchOn], which are Main's:
     * [confined] asks it off Main. A key or a latch that can't be read, a latch of any kind and a write that failed are all "something".
     */
    private fun nothingHeld(): Boolean = !mayHold && !writeFailed && !inherited && !latchUnknown && pending == null && runCatching {
        if (storage.readLatch() != null) return@runCatching false
        val stored = json.parseToJsonElement(storage.read() ?: return@runCatching true) as? kotlinx.serialization.json.JsonObject
        stored != null && stored.keys.any { it == "held" || it == "phoneOnly" } && json.decodeFromJsonElement(Stored.serializer(), stored).let { it.held.isEmpty() && it.phoneOnly.isEmpty() && it.replies.isEmpty() && it.carried.isEmpty() }
    }.getOrDefault(false)

    /**
     * A write refused with nothing latched (its arm, say): this process reads unreadable — in memory only, never written
     * anywhere. One that latched already does. [end]: a turn's end that was refused leaves its hold on disk, which a later
     * launch would release to the phone again: the end itself goes in the latch file ([END], when it can be written), and
     * the next look applies it — that hold ends, every mark untouched — and the latch comes down (the maintainer's call,
     * 2026-12-19). A latch that can't be written either leaves release's own guard: a question with a completed reply is
     * never released.
     */
    private fun failClosed(end: EndHold? = null) {
        if (unreadable) return
        fault()
        if (end != null) runCatching { setLatch(END + json.encodeToString(EndHold.serializer(), end)) }
    }

    /** What an [END] latch records: the hold of [m] in chat [t] ends for [ids] (as [turnCompleted] would have written it). */
    @Serializable private data class EndHold(val v: Int, val t: String, val m: String, val ids: List<String>)

    /**
     * Applies an [END] latch (at a look, on Main): that hold ends for its ids, every mark untouched, and the latch comes down.
     * Latched (true) until it is applied and down; a key that can't be read, or a write that fails, leaves it for the next look.
     */
    private fun applyEnd(latch: String): Boolean {
        val end = runCatching { json.decodeFromString(EndHold.serializer(), latch.removePrefix(END)) }.getOrNull()?.takeIf { it.v == ARM_VERSION }
            ?: run { inherited = true; return true }   // an END of no shape this build knows: an inherited failure
        if (!onMain()) return true
        val s = read() ?: return true
        val held = s.held.mapNotNull { h -> if (!same(h, end.t, end.m)) h else h.copy(messageIDs = h.messageIDs - end.ids.toSet()).takeIf { it.messageIDs.isNotEmpty() } }
        if (held != s.held) {
            val next = s.copy(held = held, wid = java.util.UUID.randomUUID().toString())
            val empty = next.held.isEmpty() && next.phoneOnly.values.all { it.isEmpty() }
            // no arm: the END itself is the write-ahead record — a kill before this lands leaves it, and it is applied again
            if (!runCatching { storage.write(if (empty) null else json.encodeToString(Stored.serializer(), next)) }.getOrDefault(false)) return true
        }
        return runCatching { setLatch(null) }.isFailure
    }

    /**
     * A write failed (final lows, L3): what is on disk is not what this machine holds — a phone-only mark (a re-saved
     * question, a reply that read one) may be missing there, and is never rewritten. It LATCHES (the maintainer's call,
     * 2026-12-18, as iOS round 24): set before anything else, stored durably ([Storage.writeLatch]) so every
     * instance and launch reads it. It clears after delete-all ([forgetAll], [afterDeleteAll]), or — in the SAME process,
     * as iOS — after a later write of the whole current in-memory state succeeds: every save writes [stored], which carries
     * the failed write's [pending], so that write puts every mark the failed one held on disk. A latch found at launch (a
     * different process) never clears that way: what the failed write meant died with that process. Meanwhile the machine reads as [unreadable]: every request carries only
     * the question asked now, no tools, no release.
     */
    @Volatile private var writeFailed = false

    /**
     * What this machine means to hold after a write that failed (security check of the armed-latch round, I2): reads see it, and the next
     * write — delete-all's at the latest — writes it, so a mark made while the latch was on is not lost.
     */
    private var pending: Stored? = null

    /**
     * The machine is confined to Main (security check of the armed-latch round, I3; the maintainer's call, 2026-12-19): every
     * read and write runs [confined]. One off Main while anything is held or marked is refused and FAILS CLOSED — the store reads unreadable for this process
     * ([storeFault]: every request history-free, no tools, no release) — and is logged once. The same code in every build:
     * a release build never crashes for it, and never goes on quietly either.
     */
    private fun confined() {
        if (onMain() || faulted) return
        val open = nothingHeld()
        if (!offMainLogged) { offMainLogged = true; runCatching { log("[held] the held-send state was touched off the main thread: " + if (open) "nothing is held, so nothing closes" else "unreadable for this process") } }
        if (!open) fault()
    }
    @Volatile private var offMainLogged = false

    /** Where an off-Main access is logged (AppState's log). */
    @Volatile var log: (String) -> Unit = {}

    /**
     * Main or not (security check of the write-id round, I3): a look at the latch from the getter ([unreadable]) may roll an arm
     * forward, which writes. Those writes are confined to Main in every build (AppState sets this); off Main an arm reads
     * as on until a look on Main rolls it forward.
     */
    @Volatile var onMain: () -> Boolean = { true }

    /**
     * A latch was on when this process found it (not one its own failure set): no later save of this
     * process clears it — only delete-all ([clearLatch]), which resets this. Its writes are not armed: an arm would replace
     * the failure on disk.
     */
    private var inherited = false

    /**
     * The latch could not be read at the last look (security check of the write-ahead round, F3): it counts as on, and no write goes ahead
     * — whatever is there (an arm waiting to roll forward) is not known, so nothing may be written over it or beside it.
     */
    private var latchUnknown = false

    /**
     * What an ARM records: its format [v]ersion, the write's id (null: an empty state, no key) and the raw value it writes.
     * [v] has no default, so an arm of any other shape fails to decode.
     */
    @Serializable private data class Arm(val v: Int, val wid: String?, val raw: String?)

    /**
     * An arm is rolled forward only when it is whole (security check of the write-ahead round, F6): this format's version, and either an
     * empty write (no id, no value) or a value that decodes to a record carrying the arm's id. Anything else reads as latched.
     */
    private fun valid(arm: Arm): Boolean = arm.v == ARM_VERSION && when {
        arm.wid == null -> arm.raw == null
        arm.raw == null -> false
        else -> runCatching { json.decodeFromString(Stored.serializer(), arm.raw) }.getOrNull()?.wid == arm.wid
    }

    /**
     * Whether the latch is on. An ARM found with no failure in memory is a write cut off between its arm and its take-down —
     * a kill (the last launch), or a take-down that failed. It ROLLS FORWARD (the maintainer's design call, 2026-12-18; a
     * kill in that window, which every write has, used to latch the store until delete-all — which wipes the user's
     * history — for a fault that lost nothing): the arm's state goes to the key, unless the key already carries the arm's
     * write id, and the arm comes down. A roll-forward that fails is a reported failure of this process: latched, its state
     * kept in memory, so a later full save heals it. An arm that comes down only when the delete does; an arm of no shape
     * this build knows is an inherited failure; a latch that can't be read counts as on and stops every write until it reads
     * again (N1, F3), but is not inherited (counterexample F).
     */
    /**
     * The latch was found off, or taken down, and nothing has armed it since: the look needs no disk read. Only this
     * machine writes the latch (one per process), so what it last wrote is what is there.
     */
    private var latchClear = false

    /** Every latch write: keeps [latchClear] true only after a take-down that succeeded. */
    private fun setLatch(value: String?) {
        // never off Main (L1, the Fable check of the look-first round): a latch write is the machine's, and the machine is Main's
        check(onMain()) { "a held-send latch write off the main thread" }
        latchClear = false
        storage.writeLatch(value)
        latchClear = value == null
    }

    /**
     * Every read of the latch: one that throws makes it [latchUnknown] (and not known clear); the next one that reads clears
     * that, whoever makes it (the final check of the hardened-tip round, L1: it used to stick until a restart).
     */
    private fun readLatch(): Result<String?> = runCatching { storage.readLatch() }.also { r ->
        latchUnknown = r.isFailure
        if (r.isFailure) latchClear = false
    }

    private fun latchOn(): Boolean {
        if (writeFailed) return true
        if (latchClear) return false
        // a read that throws stops every write (latchUnknown) but is NOT inherited (the formal model's counterexample F): an
        // inherited latch's writes go unarmed, and one beside a stale arm the next look reads was rolled over by it
        val latch = readLatch().getOrElse { return true }
        if (latch == null) { latchClear = true; return false }
        if (latch.startsWith(END)) return applyEnd(latch)
        val arm = if (latch.startsWith(ARM)) runCatching { json.decodeFromString(Arm.serializer(), latch.removePrefix(ARM)) }.getOrNull()?.takeIf(::valid) else null
        if (arm == null) {
            inherited = true
            if (latch != LATCH_FAILED && onMain()) runCatching { setLatch(LATCH_FAILED) }
            return true
        }
        if (!onMain()) return true   // I3: the roll-forward writes, on Main only
        confined()
        // a key that can't be read says nothing about whether the arm landed: latched, nothing written (F3)
        val landed = runCatching { if (arm.wid == null) storage.read() == null else read()?.wid == arm.wid }.getOrElse { return true }
        if (!landed && !runCatching { storage.write(arm.raw) }.getOrDefault(false)) {
            writeFailed = true
            pending = arm.raw?.let { raw -> runCatching { json.decodeFromString(Stored.serializer(), raw) }.getOrNull() } ?: Stored()
            runCatching { setLatch(LATCH_FAILED) }   // can't be recorded: the arm stays, and rolls forward next launch
            return true
        }
        return runCatching { setLatch(null) }.isFailure   // a take-down that failed reads as on; the next look retries
    }

    /** The stored value; null when the key is there and unreadable. */
    private fun read(): Stored? {
        confined()
        val raw = storage.read() ?: return Stored()
        val element = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return null
        // F3 (Fable review of the stopping-turn round): an object of no shape this key has ever held — {"x":1} decoded as an empty Stored,
        // every mark gone — is unreadable. What save() writes always has "held" or "phoneOnly" (an empty one is no key).
        if (element is kotlinx.serialization.json.JsonObject) {
            if (element.keys.none { it == "held" || it == "phoneOnly" }) return null
            return runCatching { json.decodeFromJsonElement(Stored.serializer(), element) }.getOrNull()
        }
        return runCatching { Stored(held = json.decodeFromJsonElement(list, element)) }.getOrNull()
    }

    /**
     * What this machine holds. The look runs FIRST (security check of the write-ahead round, F1): an arm left by the last launch rolls
     * forward before anything is read, so no write is ever built from the state as it was before the roll-forward — a
     * launch whose first call was a write (the downloads re-check) used to write over the rolled-forward state and take
     * the arm down, the mark it carried lost.
     */
    private fun stored(): Stored { confined(); latchOn(); return pending ?: read() ?: Stored() }

    /** [refusable]: the caller undoes what it asked when this returns false ([hold]), so nothing is lost and nothing latches. */
    private fun save(s: Stored, refusable: Boolean = false): Boolean {
        if (read() == null) return false   // fail closed: never overwrite what could not be read (item 5)
        // ...nor while the chat store holds a row the transcript doesn't (storeFault): a prune against the transcript would
        // drop that row's mark, and the next launch would read it unmarked
        if (faulted) return false
        val phone = s.phoneOnly.filterValues { it.isNotEmpty() }
        // a reply is phone-only while one of its questions is: one whose questions are all answered or gone goes
        val replies = s.replies.mapValues { (t, links) -> links.mapValues { (_, qs) -> qs.filter { it in phone[t].orEmpty() } }.filterValues { it.isNotEmpty() } }
            .filterValues { it.isNotEmpty() }
        val carried = s.carried.mapValues { (t, ids) -> ids.filter { it in phone[t].orEmpty() } }.filterValues { it.isNotEmpty() }
        val empty = s.held.isEmpty() && phone.isEmpty()
        // this write's id, which the arm records with its state (an empty state is no key: it landed when no key is there)
        val wid = if (empty) null else java.util.UUID.randomUUID().toString()
        val next = Stored(s.held, phone, replies, carried, wid)
        val raw = if (empty) null else json.encodeToString(Stored.serializer(), next)
        return guarded(Arm(ARM_VERSION, wid, raw), next, refusable) { storage.write(raw) }
    }

    /**
     * Every write of the key, under the latch (security check of the write-failed-latch round, item 1): the durable latch is ARMED with the whole
     * state the write makes (write-ahead, fsynced) before the key commit, and taken down after it — a kill anywhere between
     * rolls forward at the next look ([latchOn]). A write that FAILS (the commit returned false) records a reported failure:
     * the state it meant is kept in memory ([pending]) and every later save writes it, so a later write that lands — armed
     * too — heals it in this process; a failure found at launch (inherited) is written over only by delete-all, and its
     * writes go unarmed. A [refusable] write that fails leaves everything as it was: the latch, the key's value in memory
     * (the real storage keeps a refused commit in its map, security check of the write-id round, L3), and the failure state (I1, I2).
     */
    private fun guarded(arm: Arm, intended: Stored?, refusable: Boolean, write: () -> Boolean): Boolean {
        confined()
        latchOn()
        // never off Main (I3), and never over a latch that can't be read (F3): nothing is written, nothing changes. Unknown
        // since an earlier look, it is looked at again — a whole look, so an arm found now rolls forward before anything is
        // written over it — and read directly when that look returns early (a failure of this process in memory; L1).
        if (!onMain()) return false
        if (latchUnknown) { latchOn(); if (latchUnknown && readLatch().isFailure) return false }
        val armed = !inherited
        val prior = if (armed) readLatch().getOrElse { return false } else null
        val priorRaw = runCatching { storage.read() }.getOrElse { return false }
        val before = Triple(pending, writeFailed, prior)
        fun refuse(wrote: Boolean): Boolean {
            if (wrote) runCatching { storage.write(priorRaw) }   // the key's value in memory back to what is on disk
            pending = before.first; writeFailed = before.second
            if (armed && runCatching { setLatch(before.third) }.isFailure) {
                // the refused state's arm would not come down: it must never roll forward here; latched, as before it
                writeFailed = true
                runCatching { setLatch(LATCH_FAILED) }
            }
            return false
        }
        if (armed && runCatching { setLatch(ARM + json.encodeToString(Arm.serializer(), arm)) }.isFailure) {
            // L2: an arm that can't be written refuses the write — never an unguarded write. And no failure is kept in
            // memory only (security check of the write-ahead round, F2): nothing durable says it, so a process exit would lose it. The
            // operation is refused instead; one that creates a mark tells its caller, which fails closed (the hold is
            // refused, the turn sends nothing).
            return refuse(wrote = false)
        }
        val ok = runCatching(write).getOrDefault(false)
        if (!ok) {
            if (refusable) return refuse(wrote = true)
            failed(intended)
            if (armed) runCatching { setLatch(LATCH_FAILED) }
            return false
        }
        pending = null   // what was meant is on disk now
        if (armed) {
            // this write carried the whole state, what any failure of this process meant included: nothing is missing
            writeFailed = false
            runCatching { setLatch(null) }   // a take-down that failed: the landed arm comes down at the next look
        }
        return true
    }

    private fun failed(intended: Stored?) { writeFailed = true; if (intended != null) pending = intended }

    /** Clears the latch, after a write that succeeded (delete-all's, or one that carried what a failed write of this process meant): nothing it guarded is left. */
    private fun clearLatch() { writeFailed = false; inherited = false; pending = null; runCatching { setLatch(null) } }

    /**
     * "delete all chats" landed (final lows, 7; was MainActivity's after-lambda): the chats it wiped are forgotten, never a
     * hold made in a new chat while it ran; the raw key goes only when unreadable and no chat survived.
     */
    @Synchronized fun afterDeleteAll(wiping: Set<String>, survivors: Set<String>) {
        // every chat gone, the row a store fault kept is gone with them: delete-all clears "unreadable for this process" too,
        // as the line promises (the Fable check of the composer tip, F4), and its save below may run
        if (survivors.isEmpty()) faulted = false
        if (survivors.isEmpty() && read() == null) { forgetAll(); return }   // the raw key unreadable: nothing in it can be kept
        // otherwise only the wiped chats go — never a hold made in a new chat while the wipe ran, latch or not (Fable, info b);
        // every chat wiped, the write-failed latch clears with them: the marks it guarded are gone
        // ...but only after a SUCCESSFUL save of the whole state the machine means to hold — a mark whose write failed
        // (a reply in a chat made during the wipe, I2) included — never after a forget that failed (security check, item 3)
        val latched = latchOn()
        val wiped = wiping - survivors
        val s = stored()
        val ok = save(Stored(s.held.filter { it.threadID !in wiped }, s.phoneOnly - wiped, s.replies - wiped, s.carried - wiped))
        if (releasingThreadID in wiped) clearReleasing()
        if (survivors.isEmpty() && latched && ok) clearLatch()
        bump()
    }

    val all: List<Held> get() = stored().held.let { held -> if (mayHold) held else held.map { if (it.ended) it else it.copy(ended = true, gated = true) } }

    private fun write(held: List<Held>): Boolean = save(stored().copy(held = held))

    // PHONE-ONLY (security review of the phone-only round, F2; the maintainer's call, 2026-12-18): a question held for the phone stays on
    // the phone until a phone turn answers it. It never reaches a cloud or home-server place by any path — turn history, the
    // title request, a retry, re-verify-and-send — whatever its hold's state: HELD, RELEASING, ENDED (stopped or gated), or
    // already gone because a turn started. The hold is the WAIT; this set is the PROMISE, and outlives it. Kept here, under
    // the hold's own settings key, so a relaunch keeps it and no Room column is needed. Each id keeps the phone model it was
    // asked of: the user's own retry of it goes to that model only (ChatViewModel.retry; the maintainer's call, 2026-12-18,
    // both apps). An id leaves the set only when a phone turn that COMPLETES answers it ([phoneAnswered]: not cut off, not
    // failed, and only the ids that turn answered), or when it is deleted (once that delete is durable: [forgetRows], [forget], [forgetAll]; or the launch sweep).

    /**
     * The chat's phone-only ids — its questions, and the replies of phone turns that carried one of them (item 2, the
     * maintainer's call, 2026-12-18, as iOS has it): no wire to a place that is not the phone carries them.
     */
    fun phoneOnly(threadID: String): Set<String> = stored().let { s ->
        val questions = s.phoneOnly[threadID].orEmpty().keys
        questions + s.replies[threadID].orEmpty().filterValues { qs -> qs.any { it in questions } }.keys
    }

    /** The phone model [messageID] was asked of, while it is phone-only. */
    fun phoneModel(threadID: String, messageID: String): String? = stored().phoneOnly[threadID]?.get(messageID)

    private fun editPhoneOnly(threadID: String, edit: (Map<String, String>) -> Map<String, String>) {
        val s = stored()
        val was = s.phoneOnly[threadID].orEmpty()
        val now = edit(was)
        if (now == was) return
        save(s.copy(phoneOnly = if (now.isEmpty()) s.phoneOnly - threadID else s.phoneOnly + (threadID to now)))
        bump()
    }

    /** Saves a change that CREATES phone-only marks: refusable — false, and nothing changed; the caller fails closed (F2). */
    private fun saveMarks(s: Stored): Boolean {
        if (!save(s, refusable = true)) return false
        bump()
        return true
    }

    /**
     * A phone turn asks the question under a new id (a retry re-saves it): the new row is phone-only too, for [modelID].
     * [from]: the row it re-saves — the replies that carried that one carry this one now (they clear with it).
     */
    @Synchronized fun markPhoneOnly(threadID: String, messageID: String, modelID: String, from: String? = null): Boolean {
        val s = stored()
        val phone = s.phoneOnly[threadID].orEmpty() + (messageID to modelID)
        // the new id BESIDE the old one (review of the pin-refusal round, item 5): until the new row lands, the old id still holds its replies
        // (a kill in between used to leave them linked to neither); the old one goes when its delete is durable (forgetRows)
        val links = s.replies[threadID].orEmpty().let { links ->
            if (from == null || from == messageID) links
            else links.mapValues { (_, qs) -> qs.flatMap { if (it == from) listOf(it, messageID) else listOf(it) }.distinct() }
        }
        // one write, both marks (F2: refused whole, or on disk whole)
        return saveMarks(s.copy(phoneOnly = s.phoneOnly + (threadID to phone), replies = if (links.isEmpty()) s.replies else s.replies + (threadID to links)))
    }

    /**
     * A phone turn whose history carried the phone-only [questions] (unanswered) wrote [replyID]: that reply is phone-only
     * too, and clears with them — when a completed phone turn answers them, or they are deleted (item 2, the maintainer's
     * call, 2026-12-18; iOS has it so). A reply of a cut-off turn is its question's own row: [ChatViewModel] leaves it out
     * with that question.
     */
    /** False: the mark was not written, and nothing changed — the turn must not send (F2). */
    @Synchronized fun markPhoneOnlyReply(threadID: String, replyID: String, questions: Set<String>): Boolean {
        val s = stored()
        val asked = questions.filter { it in s.phoneOnly[threadID].orEmpty() }
        // nothing to write is nothing written: false (the final check of the hardened-tip round, L3) — the caller asked for marks on
        // questions it reads as phone-only, and this machine doesn't hold them so (its state unreadable since, say)
        if (asked.isEmpty()) return false
        return saveMarks(s.copy(replies = s.replies + (threadID to (s.replies[threadID].orEmpty() + (replyID to asked)))))
    }

    /** A phone turn COMPLETED with a reply to [ids] (its question, as held and as re-saved): those are answered, on the phone. */
    @Synchronized fun phoneAnswered(threadID: String, ids: Set<String>) = editPhoneOnly(threadID) { it - ids }

    /**
     * The user's own retry asks [modelID]'s questions now, on that model: its WAITING hold goes, as a release takes it (it
     * must not be released again beside or after this turn). An ended one stays, not sent, until the turn completes
     * ([turnCompleted]); the chat's holds for other models stay (F5). The questions stay phone-only until then too.
     * False: the hold could not be taken down — the retry must not ask (it would be released again after it; L2).
     */
    @Synchronized fun asking(threadID: String, modelID: String): Boolean {
        val held = all
        if (held.none { same(it, threadID, modelID) && !it.ended }) return true
        if (!write(held.filterNot { same(it, threadID, modelID) && !it.ended })) return false
        bump()
        return true
    }

    /**
     * The chat's live hold (HELD) for [modelID], or its first live hold when null. One chat may hold for two phone models
     * (F5, the maintainer's call, 2026-12-18): each held question waits for, and is released to, the model it was asked of.
     */
    fun held(threadID: String, modelID: String? = null): Held? =
        all.firstOrNull { it.threadID == threadID && !it.ended && (modelID == null || it.modelID == modelID) }

    /** Every live hold of the chat, one per model. */
    fun holds(threadID: String): List<Held> = all.filter { it.threadID == threadID && !it.ended }

    private fun same(h: Held, threadID: String, modelID: String) = h.threadID == threadID && h.modelID == modelID

    /** The chat's ended hold (ENDED, rule 3), if any: its question shows as not sent. */
    fun ended(threadID: String): Held? = all.firstOrNull { it.threadID == threadID && it.ended }

    fun isReleasing(threadID: String): Boolean = releasingThreadID == threadID

    // Transitions

    /**
     * NONE/HELD/ENDED/RELEASING → HELD. A second send for the SAME model while it downloads joins that model's hold; a send
     * for another model is a hold of its own (F5: it used to join, and the first question then waited for — and went to —
     * the newer model). The chat's ended holds are replaced: the new hold is what the chat shows.
     *
     * False: the mark could not be written — nothing is held (the caller keeps the draft; review of the pin-refusal round, item 6). A
     * refused hold is forgotten, as iOS's forgetRefusedHold: nothing of it is kept to be written later — no ghost hold —
     * and nothing latches, since nothing was lost.
     */
    @Synchronized fun hold(messageID: String, threadID: String, modelID: String): Boolean {
        if (!mayHold) return false
        val held = all.filterNot { it.threadID == threadID && it.ended }.toMutableList()
        val i = held.indexOfFirst { same(it, threadID, modelID) }
        if (i >= 0) held[i] = held[i].copy(messageIDs = held[i].messageIDs + messageID)
        else held += Held(threadID, listOf(messageID), modelID)
        val s = stored()
        if (!save(s.copy(held = held, phoneOnly = s.phoneOnly + (threadID to (s.phoneOnly[threadID].orEmpty() + (messageID to modelID)))), refusable = true)) return false
        if (releasingThreadID == threadID) clearReleasing()
        bump()
        return true
    }

    /**
     * HELD/ENDED → NONE for [modelID] only: a turn on that phone model COMPLETED in this chat (rule 2 as iOS has it, the
     * maintainer's call, 2026-12-18). It asked or answered that model's held questions. A cloud turn, a turn on another
     * phone model, or one that failed or was cut off ends nothing: the other holds keep waiting.
     */
    @Synchronized fun turnCompleted(threadID: String, modelID: String) {
        val held = all
        if (held.none { same(it, threadID, modelID) }) return
        write(held.filterNot { same(it, threadID, modelID) })
        bump()
    }

    /**
     * The completed phone turn on [modelID] SENT [carried] (the held questions in its history after trimming) and asked
     * [answered] (its own question, as held and re-saved): those leave that model's holds, and a hold with none left ends.
     * A held question the turn did not send (trimmed out of a long chat) keeps its hold (the maintainer's call, 2026-12-18,
     * as iOS). The phone-only mark STAYS on a question it carried without asking (the formal model's HsEnd: only a turn
     * that ASKS a question answers it — [phoneAnswered]); it is recorded as KEPT ON THE PHONE ([keptOnPhone]): no "not
     * sent", no retry, across a relaunch, until it is answered or deleted.
     */
    @Synchronized fun turnCompleted(threadID: String, modelID: String, carried: Set<String>, answered: Set<String> = emptySet()) {
        val s = stored()
        val phone = s.phoneOnly[threadID].orEmpty()
        val sent = carried + answered
        val held = s.held.mapNotNull { h -> if (!same(h, threadID, modelID)) h else h.copy(messageIDs = h.messageIDs - sent).takeIf { it.messageIDs.isNotEmpty() } }
        // kept for good: a kept question never clears (the maintainer's call, 2026-12-18) — only an answer or a delete ends its mark
        val kept = (s.carried[threadID].orEmpty() + carried.filter { it in phone && it !in answered }).distinct()
        if (held == s.held && kept == s.carried[threadID].orEmpty()) return
        // refused (F5): the hold stays on the key — this process fails closed (no release of it again here), and says so. A
        // refusal that latched (a failed commit: its state kept and healed by a later write) already reads unreadable
        if (!save(s.copy(held = held, carried = if (kept.isEmpty()) s.carried - threadID else s.carried + (threadID to kept)))) {
            failClosed(end = EndHold(ARM_VERSION, threadID, modelID, sent.toList())); return }
        bump()
    }

    /** The chat's phone-only questions a completed phone turn carried without asking: kept on the phone (no retry). */
    fun keptOnPhone(threadID: String): Set<String> = stored().let { s -> s.carried[threadID].orEmpty().filterTo(HashSet()) { it in s.phoneOnly[threadID].orEmpty() } }


    /**
     * HELD → RELEASING, at most once: only when [activeModelID] is the held model and [installed] says its file is on the
     * phone (rule 1), no other release is in flight and no turn is live in any chat (rule 4). [exists] says whether a held
     * message is still in the chat; a hold whose messages are all gone is dropped (rule 5). Nothing is taken while the
     * model is still [downloading] (the composer's arrival): its turn would meet the download gate, which ate the question.
     */
    @Synchronized fun release(threadID: String, activeModelID: String?, installed: (String) -> Boolean, exists: (String) -> Boolean,
                              anyTurnLive: Boolean = false, downloading: Boolean = false, answered: (String) -> Boolean = { false }): Release? {
        if (!mayHold || activeModelID == null || downloading || !installed(activeModelID)) return null
        if (unreadable || standIn) return null   // fail closed: nothing is released from a key that can't be read (pm, 2026-12-18)
        val held = held(threadID, activeModelID) ?: return null
        val others = { all.filterNot { same(it, threadID, activeModelID) && !it.ended } }
        // nothing is released for a question that is gone, or that already has a completed phone reply ([answered]: a turn
        // end that could not be written, the maintainer's call, 2026-12-19). No hold is dropped for an absence here: a mark
        // or a hold goes only after its row's delete is durable ([forgetRows]), or at the launch sweep ([dropOrphans])
        val question = held.messageIDs.lastOrNull { exists(it) && !answered(it) } ?: return null
        if (releasingThreadID != null || anyTurnLive) return null
        // only this model's hold: another model's questions in the chat wait for theirs (F5). Taken off the key FIRST: a
        // hold that can't be taken down is not released (L2) — it would be released again at the next launch
        if (!write(others())) return null
        releasingThreadID = threadID
        releasingModelID = held.modelID
        releasingHeld = held
        bump()
        return Release(threadID, question, held.modelID, held.messageIDs.filter(exists))
    }

    /**
     * RELEASING → HELD (rule 1): the turn read its provider and it is no longer the held phone model, so nothing was sent.
     * The hold comes back as it was (joined by any hold made since), to go when the model is active again.
     */
    @Synchronized fun unrelease(threadID: String) {
        val was = releasingHeld?.takeIf { releasingThreadID == threadID } ?: return
        clearReleasing()
        val held = all.toMutableList()
        val i = held.indexOfFirst { same(it, threadID, was.modelID) && !it.ended }
        if (i >= 0) held[i] = held[i].copy(messageIDs = was.messageIDs + held[i].messageIDs)
        else held += was
        // refused (F5): the hold the release took off the key isn't back — never lost silently: this process fails closed
        if (!write(held)) { failClosed(); return }
        bump()
    }

    /**
     * RELEASING → ENDED (gated): a trust gate stood between the release and its send, or the send refused before its turn
     * began (ChatViewModel.retryHeld). The question is not sent by itself (rule 6: the user answers the gate, or retries),
     * and it shows as not sent ([Copy.NOT_SENT]); it never goes when the gate clears.
     */
    @Synchronized fun endRelease(threadID: String) {
        val was = releasingHeld?.takeIf { releasingThreadID == threadID } ?: return
        clearReleasing()
        // refused (F5): the ended hold isn't on the key — never lost silently: this process fails closed
        if (!write(all.filterNot { same(it, threadID, was.modelID) } + was.copy(ended = true, gated = true))) { failClosed(); return }
        bump()
    }

    /** RELEASING → NONE: the released turn ended, or never started (rule 5: the "sending" line goes). */
    @Synchronized fun settled(threadID: String? = null) {
        if (threadID == null || releasingThreadID == threadID) { clearReleasing(); bump() }
    }

    /** A turn ended in [threadID] (any turn, any chat): its release settles, and every shown chat re-checks (rule 4). */
    @Synchronized fun turnEnded(threadID: String) {
        if (releasingThreadID == threadID) clearReleasing()
        bump()
    }

    /**
     * HELD → ENDED (rule 3), from the phone's downloads as they are now: a hold whose model has no running job ([running])
     * and no file on the phone ([installed]) lost its download — cancelled, failed, its file deleted, or the process
     * that ran it is gone. It is never released, even when a later download of the model lands.
     */
    @Synchronized fun downloadsChanged(running: Set<String>, installed: (String) -> Boolean) {
        // holding is off: an earlier beta's holds end on the key too, so a later version with it on never sends them either
        if (!mayHold) { if (stored().held.any { !it.ended }) { if (write(all)) bump() else failClosed() }; return }
        val held = all
        val stopped = held.filter { !it.ended && it.modelID !in running && !installed(it.modelID) }
        if (stopped.isEmpty()) return
        // a stopped download's hold must end — never sent by a later download. If that can't be written, nothing is
        // released in this process (L2): it reads unreadable, and the next launch's re-check ends the hold again
        if (!write(held.map { if (it in stopped) it.copy(ended = true) else it })) { failClosed(); return }
        bump()
    }

    /** HELD/ENDED → NONE (rule 5): the chat's held messages are gone from it. A release in flight is the turn's. */
    /**
     * Rows whose store delete is DURABLE (the maintainer's design call, 2026-12-19; iOS drops marks only after a delete saved):
     * their marks, links, holds and keeps go — only these exact ids, never by absence from a transcript or a snapshot. A
     * save that is refused leaves them (fail closed: a mark too many keeps a gone row's id off the wire, nothing more).
     */
    @Synchronized fun forgetRows(threadID: String, ids: Set<String>): Boolean {
        if (ids.isEmpty() || standIn) return true
        val s = stored()
        val held = s.held.mapNotNull { h -> if (h.threadID != threadID) h else h.copy(messageIDs = h.messageIDs - ids).takeIf { it.messageIDs.isNotEmpty() } }
        val phone = s.phoneOnly[threadID].orEmpty() - ids
        val links = s.replies[threadID].orEmpty() - ids
        val kept = s.carried[threadID].orEmpty() - ids
        if (held == s.held && phone == s.phoneOnly[threadID].orEmpty() && links == s.replies[threadID].orEmpty() && kept == s.carried[threadID].orEmpty()) return true
        val ok = save(Stored(held, if (phone.isEmpty()) s.phoneOnly - threadID else s.phoneOnly + (threadID to phone),
            if (links.isEmpty()) s.replies - threadID else s.replies + (threadID to links), if (kept.isEmpty()) s.carried - threadID else s.carried + (threadID to kept)))
        if (ok) bump()
        return ok
    }

    /**
     * A retry's re-save of [from] as [to] is durable (its replaceQuestion landed): a hold naming [from] names [to] now — the
     * question it waits for is the same question, under its new row — before [from] is forgotten ([forgetRows]).
     */
    @Synchronized fun carryHolds(threadID: String, from: String, to: String) {
        if (from == to || standIn) return
        val s = stored()
        val held = s.held.map { h -> if (h.threadID == threadID && from in h.messageIDs) h.copy(messageIDs = (h.messageIDs.map { if (it == from) to else it }).distinct()) else h }
        if (held == s.held) return
        if (save(s.copy(held = held))) bump()
    }

    /** Every row id the machine holds something for, by chat: what the launch sweep ([dropOrphans]) captures first. */
    fun markedRows(): Map<String, Set<String>> {
        val s = stored()
        val out = HashMap<String, MutableSet<String>>()
        fun add(t: String, ids: Collection<String>) { if (ids.isNotEmpty()) out.getOrPut(t) { HashSet() }.addAll(ids) }
        s.held.forEach { add(it.threadID, it.messageIDs) }
        s.phoneOnly.forEach { (t, m) -> add(t, m.keys) }
        s.replies.forEach { (t, m) -> add(t, m.keys) }
        s.carried.forEach { (t, l) -> add(t, l) }
        return out
    }

    /**
     * The launch sweep (once, before any chat is open): of the ids [captured] before the store was read, those the store's
     * snapshot [existing] does not have are gone for good — a kill between a delete and its [forgetRows] — and go. An id
     * marked after the capture is never touched: absence proves nothing about a row whose write may still be queued.
     */
    @Synchronized fun dropOrphans(captured: Map<String, Set<String>>, existing: Map<String, Set<String>>) {
        captured.forEach { (t, ids) -> forgetRows(t, ids - existing[t].orEmpty()) }
    }

    /**
     * The chats were deleted (rule 5): their holds go, and a release of theirs is no longer sending. [keepPhoneOnly]: the
     * delete is not committed yet (ChatViewModel.threadDeleted; a failed delete brings the chat back) — the phone-only set
     * goes only with the committed delete (MainActivity's `after`).
     */
    /** False: a write it needed failed. */
    @Synchronized fun forget(threadIDs: Set<String>, keepPhoneOnly: Boolean = false): Boolean {
        if (standIn) return false
        val s = stored()
        val held = s.held
        val ok = if (!keepPhoneOnly && s.phoneOnly.keys.any { it in threadIDs }) save(Stored(held.filter { it.threadID !in threadIDs }, s.phoneOnly - threadIDs, s.replies - threadIDs, s.carried - threadIDs))
            else if (held.any { it.threadID in threadIDs }) write(held.filter { it.threadID !in threadIDs }) else true
        if (releasingThreadID in threadIDs) clearReleasing()
        bump()
        return ok
    }

    /** Every chat was deleted: nothing is left to keep on the phone, so an unreadable key goes too. */
    @Synchronized fun forgetAll() {
        if (standIn) return
        if (guarded(Arm(ARM_VERSION, null, null), null, refusable = false) { storage.write(null) }) clearLatch()
        clearReleasing(); bump()
    }

    private fun clearReleasing() { releasingThreadID = null; releasingHeld = null }

    // What the chat shows

    /**
     * "sends when gemma is ready · 37%" while held, "gemma is ready — sending" once released; null otherwise. The waiting
     * line shows only while [activeModelID] is the held model: on any other place nothing is waiting to send there, and
     * the line would say the next send goes to the phone when it goes to the place shown (rule 1, the maintainer's call, 2026-12-18).
     */
    fun line(threadID: String, fraction: Double?, activeModelID: String?, shortName: (modelID: String) -> String): String? {
        // one chat may hold for two models (F5): the line is the active model's hold, and names that model
        held(threadID, activeModelID ?: return null)?.let { return Copy.waiting(shortName(it.modelID), fraction) }
        if (releasingThreadID == threadID) return Copy.sending(shortName(releasingModelID))
        return null
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val list = ListSerializer(Held.serializer())

        /** The latch's value for a reported failure (Storage.readLatch): cleared by delete-all, or a later full write in the same process. */
        const val LATCH_FAILED = "failed"

        /** The latch's prefix for an ARM: what follows is the write-ahead record of the one write it guards (its id and state). */
        const val ARM = "arm:"

        /** The latch's prefix for a refused turn's end ([EndHold]): the next look ends that hold, marks untouched. */
        const val END = "end:"

        /** The arm's format version ([Arm.v]): an arm of another version is not rolled forward. */
        private const val ARM_VERSION = 1

        /** The settings key HELD is persisted under. */
        const val KEY = "heldSends"

        /** Only a phone download that is running holds: a stopped one would hold forever, a home pull refuses as before. */
        fun canHold(arrival: Arrival?): Boolean = arrival?.kind == Arrival.Kind.PHONE && arrival.fraction != null

        /**
         * The composer's question: a running phone download of [modelID] that does not run on the phone yet ([installed],
         * the ONE predicate the release and [downloadsChanged] ask too). A model that already runs — the image model's
         * second download beside its NPU bundle — never holds: its release would meet the download gate at once.
         */
        fun canHold(arrival: Arrival?, modelID: String?, installed: (String) -> Boolean): Boolean =
            modelID != null && canHold(arrival) && !installed(modelID)

        /** "gemma" for "Gemma 4 E2B": the family the copy names. */
        fun shortName(displayName: String?): String =
            displayName?.split(' ')?.firstOrNull()?.takeIf { it.isNotEmpty() }?.lowercase() ?: Copy.THE_MODEL
    }

    /** DRAFT copy (iOS HeldSendStore.Copy, word for word). */
    object Copy {
        fun waiting(name: String, fraction: Double?): String {
            val line = "sends when $name is ready"
            return fraction?.let { "$line · ${(it * 100).toInt()}%" } ?: line
        }
        fun sending(name: String) = "$name is ready — sending"
        /** The name when a held model id is not in the catalogue. */
        const val THE_MODEL = "the model"
        /**
         * The line under a question whose release ended before it was sent (a trust gate, a refusal before the turn), with
         * the ordinary retry. PENDING: the maintainer's wording (security review of the phone-only round, item c, 2026-12-18).
         */
        const val NOT_SENT = "not sent"
        /**
         * The not-sent row's line when its phone model can never run on this phone (item 6, the maintainer's call,
         * 2026-12-18), in place of "the download stopped.". PENDING: the maintainer's wording.
         */
        const val CANNOT_RUN = "not sent · this phone can't run that model"
        /** The not-sent row's remove action, and its confirm (item 6). PENDING: the maintainer's wording. */
        const val REMOVE = "remove"
        /**
         * Under a phone reply that no cloud or home-server request carries (it read, or answered, a question still on the
         * phone): pm's parity round, 2026-12-18, as iOS has it. PENDING: the maintainer's wording.
         */
        const val KEPT_ON_PHONE = "kept on this phone"
        /**
         * The composer's and every held row's one line while the held-send key can't be read (pm, matching iOS round 10,
         * 2026-12-18): nothing waiting is sent or retried; a new question still goes, alone. PENDING: the maintainer's wording.
         */
        const val UNREADABLE = "held questions can't be read on this phone. start a new question, or delete all chats."
        const val REMOVE_CONFIRM_TITLE = "remove this question?"
        const val REMOVE_CONFIRM_BODY = "it leaves this chat. nothing is sent."
        /** The retry control on a phone-only question: it goes to that phone model only (the maintainer's call, 2026-12-18). */
        fun retryOn(name: String) = "retry on $name"
    }
}
