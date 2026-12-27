package ai.teemoon.nearai

import ai.teemoon.nearai.testing.FixedClock
import ai.teemoon.nearai.testing.FixtureTransport
import ai.teemoon.nearai.testing.FixtureTransport.Reply
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.time.Instant
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class RetryTest {
    private val now = Instant.parse("2026-12-20T00:00:00Z")
    private fun headers(map: Map<String, String>) = HttpHeaders(map.entries.map { it.key to it.value })

    private fun decisionJson(d: RetryDecision): Map<String, Any> = when (d) {
        RetryDecision.No -> mapOf("decision" to "no")
        RetryDecision.Backoff -> mapOf("decision" to "backoff")
        is RetryDecision.After -> mapOf("decision" to "after", "delay_ns" to d.delay.inWholeNanoseconds)
    }

    @Test fun crossCheckCasesGiveTheExpectedDecision() {
        val cases = TestFiles.json("verifier-fixtures/high-level/cases/retry-decisions.json").jsonObject["cases"]!!.jsonArray
        assertTrue(cases.size >= 100)
        val results = mutableListOf<kotlinx.serialization.json.JsonElement>()
        for (case in cases.map { it.jsonObject }) {
            val id = case["id"]!!.jsonPrimitive.content
            val status = case["status"]!!.jsonPrimitive.int
            val hs = case["headers"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
            val expect = case["expect"]!!.jsonObject
            val want = buildMap<String, Any> {
                put("decision", expect["decision"]!!.jsonPrimitive.content)
                expect["delay_ns"]?.let { put("delay_ns", it.jsonPrimitive.long) }
            }
            val got = decisionJson(responseRetryDelay(status, headers(hs), now))
            assertEquals(want, got, id)
            results += kotlinx.serialization.json.buildJsonObject {
                put("id", kotlinx.serialization.json.JsonPrimitive(id))
                put("decision", kotlinx.serialization.json.JsonPrimitive(got["decision"] as String))
                (got["delay_ns"] as Long?)?.let { put("delay_ns", kotlinx.serialization.json.JsonPrimitive(it)) }
            }
        }
        System.getenv("CROSS_CHECK_HIGH_LEVEL_OUT")?.let { out ->
            val dir = java.io.File(out, "kotlin").apply { mkdirs() }
            val doc = kotlinx.serialization.json.buildJsonObject {
                put("name", kotlinx.serialization.json.JsonPrimitive("retry-decisions"))
                put("results", kotlinx.serialization.json.JsonArray(results))
            }
            java.io.File(dir, "retry-decisions.json").writeText(doc.toString())
        }
    }

    @Test fun numbersAreDigitsWithAtMostOneDot() {
        for (raw in listOf("NaN", "nan", "Inf", "+Inf", "-Inf", "Infinity", "1e3", "1E3", "1e-3", "+5", "-5", "-0", "5d", "5s", "0x10", "0x1p3", "1_000", " 5", "5 ", ".", "", "1.2.3", "١")) {
            assertNull(parseRetryNumber(raw), raw)
        }
        assertEquals(5.0, parseRetryNumber("5"))
        assertEquals(0.5, parseRetryNumber(".5"))
        assertEquals(5.0, parseRetryNumber("5."))
        assertEquals(Double.POSITIVE_INFINITY, parseRetryNumber("9".repeat(400)))
    }

    @Test fun overflowMeansDoNotRetry() {
        for (raw in listOf("9".repeat(400), "18446744073709551616", "9223372036854775808", "121")) {
            assertEquals(RetryDecision.No, responseRetryDelay(429, headers(mapOf("retry-after" to raw)), now), raw)
            assertEquals(RetryDecision.No, responseRetryDelay(429, headers(mapOf("retry-after-ms" to raw + "000")), now), raw)
        }
    }

    @Test fun capIsInclusiveAtTwoMinutes() {
        assertEquals(RetryDecision.After(120.seconds), responseRetryDelay(429, headers(mapOf("retry-after" to "120")), now))
        assertEquals(RetryDecision.After(120.seconds), responseRetryDelay(429, headers(mapOf("retry-after-ms" to "120000")), now))
        assertEquals(RetryDecision.No, responseRetryDelay(429, headers(mapOf("retry-after-ms" to "120000.001")), now))
    }

    @Test fun httpDatesInThePastAreZeroAndInTheFutureAreTheDistance() {
        fun at(raw: String) = responseRetryDelay(503, headers(mapOf("retry-after" to raw)), now)
        assertEquals(RetryDecision.After(Duration.ZERO), at("Sat, 19 Dec 2026 23:59:59 GMT"))
        assertEquals(RetryDecision.After(Duration.ZERO), at("Sun, 20 Dec 2026 00:00:00 GMT"))
        assertEquals(RetryDecision.After(1.seconds), at("Sun, 20 Dec 2026 00:00:01 GMT"))
        assertEquals(RetryDecision.After(120.seconds), at("Sun, 20 Dec 2026 00:02:00 GMT"))
        assertEquals(RetryDecision.No, at("Sun, 20 Dec 2026 00:02:01 GMT"))
        assertEquals(RetryDecision.After(90.seconds), at("Sunday, 20-Dec-26 00:01:30 GMT"))
        assertEquals(RetryDecision.After(90.seconds), at("Sun Dec 20 00:01:30 2026"))
        assertEquals(RetryDecision.After(500.milliseconds), at("Sun, 20 Dec 2026 00:00:00.5 GMT"))
        assertEquals(RetryDecision.No, at("Fri, 31 Dec 9999 23:59:59 GMT"))
    }

    @Test fun httpDateParserMatchesGoOnKnownInstants() {
        assertEquals(Instant.parse("1994-11-06T08:49:37Z"), parseHttpDate("Sun, 06 Nov 1994 08:49:37 GMT"))
        assertEquals(Instant.parse("1994-11-06T08:49:37Z"), parseHttpDate("Sunday, 06-Nov-94 08:49:37 GMT"))
        assertEquals(Instant.parse("1994-11-06T08:49:37Z"), parseHttpDate("Sun Nov  6 08:49:37 1994"))
        assertEquals(Instant.parse("2068-12-31T23:59:59Z"), parseHttpDate("Friday, 31-Dec-68 23:59:59 GMT"))
        assertEquals(Instant.parse("1969-12-31T23:59:59Z"), parseHttpDate("Friday, 31-Dec-69 23:59:59 GMT"))
        assertEquals(Instant.parse("2000-02-29T00:00:00Z"), parseHttpDate("Tue, 29 Feb 2000 00:00:00 GMT"))
        assertEquals(Instant.parse("0000-01-01T00:00:00Z"), parseHttpDate("Sat, 01 Jan 0000 00:00:00 GMT"))
        assertNull(parseHttpDate("Thu, 29 Feb 1900 00:00:00 GMT"))
        assertNull(parseHttpDate("Sun, 06 Nov 1994 08:49:37 GMT "))
    }

    @Test fun backoffIsUpstreamsFormula() {
        assertEquals(500.milliseconds, backoffDelay(0, 0.0))
        assertEquals(1.seconds, backoffDelay(1, 0.0))
        assertEquals(8.seconds, backoffDelay(4, 0.0))
        assertEquals(8.seconds, backoffDelay(9, 0.0))
        assertEquals(375.milliseconds, backoffDelay(0, 1.0))
        val almostOne = 0.9999999999999999
        assertTrue(backoffDelay(4, almostOne) >= 6.seconds && backoffDelay(4, almostOne) <= 8.seconds)
        assertEquals(250.milliseconds, backoffDelay(-1, 0.0))
    }

    @Test fun transientSendErrorsAreUpstreamsList() {
        for (e in listOf(SocketTimeoutException(), UnknownHostException("h"), ConnectException("refused"), NoRouteToHostException(),
            EOFException(), SocketException("Connection reset"), SocketException("Broken pipe"), IOException("wrapped", ConnectException()))) {
            assertTrue(isTransientSendError(e), e.toString())
        }
        for (e in listOf(SSLHandshakeException("bad certificate"), IOException("other"), IllegalStateException(),
            NearAIException(ErrorCode.API_TRANSPORT_FAILED, cause = ConnectException()), CancellationException(),
            IOException("tls", SSLHandshakeException("x")), SocketException("Socket closed"))) {
            assertFalse(isTransientSendError(e), e.toString())
        }
    }

    @Test fun transientSendErrorsDuringTheHandshakeAreUpstreams() {
        for (e in listOf(
            SSLHandshakeException("handshake").apply { initCause(SocketException("Connection reset")) },
            SSLException("Read timed out", SocketTimeoutException("Read timed out")),
            SSLHandshakeException("Remote host terminated the handshake").apply { initCause(EOFException("SSL peer shut down incorrectly")) },
            SocketException("Unexpected end of file from server"),
        )) {
            assertTrue(isTransientSendError(e), e.toString())
        }
        for (e in listOf(
            SSLHandshakeException("PKIX path building failed").apply { initCause(CertificateException("untrusted")) },
            SSLHandshakeException("reset after a bad certificate").apply { initCause(CertificateException("x", SocketException("Connection reset"))) },
            SSLPeerUnverifiedException("peer not authenticated"),
            SSLException("Received fatal alert: handshake_failure"),
        )) {
            assertFalse(isTransientSendError(e), e.toString())
        }
    }

    private fun response(status: Int, vararg h: Pair<String, String>) = TransportResponse(status, HttpHeaders(h.toList()))
    private fun request() = TransportRequest("POST", "https://cloud-api.near.ai/v1/chat/completions", body = "{}".toByteArray(), purpose = RequestPurpose.INFERENCE)

    @Test fun upstreamFixtureHttpDecisions() = runBlocking<Unit> {
        val fixture = TestFiles.json("test-fixtures/inference-retry.json").jsonObject
        for (case in fixture["http_decisions"]!!.jsonArray.map { it.jsonObject }) {
            val status = case["status"]!!.jsonPrimitive.int
            val hs = case["headers"]!!.jsonObject.map { it.key to it.value.jsonPrimitive.content }
            val url = request().url
            val transport = FixtureTransport(listOf(FixtureTransport.Exchange("POST", url,
                Reply.Response(status, HttpHeaders(hs)), Reply.Response(200))))
            val clock = FixedClock()
            val result = retryInference(1, clock) { transport.send(request()) }
            val sends = case["sends"]!!.jsonPrimitive.int
            assertEquals(sends, transport.count("POST", url), "$case")
            assertEquals(if (sends == 1) status else 200, result.status, "$case")
        }
    }

    @Test fun upstreamFixtureSendCounts() = runBlocking<Unit> {
        val fixture = TestFiles.json("test-fixtures/inference-retry.json").jsonObject
        for (case in fixture["send_counts"]!!.jsonArray.map { it.jsonObject }) {
            val client = case["client"]!!.jsonPrimitive.intOrNull
            val perCall = case["request"]!!.jsonPrimitive.intOrNull
            var sends = 0
            val clock = FixedClock()
            val result = retryInference(perCall ?: client ?: 0, clock) { sends++; response(503, "Retry-After-Ms" to "1") }
            assertEquals(case["sends"]!!.jsonPrimitive.int, sends, "$case")
            assertEquals(503, result.status)
            assertTrue(clock.delays.all { it == 1.milliseconds })
        }
    }

    @Test fun serverDelayThenExponentialBackoff() = runBlocking<Unit> {
        val clock = FixedClock()
        val times = mutableListOf<Long>()
        val result = retryInference(3, clock, random = { 0.5 }) {
            times += clock.monotonicNanos()
            when (times.size) {
                1 -> response(503, "retry-after-ms" to "25")
                4 -> response(200)
                else -> response(503)
            }
        }
        assertEquals(200, result.status)
        assertEquals(4, times.size)
        assertEquals(25.milliseconds, (times[1] - times[0]).nanoseconds)
        for ((i, base) in listOf(1.seconds, 2.seconds).withIndex()) {
            val d = (times[i + 2] - times[i + 1]).nanoseconds
            assertTrue(d >= base * 3 / 4 && d <= base, "backoff $d outside [${base * 3 / 4}, $base]")
        }
    }

    @Test fun negativeRetriesAreInvalidInputBeforeAnySend() = runBlocking<Unit> {
        var sends = 0
        val e = assertFailsWith<NearAIException> { retryInference(-1, FixedClock()) { sends++; response(200) } }
        assertEquals(ErrorCode.API_INVALID_INPUT, e.code)
        assertEquals(mapOf("field" to "MaxRetries"), e.details)
        assertEquals(0, sends)
    }

    @Test fun aConnectTimeoutIsTransient() {
        val timedOut = NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "connect_timeout"), isRetryable = true)
        assertTrue(isTransientSendError(timedOut))
        assertTrue(InferenceEngine.classifySendError(timedOut).let { it is TransientSend && it.underlying === timedOut })
        for (other in listOf(NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "tls")), NearAIException(ErrorCode.API_INVALID_INPUT, mapOf("reason" to "connect_timeout")))) {
            assertFalse(isTransientSendError(other))
            assertTrue(InferenceEngine.classifySendError(other) === other)
        }
    }

    @Test fun transientFailureIsRetriedAndOtherFailuresAreNot() = runBlocking<Unit> {
        var sends = 0
        val ok = retryInference(1, FixedClock()) { if (sends++ == 0) throw ConnectException("refused") else response(200) }
        assertEquals(200, ok.status)
        assertEquals(2, sends)
        sends = 0
        assertFailsWith<SSLHandshakeException> { retryInference(3, FixedClock()) { sends++; throw SSLHandshakeException("x") } }
        assertEquals(1, sends)
        sends = 0
        assertFailsWith<ConnectException> { retryInference(2, FixedClock()) { sends++; throw ConnectException() } }
        assertEquals(3, sends)
    }

    @Test fun aDelayAboveTheCapReturnsTheResponseWithoutRetrying() = runBlocking<Unit> {
        var sends = 0
        val clock = FixedClock()
        val result = retryInference(5, clock) { sends++; response(429, "retry-after" to "121") }
        assertEquals(1, sends)
        assertEquals(429, result.status)
        assertTrue(clock.delays.isEmpty())
    }

    @Test fun cancellationDuringTheWaitStopsAtOnceAndIsNotWrapped() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        var sends = 0
        val waitingClock = object : ai.teemoon.nearai.SdkClock {
            override fun now(): Instant = now
            override fun monotonicNanos() = 0L
            override suspend fun delay(duration: Duration) { gate.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        }
        val call = async { retryInference(2, waitingClock) { sends++; response(429, "Retry-After" to "120") } }
        gate.await()
        call.cancel()
        assertFailsWith<CancellationException> { call.await() }
        yield()
        assertEquals(1, sends)
    }
}

