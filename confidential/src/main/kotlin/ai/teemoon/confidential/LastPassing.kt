// ports: teemoon/Confidential/LastPassing.swift (iOS, not in its public tree; part 2: nearai-last-passing.json; the file)
//        teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; isOk, the condition the write reads: LastPassingRule here, from values the snapshot already has)
//        ANDROID LEADS (/L4): writes held until the card reads the file, cleared with delete all chats, serialised
//        against clears, and a host's records dropped only with its last setup. iOS port pending (1.2.2).
//
// The last passing record per provider host and model, for the re-verify comparison (docs/REVERIFY.md "What's stored").
// Display only: no gate, verdict or re-check schedule reads it. Never add message content, an API key, a nonce or an IP
// address to an entry. Not Room: one small file in noBackupFilesDir, written atomically (the LiveCatalogStore and
// EndpointDirectory path), as iOS keeps it in a ProtectedFile out of backups.
package ai.teemoon.confidential

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One passing run's `compareFields` (conformance/reverify.json), and when it passed (unix seconds). */
@Serializable
data class LastPassing(
    val gatewayQuoteKey: String? = null,
    val gatewayServedKey: String? = null,
    val modelKey: String? = null,
    val modelNodeTLSKey: String? = null,
    val gatewayMeasurements: Map<String, String>? = null,
    val modelMeasurements: Map<String, String>? = null,
    val composeHash: String? = null,
    val recipe: String? = null,
    val tcbStatus: String? = null,
    val at: Double,
) {
    companion object {
        fun of(record: AttestationRecord, values: VerifyValues, dcap: RecordDcapVerification?, atEpochSeconds: Double) = LastPassing(
            gatewayQuoteKey = record.gatewayTLS?.fingerprint,
            gatewayServedKey = record.gatewayTLS?.peerSPKI,
            modelKey = record.sealedKey?.let { if (it.encryption == NearEncryption.POST_QUANTUM) RENEWED_PER_MACHINE else it.id },
            modelNodeTLSKey = values.tlsProbe?.fingerprint,
            gatewayMeasurements = record.quoteVerification?.let { measurements(it.measurements) },
            // TDX registers only: an SEV-SNP leg has none to record (1.2.2)
            modelMeasurements = record.modelQuoteVerification?.takeIf { record.modelSnp == null }?.let { measurements(it.measurements) },
            composeHash = record.composeHash.ifEmpty { null },
            recipe = record.modelFileHash?.let { listOf(it, record.modelComposeCommit ?: "", record.modelComposePath ?: "").joinToString("|") },
            tcbStatus = dcap?.worstTcbStatus?.rawValue,
            at = atEpochSeconds,
        )

        const val RENEWED_PER_MACHINE = "x-wing"

        fun measurements(m: TdxMeasurements): Map<String, String> = mapOf(
            "mrtd" to m.mrtd.toHex(), "rtmr0" to m.rtmr0.toHex(), "rtmr1" to m.rtmr1.toHex(), "rtmr2" to m.rtmr2.toHex(),
            "rtmr3" to m.rtmr3.toHex(), "mrConfigId" to m.mrConfigId.toHex())
    }

    /** The compare fields that differ from [earlier], in the kit's order. */
    fun differences(earlier: LastPassing): List<String> = buildList {
        if (gatewayQuoteKey != earlier.gatewayQuoteKey) add("gatewayQuoteKey")
        if (gatewayServedKey != earlier.gatewayServedKey) add("gatewayServedKey")
        if (modelKey != earlier.modelKey) add("modelKey")
        if (modelNodeTLSKey != earlier.modelNodeTLSKey) add("modelNodeTLSKey")
        if (gatewayMeasurements != earlier.gatewayMeasurements) add("gatewayMeasurements")
        if (modelMeasurements != earlier.modelMeasurements) add("modelMeasurements")
        if (composeHash != earlier.composeHash) add("composeHash")
        if (recipe != earlier.recipe) add("recipe")
        if (tcbStatus != earlier.tcbStatus) add("tcbStatus")
    }
}

/**
 * When a verdict may be remembered as passing (iOS TrustVerdict.isOk, formal NoVerifiedClaimUnlessOk): a green chip, nothing
 * asked or halted, every check passed, and no chain step short of ok (info is a note, not a check). Android's TrustVerdict has
 * no isOk field; the same condition is read here from what the trust snapshot already computed, so the verdict type is
 * unchanged. It reads verdicts; nothing reads it back into one.
 */
object LastPassingRule {
    fun isOk(verdict: TrustVerdict, chainHalted: Boolean, everyCheckPassed: Boolean): Boolean =
        verdict.chipMode == TrustChipMode.VERIFIED && verdict.sendPolicy == TrustSendPolicy.ALLOW && !chainHalted && everyCheckPassed &&
            verdict.everydayClaims.all { it.status == TrustClaim.Status.ORIGIN || it.status == TrustClaim.Status.OK || it.status == TrustClaim.Status.INFO ||
                // a chat with no verified reply yet is not short of ok: the lock and what is remembered stay as they were
                it.id == "signed" && it.status == TrustClaim.Status.NOT_CHECKED }
}

