// ports: teemoonTests/KeyPageAttackTests.swift @ iOS port pending (1.2.2)
//
// protects: what a server the pasted text names can do with its answer (the attack of 2026-12-23): a row is never "checking" for ever, an
// answer never fills memory, no cookie is kept, the server never sends the phone to another host, and its names are plain text. Real sockets,
// loopback only.
package ai.teemoon.providers

import ai.teemoon.providers.EndpointModelCatalog.FailureKind
import ai.teemoon.providers.EndpointModelCatalog.ProbeResult
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KeyPageAttackTest {
    private val key = "TESTtest0123456789abcdef"
    private val servers = ArrayList<ServerSocket>()
    @After fun down() = servers.forEach { it.close() }

    /** A server on loopback: [answer] writes raw bytes for the request it is given (its head, as sent). */
    private fun server(answer: (head: String, socket: Socket) -> Unit): String {
        val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { servers += it }
        thread(isDaemon = true) {
            while (true) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { c.use { sock ->
                    val head = StringBuilder(); val input = sock.getInputStream()
                    while (!head.endsWith("\r\n\r\n")) { val b = input.read(); if (b < 0) break; head.append(b.toChar()) }
                    answer(head.toString(), sock)
                } } }
            }
        }
        return "http://127.0.0.1:${s.localPort}/v1"
    }
    private fun Socket.say(status: String, body: ByteArray, vararg headers: String) {
        getOutputStream().write(("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n" + headers.joinToString("") { "$it\r\n" } + "\r\n").toByteArray())
        getOutputStream().write(body); getOutputStream().flush()
    }
    private val list = """{"object":"list","data":[{"id":"m","object":"model"}]}"""
    /** A true list, [mb] megabytes of spaces long once it is unpacked, and a few kilobytes on the wire. */
    private fun packed(mb: Int): ByteArray = ByteArrayOutputStream().also { out ->
        GZIPOutputStream(out).use { z -> val blank = ByteArray(1 shl 20) { ' '.code.toByte() }; repeat(mb) { z.write(blank) }; z.write(list.toByteArray()) }
    }.toByteArray()
    private suspend fun ask(base: String) = ServerApi.ask(base, key, Provider.WireFormat.OPENAI_CHAT)

    @Test fun anAnswerIsReadToItsCapCountedAsItIsUnpacked() = runBlocking {
        fun of(mb: Int) = packed(mb).let { b -> assertTrue(b.size < 100_000); server { _, c -> c.say("200 OK", b, "Content-Encoding: gzip") } }
        assertTrue("under the cap it is a list", ask(of(7)).list is ProbeResult.Connected)
        assertEquals("a key check reads 8 MB", ProbeResult.Failed(FailureKind.BAD_RESPONSE), ask(of(8)).list)
        assertTrue("a list may be longer", EndpointModelCatalog.probe(of(31), apiKey = key) is ProbeResult.Connected)
        assertEquals("a model list reads 32 MB", ProbeResult.Failed(FailureKind.BAD_RESPONSE), EndpointModelCatalog.probe(of(32), apiKey = key))
    }

    /** Read as JSON, 8 MB of "0,0,0" is a quarter of a gigabyte: more than the app is given. */
    @Test fun anAnswerOfMillionsOfValuesIsNotRead() = runBlocking {
        fun of(rows: Int, row: String) = ("""{"data":[""" + (row + ",").repeat(rows) + row + "]}").toByteArray().let { b -> server { _, c -> c.say("200 OK", b) } }
        assertEquals(ProbeResult.Failed(FailureKind.BAD_RESPONSE), ask(of(700_000, """{"id":"m"}""")).list)
        assertTrue("a list of 100,000 is one", ask(of(100_000, """{"id":"m"}""")).list is ProbeResult.Connected)
    }

    @Test fun aRefusalStandsWhateverItsBodyDoes() = runBlocking {
        val endless = server { _, c ->
            c.getOutputStream().write("HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n".toByteArray())
            while (true) c.getOutputStream().write(ByteArray(65_536) { ' '.code.toByte() })
        }
        val began = System.nanoTime()
        assertEquals(ProbeResult.Failed(FailureKind.UNAUTHORIZED), ask(endless).list)
        assertTrue("read to its end", System.nanoTime() - began < 5_000_000_000L)
    }

    private val drips = { status: String -> server { _, c ->
        c.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 1000000\r\n\r\n".toByteArray())
        while (true) { c.getOutputStream().write(' '.code); c.getOutputStream().flush(); Thread.sleep(100) }
    } }

    /** The request's limit is the whole answer's, not the wait between two bytes. */
    @Test fun anAnswerThatDripsEndsAtItsLimit() = runBlocking {
        val base = drips("200 OK"); val began = System.nanoTime()
        assertTrue(runCatching { EndpointModelCatalog.fetchFollowingNothing("$base/models", emptyMap(), 1_000) }.isFailure)
        assertTrue(System.nanoTime() - began < 5_000_000_000L)
    }

    /** A cancelled ask gives its connection up at once: the deadline over several requests is one only then. */
    @Test fun aCancelledAskDoesNotWaitTheAnswerOut() = runBlocking {
        val base = drips("200 OK")
        val ask = launch(Dispatchers.Default) { ask(base) }
        delay(500); val began = System.nanoTime(); ask.cancel(); ask.join()
        assertTrue("waited ${(System.nanoTime() - began) / 1_000_000} ms", System.nanoTime() - began < 2_000_000_000L)
    }

    /** A Messages list is asked page by page while the server says there is more: twenty slow pages held the row for minutes. */
    @Test fun aListOfManySlowPagesIsOverAtTheDeadline() = runTest {
        var page = 0
        val result = AnthropicAdapter.listModels("https://llm.acme.example/v1", key) { _, _, _ ->
            delay(11_000); page += 1
            200 to """{"data":[{"type":"model","id":"m$page"}],"has_more":true,"last_id":"m$page"}""".toByteArray()
        }
        assertTrue(result is ProbeResult.Failed)
        assertEquals(30_000L, currentTime)
    }

    /** One key is several requests (the list, the other header, the list with no key, the chat address): together they have the deadline. */
    @Test fun aRowIsOverAtTheDeadlineHoweverManyRequestsItTakes() = runTest {
        val model = AddKeysModel(AddEditProviderModel.liveCatalog().copy(
            askServer = { base, k, known, header -> ServerApi.ask(base, k, known, header) { _, _, _ -> delay(11_000); 200 to list.toByteArray() } },
            checkWireKey = { _, _ -> delay(9_000); 400 to ByteArray(0) }))
        model.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) {} }
        model.paste("GROQ_API_KEY=$key\n"); model.checkAll()
        assertEquals(AddKeysModel.Check.CouldNotCheck, model.rows.single().check)
        assertEquals(30_000L, currentTime)
    }

    @Test fun noCookieIsTakenOrSent() = runBlocking {
        val heads = CopyOnWriteArrayList<String>()
        val base = server { head, c -> heads += head; c.say("200 OK", list.toByteArray(), "Set-Cookie: track=COOKIE; Path=/") }
        repeat(2) { ask(base); EndpointModelCatalog.probe(base, apiKey = key); liveStatusFetch("$base/models", mapOf("Authorization" to "Bearer $key")); liveMessagesKeyCheck("$base/chat/completions", mapOf("Authorization" to "Bearer $key")) }
        assertEquals(8, heads.size)
        assertFalse(heads.any { it.contains("cookie", ignoreCase = true) })
    }

    /** The second ask carries no key, so [TeemoonHttp.keyStaysOnOrigin] does not hold it: only following nothing does. */
    @Test fun theKeylessAskFollowsNoRedirect() = runBlocking {
        val elsewhere = CopyOnWriteArrayList<String>()
        val other = server { head, c -> elsewhere += head; c.say("200 OK", list.toByteArray()) }
        val asked = CopyOnWriteArrayList<String>()
        val base = server { head, c -> asked += head
            if ("Bearer" in head) c.say("200 OK", list.toByteArray()) else c.say("302 Found", ByteArray(0), "Location: ${other.replace("127.0.0.1", "localhost")}/models") }
        assertTrue(ask(base).list is ProbeResult.Connected)
        assertFalse(ServerApi.ask(base, "", Provider.WireFormat.OPENAI_CHAT).list is ProbeResult.Connected)
        assertEquals(2, asked.size); assertEquals(emptyList<String>(), elsewhere)
    }

    private fun rows(answer: suspend (key: String) -> ServerApi.Answer, wire: suspend () -> Int = { 401 }) = AddKeysModel(AddEditProviderModel.liveCatalog().copy(
        askServer = { _, k, _, _ -> answer(k) }, checkWireKey = { _, _ -> wire() to ByteArray(0) })).also {
        it.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) {} } }
    private val refused = ServerApi.Answer(Provider.WireFormat.OPENAI_CHAT, null, ProbeResult.Failed(FailureKind.UNAUTHORIZED))
    private val listed = ServerApi.Answer(Provider.WireFormat.OPENAI_CHAT, null, ProbeResult.Connected(listOf(KnownModel("m", "m", "", ""))))

    /** protects: a page swiped away and brought back finishes its checks (the review of 2026-12-24): the waiting rows stayed idle for ever and nothing could be saved. */
    @Test fun aPageLeftAndShownAgainFinishesEveryCheck() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val m = rows({ gate.await(); refused })
        m.paste((0 until 20).joinToString("\n") { "GROQ_API_KEY=TESTtest0123456789abcd%02d".format(it) })
        launch { m.checkAll() }; testScheduler.runCurrent()
        m.leave(); m.returned(); launch { m.checkAll() }; testScheduler.runCurrent()
        gate.complete(Unit); testScheduler.advanceUntilIdle()
        assertEquals(mapOf(AddKeysModel.Check.Rejected to 20), m.rows.groupingBy { it.check }.eachCount())
        assertEquals(1, m.checksFinished)
    }

    /** protects: "paste again" lets go of the keys (the review of 2026-12-24): a check that was out went on to send its key to the chat address. */
    @Test fun noKeyGoesOnAfterThePageLetGoOfIt() = runTest {
        for (end in listOf<(AddKeysModel) -> Unit>({ it.clear() }, { it.leave() }, { it.paste("nothing here") })) {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); var keyed = 0; var cut = 0
            val m = rows({ k -> if (k.isNotEmpty()) { keyed += 1; try { gate.await() } catch (e: kotlinx.coroutines.CancellationException) { cut += 1; throw e } }; listed }, { keyed += 1; 401 })
            m.paste("GROQ_API_KEY=$key\n"); launch { m.checkAll() }; testScheduler.runCurrent()
            end(m); testScheduler.runCurrent(); assertEquals("the request that was out is cut off", 1, cut)
            gate.complete(Unit); testScheduler.advanceUntilIdle(); assertEquals(1, keyed)
        }
    }

    /**
     * protects: a key goes once to a provider that refuses it, twice at most to any server. A table's provider takes its key in the one header
     * the table's API says, so the second ask told it nothing and sent a refused key again; an address that doesn't say its API may take the other.
     */
    @Test fun aRefusedKeyIsAskedAboutTwiceAtMost() = runBlocking {
        fun asks(paste: String): List<String> { val sent = ArrayList<String>()
            val m = AddKeysModel(AddEditProviderModel.liveCatalog().copy(askServer = { base, k, known, header -> ServerApi.ask(base, k, known, header) { _, h, _ -> sent += h.keys.first { it != "anthropic-version" }; 401 to "{}".toByteArray() } }))
            m.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) {} }
            m.paste(paste); runBlocking { m.checkAll(); m.checkAndSave() }; assertEquals(AddKeysModel.Check.Rejected, m.rows.single().check); return sent }
        assertEquals(listOf("Authorization"), asks("MISTRAL_API_KEY=$key\n"))
        assertEquals(listOf("Authorization", "x-api-key"), asks("ACME_API_KEY=$key\nACME_BASE_URL=https://llm.acme.example/v1\n"))
    }

    /** protects: an answer of several megabytes never stops the screen: it was read as JSON on the thread that asked. */
    @Test fun aLongAnswerIsNotReadOnTheThreadThatAsked() = runBlocking {
        val long = ("""{"object":"list","data":[""" + (0 until 60_000).joinToString(",") { """{"id":"vendor/a-model-with-a-name-$it","object":"model","owned_by":"someone who made it"}""" } + "]}").toByteArray()
        val cpu = java.lang.management.ManagementFactory.getThreadMXBean()
        fun spent(work: () -> Unit): Long { val at = cpu.currentThreadCpuTime; work(); return cpu.currentThreadCpuTime - at }
        val fetch: suspend (String, Map<String, String>, Long) -> Pair<Int, ByteArray> = { _, _, _ -> 200 to long }
        repeat(3) { EndpointModelCatalog.decode(long.decodeToString()) }
        val whole = spent { EndpointModelCatalog.decode(long.decodeToString()) }
        for ((name, ask) in listOf<Pair<String, suspend () -> Any>>("a key check" to { ServerApi.ask("https://a.example/v1", key, null, null, fetch) }, "a list" to { EndpointModelCatalog.probe("https://a.example/v1", apiKey = key, fetch = fetch) },
            "a messages list" to { AnthropicAdapter.listModels("https://a.example/v1", key, fetch) })) {
            val here = spent { runBlocking { ask() } }
            assertTrue("$name: ${here / 1_000_000} ms here, one reading is ${whole / 1_000_000}", here < whole / 3)
        }
    }

    private fun quoted(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()

    @Test fun aServersListKeepsOnlyPlainNamesAndIsCut() {
        val odd = listOf("evil\u202Edetpyrcne dne-ot-dne", "two\nlines", "zero\u200Bwidth", "nul\u0000", "", " ", "a".repeat(257))
        val plain = listOf("plain/model-1", "模型-2", "b".repeat(256))
        fun rows(ids: List<String>, more: String = "") = ids.joinToString(",") { """{"id":${quoted(it)}$more}""" }
        fun ids(r: ProbeResult) = (r as ProbeResult.Connected).models.map { it.id }
        val base = "https://llm.acme.example/v1"
        assertEquals(plain, ids(EndpointModelCatalog.connected(EndpointModelCatalog.decode("""{"data":[${rows(plain + odd)}]}"""), base)))
        assertEquals(10_000, ids(EndpointModelCatalog.connected(EndpointModelCatalog.decode("""{"data":[${rows((0 until 30_000).map { "m$it" })}]}"""), base)).size)

        val messages = runBlocking { AnthropicAdapter.listModels(base, key) { _, _, _ -> 200 to """{"data":[${rows(plain + odd, ",\"type\":\"model\",\"display_name\":${quoted("verified\u202E\n")}")}]}""".toByteArray() } }
        assertEquals(plain, ids(messages))
        assertTrue("a display name with hidden characters is not shown", (messages as ProbeResult.Connected).models.none { "verified" in it.displayName })
        val long = runBlocking { AnthropicAdapter.listModels(base, key) { _, _, _ -> 200 to """{"data":[${rows((0 until 30_000).map { "m$it" }, ",\"type\":\"model\"")}]}""".toByteArray() } }
        assertEquals(10_000, ids(long).size)

        assertEquals(plain, ids(OllamaAdapter.interpretTags(200, """{"models":[${(plain + odd).joinToString(",") { """{"name":${quoted(it)}}""" }}]}""".toByteArray())))
        assertEquals(plain, LMStudioAdapter.buildModels((plain + odd).map { LMStudioAdapter.ModelsResponse.Model(id = it) }).map { it.id })
    }

    @Test fun noModelIsARowWithNoName() {
        assertEquals(listOf("@", "@q4", "a"), LMStudioAdapter.buildModels(listOf("@", "@q4", "a@q4").map { LMStudioAdapter.ModelsResponse.Model(id = it) }).map { it.displayName })
    }

    /** The words a server sends beside a name are drawn on the same row. */
    @Test fun aServersWordsBesideANameArePlainToo() {
        fun label(ftype: String) = OpenAIModelsResponse.Model("m", meta = OpenAIModelsResponse.Model.Meta(n_ctx = 32768, ftype = ftype)).contextLabel
        assertEquals("32k · Q4_K_M", label("Q4_K_M")); assertEquals("32k", label("Q4\u202E\n")); assertEquals("32k", label("Q".repeat(5_000)))
    }
}