class InferenceRetryTest {
    private fun JsonObject.str(name: String) = this[name]!!.jsonPrimitive.content
    private val retryFixture get() = TestFiles.json("test-fixtures/inference-retry.json").jsonObject

    private fun body(endpoint: String, stream: Boolean): String = when (endpoint) {
        "responses" -> """{"model":"canonical/model","store":false,"stream":$stream,"input":"hello"}"""
        "messages" -> """{"model":"canonical/model","max_tokens":16,"stream":$stream,"messages":[{"role":"user","content":"hi"}]}"""
        else -> """{"model":"canonical/model","stream":$stream,"messages":[{"role":"user","content":"review"}]}"""
    }

    private fun JsonObject.intOrNull(name: String): Int? = this[name]?.takeUnless { it is JsonNull }?.jsonPrimitive?.int

    @Test fun aRefusedRequestIsSentAsOftenAsUpstreamsFixtureSays() = runBlocking<Unit> {
        for (route in retryFixture["routes"]!!.jsonArray.map { it.jsonObject }) {
            val endpoint = route.str("endpoint")
            if (endpoint == "systemone") continue
            for (count in retryFixture["send_counts"]!!.jsonArray.map { it.jsonObject }) {
                val world = ClientWorld()
                world.cloud.script(endpoint, listOf(TestCloud.Reply.json("{}", status = 503, headers = listOf("Retry-After-Ms" to "1"))))
                val client = world.client { count.intOrNull("client")?.let { maxRetries = it } }
                val stream = route["stream"]!!.jsonPrimitive.content == "true"
                val reply = client.send(inferenceRequest(endpoint, body(endpoint, stream)), maxRetries = count.intOrNull("request"))
                assertEquals(503, reply.status)
                val sends = count.intOrNull("sends")!!
                assertEquals(sends, world.cloud.requests("/$endpoint").size, "$endpoint $count")
                assertEquals(List(sends - 1) { 1.milliseconds }, world.clock.delays)
                client.closeAndJoin()
            }
        }
    }

