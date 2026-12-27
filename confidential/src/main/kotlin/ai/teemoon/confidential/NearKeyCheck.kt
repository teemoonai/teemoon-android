// android leads (docs/SDK_ADOPTION.md, section 11, 2026-12-23); iOS port pending (1.2.2)
package ai.teemoon.confidential

import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.HttpTransport
import ai.teemoon.nearai.RequestPurpose
import ai.teemoon.nearai.TransportRequest
import ai.teemoon.providers.NearKeyWire
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

/**
 * The check of a near.ai key when it is saved, asked of a verified gateway only ([NearReports.toVerifiedGateway]). A gateway verified under an
 * hour ago is asked at once; else it is verified first, which is one attempt and what the person waits longer (docs/SDK_ADOPTION.md, section 11).
 * One that can't be verified, because it is another server's, or Intel can't be reached, or the phone is offline, gets no key: this throws, and
 * the form says it couldn't check, as it does offline.
 */
class NearKeyCheck(private val reports: () -> NearReports, /** A transport of its own for each check, so a kept connection that went dead is not asked again. */ private val transport: () -> HttpTransport = NearSdk::transport) : NearKeyWire {
    // Dispatchers.IO: ending an answer that is not read closes its socket, which Android refuses on the main thread (#148)
    override suspend fun status(base: String, method: String, url: String, headers: Map<String, String>, body: ByteArray?): Int = withContext(Dispatchers.IO) {
        withTimeoutOrNull(WHOLE_MS) {
            reports().toVerifiedGateway(base, transport()) { pinned ->
                // the status is the answer; the body (the reports again) is not waited for
                pinned.stream(TransportRequest(method, url, HttpHeaders(headers.toList()), body, 10.seconds, purpose = RequestPurpose.ATTESTATION)).let { it.close(); it.status }
            }
        } ?: throw IOException("near.ai's gateway wasn't verified in time: the key was not sent, or got no answer")
    }

    companion object {
        /** The whole check, the gateway's verification included (about 2 s when it is needed). It was 10 s for the key's request alone. */
        const val WHOLE_MS = 20_000L
    }
}
