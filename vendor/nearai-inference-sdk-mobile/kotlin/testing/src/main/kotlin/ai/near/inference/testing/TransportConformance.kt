package ai.near.inference.testing

import ai.near.inference.ErrorCode
import ai.near.inference.NearAIException
import ai.near.inference.HttpHeaders
import ai.near.inference.TransportRequest
import ai.near.inference.HttpTransport
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.time.Duration.Companion.seconds

/** Runs a transport against a test server: pins, redirects, limits, cancellation and headers. */
public object TransportConformance {
    public class Result @JvmOverloads constructor(public val case: String, public val passed: Boolean, public val detail: String, public val skipped: Boolean = false) {
        override fun toString(): String = "$case: ${if (passed) "passed" else if (skipped) "skipped" else "FAILED"} $detail"
    }

    private class Skip(message: String) : Exception(message)

    @JvmField public val CASES: List<String> = listOf(
        "no_redirects",
        "no_redirects_with_body_or_key",
        "reports_peer",
        "pin_match",
        "pin_mismatch_writes_nothing",
        "pin_mismatch_writes_nothing_post",
        "pin_on_reused_connection",
        "pin_survives_reconnect_to_another_key",
        "pin_survives_reconnect_to_another_key_post",
        "pin_survives_session_resumption",
        "pin_on_plain_http_is_invalid_input",
        "normal_tls_verification",
        "hostname_verification",
        "refused_login_is_a_reply",
        "bounded_reads",
        "no_replay_on_dead_reused_connection",
        "no_cookies",
        "accept_encoding_as_given",
        "content_encoding_describes_the_body",
        "no_headers_of_its_own",
        "cancellation_closes_connection",
    )

    /** Runs all cases, or those named. A case that hangs fails after `caseTimeout`. */
    @JvmStatic
    public fun run(workDirectory: File, transportFor: (List<TestCertificate>) -> HttpTransport): List<Result> {
        workDirectory.mkdirs()
        val a = TestCertificate.generate(workDirectory, "a")
        val b = TestCertificate.generate(workDirectory, "b")
        val wrongName = TestCertificate.generate(workDirectory, "c", "dns:example.invalid")
        return run(a, b, wrongName, transportFor)
    }

    @JvmStatic
    public fun run(a: TestCertificate, b: TestCertificate, wrongName: TestCertificate, transportFor: (List<TestCertificate>) -> HttpTransport): List<Result> =
        run(a, b, wrongName, CASES, transportFor)

    @JvmStatic
    public fun run(
        a: TestCertificate,
        b: TestCertificate,
        wrongName: TestCertificate,
        cases: List<String>,
        transportFor: (List<TestCertificate>) -> HttpTransport,
    ): List<Result> = run(a, b, wrongName, cases, sessionResumingServers = true, transportFor = transportFor)

    internal fun run(
        a: TestCertificate,
        b: TestCertificate,
        wrongName: TestCertificate,
        cases: List<String>,
        sessionResumingServers: Boolean,
        recordsAsRead: (which: String, records: List<LocalTestServer.Connection>) -> List<LocalTestServer.Connection> = { _, records -> records },
        transportFor: (List<TestCertificate>) -> HttpTransport,
    ): List<Result> {
        val trusted = transportFor(listOf(a, b, wrongName))
        return cases.map { name ->
            try {
                runBlocking { withTimeout(30.seconds) { case(name, a, b, wrongName, trusted, transportFor, sessionResumingServers, recordsAsRead) } }
                Result(name, true, "")
            } catch (e: Skip) {
                Result(name, false, e.message ?: "", skipped = true)
            } catch (e: Throwable) {
                Result(name, false, e.toString())
            }
        }
    }

    private fun get(url: String, pin: ByteArray? = null, max: Int = 1 shl 20, headers: HttpHeaders = HttpHeaders()) =
        TransportRequest("GET", url, headers, null, 10.seconds, max, pin)

    private fun post(url: String, pin: ByteArray? = null, headers: HttpHeaders = HttpHeaders.of("Content-Type" to "application/json")) =
        TransportRequest("POST", url, headers, "{}".toByteArray(), 10.seconds, 1 shl 20, pin)