    @Test fun aResponseIsRetriedOnlyWhenUpstreamsFixtureSays() = runBlocking<Unit> {
        for (decision in retryFixture["http_decisions"]!!.jsonArray.map { it.jsonObject }) {
            val world = ClientWorld()
            val headers = decision["headers"]!!.jsonObject.map { it.key to it.value.jsonPrimitive.content }
            val status = decision.intOrNull("status")!!
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.json("{}", status = status, headers = headers), TestCloud.Reply.json(CHAT_JSON)))
            val client = world.client { maxRetries = 1 }
            val reply = client.send(inferenceRequest())
            val sends = decision.intOrNull("sends")!!
            assertEquals(sends, world.cloud.requests("/chat/completions").size, "$decision")
            if (sends == 1) {
                assertEquals(status, reply.status)
            } else {
                assertEquals(200, reply.status)
                client.verifyResponse("chat-1")
            }
            client.closeAndJoin()
        }
    }

    @Test fun aFailedSendIsRepeatedOnlyForATransientFailureAndOnlyWhenAsked() = runBlocking<Unit> {
        val cases = listOf(
            Triple(TestCloud.Failure.RESET, 0, 1), Triple(TestCloud.Failure.RESET, 1, 2), Triple(TestCloud.Failure.TIMEOUT, 1, 2),
            Triple(TestCloud.Failure.CERTIFICATE, 3, 1), Triple(TestCloud.Failure.OTHER, 3, 1),
        )
        for ((failure, retries, sends) in cases) {
            val world = ClientWorld()
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.failure(failure), TestCloud.Reply.json(CHAT_JSON)))
            val client = world.client { maxRetries = retries }
            if (sends == 2) {
                assertEquals(200, client.send(inferenceRequest()).status)
                client.verifyResponse("chat-1")
                assertEquals(listOf(500.milliseconds), world.clock.delays)
            } else {
                expectCode(ErrorCode.API_TRANSPORT_FAILED) { client.send(inferenceRequest()) }
            }
            assertEquals(sends, world.cloud.requests("/chat/completions").size, "$failure with $retries")
            client.closeAndJoin()
        }
    }

    @Test fun aReplyThatBreaksWhileItIsReadIsNeverSentAgain() = runBlocking<Unit> {
        for (stream in listOf(false, true)) {
            val world = ClientWorld()
            val broken = (if (stream) TestCloud.Reply.events(CHAT_EVENTS) else TestCloud.Reply.json(CHAT_JSON)).copy(chunk = 5, dropAfter = 10)
            world.cloud.script("chat/completions", listOf(broken, TestCloud.Reply.json(CHAT_JSON)))
            val client = world.client { maxRetries = 3 }
            expectCode(ErrorCode.API_TRANSPORT_FAILED) { client.send(inferenceRequest()) }
            assertEquals(1, world.cloud.requests("/chat/completions").size)
            expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-1") }
            assertTrue(client.engine.snapshot.responses.isEmpty())
            client.closeAndJoin()
        }
    }

    @Test fun backoffDoublesFromHalfASecondAndAServerDelayIsTaken() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script(
            "chat/completions",
            listOf(
                TestCloud.Reply.json("{}", status = 503, headers = listOf("retry-after-ms" to "25")), TestCloud.Reply.json("{}", status = 503),
                TestCloud.Reply.json("{}", status = 503), TestCloud.Reply.json(CHAT_JSON),
            ),
        )
        val client = world.client { maxRetries = 3 }
        assertEquals(200, client.send(inferenceRequest()).status)
        assertEquals(listOf<Duration>(25.milliseconds, 1.seconds, 2.seconds), world.clock.delays)
        client.closeAndJoin()
    }

    @Test fun aRetryAsksForTheSessionAgainSoItNeverUsesAKeyTheCurrentVerificationDidNotAccept() = runBlocking<Unit> {
        lateinit var world: ClientWorld
        world = ClientWorld(TestCloud.Options(tee = true), onDelay = {
            world.cloud.options = world.cloud.options.copy(signer = TestCloud.Signer(ByteArray(32) { 9 }), spki = ByteArray(32) { 0xa5.toByte() })
        })
        world.cloud.script(
            "chat/completions", listOf(TestCloud.Reply.json("{}", status = 503, headers = listOf("Retry-After" to "5")), TestCloud.Reply.json(CHAT_JSON)),
        )
        val client = world.client {
            maxRetries = 1
            attestationTtl = 3.seconds
        }
        val oldKey = world.cloud.options.signer.address
        val reply = client.send(inferenceRequest())
        assertEquals(200, reply.status)
        val attempts = world.cloud.requests("/chat/completions")
        assertEquals(2, attempts.size)
        assertTrue(attempts[0].pin.contentEquals(ByteArray(32) { 0x5a }) && attempts[0].headers["X-Model-Pub-Key"] == oldKey)
        assertContentEquals(ByteArray(32) { 0xa5.toByte() }, attempts[1].pin)
        assertTrue(attempts[1].headers["X-Model-Pub-Key"] == world.cloud.options.signer.address && attempts[1].headers["X-Model-Pub-Key"] != oldKey)
        assertEquals(2, world.cloud.gatewayReports)
        client.closeAndJoin()
    }
}
