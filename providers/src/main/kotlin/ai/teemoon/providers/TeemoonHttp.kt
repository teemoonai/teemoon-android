// android-only: the RUNTIME half of the cleartext gate (iOS: ATS with NSAllowsLocalNetworking, Info.plist).
package ai.teemoon.providers

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * Every HTTP client in the app is built here, so every one carries the cleartext gate.
 *
 * iOS lets a self-hosted server be reached over plain http with ATS's `NSAllowsLocalNetworking`, and ATS refuses
 * cleartext to everything else. Android's network-security-config cannot say "private networks": it names domains,
 * not RFC-1918 ranges. So the config opens cleartext (res/xml/network_security_config.xml) and THIS decides what
 * teemoon will actually talk to in the clear — [Provider.isPrivateHost]: loopback, RFC-1918, link-local, the
 * Tailscale range, `.local`, `.ts.net`. The two halves only ever ship together: opening the config without this is
 * a security regression, and this without the opened config is what shipped until 2026-10-02 — the config allowed
 * only the emulator's 10.0.2.2, so "connect a computer" at a LAN address failed on every real phone.
 *
 * The refusal says CLEARTEXT, so [EndpointModelCatalog.failureKindForTransport] files it as HTTP_BLOCKED and the
 * user gets the same "use https" guidance a platform block gave. A redirect cannot launder it either: the gate is
 * also a NETWORK interceptor, which OkHttp runs on every hop. As an application interceptor alone it saw the request
 * once, before redirects, and `followSslRedirects(false)` stops only a scheme change — so a private http endpoint
 * answering 307 to another http host had the body re-sent there in clear (the local audit, 2026-10-13). The network
 * pass runs after the connection opens and before a byte of the request is written.
 */
object TeemoonHttp {
    val cleartextGate = Interceptor { chain ->
        val url = chain.request().url
        if (!url.isHttps && !Provider.isPrivateHost(url.host)) {
            throw IOException("CLEARTEXT communication to ${url.host} not permitted: teemoon uses plain http only " +
                "to a private host (your LAN, Tailscale, .local or this device)")
        }
        chain.proceed(chain.request())
    }

    /**
     * Instrumented tests only (1.2.2, #109): the app-process half of "no live host in a test". Null in every shipped run;
     * the instrumentation runner (TeemoonTestRunner) sets it before the app starts, and it answers why a host is refused,
     * or null to let the request through. It can only refuse: a guard never widens what [cleartextGate] allows.
     */
    @Volatile var hostGuard: ((host: String) -> String?)? = null

    /** [hostGuard] on every request and every hop (a redirect to a live host is refused too). */
    val testHostGuard = Interceptor { chain ->
        val host = chain.request().url.host
        hostGuard?.invoke(host)?.let { why -> throw IOException("[network guard] $host refused: $why") }
        chain.proceed(chain.request())
    }

    const val API_KEY_HEADER = "x-api-key"

    /** [client] as-is, or without redirects when [headerNames] carry `x-api-key` (a 3xx then comes back as the answer). */
    fun forHeaders(client: OkHttpClient, headerNames: Iterable<String>): OkHttpClient =
        if (headerNames.any { it.equals(API_KEY_HEADER, ignoreCase = true) }) client.newBuilder().followRedirects(false).followSslRedirects(false).build() else client

    /**
     * A SEND NEVER FOLLOWS A REDIRECT TO ANOTHER SCHEME, HOST OR PORT, whatever header its key rides in — Bearer, a header of the
     * place's own, or none (the maintainer's call, 2026-12-22; iOS port pending (1.2.2)). OkHttp follows one: a 307 or 308 re-posted
     * the whole conversation to the other host with the key removed, and a 301 to 303 became a GET whose reply was shown as the
     * answer. A network interceptor, so it sees every hop's answer: a 3xx whose Location leaves the origin of the CALL (the URL
     * the turn was built for, not the hop's, so a same-host hop cannot launder a second one) loses its Location, OkHttp then has
     * nowhere to go, and the 3xx comes back as the answer; the transport fails the turn on it with the card a refused redirect
     * already had ([forHeaders]). A Location that cannot be read is refused too. Same scheme, host and port: the server's own
     * business, followed as before. For the chat request, its tool-round follow-ups and the title request (OpenAiTransport).
     */
    val sendStaysOnOrigin = Interceptor { chain -> stayOnOrigin(chain) }

