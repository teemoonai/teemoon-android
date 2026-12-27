@file:OptIn(SdkClockApi::class)

package ai.teemoon.confidential

import ai.teemoon.nearai.NearAIHosts
import ai.teemoon.nearai.SdkClockApi
import ai.teemoon.nearai.SdkEnvironment
import ai.teemoon.nearai.VerifiedCaches
import ai.teemoon.nearai.testing.FixedClock
import ai.teemoon.nearai.verifier.VerifierEngine
import java.time.Instant
import java.util.Collections
import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.HttpTransport
import ai.teemoon.nearai.TransportRequest
import ai.teemoon.nearai.TransportResponse
import ai.teemoon.nearai.TransportStreamingResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

// near.ai's shared SDK for the tests of this module: the real one, over scripted answers ([Answers], test fixtures) and a clock that moves
// when told to. Nothing here touches the network.

/**
 * near.ai's SDK over [client], as the app makes it ([NearSdkHardware]), at a time of the test's own. [launch] is the same phone after a
 * restart: the kept documents ([shelf]) stay, what was in memory is gone.
 */
class TestSdk(client: CollateralHttpClient, at: Long, private val shelf: KeptDocuments.Shelf = KeptInMemory(), private val engine: () -> VerifierEngine? = { NearSdkVerifiers.engine }) {
    val answers = Answers(client)
    val clock = FixedClock(Instant.ofEpochSecond(at))
    val log: MutableList<String> = Collections.synchronizedList(ArrayList())
    var hardware = launch(); private set
    val tdx: TdxQuoteCheck get() = hardware.tdx
    val amd: SnpHardwareCheck get() = hardware.amd

    /** What the SDK runs in, as the app gives it. */
    val env: () -> SdkEnvironment get() = hardware.environment

    fun launch(): NearSdkHardware {
        val caches = VerifiedCaches(clock)
        val env = { SdkEnvironment(answers, clock = clock, caches = caches, verifierLimits = NearSdkVerifiers.LIMITS, verifierEngine = engine()) }
        return NearSdkHardware(env, { log += it }, shelf = shelf).also { hardware = it }
    }
    fun setTime(at: Long) = clock.setWallClock(Instant.ofEpochSecond(at))
}

/** The kit's quote's own check: near.ai's dcap.wasm over Intel's captured answers, at the capture's time. */
fun kitQuotes(http: CollateralHttpClient = KitFixtures.StubHttp(), at: Long = KitFixtures.nowSecs): TdxQuoteCheck = TestSdk(http, at).tdx

/** Intel can't be reached: every quote that names its collateral is "couldn't check". [seen]: the quotes that got as far as Intel. */
fun intelDown(seen: MutableCollection<ByteArray>? = null): TdxQuoteCheck = TdxQuoteCheck { quote, pck ->
    seen?.add(quote); TdxAnswer.Refused(DcapVerifier.collateralOutcome(java.io.IOException("timed out"), pck.fmspc))
}

/** A verifier that answers [answer], for what teemoon does with an answer. */
fun answering(answer: (ByteArray) -> DcapVerifiedQuote): TdxQuoteCheck = TdxQuoteCheck { quote, _ -> TdxAnswer.Verified(answer(quote)) }

/** AMD's key server with the day's fixtures ([AmdFixtures]). */
class KdsFixtures(private val crl: () -> ByteArray = { AmdFixtures.crl }, private val chain: () -> ByteArray = { AmdFixtures.chain },
                  private val vcek: (String) -> ByteArray = AmdFixtures::vcek) : CollateralHttpClient {
    override suspend fun get(url: String): Pair<ByteArray, Map<String, String>> = when (val path = url.removePrefix(NearAIHosts.AMD_KDS)) {
        NearSdkAmd.CRL_PATH -> crl()
        NearSdkAmd.CHAIN_PATH -> chain()
        else -> vcek(path.removePrefix("/vcek/v1/Turin/").substringBefore('?'))
    } to emptyMap()
}

// What SendGateRuleTest calls (it passes untouched through the move, docs/SDK_ADOPTION.md): a quote checked with [http]'s answers from Intel.
// The names are teemoon's own client's of before the move; what runs is the SDK's. [engine] stands where the verifier's answer would be read,
// so a test that says it is never reached still says so.

