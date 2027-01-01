// Ported from nearai/inference-sdk go/verification.go, replayEvents (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Hex
import ai.near.inference.json.GoJson
import ai.near.inference.json.GoStruct
import ai.near.inference.json.RawJson
import ai.near.inference.json.Utf8
import ai.near.inference.verifier.RuntimeMeasurements
import java.util.Collections

/** The RTMR3 event log of a report. */
public class EventLog private constructor(entries: List<Entry>?, @Suppress("UNUSED_PARAMETER") decoded: Unit) {

    public constructor(entries: List<Entry>) : this(entries, Unit)

    public val entries: List<Entry>? = entries?.let { Collections.unmodifiableList(ArrayList(it)) }

    override fun equals(other: Any?): Boolean = other is EventLog && entries == other.entries
    override fun hashCode(): Int = entries.hashCode()
    override fun toString(): String = "EventLog(${entries?.size?.let { "$it entries" } ?: "not a list of entries"})"

    public class Entry @JvmOverloads constructor(
        public val imr: Long? = null,
        public val eventType: Long = 0,
        public val event: String = "",
        public val eventPayload: String = "",
        /** Hex. Empty for a dstack runtime event, whose digest is computed. */
        public val digest: String? = null,
    ) {
        init {
            require(imr == null || imr in 0..GoStruct.MAX_UINT32) { "imr is a uint32" }
            require(eventType in 0..GoStruct.MAX_UINT32) { "eventType is a uint32" }
        }

        private fun fields() = listOf(imr, eventType, event, eventPayload, digest)

        override fun equals(other: Any?): Boolean = other is Entry && fields() == other.fields()
        override fun hashCode(): Int = fields().hashCode()
        override fun toString(): String = "EventLog.Entry(imr=$imr, eventType=$eventType, event=$event)"
    }

    public companion object {
        @JvmStatic
        public fun fromJson(json: ByteArray): EventLog = EventLog(GoJson.read(json)?.let(::decode), Unit)

        @JvmSynthetic
        internal fun of(json: RawJson): EventLog = EventLog(decode(json), Unit)

        private val ENTRY_FIELDS = listOf("imr", "event_type", "event", "event_payload", "digest")

        @JvmSynthetic
        internal fun decode(json: RawJson): List<Entry>? {
            val text = json.string
            val raw = if (text != null) GoJson.read(Utf8.encode(text)) else json
            val elements = raw?.elements() ?: return null
            val entries = ArrayList<Entry>(elements.size)
            for (element in elements) {
                var imr: Long? = null
                var eventType = 0L
                var event = ""
                var eventPayload = ""
                var digest: String? = null
                val read = GoStruct.decode(element, ENTRY_FIELDS) { field, value ->
                    when (field) {
                        "imr" -> GoStruct.optionalUInt32(value) { imr = it }
                        "event_type" -> GoStruct.uint32(value) { eventType = it }
                        "event" -> GoStruct.string(value) { event = it }
                        "event_payload" -> GoStruct.string(value) { eventPayload = it }
                        else -> GoStruct.optionalString(value) { digest = it }
                    }
                }
                if (!read) return null
                entries.add(Entry(imr, eventType, event, eventPayload, digest))
            }
            return entries
        }

        internal const val RUNTIME_EVENT_TYPE: Long = 0x0800_0001L

        /** The replayed register 3 must equal the authenticated RTMR3. */
        @JvmSynthetic
        internal fun replay(log: EventLog?, expected: ByteArray, composeHash: ByteArray): RuntimeMeasurements {
            fun invalid() = NearAIException(ErrorCode.MEASUREMENT_EVENT_LOG_INVALID)
            fun mismatch(reason: String) = NearAIException.detail(ErrorCode.MEASUREMENT_RTMR3_MISMATCH, "reason", reason)
            val entries = log?.entries ?: throw invalid()
            val named = HashMap<String, String>()
            var replayed = ByteArray(48)
            var hasEvents = false
            var boot = true
            for (entry in entries) {
                val imr = entry.imr ?: throw invalid()
                val stated = entry.digest ?: throw invalid()
                if (imr != 3L) continue
                hasEvents = true
                if (entry.eventType != RUNTIME_EVENT_TYPE || ':' in entry.event) throw invalid()
                val payload = Hex.decodePlain(Hex.withoutPrefix(entry.eventPayload)) ?: throw invalid()
                val digest = Bytes.sha384(byteArrayOf(0x01, 0x00, 0x00, 0x08), Utf8.encode(":" + entry.event + ":"), payload)
                if (stated.isNotEmpty() && !Hex.same(stated, Hex.encode(digest))) throw invalid()
                replayed = Bytes.sha384(replayed, digest)
                if (!boot) continue
                when (entry.event) {
                    "system-ready" -> boot = false
                    "instance-id", "mr-kms", "app-id", "os-image-hash", "compose-hash" ->
                        if (named.put(entry.event, entry.eventPayload) != null) throw invalid()
                }
            }
            if (!hasEvents) throw mismatch("no_events")
            if (boot) throw mismatch("missing_system_ready")
            if (!replayed.contentEquals(expected)) throw mismatch("replay_mismatch")
            val compose = named["compose-hash"]
            if (compose != null && !Hex.same(compose, Hex.encode(composeHash))) throw NearAIException(ErrorCode.MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH)
            return RuntimeMeasurements(
                appId = named["app-id"], mrKms = named["mr-kms"],
                // An instance ID that is not 20 bytes counts as absent.
                instanceId = named["instance-id"]?.let(Hex::decode)?.takeIf { it.size == 20 }?.let(Hex::encode),
                snpLaunchMeasurement = null, osImageHash = named["os-image-hash"], composeHash = compose,
            )
        }
    }
}

internal fun RuntimeMeasurements.absentAsNull(): RuntimeMeasurements = RuntimeMeasurements(
    appId = appId?.ifEmpty { null }, mrKms = mrKms?.ifEmpty { null }, instanceId = instanceId?.ifEmpty { null },
    snpLaunchMeasurement = snpLaunchMeasurement?.ifEmpty { null }, osImageHash = osImageHash?.ifEmpty { null }, composeHash = composeHash?.ifEmpty { null },
)
