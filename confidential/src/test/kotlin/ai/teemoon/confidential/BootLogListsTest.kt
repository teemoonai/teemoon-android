// A report's boot logs: the one that replays to the quote is read, and the other must say the same as far as both go. near.ai writes to the register
// while it runs, and a list it keeps beside the quote can be events behind: on 2026-12-28 that blocked a model with nothing wrong.
// The rows are the iPhone's conformance/bootlog.json (`reports`); the other fixture is near.ai's own bytes of that day.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BootLogListsTest {
    private fun resource(path: String) = Json.parseToJsonElement(javaClass.getResource(path)!!.readText()).jsonObject
    private fun sha256(s: String) = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).toHex()

    /** A row's report: each list as the row gives it (a list, a text, anything else), and `tcb_info` itself as a text where it says so. */
    private fun report(row: JsonObject): JsonObject {
        val tcb = JsonObject(mapOf("event_log" to (row["tcb"] ?: JsonNull)))
        val asText = (row["tcbInfoAsText"] as? JsonPrimitive)?.content == "true"
        return JsonObject(mapOf("event_log" to (row["top"] ?: JsonNull), "info" to JsonObject(mapOf("tcb_info" to if (asText) JsonPrimitive(tcb.toString()) else tcb)),
            "compose_manager_attestation" to JsonObject(mapOf("event_log" to (row["manager"] ?: JsonNull)))))
    }

    @Test fun everySharedRowReadsAsWritten() {
        val rows = resource("/fixtures/bootlog.json").getValue("reports").jsonArray.map { it.jsonObject }
        assertEquals(67, rows.size)
        for (row in rows) {
            fun s(k: String) = row.getValue(k).jsonPrimitive.content
            val log = Rtmr3Replay.read(report(row), s("rtmr3").hexToBytes())
            var binding = Rtmr3Replay.check(log, s("appCompose"), sha256(s("appCompose")), s("osImageHash"))
            // a row near.ai's SDK verified is read as it measured, with no compose file or hash repeated in tcb_info
            if ((row["verified"] as? JsonPrimitive)?.content == "true") {
                val m = row.getValue("measured").jsonObject
                fun field(k: String) = m[k]?.jsonPrimitive?.content
                val sdk = ReportCheck(verifiedReport(ai.near.inference.SigningIdentity(ai.near.inference.SigningAlgorithm.ECDSA, "0x00"), gateway = true,
                    measured = ai.near.inference.verifier.RuntimeMeasurements(osImageHash = field("osImageHash"), composeHash = field("composeHash"), instanceId = field("instanceID"), mrKms = field("mrKMS"))),
                    null, DcapOutcome.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
                assertEquals(s("name"), BootLogReplay.Matches, Rtmr3Replay.result(sdk, report(row), s("rtmr3").hexToBytes(), s("osImageHash")))
                binding = Rtmr3Replay.check(log, null, null, s("osImageHash"), verified = true)
            }
            val said = when (val r = binding) {
                is BindingCheck.Verified -> "matches"
                is BindingCheck.Inconclusive -> "absent"
                is BindingCheck.Failed -> "mismatch:" + when (r.reason) {
                    Rtmr3Replay.COMPOSE_MISMATCH -> "composeHash"
                    Rtmr3Replay.OS_MISMATCH -> "osImageHash"
                    Rtmr3Replay.OTHER_LIST_MISMATCH -> "otherReading"
                    else -> when {
                        r.reason.startsWith(Rtmr3Replay.DIGEST_MISMATCH_PREFIX) -> "eventDigest"
                        "where the boot ended" in r.reason -> "noSystemReady"
                        r.reason.endsWith("twice") -> "twice"
                        "nothing measures by name" in r.reason -> "event"
                        else -> "rtmr3"
                    }
                }
            }
            assertEquals(s("name"), s("check"), said)
            (row["measured"] as? JsonObject)?.let { want ->
                assertEquals(s("name"), want["composeHash"]?.jsonPrimitive?.content, log.measured?.composeHash)
                assertEquals(s("name"), want["instanceID"]?.jsonPrimitive?.content, log.measured?.instanceId)
                assertEquals(s("name"), want["osImageHash"]?.jsonPrimitive?.content, log.measured?.osImageHash)
            }
        }
    }

    // MARK: near.ai's bytes

    private val entries = resource("/fixtures/nearai-trust/glm-5-3-flash-stale-log-2026-12-28.json").getValue("model_attestations").jsonArray.map { it.jsonObject }
    private val key = entries[0].getValue("signing_public_key").jsonPrimitive.content.hexToBytes()
    private val nonce = entries[0].getValue("request_nonce").jsonPrimitive.content
    private val stale = entries[0]

    private fun tcb(e: JsonObject) = e.getValue("info").jsonObject.getValue("tcb_info").jsonObject
    private fun tcbList(e: JsonObject) = tcb(e).getValue("event_log").jsonArray
    private fun withTcbList(e: JsonObject, list: JsonArray): JsonObject {
        val info = e.getValue("info").jsonObject
        return JsonObject(e + ("info" to JsonObject(info + ("tcb_info" to JsonObject(tcb(e) + ("event_log" to list))))))
    }
    private fun topList(e: JsonObject) = e.getValue("event_log").jsonArray
    private fun verdict(e: JsonObject) = ModelCandidates.check(e, key, nonce)
    private fun refused(why: String, e: JsonObject) = assertEquals(why, ModelCandidates.Result.Mismatch(ModelCandidates.Why.BOOT_LOG), verdict(e))
    private fun register3(list: JsonArray) = list.filter { it.jsonObject.getValue("imr").jsonPrimitive.content == "3" }
    private fun JsonObject.payload() = getValue("event_payload").jsonPrimitive.content
    private fun edited(e: JsonElement) = JsonObject(e.jsonObject + ("event_payload" to JsonPrimitive("00" + e.jsonObject.payload())) + ("digest" to JsonPrimitive("")))

    @Test fun theCaptureIsOneListBehindItsQuoteAndIsClean() {
        assertEquals("the stale entry's own list", register3(topList(stale)).size - 1, register3(tcbList(stale)).size)
        val listed = ModelCandidates.enclaves(entries, nonce, key, null, null)!!
        assertEquals(List(entries.size) { ModelCandidates.Result.Clean }, listed.enclaves.map { it.result })
        assertEquals("the two entries of one enclave are one", 3, ModelCandidates.instances(listed.enclaves).size)
        assertEquals(entries[0].getValue("info").jsonObject.getValue("instance_id").jsonPrimitive.content, listed.enclaves[0].instanceID)
        val os = stale.getValue("info").jsonObject.getValue("os_image_hash").jsonPrimitive.content
        assertEquals(BootLogReplay.Matches, NearTrustScope.bootLogReplay(stale, stale.getValue("intel_quote").jsonPrimitive.content, os))
    }

    @Test fun aListSeveralBehindIsClean() {
        for (behind in 2..11) assertEquals("$behind behind", ModelCandidates.Result.Clean, verdict(withTcbList(stale, JsonArray(tcbList(stale).dropLast(behind - 1)))))
    }

    @Test fun theComposeManagersLogIsNotOneOfTheReports() {
        val other = JsonObject(mapOf("event_log" to topList(entries[2])))
        assertEquals(ModelCandidates.Result.Clean, verdict(JsonObject(stale + ("compose_manager_attestation" to other))))
        refused("it can't stand in for them", JsonObject(stale - "event_log" + ("compose_manager_attestation" to JsonObject(mapOf("event_log" to stale.getValue("event_log"))))))
    }

    @Test fun aCopyThatGoesOnBeyondTheProvenListMayNotRenameTheBoot() {
        val later = tcbList(entries[1]).last()
        fun more(vararg extra: JsonElement) = withTcbList(stale, JsonArray(tcbList(entries[1]) + extra))
        assertEquals("one key event more than the quote", ModelCandidates.Result.Clean, verdict(more(later)))
        assertEquals("several", ModelCandidates.Result.Clean, verdict(more(later, later, later)))
        for (name in listOf("compose-hash", "instance-id", "app-id", "os-image-hash", "key-provider", "mr-kms"))
            refused("$name beyond the proven list", more(JsonObject(later.jsonObject + ("event" to JsonPrimitive(name)) + ("digest" to JsonPrimitive("")))))
        val list = tcbList(entries[1])
        refused("longer, with an edit inside", withTcbList(stale, JsonArray(list.toMutableList().also { it[it.lastIndex] = edited(it.last()) } + later)))
    }

    @Test fun whatDiffersWhereBothHaveAnEventIsRefused() {
        val list = tcbList(stale)
        val last = list.lastIndex
        refused("another machine's list", withTcbList(stale, tcbList(entries[2])))
        refused("an edited event", withTcbList(stale, JsonArray(list.toMutableList().also { it[last] = edited(it[last]) })))
        refused("two events swapped", withTcbList(stale, JsonArray(list.toMutableList().also { java.util.Collections.swap(it, last, last - 1) })))
        refused("one missing in the middle", withTcbList(stale, JsonArray(list.toMutableList().also { it.removeAt(last - 2) })))
        refused("shorter, and with an edited event", withTcbList(stale, JsonArray(list.dropLast(3).toMutableList().also { it[it.lastIndex] = edited(it.last()) })))
        refused("a list nobody can read", JsonObject(stale + ("event_log" to JsonPrimitive("no list"))))
    }

    @Test fun withNoListThatReplaysItIsRefused() {
        refused("the stale list alone, as before", JsonObject(stale - "event_log"))
        val other = topList(entries[2])
        refused("another machine's lists", JsonObject(withTcbList(stale, tcbList(entries[2])) + ("event_log" to other)))
        val behind = JsonArray(topList(stale).dropLast(1))
        refused("both behind", JsonObject(stale + ("event_log" to behind)))
    }

    // MARK: odd shapes, read as the iPhone reads them

    @Test fun aCopyThatIsTheWordNullIsOneNobodyCanRead() {
        refused("as the report's own", JsonObject(stale + ("event_log" to JsonPrimitive("null"))))
        refused("as tcb_info's", JsonObject(withTcbList(stale, tcbList(stale)) + ("info" to JsonObject(stale.getValue("info").jsonObject +
            ("tcb_info" to JsonObject(tcb(stale) + ("event_log" to JsonPrimitive("null"))))))))
        assertEquals("null itself is not there", ModelCandidates.Result.Clean, verdict(JsonObject(stale + ("event_log" to JsonNull) + ("info" to JsonObject(stale.getValue("info").jsonObject +
            ("tcb_info" to JsonObject(tcb(entries[1]))))))))
    }

    @Test fun aRowsFieldsAreTakenAsTheIPhoneTakesThem() {
        fun row(vararg change: Pair<String, JsonElement?>): List<Rtmr3Replay.Entry>? {
            val base = mapOf<String, JsonElement>("imr" to JsonPrimitive(3), "event_type" to JsonPrimitive(134217729), "digest" to JsonPrimitive(""), "event" to JsonPrimitive("x"), "event_payload" to JsonPrimitive("0a0b"))
            val changed = base.toMutableMap()
            for ((k, v) in change) if (v == null) changed.remove(k) else changed[k] = v
            return Rtmr3Replay.entries(JsonArray(listOf(JsonObject(changed))))
        }
        assertEquals(3, row("imr" to JsonPrimitive(3.0))!![0].imr)
        assertEquals(1, row("imr" to JsonPrimitive(true))!![0].imr)
        assertEquals(3, row("imr" to JsonPrimitive("+3"))!![0].imr)
        assertEquals("a register beyond 32 bits is only not register 3", -1, row("imr" to JsonPrimitive(1L shl 40))!![0].imr)
        assertEquals("a name that is no text is none", "", row("event" to JsonPrimitive(7))!![0].event)
        assertEquals("a last single digit is a byte", listOf<Byte>(10, 11), row("event_payload" to JsonPrimitive("0ab"))!![0].payload.toList())
        for ((why, change) in listOf<Pair<String, Pair<String, JsonElement?>>>(
            "a digest as a number" to ("digest" to JsonPrimitive(12)), "a payload as a number" to ("event_payload" to JsonPrimitive(12)),
            "no payload" to ("event_payload" to null), "a null payload" to ("event_payload" to JsonNull), "no digest" to ("digest" to null),
            "a type below zero" to ("event_type" to JsonPrimitive(-1)), "a type beyond 32 bits" to ("event_type" to JsonPrimitive(1L shl 32)),
            "a register in other digits" to ("imr" to JsonPrimitive("\u0663")), "a register that is no whole number's text" to ("imr" to JsonPrimitive("3.0")),
            "a payload in other digits" to ("event_payload" to JsonPrimitive("\uFF10\uFF10"))))
            assertEquals(why, null, row(change))
    }

    /** protects: a report near.ai's SDK verified need not say in `tcb_info` what the SDK already held it to. */
    @Test fun aVerifiedReportNeedNotRepeatTheComposeHash() {
        val quote = stale.getValue("intel_quote").jsonPrimitive.content
        val own = Rtmr3Replay.read(stale, quote).measured!!
        val sdk = ReportCheck(verifiedReport(ai.near.inference.SigningIdentity(ai.near.inference.SigningAlgorithm.ED25519, key.toHex()), signingPublicKey = key.toHex(),
            measured = ai.near.inference.verifier.RuntimeMeasurements(osImageHash = own.osImageHash, composeHash = own.composeHash, instanceId = own.instanceId, mrKms = own.mrKms)),
            null, DcapOutcome.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
        fun report(edit: (Map<String, JsonElement>) -> Map<String, JsonElement>?): JsonObject {
            val info = stale.getValue("info").jsonObject
            val tcb = edit(tcb(stale))
            return JsonObject(stale + ("info" to JsonObject(if (tcb == null) info - "tcb_info" else info + ("tcb_info" to JsonObject(tcb)))))
        }
        val bare = report { it - "event_log" - "compose_hash" }
        assertEquals(BootLogReplay.Matches, NearTrustScope.bootLogReplay(bare, quote, null, sdk))
        assertEquals("with no tcb_info at all", BootLogReplay.Matches, NearTrustScope.bootLogReplay(report { null }, quote, null, sdk))
        val other = report { it - "event_log" - "compose_hash" + ("app_compose" to JsonPrimitive("another")) }
        assertEquals(BootLogReplay.Mismatch(BootLogReplay.What.COMPOSE_HASH), NearTrustScope.bootLogReplay(other, quote, null, sdk))
        val wrong = report { it + ("compose_hash" to JsonPrimitive("00".repeat(32))) }
        assertEquals("one that is there is held to the measured", BootLogReplay.Mismatch(BootLogReplay.What.COMPOSE_HASH), NearTrustScope.bootLogReplay(wrong, quote, null, sdk))
        assertEquals("nobody verified it: it has to say", BootLogReplay.Mismatch(BootLogReplay.What.COMPOSE_HASH), NearTrustScope.bootLogReplay(report { it - "compose_hash" }, quote, null, null))
    }

    @Test fun theGatewaysOwnCopyMayBeBehind() {
        val leg = LiveGatewayTLS.load().leg
        val list = leg.getValue("info").jsonObject.getValue("tcb_info").jsonObject.getValue("event_log").jsonArray
        assertEquals(BootLogReplay.Matches, GatewayBootLog.check(JsonObject(leg + ("event_log" to JsonPrimitive(JsonArray(list.dropLast(1)).toString())))))
    }
}
