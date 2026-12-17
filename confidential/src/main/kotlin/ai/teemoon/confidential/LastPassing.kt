// ports: iOS port pending (1.2.2) (backlog #10 part 2: nearai-last-passing.json; pm approved the file)
//        teemoon/Confidential/TrustVerdict.swift (iOS v1.2.1; isOk, the condition the write reads: LastPassingRule here, from values the snapshot already has)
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
            modelKey = record.modelEd25519PubKey?.toHex(),
            modelNodeTLSKey = values.tlsProbe?.fingerprint,
            gatewayMeasurements = record.quoteVerification?.let { measurements(it.measurements) },
            modelMeasurements = record.modelQuoteVerification?.let { measurements(it.measurements) },
            composeHash = record.composeHash.ifEmpty { null },
            recipe = record.modelFileHash?.let { listOf(it, record.modelComposeCommit ?: "", record.modelComposePath ?: "").joinToString("|") },
            tcbStatus = dcap?.worstTcbStatus?.rawValue,
            at = atEpochSeconds,
        )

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
            verdict.everydayClaims.all { it.status == TrustClaim.Status.ORIGIN || it.status == TrustClaim.Status.OK || it.status == TrustClaim.Status.INFO }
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

/** `nearai-last-passing.json`: at most 64 entries keyed `⟨host⟩|⟨model id, lowercased⟩`, none older than 30 days. */
class LastPassingStore(private val file: LastPassingFile, private val nowEpochSeconds: () -> Double = { System.currentTimeMillis() / 1000.0 }) {
    companion object {
        const val FILE_NAME = "nearai-last-passing.json"
        const val MAX_AGE_SECONDS = 30 * 86_400.0
        const val MAX_ENTRIES = 64

        fun key(host: String, model: String): String = "${host.lowercase()}|${model.lowercase()}"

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

    /** A passing run replaces the entry; the least recently written go first past 64. */
    fun record(entry: LastPassing, host: String, model: String) = synchronized(this) {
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