/** The bytes behind the store: a file seam, so tests use a temp file and the app its noBackupFilesDir. */
interface LastPassingFile {
    fun read(): ByteArray?
    fun write(data: ByteArray)
    fun remove()

    /** A file written atomically (tmp + rename, as LiveCatalogStore writes): a torn file decodes as nothing. */
    class OnDisk(private val file: File) : LastPassingFile {
        override fun read(): ByteArray? = runCatching { file.takeIf { it.isFile }?.readBytes() }.getOrNull()
        override fun write(data: ByteArray) {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeBytes(data)
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            }
        }
        override fun remove() { file.delete() }
    }
}

/**
 * `nearai-last-passing.json`: at most 64 entries keyed `⟨host⟩|⟨model id, lowercased⟩`, none older than 30 days.
 *
 * HELD (privacy): the file keeps which near.ai host and model the user used, and when, for 30 days, and
 * nothing reads it yet — the re-verify card that compares against it is not built. So [recording] is off by default and
 * [record] writes nothing until the card that uses it lands (it is switched on with that card, and its tests). Delete all
 * chats clears it ([clear]): a record of what was used does not outlive the chats it was used for.
 *
 * Writes are serialised against clears: the session queues a write off the main thread, and a write queued before a
 * [clear] or a [drop] landed after it, putting back what was just removed. A write carries the [ticket] it was queued
 * under; a clear or a drop takes a new one, and a write under an older ticket is dropped.
 */
class LastPassingStore(private val file: LastPassingFile, private val nowEpochSeconds: () -> Double = { System.currentTimeMillis() / 1000.0 },
                       val recording: Boolean = false) {
    private var epoch = 0L

    /** The ticket a write is queued under: a [clear] or a [drop] after this voids it. */
    fun ticket(): Long = synchronized(this) { epoch }

    /** Delete all chats: the file goes, and no write queued before this lands after it. */
    fun clear() = synchronized(this) { epoch++; file.remove() }

    companion object {
        const val FILE_NAME = "nearai-last-passing.json"
        const val MAX_AGE_SECONDS = 30 * 86_400.0
        const val MAX_ENTRIES = 64

        fun key(host: String, model: String): String = "${host.lowercase()}|${model.lowercase()}"

        /** The host of a provider's base URL, as the session writes it under; null when it has none. */
        fun hostOf(baseUrl: String?): String? = baseUrl?.let { runCatching { java.net.URI(it).host }.getOrNull() }

        /**
         * The host whose records go when a setup is removed: the removed setup's, unless a setup that stays
         * talks to the same host — two setups on one near.ai host share its records, and removing one dropped the kept
         * one's. Null: nothing to drop.
         */
        fun hostReleased(removedBaseUrl: String?, keptBaseUrls: List<String?>): String? {
            val host = hostOf(removedBaseUrl) ?: return null
            return host.takeIf { keptBaseUrls.none { hostOf(it)?.equals(host, ignoreCase = true) == true } }
        }

        private val json = Json { ignoreUnknownKeys = true }
    }

    @Serializable private data class Document(val entries: Map<String, LastPassing>)

    /** Every entry still inside 30 days. An unreadable or undecodable file reads as empty: nothing here gates anything. */
    fun entries(): Map<String, LastPassing> = synchronized(this) {
        val data = file.read() ?: return emptyMap()
        val doc = runCatching { json.decodeFromString(Document.serializer(), String(data, Charsets.UTF_8)) }.getOrNull() ?: return emptyMap()
        val cutoff = nowEpochSeconds() - MAX_AGE_SECONDS
        doc.entries.filterValues { it.at >= cutoff }
    }

    fun entry(host: String, model: String): LastPassing? = entries()[key(host, model)]

    /**
     * A passing run replaces the entry; the least recently written go first past 64. Nothing while not [recording], and
     * nothing when a clear or a drop came after [ticket] (null: written now, under the current ticket).
     */
    fun record(entry: LastPassing, host: String, model: String, ticket: Long? = null) = synchronized(this) {
        if (!recording || (ticket != null && ticket != epoch)) return@synchronized
        val all = entries().toMutableMap()
        all[key(host, model)] = entry
        while (all.size > MAX_ENTRIES) {
            val oldest = all.minByOrNull { it.value.at }?.key ?: break
            all.remove(oldest)
        }
        write(all)
    }

    /** Removing a provider drops its host's entries. */
    fun drop(host: String) = synchronized(this) {
        epoch++   // a write queued before the drop may be this host's: it must not put it back
        val prefix = host.lowercase() + "|"
        val all = entries()
        val kept = all.filterKeys { !it.startsWith(prefix) }
        if (kept.size == all.size) return@synchronized
        if (kept.isEmpty()) file.remove() else write(kept)
    }

    private fun write(entries: Map<String, LastPassing>) {
        // sorted keys, as iOS encodes with .sortedKeys
        file.write(json.encodeToString(Document.serializer(), Document(entries.toSortedMap())).toByteArray(Charsets.UTF_8))
    }
}
