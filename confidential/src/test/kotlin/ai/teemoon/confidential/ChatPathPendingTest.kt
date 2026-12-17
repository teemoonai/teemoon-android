// ports: teemoon/Confidential/ConfidentialSession+Verifiers.swift (iOS v1.2.1; iOS fix/121-chatpath-pending: the scope is published before chatPath is set, so a
//        path not traced yet reads null). Android derives the scope in one pass (android-only, see ConfidentialSession.nearScope): while the
//        running revisions' bodies are still being fetched, NearTrustScope.runningSection must say null too, not "a running revision's file
//        is unread" (Ambiguous), or the rollup's pending branch is never reached and the lock goes orange before any trace ran.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPathPendingTest {
    private fun text(name: String) = javaClass.getResource("/fixtures/nearai-trust/$name")!!.readText()
    private val chatPath = Json.parseToJsonElement(text("expected.json")).jsonObject.getValue("chat_path").jsonObject
    private val actions = Json.parseToJsonElement(text(chatPath.getValue("log").jsonObject.getValue("file").jsonPrimitive.content)).jsonArray
    private val host = chatPath.getValue("cases").jsonArray.first().jsonObject.getValue("host").jsonPrimitive.content

    @Test fun noBodyReadYetIsNotTracedNotAmbiguous() {
        val (running, path) = NearTrustScope.runningSection(actions, ChatPathTest.vendored, emptyMap(), null, host)
        assertTrue("precondition: the log names running revisions", running.any { ChatPath.sourceOf(it) != null })
        assertNull("bodies still in flight: not traced yet", path)
    }

    @Test fun aBodyThatNeverLandedBesideOnesThatDidIsStillAmbiguous() {
        val running = ChatPathTest.running(actions)
        val sources = running.mapNotNull(ChatPath::sourceOf).distinct()
        val bodies = sources.mapNotNull { s -> ChatPathTest.body(s)?.let { s to it } }.toMap()
        assertTrue("precondition: some bodies vendored", bodies.isNotEmpty())
        val (_, full) = NearTrustScope.runningSection(actions, ChatPathTest.vendored, bodies, null, host)
        assertTrue("every body: a path ($full)", full is ChatPath.Result.Path)
        val (_, short) = NearTrustScope.runningSection(actions, ChatPathTest.vendored, bodies - bodies.keys.first(), null, host)
        assertTrue("one body missing after the fetch landed: ambiguous ($short)", short is ChatPath.Result.Ambiguous)
    }
}
