// ports: teemoonTests/RunningPairCheckTests.swift (SharedFileRequestTests, 2026-12-24)
package ai.teemoon.confidential

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/** protects: near.ai's enclaves for one model run much the same files, and GitHub is asked once for a file several of their logs name (the iPhone, 2026-12-24: 117 requests for 61 files). */
class SharedFileRequestTest {
    private val asked = ArrayList<String>()
    private val body = "services:\n  a:\n    image: x/y:1\n".toByteArray()
    private val commit = "a".repeat(40)
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** GitHub, answering each request 150 ms later, so askers at one moment do meet. */
    private fun TestScope.github(bodies: Map<String, ByteArray>) = ProvenanceService(http = { url, _ ->
        asked += url; delay(150); bodies[url]?.let { ProvenanceResponse(200, emptyMap(), it) } ?: ProvenanceResponse(404, emptyMap(), ByteArray(0))
    }, cache = InMemoryProvenanceCacheStore(), io = StandardTestDispatcher(testScheduler))

    private fun logs(): List<JsonArray> = Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/nearai_live_actionlogs_20261120.json")!!.readText()).jsonObject.getValue("logs").jsonArray.map { it.jsonArray }

    /** [log] with each file's pin the digest of what [bodies] serves for it. */
    private fun served(log: JsonArray, bodies: MutableMap<String, ByteArray>) = JsonArray(log.map { a ->
        val o = a.jsonObject; val c = (o["commit"] as? JsonPrimitive)?.content; val f = (o["file"] as? JsonPrimitive)?.content
        if (c == null || f == null || !ComposeFiles.fetchable(c, f)) o else {
            val b = "# $c/$f\nservices:\n  s${sha(f.toByteArray()).take(6)}:\n    image: x/y:1\n".toByteArray(); bodies[ComposeFiles.url(c, f)] = b
            if ("file_sha256" in o) JsonObject(o + ("file_sha256" to JsonPrimitive(sha(b)))) else o
        }
    })

    /** One log's pass, as the session makes it: the whole files' names, the pairs, the chat path's files. */
    private suspend fun pass(actions: JsonArray, from: ProvenanceService): List<ComposeFileFetch> {
        val budget = FetchBudget(); val names = HashMap<Pair<String, String>, List<String>?>(); val got = ArrayList<ComposeFileFetch>()
        suspend fun fetch(c: String, f: String) = from.fetchComposeFile(c, f, budget).also { got += it }
        for (s in (DeployLog.wholeFileSources(actions) + DeployLog.upRevisionSources(actions)).distinct()) names[s.commit to s.file] = (fetch(s.commit, s.file) as? ComposeFileFetch.Digest)?.services
        val services = DeployLog.runningServices(actions) { names[it.commit to it.file] }
        for ((c, f) in ComposeFiles.toFetch(services)) fetch(c, f)
        for (s in services.mapNotNull(ChatPath::sourceOf).distinct()) from.fetchComposeBody(s, budget)
        return got
    }

    @Test fun enclavesWithOneLogAskForEachFileOnce() = runTest {
        val bodies = HashMap<String, ByteArray>(); val small = served(logs()[1], bodies); val big = served(logs()[0], bodies)
        val service = github(bodies)
        // the read enclave first, then the listed ones at once: its own log again, and two that say the same
        pass(small, service)
        val outcomes = listOf(small, big, big).map { async { pass(it, service) } }.awaitAll()
        assertEquals("${asked.size} requests for ${asked.toSet().size} files", asked.toSet().size, asked.size)
        assertTrue("${asked.size}", asked.size > 90)
        assertTrue("whoever waited has the answer too", outcomes.all { o -> o.isNotEmpty() && o.all { it is ComposeFileFetch.Digest } })
    }

    /** One pass given up on leaves the others their answer, and the next asker is not handed the one that was cancelled. */
    @Test fun onePassGivingUpEndsNobodyElsesRequest() = runTest {
        val service = github(listOf("prod/a.yaml", "prod/b.yaml").associate { ComposeFiles.url(commit, it) to body })
        val first = async { service.fetchComposeFile(commit, "prod/a.yaml") }; val second = async { service.fetchComposeFile(commit, "prod/a.yaml") }
        runCurrent(); assertEquals(1, asked.size); first.cancel()
        assertEquals(sha(body), (second.await() as ComposeFileFetch.Digest).sha256); assertEquals(1, asked.size)
        val alone = async { service.fetchComposeFile(commit, "prod/b.yaml") }
        runCurrent(); assertEquals(2, asked.size); alone.cancel(); runCurrent()
        assertTrue(service.fetchComposeFile(commit, "prod/b.yaml") is ComposeFileFetch.Digest); assertEquals("the cancelled one is not handed on", 3, asked.size)
    }

    /** Who joins a request pays nothing of its log's budget; a budget that is spent starts none. */
    @Test fun joiningARequestCostsNoBudget() = runTest {
        val service = github(mapOf(ComposeFiles.url(commit, "prod/a.yaml") to body, ComposeFiles.url(commit, "prod/b.yaml") to body))
        val one = FetchBudget(1); val none = FetchBudget(0)
        val both = listOf(one, none).map { async { service.fetchComposeFile(commit, "prod/a.yaml", it) } }.awaitAll()
        assertTrue("$both", both.all { it is ComposeFileFetch.Digest })
        assertEquals(ComposeFileFetch.Failed, service.fetchComposeFile(commit, "prod/b.yaml", none)); assertEquals(1, asked.size)
    }

    /** The model's recipe is one of the running files: whoever read it first, it is not asked for again; under another pin it is. */
    @Test fun aRecipeAlreadyReadIsNotAskedForAgain() = runTest {
        val url = ComposeFiles.url(commit, "prod/a.yaml"); val service = github(mapOf(url to body))
        assertTrue(service.fetchModelLayerManifest("prod/a.yaml", commit, sha(body)) is ModelLayerFetch.Verified)
        assertTrue(service.fetchComposeFile(commit, "prod/a.yaml") is ComposeFileFetch.Digest); assertEquals(1, asked.size)
        assertTrue(service.fetchModelLayerManifest("prod/a.yaml", commit, sha(body)) is ModelLayerFetch.Verified); assertEquals(1, asked.size)
        assertTrue("another pin is asked for", service.fetchModelLayerManifest("prod/a.yaml", commit, "0".repeat(64)) is ModelLayerFetch.HashMismatch); assertEquals(2, asked.size)
    }
}