class IntelPcsCollateralProvider(val http: CollateralHttpClient)

fun DcapVerifier(collateral: IntelPcsCollateralProvider, engine: (ByteArray, ByteArray, Long) -> DcapVerifiedQuote) = QuoteAt { at ->
    val tdx = kitQuotes(collateral.http, at)
    TdxQuoteCheck { quote, pck -> tdx.check(quote, pck).let { if (it is TdxAnswer.Verified) TdxAnswer.Verified(engine(quote, ByteArray(0), at)) else it } }
}

class QuoteAt(private val at: (Long) -> TdxQuoteCheck) {
    suspend fun verify(quoteHex: String, nowSecs: Long): DcapVerification = check(quoteHex, nowSecs).verification
    suspend fun check(quoteHex: String, nowSecs: Long): DcapOutcome = DcapVerifier(at(nowSecs)).check(quoteHex)
}

/** NVIDIA's two services, scripted; the names are the ones SendGateRuleTest calls, what runs is [NearSdkNvidia] over the SDK's verifier. */
fun interface NrasHttpClient { suspend fun post(url: String, body: ByteArray): ByteArray }
fun interface NrasKeySource { suspend fun jwks(refresh: Boolean): ByteArray }

class NrasService(http: NrasHttpClient, keys: NrasKeySource, now: () -> Double = { System.currentTimeMillis() / 1000.0 }, log: (String) -> Unit = {}) {
    private val clock = FixedClock(Instant.ofEpochMilli((now() * 1000).toLong()))
    private val nvidia = NearSdkNvidia(SdkEnvironment(object : HttpTransport {
        private var keysAsked = 0
        override suspend fun stream(request: TransportRequest): TransportStreamingResponse = error("nothing here streams")
        override suspend fun send(request: TransportRequest): TransportResponse = try { TransportResponse(200, HttpHeaders(),
            if (request.method == "POST") http.post(request.url, request.body!!) else keys.jwks(refresh = keysAsked++ > 0)) } catch (e: HttpStatusException) { TransportResponse(e.status, HttpHeaders(), ByteArray(0)) }
    }, clock = clock, caches = VerifiedCaches(clock)), log)
    suspend fun check(payloadJson: String, expectedNonceHex: String?): NrasOutcome = nvidia.check(payloadJson, expectedNonceHex)
    suspend fun verify(payloadJson: String, expectedNonceHex: String?): NrasVerification = check(payloadJson, expectedNonceHex).verification
}

/** The key the fetch takes from a list whose one entry is what [http] answers (the kit's model-name rule, [ModelCandidates.sealedKey]). */
class ServedKey(val ed25519PubKey: ByteArray)
@Suppress("UnusedReceiverParameter", "UNUSED_PARAMETER")
suspend fun AttestationService.fetchModelAttestation(endpoint: String, includeModelParam: Boolean, expectedModel: String, apiKey: String, maxAttempts: Int, label: String, http: AttestationHttp): ServedKey? =
    ModelCandidates.sealedKey(listOf(Json.parseToJsonElement(http(endpoint, emptyMap()).second.decodeToString()).jsonObject), expectedModel)?.let(::ServedKey)

/** AMD's check of every SEV-SNP entry of a list, one by one, for the rules teemoon keeps on each ([ModelCandidates.checkSnp]). The fetch has the SDK's for the whole report. */
@Suppress("UnusedReceiverParameter")
suspend fun AttestationService.snpAnswers(body: ByteArray, check: SnpHardwareCheck?, nowSecs: Long): Map<String, SnpAuth>? = check?.let {
    ModelCandidates.list(body).mapNotNull { e -> ModelCandidates.snpEvidenceHex(e)?.let { hex -> hex to ModelCandidates.snpCompose(e) } }.distinctBy { it.first }.associate { (hex, compose) ->
        hex to runCatching { SnpEvidence.decode(hex) }.fold({ check.check(it, nowSecs) }, { SnpAuth.Failed(it.message ?: "invalid dstack attestation") }).withDeployment(compose)
    }
}
@Suppress("UnusedReceiverParameter")
fun AttestationService.adoptCandidates(body: ByteArray, nonce: String, sealedKey: ByteArray, snp: Map<String, SnpAuth>? = null): ModelCandidates.Listed? = ModelCandidates.enclaves(body, nonce, sealedKey, snp)