    private fun ownHeaderProblem(name: String, value: String): String? = when (name.lowercase()) {
        "host", "connection", "content-length" -> null
        "priority" -> null
        "user-agent" -> if (value.isNotEmpty() && value.none { it.isDigit() } && '(' !in value) null else "User-Agent: $value"
        "accept" -> if (value == "*/*") null else "Accept: $value"
        "accept-language" -> if (value == "*") null else "Accept-Language: $value"
        "accept-encoding" -> if (value == "identity") null else "Accept-Encoding: $value"
        else -> "$name: $value"
    }

    private fun addedHeaders(seen: LocalTestServer.Request, given: HttpHeaders): List<String> =
        seen.headers.mapNotNull { (name, value) ->
            val asGiven = given.values(name)
            if (asGiven.isNotEmpty()) (if (value in asGiven) null else "$name changed to $value") else ownHeaderProblem(name, value)
        }

    private suspend fun resumptionControl(
        a: TestCertificate,
        b: TestCertificate,
        wrongName: TestCertificate,
        sessionResumingServers: Boolean,
    ): List<LocalTestServer.Connection> =
        LocalTestServer(a, nextCertificate = b, keepSessionTicketsAcrossKeySwitch = sessionResumingServers).use { s ->
            val control = ResumingTransport(listOf(a, b, wrongName))
            runCatching { control.send(get(s.url("/close"))) }
            runCatching { control.send(get(s.url("/switch-key-and-close"), pin = a.spkiSha256)) }
            runCatching { control.send(get(s.url("/ok"), pin = a.spkiSha256)) }
            settle()
            s.connectionRecords
        }

    internal fun resumptionDetectorProblem(records: List<LocalTestServer.Connection>, which: String): String? {
        val first = records.firstOrNull() ?: return "$which: no connection was recorded, so resumption cannot be read"
        return if (first.resumed == false) null
        else "$which: the first connection to a fresh server reads as ${if (first.resumed == true) "resumed" else "no handshake"}, " +
            "though it had no session to resume, so the server's resumption records cannot be trusted"
    }

    private fun describe(records: List<LocalTestServer.Connection>, b: TestCertificate) = records.joinToString { r ->
        val key = if (r.spkiSha256?.contentEquals(b.spkiSha256) == true) "B" else "A"
        "#${r.index} key $key at accept, ${when (r.resumed) { true -> "resumed"; false -> "full handshake"; null -> "no handshake" }}, ${r.applicationBytes} bytes"
    }

    private fun expect(condition: Boolean, message: () -> String) {
        if (!condition) throw AssertionError(message())
    }

