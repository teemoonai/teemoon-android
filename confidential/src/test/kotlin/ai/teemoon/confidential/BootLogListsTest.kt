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
        assertEquals(52, rows.size)
        for (row in rows) {
            fun s(k: String) = row.getValue(k).jsonPrimitive.content
            val log = Rtmr3Replay.read(report(row), s("rtmr3").hexToBytes())
            val said = when (val r = Rtmr3Replay.check(log, s("appCompose"), sha256(s("appCompose")), s("osImageHash"))) {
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
}
