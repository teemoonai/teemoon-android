// protects: a failed example prints the same plain sentence as the Swift examples, not a dump of Kotlin values (live run, 2026-12-23).
package ai.teemoon.nearai.examples.utils

import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.NearAIException
import java.net.SocketException
import kotlin.test.Test
import kotlin.test.assertEquals

class ErrorOutputTest {
    @Test fun aRefusedKeyIsASentence() {
        val error = NearAIException(ErrorCode.API_HTTP_STATUS, mapOf("status" to 401))
        assertEquals("nearai: api.http_status (status 401): the server refused the API key.", describeError(error))
    }

    @Test fun aBusyServerIsASentence() {
        val error = NearAIException(ErrorCode.API_HTTP_STATUS, mapOf("status" to 429))
        assertEquals("nearai: api.http_status (status 429): the server is busy; try again later.", describeError(error))
    }

    @Test fun aFailedTLSCheckIsASentenceWithoutTheURL() {
        val cause = SocketException("https://127.0.0.1/v1/x?nonce=1")
        val error = NearAIException(ErrorCode.API_TRANSPORT_FAILED, mapOf("reason" to "tls"), cause = cause)
        assertEquals(
            "nearai: api.transport_failed (reason tls): the server's TLS certificate failed the check; nothing was sent.",
            describeError(error),
        )
    }

    @Test fun otherDetailsArePlainValues() {
        val error = NearAIException(ErrorCode.API_HTTP_STATUS, mapOf("status" to 500, "retry" to true, "ids" to listOf("a", 2)))
        assertEquals("nearai: api.http_status (ids [a, 2], retry true, status 500)", describeError(error))
    }
}
