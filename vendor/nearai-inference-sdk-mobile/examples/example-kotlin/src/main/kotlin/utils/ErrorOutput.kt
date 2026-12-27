package ai.teemoon.nearai.examples.utils

import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.NearAIException
import java.io.IOException

/**
 * The line an example prints for a failure: the SDK's code, its details as plain values, and a sentence for the failures
 * a reader meets first. The same lines as the Swift examples' `describeError`. An I/O error's own text can name the request
 * URL, so it is left out.
 */
fun describeError(error: Throwable): String {
    if (error !is NearAIException) return error.message ?: error.toString()
    val details = error.details.entries.sortedBy { it.key }.joinToString(", ") { "${it.key} ${plain(it.value)}" }
    var line = "nearai: ${error.code}" + if (details.isEmpty()) "" else " ($details)"
    sentence(error)?.let { return "$line: $it" }
    val cause = error.cause
    if (cause != null && cause !is IOException) line += " ($cause)"
    return line
}

private fun sentence(error: NearAIException): String? {
    val status = (error.details["status"] as? Number)?.toInt()
    return when {
        error.code == ErrorCode.API_HTTP_STATUS && status == 401 -> "the server refused the API key."
        error.code == ErrorCode.API_HTTP_STATUS && status == 429 -> "the server is busy; try again later."
        error.code == ErrorCode.API_TRANSPORT_FAILED && error.details["reason"] == "tls" ->
            "the server's TLS certificate failed the check; nothing was sent."
        else -> null
    }
}

private fun plain(value: Any?): String = when (value) {
    is List<*> -> value.joinToString(", ", "[", "]") { plain(it) }
    else -> value.toString()
}
