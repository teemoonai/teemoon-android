// android leads (docs/SDK_ADOPTION.md, section 11, 2026-12-23); iOS port pending (1.2.2)
package ai.teemoon.providers

import java.io.IOException
import okhttp3.Interceptor

/**
 * How a near.ai key is asked about when it is saved: on a connection pinned to a near.ai gateway this app has verified, or not at all (the
 * maintainer's rule, 2026-12-22). This module can't verify a gateway, so the app hands it what can (:confidential's NearKeyCheck, planted by
 * AppState); with nothing planted nothing is asked.
 */
fun interface NearKeyWire {
    /**
     * [method] [url] with [headers] (and [body]) to the gateway at [base] once it is verified; the HTTP status. Throws when no gateway verified
     * or none answered: the key was not sent, or got no answer, and either way nothing is known about it.
     */
    suspend fun status(base: String, method: String, url: String, headers: Map<String, String>, body: ByteArray?): Int

    companion object {
        @Volatile var planted: NearKeyWire? = null

        /** near.ai's chat key check: the attestation report for a model, which refuses a wrong key (and answers with no key, so its yes is about this one). */
        val report: StatusFetch = { url, headers -> asked().status(url.substringBefore("/attestation/report"), "GET", url, headers, null) }
        /** near.ai's Messages key check: POST `{}` to the setup's own `/v1/messages` (D3, [liveMessagesKeyCheck]'s request). */
        val messages: StatusFetch = { url, headers -> asked().status(url.substringBeforeLast("/messages"), "POST", url, headers + ("Content-Type" to "application/json"), "{}".toByteArray()) }

        private fun asked(): NearKeyWire = planted ?: throw IOException("nothing here can verify near.ai's gateway")

        /**
         * No client that carries this may take a key to near.ai: the forms' and the model lists', and the one that asks a direct model host.
         * None of them can check who answers. Throws before a connection is opened; the callers read that as "no answer".
         */
        val noKeyToNear = Interceptor { chain ->
            val request = chain.request()
            if (Provider.isNearAIHost(request.url.host)) {
                val keyNames = CredentialHeaders.all()
                if (request.headers.names().any { it.lowercase() in keyNames }) throw IOException("refused: a key for ${request.url.host} outside a verified gateway's connection")
            }
            chain.proceed(request)
        }
    }
}
