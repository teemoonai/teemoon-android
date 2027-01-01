// protects: a send never follows a redirect to another scheme, host or port (iOS port pending
// (1.2.2)) — the title request too, which carries the chat's first question and reply. Built as the app builds it
// (ChatTitleRequest.liveTransport), over real sockets on loopback. The chat request's own cases: inference SendRedirectWireTest.
//
// In the motion JVM (testDebugMotionCheck), as ChatTitleNearV4Test: it builds real OkHttp clients, which the unit JVM cannot once a
// Paparazzi test has initialised OkHttp under layoutlib.
package ai.teemoon.app.motion

import ai.teemoon.app.ChatTitleRequest
import ai.teemoon.providers.Provider
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatTitleRedirectWireTest {
    private val servers = ArrayList<HttpServer>()
    @After fun down() = servers.forEach { it.stop(0) }

    private fun server(asked: MutableList<String>, redirectTo: (() -> String)?): HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            asked += x.requestMethod + " " + x.requestURI.path; x.requestBody.readBytes()
            if (redirectTo != null) { x.responseHeaders.add("Location", redirectTo()); x.sendResponseHeaders(307, -1) }
            else {
                val b = "data: {\"id\":\"c\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"A Title\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n".toByteArray()
                x.responseHeaders.add("Content-Type", "text/event-stream"); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.write(b)
            }
            x.close()
        }
        start(); servers += this
    }

    private fun title(base: String) = runBlocking {
        val place = Provider.fireworks.copy(id = "home", endpoint = "$base/v1")
        ChatTitleRequest.run(ChatTitleRequest.liveTransport(ai.teemoon.confidential.permitForTests(place, "title-key-0123456789", null))!!, place, "t", sealed = false, firstUserText = "the first question", firstReply = "the first reply")
    }

    @Test fun aTitleRequestIsNotRedirectedToAnotherServer() {
        val elsewhere = CopyOnWriteArrayList<String>(); val other = server(elsewhere, null)
        val asked = CopyOnWriteArrayList<String>()
        val first = server(asked) { "http://127.0.0.1:${other.address.port}/v1/chat/completions" }
        assertNull("a redirect's answer is not a title", title("http://127.0.0.1:${first.address.port}").reply)
        assertEquals("nothing of the chat reaches the other server", emptyList<String>(), elsewhere.toList())
        assertEquals(1, asked.size)
    }

    @Test fun aTitleRequestStillGetsItsTitleFromItsOwnServer() {
        val asked = CopyOnWriteArrayList<String>(); val s = server(asked, null)
        assertEquals("A Title", title("http://127.0.0.1:${s.address.port}").reply)
    }
}
