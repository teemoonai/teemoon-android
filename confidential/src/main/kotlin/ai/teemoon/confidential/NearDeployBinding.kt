// android-only until iOS's sha: audit's 1.1.0 near.ai trust spec (2026-10-30, every value checked against a live
// glm-5-3-flash report), items (a) and (b). The fixture both platforms pin is
// src/test/resources/fixtures/nearai-trust/ (audit's bytes; iOS vendors the same files).
// ports: teemoon/Confidential/ActionLogBinding.swift (iOS v1.3.2; 1.1.2: BootLogReplay.instanceID: the replayed RTMR3 instance-id event; digest)
package ai.teemoon.confidential

import ai.near.inference.verifier.RuntimeMeasurements
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** One binding check's outcome. FAILED is hard (like a replayed quote); INCONCLUSIVE moves off green without blocking. */
sealed interface BindingCheck {
    data class Verified(val detail: String) : BindingCheck
    data class Failed(val reason: String) : BindingCheck
    data class Inconclusive(val reason: String) : BindingCheck
}

/**
 * The bytes near.ai hashes into actions_hash: the parsed JSON value re-serialised with object keys sorted, compact
 * separators and raw UTF-8 — Python's `json.dumps(v, sort_keys=True, separators=(",", ":"), ensure_ascii=False)`.
 * It walks the parsed VALUE, not a typed class, so a field this app does not know still counts: dropping one would turn
 * every honest log into a mismatch the day near.ai adds it.
 */
object CanonicalJson {
    fun encode(e: JsonElement): String = StringBuilder().also { write(e, it) }.toString()

    private fun write(e: JsonElement, out: StringBuilder) {
        when (e) {
            is JsonNull -> out.append("null")
            is JsonObject -> {
                out.append('{')
                e.keys.sorted().forEachIndexed { i, k -> if (i > 0) out.append(','); quote(k, out); out.append(':'); write(e.getValue(k), out) }
                out.append('}')
            }
            is JsonArray -> { out.append('['); e.forEachIndexed { i, v -> if (i > 0) out.append(','); write(v, out) }; out.append(']') }
            is JsonPrimitive -> if (e.isString) quote(e.content, out) else out.append(e.content)
        }
    }

    /** Python's escaping with ensure_ascii off: the quote, the backslash and control characters; everything else raw. */
    private fun quote(s: String, out: StringBuilder) {
        out.append('"')
        for (c in s) when (c) {
            '"' -> out.append("\\\""); '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n"); '\r' -> out.append("\\r"); '\t' -> out.append("\\t")
            '\b' -> out.append("\\b"); '\u000C' -> out.append("\\f")
            else -> if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
        }
        out.append('"')
    }
}

private fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
private fun sha384(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-384").digest(b)
private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull

/**
 * (a) The compose-manager quote binds the deploy log to the hardware. Its TD report's report_data is
 * SHA256(canonical actions) ‖ the nonce WE sent — not the response's `.nonce`, which the server writes — and its MRTD and
 * RTMR0–3 equal the model node quote's, because it is the same TD. They are compared, never pinned: they move with every
 * OS or compose change. Until this passes, nothing from `.actions` may be shown as pinned.
 */
object ComposeManagerBinding {
    // The outcomes NearTrustScope reads as (a)'s field; the words are placeholders until they are settled.
    const val CHECKING = "checking the deploy log's quote"
    const val NO_NODE_QUOTE = "no model node quote to compare"
    const val ACTIONS_HASH_MISMATCH = "the deploy log does not match the hash its quote signs"
    const val NONCE_MISMATCH = "the deploy log's quote does not echo this session's nonce (possible replay)"
    const val OTHER_TD = "the deploy log's quote comes from a different machine than the model"

    /**
     * [dcapPassed]: the manager quote's DCAP verdict under the node quote's policy (an out-of-date TCB is advisory,
     * anything else hard); null while it runs. A manager quote whose TCB verdict differs from the node's is a hard
     * mismatch — one platform cannot report two (audit, 2026-10-30) — and the caller passes false for it.
     */
    fun check(cm: JsonObject?, sentNonceHex: String, nodeQuoteHex: String?, dcapPassed: Boolean?): BindingCheck {
        val quoteHex = cm?.str("quote") ?: return BindingCheck.Inconclusive("deploy log not bound")
        val actions = cm["actions"] as? JsonArray ?: return BindingCheck.Inconclusive("deploy log not bound")
        val quote = runCatching { QuoteParser.parseHex(quoteHex) }.getOrNull() ?: return BindingCheck.Failed("the deploy log's quote does not parse")
        when (dcapPassed) {
            false -> return BindingCheck.Failed("the deploy log's quote failed Intel DCAP verification")
            null -> return BindingCheck.Inconclusive(CHECKING)
            true -> {}
        }
        val rd = quote.body.reportData
        val actionsHash = sha256(CanonicalJson.encode(actions).toByteArray(Charsets.UTF_8))
        if (!rd.copyOfRange(0, 32).contentEquals(actionsHash)) return BindingCheck.Failed(ACTIONS_HASH_MISMATCH)
        val nonce = sentNonceHex.hexToBytesOrNull()
        if (nonce == null || nonce.size != 32 || !rd.copyOfRange(32, 64).contentEquals(nonce)) return BindingCheck.Failed(NONCE_MISMATCH)
        val node = nodeQuoteHex?.let { runCatching { QuoteParser.parseHex(it) }.getOrNull() } ?: return BindingCheck.Inconclusive(NO_NODE_QUOTE)
        val a = quote.body; val b = node.body
        val same = listOf(a.mrtd to b.mrtd, a.rtmr0 to b.rtmr0, a.rtmr1 to b.rtmr1, a.rtmr2 to b.rtmr2, a.rtmr3 to b.rtmr3).all { (x, y) -> x.contentEquals(y) }
        if (!same) return BindingCheck.Failed(OTHER_TD)
        return BindingCheck.Verified("${actions.size} deploy actions bound to the model's hardware")
    }

    /** The actions_hash field against the recomputed hash: display only, never a verdict. */
    fun actionsHashFieldMatches(cm: JsonObject): Boolean? {
        val field = cm.str("actions_hash") ?: return null
        val actions = cm["actions"] as? JsonArray ?: return null
        return sha256(CanonicalJson.encode(actions).toByteArray(Charsets.UTF_8)).toHex() == field.lowercase()
    }
}

/**
 * (b) RTMR3's event log replayed against the model node quote, by near.ai's own rule (its SDK since 2026-12-24; the cases are the iPhone's
 * conformance/bootlog.json): what binds compose_hash and os_image_hash to the hardware. The measurements are the ones named before
 * `system-ready`. Software goes on writing to RTMR3 after the boot, so never take a name's last event, and never read a log that doesn't
 * say where the boot ended.
 *
 * A log is only a claim. A report carries two (its own `event_log` and `info.tcb_info.event_log`; the compose manager's belongs to a quote of
 * its own, taken at another moment), and the one that counts is the first that replays exactly to the signed quote: every fact is read from it
 * alone. near.ai writes to the register while it runs (a `nearai-replica-report-key-v1` event each time a replica's key changes), so the other
 * copy can be any number of events behind it, or ahead. Where both have an event they must say the same. What the other copy has beyond the
 * proven one is signed by nothing here: it is not read, but it may not name what the boot names. A list is never cut to fit the quote.
 *
 * `imr` and `event_type` arrive as decimal strings or numbers (both seen live, 2026-10-30).
 */
object Rtmr3Replay {
    // The failures NearTrustScope reads as (b)'s field; placeholder words, as above.
    const val COMPOSE_MISMATCH = "the launch config is not the one the hardware measured"
    const val OS_MISMATCH = "the OS image is not the one the hardware measured"
    const val DIGEST_MISMATCH_PREFIX = "the boot event “"
    const val OTHER_LIST_MISMATCH = "the report's boot event logs disagree"

    data class Entry(val imr: Int, val eventType: Long, val digest: ByteArray, val event: String, val payload: ByteArray)

    /** A row read as the iPhone reads it (BootLogReplay.entries): one field of another shape, and nobody can read the list. */
    fun entries(log: JsonArray): List<Entry>? = runCatching {
        log.map { e ->
            val o = e as JsonObject
            val imr = number(o["imr"])!!
            val type = number(o["event_type"])!!.also { require(it in 0..0xFFFF_FFFFL) }
            // a register no log of ours names is only not register 3, however large its number
            Entry(if (imr in Int.MIN_VALUE..Int.MAX_VALUE) imr.toInt() else -1, type, hex(o["digest"])!!, o.str("event").takeIf { (o["event"] as? JsonPrimitive)?.isString == true }.orEmpty(), hex(o["event_payload"])!!)
        }
    }.getOrNull()

    private val DECIMAL = Regex("[+-]?[0-9]+")
    private val HEX_DIGITS = Regex("[0-9a-fA-F]*")

    /**
     * A whole number, written as one or as a text of one; a JSON number is cut to its whole part and true is 1. One past what a number holds
     * exactly is only outside every register and type. Null: neither.
     */
    private fun number(v: JsonElement?): Long? {
        val p = (v as? JsonPrimitive)?.takeUnless { it is JsonNull } ?: return null
        return when {
            p.isString -> p.content.takeIf(DECIMAL::matches)?.toLongOrNull()
            p.content == "true" -> 1L
            p.content == "false" -> 0L
            else -> p.content.toDoubleOrNull()?.let { if (kotlin.math.abs(it) < 9_007_199_254_740_992.0) it.toLong() else -1L }
        }
    }

    /** A text of hex digits, 0-9 and a-f in either case; a last single digit is a byte. Null: anything else. */
    private fun hex(v: JsonElement?): ByteArray? {
        val text = (v as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(HEX_DIGITS::matches) ?: return null
        return (if (text.length % 2 == 0) text else text.dropLast(1) + "0" + text.last()).hexToBytes()
    }

    /** 48 zero bytes, then SHA384(rtmr3 ‖ digest) for every imr-3 entry in array order, each digest computed ([read] holds a stated one to it). */
    fun replay(entries: List<Entry>): ByteArray = entries.filter { it.imr == 3 }.fold(ByteArray(48)) { acc, e -> sha384(acc + digest(e)) }

    /** An entry's digest is SHA384(u32le(event_type) ‖ ":" ‖ event ‖ ":" ‖ payload). */
    fun digest(e: Entry): ByteArray {
        val t = e.eventType.toInt()
        val le = byteArrayOf(t.toByte(), (t shr 8).toByte(), (t shr 16).toByte(), (t shr 24).toByte())
        return sha384(le + ":".toByteArray() + e.event.toByteArray(Charsets.UTF_8) + ":".toByteArray() + e.payload)
    }
    fun digestRecomputes(e: Entry): Boolean = digest(e).contentEquals(e.digest)

    /** What the boot measured, in hex as near.ai's SDK gives it. Null: the boot named none, or an empty one. [keyProvider]: the payload as served, JSON. */
    class Measured(val composeHash: String?, val osImageHash: String?, val instanceId: String?, val mrKms: String?, val keyProvider: ByteArray?)

    enum class Why {
        RTMR3,
        /** An event of register 3 that is no dstack runtime event (nothing hashes its name), or a name with ":" in it: the digest joins type, name and payload with ":", so another name and payload have the same one. */
        EVENT,
        /** A name that is read, twice before `system-ready`. */
        TWICE,
        NO_SYSTEM_READY,
        EVENT_DIGEST,
        /** The report's other list says something the chosen one doesn't. */
        OTHER_LIST,
    }

    sealed interface Reading {
        /** No boot event log. */
        data object Absent : Reading
        data class Refused(val why: Why, val event: String = "") : Reading
        class Read(override val measured: Measured) : Reading

        val measured: Measured? get() = null
    }

    /** dstack's runtime event, the only type register 3 holds. */
    private const val RUNTIME_EVENT = 0x0800_0001L
    private val READ = setOf("compose-hash", "os-image-hash", "instance-id", "mr-kms", "app-id", "key-provider")

    /** Every entry of register 3 is held to the rule, the ones after `system-ready` too; only the ones before it name anything. */
    fun read(entries: List<Entry>?, nodeRtmr3: ByteArray): Reading {
        if (entries.isNullOrEmpty()) return Reading.Absent
        val named = HashMap<String, ByteArray>()
        var isBoot = true
        for (e in entries) {
            if (e.imr != 3) continue
            if (e.eventType != RUNTIME_EVENT || ':' in e.event) return Reading.Refused(Why.EVENT, e.event)
            if (e.digest.isNotEmpty() && !digestRecomputes(e)) return Reading.Refused(Why.EVENT_DIGEST, e.event)
            if (!isBoot) continue
            if (e.event == "system-ready") isBoot = false
            else if (e.event in READ && named.put(e.event, e.payload) != null) return Reading.Refused(Why.TWICE, e.event)
        }
        if (isBoot) return Reading.Refused(Why.NO_SYSTEM_READY)
        if (!replay(entries).contentEquals(nodeRtmr3)) return Reading.Refused(Why.RTMR3)
        fun value(name: String) = named[name]?.takeIf { it.isNotEmpty() }
        return Reading.Read(Measured(value("compose-hash")?.toHex(), value("os-image-hash")?.toHex(), value("instance-id")?.toHex(), value("mr-kms")?.toHex(), value("key-provider")))
    }

    /** The enclave's instance id as dstack measured it. null is no id. Never read `info.instance_id` for this (1.1.2, iOS, audit trust1e): it is unsigned. */
    fun instanceID(entries: List<Entry>?, nodeRtmr3: ByteArray): String? = read(entries, nodeRtmr3).measured?.instanceId

    /** No list of the app's own: none, null or an empty one. Any other value there is a list, read or refused. */
    internal fun isAbsent(list: JsonElement?): Boolean = list == null || list is JsonNull || (list is JsonArray && list.isEmpty())

    /**
     * The answer for a report near.ai's SDK verified. It replayed the report's `event_log` by the same rule, and its measurements count. The app's own reading of
     * the report's lists ([read]) must say the same when there is one; with none the SDK's reading is enough. Then the guest image the report claims without
     * a signature. Null: the SDK didn't verify it, so [check] reads the lists. The cases are the iPhone's (bootlog.json, `verified`).
     */
    internal fun result(check: ReportCheck?, report: JsonObject, nodeRtmr3: ByteArray, claimedOsImage: String?): BootLogReplay? {
        val theirs = check?.verified?.deployment?.runtimeMeasurements ?: return null
        fun mismatch(what: BootLogReplay.What) = BootLogReplay.Mismatch(what)
        when (val own = read(report, nodeRtmr3)) {
            Reading.Absent -> Unit
            is Reading.Refused -> return mismatch(when (own.why) {
                Why.EVENT_DIGEST -> BootLogReplay.What.EVENT_DIGEST
                Why.OTHER_LIST -> BootLogReplay.What.OTHER_READING
                else -> BootLogReplay.What.RTMR3
            })
            is Reading.Read -> if (!agrees(own.measured, theirs)) return mismatch(BootLogReplay.What.OTHER_READING)
        }
        if (plainHex(theirs.composeHash) == null) return BootLogReplay.Absent
        val os = plainHex(theirs.osImageHash)
        return if (os != null && claimedOsImage != null && os != plainHex(claimedOsImage)) mismatch(BootLogReplay.What.OS_IMAGE_HASH) else BootLogReplay.Matches
    }

    private fun agrees(own: Measured, theirs: RuntimeMeasurements): Boolean = plainHex(theirs.instanceId) == own.instanceId && plainHex(theirs.mrKms) == own.mrKms &&
        plainHex(theirs.osImageHash) == own.osImageHash && plainHex(theirs.composeHash) == own.composeHash

    /** The SDK's hex as the log had it: a prefix and capitals are allowed there. Null: none. */
    internal fun plainHex(hex: String?): String? = hex?.lowercase()?.removePrefix("0x")?.takeIf { it.isNotEmpty() }

    /** [value] as an object or a list, read out of a text when near.ai sent it as one. Any other text stays one: nobody can read it, the word `null` too. */
    private fun decoded(value: JsonElement?): JsonElement? =
        if (value is JsonPrimitive && value.isString) runCatching { Json.parseToJsonElement(value.content) }.getOrNull()?.takeIf { it is JsonObject || it is JsonArray } ?: value else value

    /** A report's `info.tcb_info`: an object, or a text holding one. */
    private fun tcbInfo(report: JsonObject): JsonObject? = decoded((report["info"] as? JsonObject)?.get("tcb_info")) as? JsonObject

    /** The logs [report] carries, in the order they are tried. One it doesn't have, or has empty, is not there; one nobody can parse is null. */
    private fun lists(report: JsonObject): List<List<Entry>?> = listOf(report["event_log"], tcbInfo(report)?.get("event_log"))
        .map(::decoded).filterNot(::isAbsent).map { (it as? JsonArray)?.let(::entries) }

    /** Why [other] contradicts [chosen], the list the quote proves; null when it doesn't. */
    private fun contradiction(other: List<Entry>, chosen: List<Entry>): Reading.Refused? {
        val mine = other.filter { it.imr == 3 }
        mine.firstOrNull { it.digest.isNotEmpty() && !digestRecomputes(it) }?.let { return Reading.Refused(Why.EVENT_DIGEST, it.event) }
        val theirs = chosen.filter { it.imr == 3 }
        for ((i, e) in mine.withIndex()) {
            val proven = theirs.getOrNull(i)
            // beyond the proven list nothing is signed: only a second word on what the boot names matters
            if (proven == null) { if (e.event in READ) return Reading.Refused(Why.OTHER_LIST, e.event) else continue }
            // one list states the digests and another leaves them empty, so the events are compared, not the entries
            if (e.eventType != proven.eventType || e.event != proven.event || !e.payload.contentEquals(proven.payload)) return Reading.Refused(Why.OTHER_LIST, e.event)
        }
        return null
    }

    /** Whether [report] carries a boot log at all. */
    internal fun hasLog(report: JsonObject): Boolean = lists(report).isNotEmpty()

    /** What the boot measured, by the first of [report]'s logs that replays to [nodeRtmr3], with the other held to that one. */
    fun read(report: JsonObject, nodeRtmr3: ByteArray): Reading {
        val logs = lists(report)
        if (logs.isEmpty()) return Reading.Absent
        val readings = logs.map { log -> log?.let { read(it, nodeRtmr3) } }
        val at = readings.indexOfFirst { it is Reading.Read }
        // none replays: what `info.tcb_info`'s own list says is wrong with it (one sent as a list, as the iPhone asks), else the first that can be read
        if (at < 0) return (tcbInfo(report)?.get("event_log") as? JsonArray)?.let(::entries)?.let { read(it, nodeRtmr3) as? Reading.Refused }
            ?: readings.filterIsInstance<Reading.Refused>().firstOrNull() ?: Reading.Refused(Why.OTHER_LIST)
        for ((i, log) in logs.withIndex()) {
            if (i == at) continue
            if (log == null) return Reading.Refused(Why.OTHER_LIST)
            contradiction(log, logs[at]!!)?.let { return it }
        }
        return readings[at]!!
    }

    /** Every report-level replay ([instanceID] over a report) this process has run: the send-glide tests read it. */
    val reportReplays: Int get() = reportReplayCount.get()
    private val reportReplayCount = java.util.concurrent.atomic.AtomicInteger()

    /** The instance id a report's boot log measured, against the node's quote ([read]). */
    fun instanceID(report: JsonObject?, nodeQuoteHex: String?): String? = read(report, nodeQuoteHex).measured?.instanceId

    /** A report's logs against its own quote. */
    fun read(report: JsonObject?, nodeQuoteHex: String?): Reading {
        reportReplayCount.incrementAndGet()
        val node = nodeQuoteHex?.let { runCatching { QuoteParser.parseHex(it) }.getOrNull() } ?: return Reading.Absent
        return report?.let { read(it, node.body.rtmr3) } ?: Reading.Absent
    }

    /** [verified]: near.ai's SDK verified this report, which then need not repeat the compose file's hash in `tcb_info`. */
    fun check(report: JsonObject, nodeQuoteHex: String?, osImageHash: String?, verified: Boolean = false): BindingCheck {
        if (!hasLog(report)) return BindingCheck.Inconclusive("no boot event log")
        val node = nodeQuoteHex?.let { runCatching { QuoteParser.parseHex(it) }.getOrNull() } ?: return BindingCheck.Inconclusive("no model node quote to replay against")
        val tcb = tcbInfo(report)
        return check(read(report, node.body.rtmr3), tcb?.str("app_compose"), tcb?.str("compose_hash"), osImageHash, verified)
    }

    internal fun check(log: Reading, appCompose: String?, composeHash: String?, osImageHash: String?, verified: Boolean = false): BindingCheck {
        val measured = when (log) {
            Reading.Absent -> return BindingCheck.Inconclusive("no boot event log")
            is Reading.Refused -> return BindingCheck.Failed(when (log.why) {
                Why.RTMR3 -> "the boot event log does not replay to the quote's RTMR3"
                Why.EVENT -> "the boot event log has an event nothing measures by name"
                Why.TWICE -> "the boot event log names “${log.event}” twice"
                Why.NO_SYSTEM_READY -> "the boot event log does not say where the boot ended"
                Why.EVENT_DIGEST -> "$DIGEST_MISMATCH_PREFIX${log.event}” does not match its digest"
                Why.OTHER_LIST -> OTHER_LIST_MISMATCH
            })
            is Reading.Read -> log.measured
        }
        val compose = measured.composeHash ?: return BindingCheck.Inconclusive("the boot event log names no compose")
        val unrepeated = verified && composeHash == null
        if (appCompose == null && !unrepeated) return BindingCheck.Inconclusive("no launch config to compare")
        if (appCompose != null && compose != sha256(appCompose.toByteArray(Charsets.UTF_8)).toHex() || !unrepeated && composeHash?.lowercase() != compose) return BindingCheck.Failed(COMPOSE_MISMATCH)
        if (measured.osImageHash != null && osImageHash != null && measured.osImageHash != osImageHash.lowercase()) return BindingCheck.Failed(OS_MISMATCH)
        return BindingCheck.Verified("launch config and OS image bound to the model's hardware")
    }
}

/**
 * (d) A measured child image whose attestation was made for its multi-platform INDEX (the launcher 079a14b4…: GitHub's
 * attestation API answers 404 for the child, and lists the index 91fdff3c…). OCI has no child → parent lookup, so the
 * index digest comes from outside — a hint or a registry listing — and these checks are what make that safe: the
 * index is content-addressed, so a wrong hint cannot forge a pass. The caller then verifies the index's attestation
 * exactly as any image's, with the subject digest == the index digest.
 */
object ImageIndexResolution {
    const val INDEX_MEDIA_TYPE = "application/vnd.oci.image.index.v1+json"

    /** [indexBytes] as the registry served them; [indexDigest] and [childDigest] are 64 hex, without "sha256:". */
    fun check(indexBytes: ByteArray, indexDigest: String, childDigest: String): BindingCheck {
        if (sha256(indexBytes).toHex() != indexDigest.lowercase()) return BindingCheck.Failed("the index is not the one its digest names")
        val index = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(indexBytes.decodeToString()) as JsonObject }.getOrNull()
            ?: return BindingCheck.Failed("the index does not parse")
        if (index.str("mediaType") != INDEX_MEDIA_TYPE) return BindingCheck.Failed("not an image index")
        val manifests = index["manifests"] as? JsonArray ?: return BindingCheck.Failed("the index lists no images")
        val listed = manifests.any { m ->
            val o = m as? JsonObject ?: return@any false
            // Build-attestation entries ride along in the same index (platform unknown/unknown): never the image itself.
            val ref = (o["annotations"] as? JsonObject)?.str("vnd.docker.reference.type")
            val p = o["platform"] as? JsonObject
            ref != "attestation-manifest" && o.str("digest") == "sha256:${childDigest.lowercase()}" && p?.str("os") == "linux" && p.str("architecture") == "amd64"
        }
        return if (listed) BindingCheck.Verified("attested via its linux/amd64 index ${indexDigest.take(8)}")
        else BindingCheck.Failed("the image is not this index's linux/amd64 image")
    }
}

/**
 * What the deploy log (compose_manager_attestation.actions) names — only once [ComposeManagerBinding] has passed; before
 * that nothing from it may be shown as pinned. "Names", not "pins": the compose-manager seat is not measured (the
 * measured launcher only requires near.ai's cosign signature on it), and the log records no compose project.
 */
object DeployLog {
    private val managerDefault = Regex("""\$\{COMPOSE_MANAGER_IMAGE:-[^}@]*@sha256:([0-9a-f]{64})\}""")
    private val digestRef = Regex("""@sha256:([0-9a-f]{64})""")

    /** (2) The compose-manager the MEASURED launch config declares: its `${COMPOSE_MANAGER_IMAGE:-…}` default. */
    fun declaredManager(appCompose: String): String? = managerDefault.find(appCompose)?.groupValues?.get(1)

    /** (2) The compose-manager the log says started: the LAST compose_manager_started (the log is append-only). */
    fun runningManager(actions: JsonArray): String? = actions.lastOrNull { (it as? JsonObject)?.str("action") == "compose_manager_started" }
        ?.let { (it as JsonObject).str("image") }?.let { digestRef.find(it)?.groupValues?.get(1) }

    /** A compose file at a commit, with the hash the log pins for it ("" when no up pins it: read unhashed). */
    data class Source(val commit: String, val file: String, val fileSha256: String)

    /**
     * (c) What the log names as up, walked newest first (audit 2026-11-06, canonical rule A; iOS
     * ActionLogReading.runningServices (iOS v1.3.2)): an entry naming services decides the ones no newer entry decided
     * (an up attributes, a down retires). An entry naming none is the whole file — compose-manager runs
     * `up -d --remove-orphans` per model project — so it decides every service [servicesIn] reads from that revision,
     * and every older entry of that file is ignored. A whole file it can't read is one row with service "", services
     * unknown; the walk never stops early. Every up also runs `--remove-orphans`, so an older entry of F only keeps
     * services in every newer up revision of F (rule 3, iOS): a name outside that bound is decided — as gone —
     * so an older file naming the same service can't reclaim it. Cross-file eviction (two files sharing one project)
     * isn't in the log and isn't modelled. Each row carries its entry's index, for [undecidableServices].
     */
    fun runningServices(actions: JsonArray, servicesIn: (Source) -> List<String>?): List<RunningService> = walk(actions, servicesIn).rows

    /**
     * The services a file's newest running revision names that no retained entry decides (android leads, the audit round of 2026-12-22;
     * iOS port pending (1.2.2)). near.ai's compose manager prunes its log, and an up that names services replaces only those: on the
     * DeepSeek-V4.1-Flash-1017 machines the retained entries attribute 5 of the 19 services the newest revision names, and the eight
     * engines and the router have none. They run, but nothing in the log says from which revision, so the file's text (and the review
     * of what it names) says nothing sure about them. For each file with a row the log vouches for: the names of its newest up
     * revision, less every name an entry decided, up or down. A revision that can't be read names nothing here (the walk already
     * says "services unknown" for it); a file whose only rows in [running] are undecidable leftovers is left out, as nothing says it still runs.
     * Read by the audit rollup alone, as a gap: never evidence, never the gate's.
     */
    fun unattributedServices(actions: JsonArray, servicesIn: (Source) -> List<String>?, running: List<RunningService>): List<String> {
        val walked = walk(actions, servicesIn)
        val out = LinkedHashSet<String>()
        for ((file, newest) in walked.newestUp) {
            if (running.none { it.file == file && it.service.isNotEmpty() && !it.undecidable }) continue
            servicesIn(newest)?.filterTo(out) { it !in walked.decided }
        }
        return out.toList()
    }

    private class Walk(val rows: List<RunningService>, val decided: Set<String>, /** Each file's newest up the walk reached, by file. */ val newestUp: Map<String, Source>)

    private fun walk(actions: JsonArray, servicesIn: (Source) -> List<String>?): Walk {
        val pinned = pinnedHashes(actions)
        val decided = HashSet<String>(); val deadFiles = HashSet<String>()
        val bound = HashMap<String, Set<String>>()
        val rows = ArrayList<RunningService>()
        val newestUp = LinkedHashMap<String, Source>()
        for (index in actions.indices.reversed()) {
            val a = actions[index] as? JsonObject ?: continue
            val action = a.str("action")
            if (action != "compose_up" && action != "compose_down") continue
            val file = a.str("file") ?: continue; val commit = a.str("commit") ?: continue
            if (file in deadFiles) continue
            val source = Source(commit, file, a.str("file_sha256") ?: pinned["$commit/$file"] ?: "")
            val named = (a["services"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (named == null) deadFiles += file
            fun row(service: String) = RunningService(service, file, source.fileSha256, commit, a.str("tag"), a.str("timestamp"), entry = index)
            val limit = bound[file]
            if (action == "compose_up") { newestUp.putIfAbsent(file, source); servicesIn(source)?.toSet()?.let { revision -> bound[file] = limit?.intersect(revision) ?: revision } }
            val all = named ?: servicesIn(source)
            if (all == null) { if (action == "compose_up") rows += row(""); continue }
            // A name a newer up's revision lacks was removed as an orphan: this entry still decides it, as gone.
            val retired = limit?.let { l -> all.filter { it !in l } }.orEmpty()
            decided += retired
            for (name in all) if (name !in retired && decided.add(name) && action == "compose_up") rows += row(name)
        }
        return Walk(rows, decided, newestUp)
    }

    /** The whole-file entries the walk can reach: the newest of each file, since it kills the older ones. Fetched before the walk. */
    fun wholeFileSources(actions: JsonArray): List<Source> {
        val pinned = pinnedHashes(actions)
        val seen = HashSet<String>()
        return actions.reversed().mapNotNull { e ->
            val a = e as? JsonObject ?: return@mapNotNull null
            if (a.str("action") !in setOf("compose_up", "compose_down") || a["services"] != null) return@mapNotNull null
            val file = a.str("file") ?: return@mapNotNull null; val commit = a.str("commit") ?: return@mapNotNull null
            if (!seen.add(file)) return@mapNotNull null
            Source(commit, file, a.str("file_sha256") ?: pinned["$commit/$file"] ?: "")
        }
    }

    /** Every up revision: rule 3 bounds older entries by each one's services. Fetched with the whole files. */
    fun upRevisionSources(actions: JsonArray): List<Source> {
        val seen = LinkedHashSet<Source>()
        for (e in actions.reversed()) {
            val a = e as? JsonObject ?: continue
            if (a.str("action") != "compose_up") continue
            val file = a.str("file") ?: continue; val commit = a.str("commit") ?: continue; val sha = a.str("file_sha256") ?: continue
            seen += Source(commit, file, sha)
        }
        return seen.toList()
    }

    /** A down pins no hash; an up of the same (commit, file) elsewhere in the log does, and binds the down too. */
    private fun pinnedHashes(actions: JsonArray): Map<String, String> {
        val out = HashMap<String, String>()
        for (e in actions) {
            val a = e as? JsonObject ?: continue
            if (a.str("action") != "compose_up") continue
            val c = a.str("commit") ?: continue; val f = a.str("file") ?: continue; val sha = a.str("file_sha256") ?: continue
            out["$c/$f"] = sha
        }
        return out
    }

    /**
     * Running services the log can't vouch for (audit 2026-11-06, per service; iOS), each with the entry that
     * may have removed it: the first later up of ANOTHER file whose revision lacks the name. Every up removes orphans;
     * whether that file shares the project isn't in the log. An unreadable revision counts. Downs never count. A proxy
     * that answered this report ([alive]) is alive, so a later up of a file lacking its name didn't evict its file: that
     * file's ups count against nothing in the proxy's file. A pair is leftover only when all its services are here.
     */
    fun undecidableServices(actions: JsonArray, running: List<RunningService>, servicesIn: (Source) -> List<String>?,
                            alive: List<RunningService> = emptyList()): Map<String, Int> {
        val pinned = pinnedHashes(actions)
        class Up(val index: Int, val file: String, val names: Set<String>?)
        val ups = actions.mapIndexedNotNull { i, e ->
            val a = e as? JsonObject ?: return@mapIndexedNotNull null
            if (a.str("action") != "compose_up") return@mapIndexedNotNull null
            val file = a.str("file") ?: return@mapIndexedNotNull null; val commit = a.str("commit") ?: return@mapIndexedNotNull null
            Up(i, file, servicesIn(Source(commit, file, a.str("file_sha256") ?: pinned["$commit/$file"] ?: ""))?.toSet())
        }
        fun lacks(up: Up, name: String) = up.names?.contains(name) != true
        val refuted = HashMap<String, MutableSet<String>>()   // the proxy's file → files shown not to evict it
        for (proxy in alive) {
            val pf = proxy.file ?: continue
            for (up in ups) if (up.index > proxy.entry && up.file != pf && lacks(up, proxy.service)) refuted.getOrPut(pf) { HashSet() } += up.file
        }
        val out = LinkedHashMap<String, Int>()
        for (s in running) {
            val sf = s.file ?: continue
            if (s.service.isEmpty()) continue
            val shown = refuted[sf].orEmpty()
            ups.firstOrNull { it.index > s.entry && it.file != sf && it.file !in shown && lacks(it, s.service) }?.let { out[s.service] = it.index }
        }
        return out
    }

    /** The service names of a compose file (manifest JSON unwrapped first): the headers of its `services:` block. */
    fun serviceNames(compose: String): List<String> =
        ComposeFile.of(compose)?.services.orEmpty().map { it.name }
}
