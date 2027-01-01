// iOS: teemoon/Inference/SealedReply.swift (SealedReplyBytes, SealedReplyWire)
//
// A sealed near.ai reply's bytes, on their way to the SDK that opens them.
//
// The reply is whole at its authenticated end (`encrypted_end`), and `[DONE]` proves nothing. near.ai sends it 0.1 to 4 s after that end (six requests,
// 2026-12-27); a turn that waited for it stood under "thinking…" with its answer complete. The server is still let finish: its signature of the reply
// covers `[DONE]` too and is stored once the stream has ended, so the reading goes on to it, away from the turn.
package ai.teemoon.inference

import ai.teemoon.confidential.ResponseVerification
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException

/** [body] read as it arrives, for as long as the turn wants it, and on to `[DONE]` after that ([finishQuietly]). [hangUp] ends the connection. */
internal class SealedReplyReads(body: Flow<ByteArray>, private val lastBytesMs: Long = LAST_BYTES_MS, private val hangUp: () -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reads = Channel<ByteArray>(Channel.UNLIMITED)
    private val wire = ByteArrayOutputStream()
    private val records = Records()
    /** Where the reply's end is in [wire]. */
    private var endsAt = 0
    /** Read, and not looked at: what came with the end, after it. */
    private var rest = ByteArray(0)
    /** The server's last bytes are still read, away from the turn: true once `[DONE]` is there. */
    @Volatile private var finishing: Deferred<Boolean>? = null

    init {
        scope.launch { val failure = try { body.collect { reads.send(it) }; null } catch (e: Throwable) { e }; reads.close(failure) }
    }

    /**
     * Hands [open] (the SDK) the reply a piece at a time, each ending one record at most, and each record ended for good: given more, the SDK keeps the failure
     * of a record until it is fed again, and one that does not open must never be taken for an end that did not come. [onRead] after each network read.
     * [open] is told what a record says it is, which anyone can write: what it is, only the SDK knows. True after a record that says it is the end; false when
     * the connection closed first.
     */
    suspend fun untilEnd(onRead: () -> Unit, open: suspend (piece: ByteArray, says: Record?) -> Unit): Boolean {
        try {
            for (read in reads) {
                var at = 0
                while (at < read.size) {
                    val piece = records.next(read, at); wire.write(read, at, piece.to - at)
                    val from = at; at = piece.to
                    if (piece.opened) open(if (piece.loneCr) read.copyOfRange(from, at) + LF else read.copyOfRange(from, at), piece.says)
                    if (piece.says == Record.END) { endsAt = wire.size(); rest = read.copyOfRange(at, read.size); return true }
                }
                onRead()
            }
        } catch (e: IOException) { lastRecord(open); throw e }
        return (lastRecord(open) == Record.END).also { endsAt = wire.size() }
    }

    /** The connection is gone, and a last record came whole but for its blank line: it is opened like any other. Half a one is only a missing end. */
    private suspend fun lastRecord(open: suspend (ByteArray, Record?) -> Unit): Record? {
        if (!records.partial.trimEnd().endsWith("}")) return null
        return records.says().also { open(byteArrayOf(LF, LF), it) }
    }

    /** The turn has the reply. The server is let say its last, for as long as nothing else is wanted ([endAll]) and [stands], and then the connection goes. */
    fun finishQuietly(stands: () -> Boolean = { true }) {
        // Known to [end] and [endAll] before its first step: a setup changed in this same instant must find something to end.
        val reading = scope.async(start = CoroutineStart.LAZY) {
            val look = launch { while (stands()) delay(LOOK_MS); end() }
            val done = try { withTimeoutOrNull(lastBytesMs) { var there = untilDone(rest); if (!there) for (read in reads) if (untilDone(read)) { there = true; break }; there } == true }
                catch (_: IOException) { false } finally { look.cancel() }
            if (done) delay(LAST_CHUNK_MS)   // the response's own end, so that the connection can serve another request
            done
        }
        finishing = reading; live += this
        reading.invokeOnCompletion { live -= this; hangUp(); scope.cancel() }
        reading.start()
    }

    /** Keeps [read] up to `[DONE]`; true when it is there. Nothing in it is read as anything else. */
    private fun untilDone(read: ByteArray): Boolean {
        var at = 0
        while (at < read.size) { val piece = records.next(read, at); wire.write(read, at, piece.to - at); at = piece.to; if (piece.says == Record.DONE) return true }
        return false
    }

    /** What near.ai's signature is over, once it is there: every byte up to `[DONE]`. Null when that never came or was not waited for: there is nothing to check. */
    suspend fun signedText(): String? {
        val done = try { finishing?.await() } catch (e: CancellationException) { currentCoroutineContext().ensureActive(); false }
        return if (done == true) textSoFar() else null
    }
    /** Plain lines came between the end and `[DONE]`. They are nobody's word: a signature that does not fit then says nothing of the reply. */
    val saidMore: Boolean get() = wire.toByteArray().let { String(it, endsAt, it.size - endsAt, Charsets.UTF_8) }.trim() != "data: [DONE]"
    fun textSoFar(): String = wire.toString(Charsets.UTF_8)

    /** Reads no further. */
    fun end() { finishing?.cancel() }

    /** The turn is over in any other way: the connection goes now. */
    fun close() { if (finishing == null) { hangUp(); scope.cancel() } }

    /** What a record says it is. */
    enum class Record { END, DONE, OTHER }

    /** [to]: where the piece ends in the read. [says]: the record that ended with it. [loneCr]: it ended with a CR that no LF followed yet. [opened] false: the LF of one. */
    private class Piece(val to: Int, val says: Record? = null, val loneCr: Boolean = false, val opened: Boolean = true)

    /** Where records end: at an empty line, with CR, LF or CRLF. */
    private class Records {
        private val open = StringBuilder()
        private var lineLength = 0
        private var afterCr = false
        /** The last record ended with a CR, and the SDK was given an LF for it. */
        private var lfGiven = false
        val partial: String get() = open.toString()

        fun next(read: ByteArray, from: Int): Piece {
            if (lfGiven) { lfGiven = false; if (read[from] == LF) return Piece(from + 1, opened = false) }
            for (i in from until read.size) {
                val b = read[i]; open.append((b.toInt() and 0xff).toChar())
                if (b == LF && afterCr) { afterCr = false; continue }   // the rest of a line's CRLF
                afterCr = b == CR
                if (b != LF && b != CR) { lineLength++; continue }
                val empty = lineLength == 0; lineLength = 0
                if (!empty) continue
                val says = says(); open.setLength(0); afterCr = false
                if (b == LF) return Piece(i + 1, says)
                if (i + 1 < read.size && read[i + 1] == LF) return Piece(i + 2, says)
                lfGiven = i + 1 == read.size
                return Piece(i + 1, says, loneCr = true)
            }
            return Piece(read.size)
        }

        fun says(): Record {
            val data = open.lineSequence().filter { it.startsWith("data:") }.toList()
            return if (data.any { it.substring(5).trim() == "[DONE]" }) Record.DONE else if (data.any { "\"encrypted_end\"" in it }) Record.END else Record.OTHER
        }
    }

    companion object {
        /** [verdict] as the reply gets it: one that says nothing of it ([OpenAiTransport.saysNothing]) reads as a signature that is not there. */
        fun heard(verdict: ResponseVerification, saidMore: Boolean): ResponseVerification = if (saidMore && OpenAiTransport.saysNothing(verdict))
            ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.SignatureUnavailable) else verdict

        private const val CR = '\r'.code.toByte()
        private const val LF = '\n'.code.toByte()
        /** After the reply's end, how long `[DONE]` may take (turnends.json `doneWait`): 0.12 to 4.05 s, or much later (2026-12-27). Only the signature waits for it. */
        const val LAST_BYTES_MS = 180_000L
        /** After [DONE], how long the response's own end is waited for (OkHttp's own allowance for a kept connection). */
        private const val LAST_CHUNK_MS = 100L
        /** How often what is done behind a turn looks whether its setup is still the same. */
        private const val LOOK_MS = 250L

        /** [work], ended with null once [stands] is false: the setup was edited, given another key or deleted. */
        suspend fun <T> whileStands(stands: () -> Boolean, work: suspend () -> T?): T? = coroutineScope {
            val job = async { work() }
            val look = launch { while (stands()) delay(LOOK_MS); job.cancel() }
            try { job.await() } catch (e: CancellationException) { currentCoroutineContext().ensureActive(); null } finally { look.cancel() }
        }

        private val live: MutableSet<SealedReplyReads> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        /** Something else is wanted (a message, another chat, a stop, the app put away): every such read ends here, and its reply's signature stays unasked. */
        fun endAll() = live.forEach { it.end() }
    }
}
