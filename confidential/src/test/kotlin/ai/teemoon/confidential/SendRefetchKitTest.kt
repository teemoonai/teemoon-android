// ports: teemoonTests/KeyRejectedTests.swift (iOS v1.2.0; SendRefetchAfterUnreachableTests.theRule: sendgate.json 0.9.0 sendRefetch); (iOS v1.2.0; 0.9.1: 8 vectors,
//        the 2 composer ones also run through the tap in app ComposerRefetchKitTest)
//
// Whether a send with no record asks near.ai again before it asks the user: an unreachable answer always (it may be stale: a key
// saved offline), a key near.ai rejected only past the 60 s interval, a fetch in flight or a record never.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class SendRefetchKitTest {
    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject

    @Test fun everySendRefetchVectorHolds() {
        val vectors = kit.getValue("sendRefetch").jsonArray.map { it.jsonObject }
        assertEquals(8, vectors.size)
        for (v in vectors) {
            val last = v.getValue("lastFetch").jsonPrimitive.content
            val got = ConfidentialSession.sendRefetches(hasRecord = v.getValue("hasRecord").jsonPrimitive.boolean, lastFetchFailed = last != "none",
                keyRejected = last == "keyRejected", secondsSinceAttempt = v.getValue("secondsSinceAttempt").jsonPrimitive.double.toLong())
            assertEquals(v.getValue("name").jsonPrimitive.content, v.getValue("refetch").jsonPrimitive.boolean, got)
        }
    }
}