    /**
     * A REQUEST THAT CARRIES A KEY FOLLOWS NO REDIRECT TO ANOTHER SCHEME, HOST OR PORT (the send-path security review, 2026-12-23; iOS port
     * pending (1.2.2)): [sendStaysOnOrigin]'s rule for model lists, key checks, other providers' catalogs, web search and whatever is added
     * next, since every client built here carries it. Keyed is a header on [CredentialHeaders.all], read off the call as it was made.
     * OkHttp drops only `Authorization` on such a hop, and teemoon took the other key headers off itself and still followed: the key
     * stayed home, but another host's list or its 200 was read as the answer of the server the key belongs to. The 3xx is the answer now.
     * near.ai's reports and signatures and NVIDIA's go through the SDK's transport, which follows no redirect at all. A request with no
     * key is followed as before (a model's file comes from another host).
     */
    val keyStaysOnOrigin = Interceptor { chain ->
        val names = CredentialHeaders.all()
        if (chain.call().request().headers.names().any { it.lowercase() in names }) stayOnOrigin(chain) else chain.proceed(chain.request())
    }

    /** The last look before the wire: whatever built the request, a key header that holds more than one key goes nowhere ([CredentialHeaders.isSendable]). */
    val oneKeyOnly = Interceptor { chain ->
        val headers = chain.request().headers
        if (headers.names().any { n -> headers.values(n).any { CredentialHeaders.carriesUnsendable(n, it, chain.request().url.toString()) } }) throw UnsendableKey()
        chain.proceed(chain.request())
    }

    private fun stayOnOrigin(chain: Interceptor.Chain): okhttp3.Response {
        val response = chain.proceed(chain.request())
        if (response.code !in 300..399) return response
        val origin = chain.call().request().url
        val to = response.header("Location")?.let { chain.request().url.resolve(it) }
        return if (to != null && sameOrigin(to, origin)) response else response.newBuilder().removeHeader("Location").build()
    }

    /** Same scheme, host and port (the port as OkHttp reads it: the scheme's default when none is written). */
    fun sameOrigin(a: okhttp3.HttpUrl, b: okhttp3.HttpUrl): Boolean = a.scheme == b.scheme && a.host.equals(b.host, ignoreCase = true) && a.port == b.port

    /**
     * The one connection pool and dispatcher every client shares (iOS: one chat URLSession for the app's life).
     * The transport is built per send, and a fresh `OkHttpClient.Builder()` meant a fresh pool each time — a new TCP and
     * TLS handshake for every turn to the same host. `newBuilder()` shares the pool; OkHttp still keys a pooled
     * connection by its whole address (TLS settings included), so a client with its own trust never borrows another's.
     */
    private val shared: OkHttpClient by lazy { OkHttpClient() }

    /** The one way to build a client: the gate (before the call and on every hop), a keyed request kept to its origin, and no https→http redirect. Add timeouts on the result. */
    fun builder(): OkHttpClient.Builder = shared.newBuilder()
        .addInterceptor(testHostGuard)
        .addNetworkInterceptor(testHostGuard)
        .addInterceptor(oneKeyOnly)
        .addInterceptor(cleartextGate)
        .addNetworkInterceptor(cleartextGate)
        .addNetworkInterceptor(keyStaysOnOrigin)
        .followSslRedirects(false)

    fun client(): OkHttpClient = builder().build()
}