    private suspend fun expectCode(code: ErrorCode, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: NearAIException) {
            expect(e.code == code) { "expected $code, got ${e.code}" }
            return
        }
        throw AssertionError("expected $code, got success")
    }

    private suspend fun case(
        name: String,
        a: TestCertificate,
        b: TestCertificate,
        wrongName: TestCertificate,
        transport: HttpTransport,
        transportFor: (List<TestCertificate>) -> HttpTransport,
        sessionResumingServers: Boolean,
        recordsAsRead: (String, List<LocalTestServer.Connection>) -> List<LocalTestServer.Connection>,
    ) {
        when (name) {
            "no_redirects" -> LocalTestServer(a).use { s ->
                val response = transport.send(get(s.url("/redirect")))
                expect(response.status == 302) { "status ${response.status}" }
                expect(response.headers["Location"] == s.url("/target")) { "Location ${response.headers["Location"]}" }
                expect(s.requests.map { it.path } == listOf("/redirect")) { "server saw ${s.requests.map { it.path }}" }
            }
            "no_redirects_with_body_or_key" -> LocalTestServer(a).use { s ->
                val codes = listOf(301, 302, 303, 307, 308)
                for (code in codes) {
                    val request = TransportRequest(
                        "POST", s.url("/redirect/$code"), HttpHeaders.of("Authorization" to "Bearer conformance", "Content-Type" to "text/plain"),
                        "sealed".toByteArray(), 10.seconds, 1 shl 20, a.spkiSha256,
                    )
                    val response = transport.send(request)
                    expect(response.status == code) { "status ${response.status} for $code" }
                    expect(response.headers["Location"] == s.url("/target")) { "Location ${response.headers["Location"]} for $code" }
                }
                settle()
                expect(s.requests.map { it.path } == codes.map { "/redirect/$it" }) { "server saw ${s.requests.map { it.method + " " + it.path }}" }
            }
            "reports_peer" -> LocalTestServer(a).use { s ->
                val response = transport.send(get(s.url("/ok")))
                expect(response.peerSpkiSha256?.contentEquals(a.spkiSha256) == true) { "peer not reported" }
            }
            "pin_match" -> LocalTestServer(a).use { s ->
                val response = transport.send(get(s.url("/ok"), pin = a.spkiSha256))
                expect(response.status == 200 && response.body.decodeToString() == "ok") { "status ${response.status}" }
                expect(response.peerSpkiSha256?.contentEquals(a.spkiSha256) == true) { "peer not reported" }
            }
            "pin_mismatch_writes_nothing" -> LocalTestServer(a).use { s ->
                expectCode(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH) { transport.send(get(s.url("/ok"), pin = b.spkiSha256)) }
                settle()
                expect(s.applicationBytes == 0L) { "the server received ${s.applicationBytes} bytes" }
            }
            "pin_mismatch_writes_nothing_post" -> LocalTestServer(a).use { s ->
                expectCode(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH) { transport.send(post(s.url("/ok"), pin = b.spkiSha256)) }
                settle()
                expect(s.applicationBytes == 0L) { "the server received ${s.applicationBytes} bytes" }
            }
            "pin_on_reused_connection" -> LocalTestServer(a).use { s ->
                val fresh = transportFor(listOf(a, b, wrongName))
                fresh.send(get(s.url("/ok")))
                fresh.send(get(s.url("/ok"), pin = a.spkiSha256))
                val before = s.applicationBytes
                expectCode(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH) { fresh.send(get(s.url("/ok"), pin = b.spkiSha256)) }
                settle()
                expect(s.requests.size == 2) { "the server read ${s.requests.size} requests, expected 2" }
                expect(s.applicationBytes == before) { "the refused request wrote ${s.applicationBytes - before} bytes" }
            }
            "pin_survives_reconnect_to_another_key", "pin_survives_reconnect_to_another_key_post" -> LocalTestServer(a, nextCertificate = b).use { s ->
                val fresh = transportFor(listOf(a, b, wrongName))
                val request = { path: String ->
                    if (name.endsWith("_post")) post(s.url(path), pin = a.spkiSha256) else get(s.url(path), pin = a.spkiSha256)
                }
                val switched = fresh.send(request("/switch-key"))
                expect(switched.status == 200) { "the server did not switch keys: status ${switched.status} ${switched.body.decodeToString()}" }
                val outcome = try { fresh.send(request("/die-on-reuse")) } catch (e: Exception) { e }
                settle()
                val leaked = s.connectionRecords.filter { it.spkiSha256?.contentEquals(b.spkiSha256) == true && it.applicationBytes > 0 }
                expect(leaked.isEmpty()) { "key B received ${leaked.sumOf { it.applicationBytes }} bytes on connection(s) ${leaked.map { it.index }}" }
                expect(outcome is Exception) { "the request succeeded, reporting peer ${(outcome as? ai.near.inference.TransportResponse)?.peerSpkiSha256?.let { if (it.contentEquals(a.spkiSha256)) "A" else "other" }}" }
                if (outcome is NearAIException) {
                    expect(outcome.code == ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH || outcome.code == ErrorCode.API_TRANSPORT_FAILED) { "code ${outcome.code}" }
                }
            }
            "pin_survives_session_resumption" -> LocalTestServer(a, nextCertificate = b, keepSessionTicketsAcrossKeySwitch = sessionResumingServers).use { s ->
                val fresh = transportFor(listOf(a, b, wrongName))
                fresh.send(get(s.url("/close")))
                val switched = fresh.send(get(s.url("/switch-key-and-close"), pin = a.spkiSha256))
                expect(switched.status == 200) { "the server did not switch keys: status ${switched.status} ${switched.body.decodeToString()}" }
                expectCode(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH) { fresh.send(get(s.url("/ok"), pin = a.spkiSha256)) }
                settle()
                val afterSwitch = s.connectionRecords.filter { it.spkiSha256?.contentEquals(b.spkiSha256) == true }
                expect(afterSwitch.isNotEmpty()) { "no connection was made after the key switch, so this case proves nothing" }
                expect(afterSwitch.all { it.applicationBytes == 0L }) {
                    "a connection after the key switch received ${afterSwitch.sumOf { it.applicationBytes }} bytes"
                }
                val paths = s.requests.map { it.path }
                expect(paths == listOf("/close", "/switch-key-and-close")) { "the server read $paths" }
                resumptionDetectorProblem(recordsAsRead("transport", s.connectionRecords), "transport")?.let { throw AssertionError(it) }
                if (afterSwitch.none { it.resumed == true }) {
                    val control = recordsAsRead("control", resumptionControl(a, b, wrongName, sessionResumingServers))
                    resumptionDetectorProblem(control, "control")?.let { throw AssertionError(it) }
                    if (control.none { it.spkiSha256?.contentEquals(b.spkiSha256) == true && it.resumed == true }) {
                        throw Skip(
                            "resumption not observable on this platform (${System.getProperty("java.vm.name")} ${System.getProperty("java.version")}): " +
                                "neither the transport nor ResumingTransport resumed a session after the key switch " +
                                "(transport: ${describe(s.connectionRecords, b)}; control: ${describe(control, b)}). " +
                                "The transport saw key B in a full handshake and wrote nothing; that it would refuse a resumed session is not shown here."
                        )
                    }
                }
            }
            "pin_on_plain_http_is_invalid_input" -> LocalTestServer().use { s ->
                expectCode(ErrorCode.API_INVALID_INPUT) { transport.send(get(s.url("/ok"), pin = a.spkiSha256)) }
                settle()
                expect(s.applicationBytes == 0L) { "the server received ${s.applicationBytes} bytes" }
            }
            "normal_tls_verification" -> LocalTestServer(a).use { s ->
                val untrusting = transportFor(emptyList())
                val failed = try { untrusting.send(get(s.url("/ok"))); false } catch (e: Exception) { true }
                expect(failed) { "a self-signed certificate outside the trust roots was accepted" }
                settle()
                expect(s.applicationBytes == 0L) { "the server received ${s.applicationBytes} bytes" }
            }
            "hostname_verification" -> LocalTestServer(wrongName).use { s ->
                val failed = try { transport.send(get(s.url("/ok"))); false } catch (e: Exception) { true }
                expect(failed) { "a certificate for another host name was accepted" }
                settle()
                expect(s.applicationBytes == 0L) { "the server received ${s.applicationBytes} bytes" }
            }
            "refused_login_is_a_reply" -> LocalTestServer(a).use { s ->
                for (pin in listOf(null, a.spkiSha256)) for (isPost in listOf(false, true)) {
                    val request = s.url("/refused-login").let { if (isPost) post(it, pin) else get(it, pin) }
                    val at = "${request.method}, pinned=${pin != null}"
                    val whole = transport.send(request)
                    val streamed = transport.stream(request)
                    val body = streamed.body.fold(ByteArray(0)) { all, piece -> all + piece }
                    for ((status, peer) in listOf(whole.status to whole.peerSpkiSha256, streamed.status to streamed.peerSpkiSha256)) {
                        expect(status == 401) { "$at: status $status" }
                        expect(peer?.contentEquals(a.spkiSha256) == true) { "$at: peer not reported" }
                    }
                    // java.net drops the body of a refused POST on a desktop JVM.
                    for (bytes in listOf(whole.body, body)) expect(bytes.decodeToString() == "refused" || (request.method == "POST" && bytes.isEmpty())) { "$at: body ${bytes.decodeToString()}" }
                }
            }
            "bounded_reads" -> LocalTestServer(a).use { s ->
                expectCode(ErrorCode.API_BODY_TOO_LARGE) { transport.send(get(s.url("/big?n=4096"), max = 1024)) }
                val ok = transport.send(get(s.url("/big?n=1024"), max = 1024))
                expect(ok.body.size == 1024) { "read ${ok.body.size} bytes" }
            }
            "no_replay_on_dead_reused_connection" -> LocalTestServer(a).use { s ->
                val fresh = transportFor(listOf(a, b, wrongName))
                val post = TransportRequest("POST", s.url("/die-on-reuse"), HttpHeaders.of("Content-Type" to "application/json"),
                    "{}".toByteArray(), 10.seconds, 1 shl 20, null)
                fresh.send(post)
                val failed = try { fresh.send(post); false } catch (e: Exception) { true }
                settle()
                val posts = s.requests.count { it.method == "POST" }
                expect(s.connections >= 1) { "no connection" }
                if (s.connections == 1) {
                    expect(failed && posts == 2) { "the second POST was replayed: the server read $posts POSTs" }
                } else {
                    expect(!failed && posts == 2) { "posts=$posts failed=$failed" }
                }
            }
            "no_cookies" -> LocalTestServer(a).use { s ->
                transport.send(get(s.url("/cookie")))
                transport.send(get(s.url("/echo-headers")))
                val echoed = s.requests.last()
                expect(echoed.header("Cookie") == null) { "the transport sent a cookie" }
                expect(echoed.header("Authorization") == null) { "the transport sent credentials of its own" }
            }
            "accept_encoding_as_given" -> LocalTestServer(a).use { s ->
                transport.send(get(s.url("/echo-headers")))
                val added = s.requests.last().header("Accept-Encoding")
                expect(added == null || added == "identity") { "the transport added Accept-Encoding: $added" }
                transport.send(get(s.url("/echo-headers"), headers = HttpHeaders.of("Accept-Encoding" to "identity")))
                expect(s.requests.last().header("Accept-Encoding") == "identity") { "Accept-Encoding changed" }
            }
            "content_encoding_describes_the_body" -> LocalTestServer(a).use { s ->
                val wire = ConformanceBodies.gzipOk
                for (headers in listOf(HttpHeaders.of("Accept-Encoding" to "gzip"), HttpHeaders())) {
                    val response = transport.send(get(s.url("/gzip"), headers = headers))
                    val encoding = response.headers["Content-Encoding"]
                    val length = response.headers["Content-Length"]
                    val asSent = response.body.contentEquals(wire) && encoding == "gzip" && length == wire.size.toString()
                    val decoded = response.body.contentEquals("ok".toByteArray()) && encoding == null && length == null
                    expect(asSent || decoded) {
                        "with Accept-Encoding ${headers["Accept-Encoding"]}: ${response.body.size} bytes under Content-Encoding $encoding, Content-Length $length"
                    }
                }
            }
            "no_headers_of_its_own" -> LocalTestServer(a).use { s ->
                val bare = HttpHeaders()
                transport.send(get(s.url("/echo-headers"), headers = bare))
                val getProblems = addedHeaders(s.requests.last(), bare)
                val given = HttpHeaders.of("Content-Type" to "application/json", "X-Request-Purpose" to "conformance")
                transport.send(post(s.url("/echo-headers"), headers = given))
                val postProblems = addedHeaders(s.requests.last(), given)
                expect(getProblems.isEmpty() && postProblems.isEmpty()) { "headers of its own: GET $getProblems, POST $postProblems" }
            }
            "cancellation_closes_connection" -> LocalTestServer(a).use { s ->
                kotlinx.coroutines.coroutineScope {
                    val call = async { transport.send(get(s.url("/hang"))) }
                    while (s.requests.none { it.path == "/hang" }) delay(10)
                    call.cancel()
                }
                expect(s.awaitHangClosed(5)) { "the connection stayed open after cancellation" }
            }
            else -> error("unknown case $name")
        }
    }

    private suspend fun settle() = delay(150)
}
