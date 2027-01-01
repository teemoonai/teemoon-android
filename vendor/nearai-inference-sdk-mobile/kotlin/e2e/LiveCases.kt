package ai.near.inference

import ai.near.inference.verifier.TestEngines
import ai.near.inference.verifier.VerifierLimits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.DynamicTest

/** What e2e/live-cases.json and NEARAI_E2E_MODELS ask of every SDK. */
object LiveCases {
    class Case(private val json: JsonNode) {
        val id: String = json["id"]!!.stringValue!!
        val algorithm: SigningAlgorithm = SigningAlgorithm.fromWireName(json["signing_algo"]!!.stringValue!!)!!
        val ohttp: Boolean = flag("ohttp")
        val e2ee: Boolean = flag("e2ee")
        val amd: Boolean = flag("amd")
        val verifyFirst: Boolean = flag("verify_first")
        val version: E2eeVersion = if (json["version"]?.intValue == 3) E2eeVersion.V3 else E2eeVersion.V4
        val modelKeyMode: E2eeKeyMode? = if (json["model_key_mode"]?.stringValue == "ephemeral") E2eeKeyMode.EPHEMERAL else null
        val signatureKind: String? = json["signature_kind"]?.stringValue
        val isPostQuantum: Boolean = algorithm == SigningAlgorithm.ML_DSA_65 || algorithm == SigningAlgorithm.ML_DSA_87
        val usesEphemeralKey: Boolean = modelKeyMode != null || (isPostQuantum && e2ee)

        private fun flag(name: String) = json[name]?.boolValue == true

        fun expectsModel(model: Model): Boolean = model.isNear && (!isPostQuantum || e2ee)

        /** The models of this mode. Encryption, OHTTP and ML-DSA need one that NEAR AI runs. */
        fun models(amd: Boolean = false): List<Model> {
            val selected = selected("chat").filter { model ->
                model.amd == amd && (!(e2ee || ohttp || isPostQuantum) ||
                    (model.isNear && (!isPostQuantum || model.pq) && (modelKeyMode == null || model.ephemeral)))
            }
            assertTrue(selected.isNotEmpty(), "expected a model for $id")
            return selected
        }
    }

    class Model(json: JsonNode) {
        val id: String = json["id"]!!.stringValue!!
        val provider: String = json["provider"]!!.stringValue!!
        val endpoint: String = json["endpoint"]!!.stringValue!!
        val ephemeral: Boolean = json["ephemeral"]?.boolValue == true
        val pq: Boolean = json["pq"]?.boolValue == true
        val amd: Boolean = json["amd"]?.boolValue == true
        val isNear: Boolean = provider == "near"
    }

    private val json = JsonNode.parse(TestFiles.file("e2e/live-cases.json").readBytes())
    private fun cases(name: String) = json[name]!!.arrayValue!!.map(::Case)

    val chat: List<Case> = cases("chat")
    val receipts: List<Case> = cases("receipts")
    val embeddings: List<Case> = cases("embeddings")
    val pqMessages: List<Case> = cases("pq_messages")
    val systemOne: List<SigningAlgorithm> = json["systemone"]!!.arrayValue!!.map { SigningAlgorithm.fromWireName(it.stringValue!!)!! }
    val amdKdsUrl: String = json["amd_kds_url"]!!.stringValue!!

    fun selected(endpoint: String): List<Model> {
        val selected = JsonNode.parse(Live.required("NEARAI_E2E_MODELS").encodeToByteArray()).arrayValue!!.map(::Model).filter { it.endpoint == endpoint }
        assertTrue(selected.isNotEmpty(), "expected representative $endpoint models")
        return selected
    }
}

/** Live tests run with NEARAI_LIVE set and spend the quota of NEARAI_API_KEY. */
object Live {
    fun required(name: String): String = checkNotNull(System.getenv(name)?.ifEmpty { null }) { "$name is required for live E2E tests" }

    fun client(
        algorithm: SigningAlgorithm, e2ee: Boolean = false, version: E2eeVersion = E2eeVersion.V4, modelKeyMode: E2eeKeyMode? = null,
        ohttp: Boolean = false, amd: Boolean = false, maxRetries: Int = 2,
    ): InferenceClient {
        val environment = SdkEnvironment(verifierLimits = VerifierLimits(deadline = 120.seconds), verifierEngine = TestEngines.node())
        return InferenceClient(
            apiKey = required("NEARAI_API_KEY"), e2ee = e2ee, baseUrl = required("NEARAI_BASE_URL"), maxRetries = maxRetries, e2eeVersion = version,
            modelKeyMode = modelKeyMode, ohttp = ohttp, signingAlgorithm = algorithm,
            cpu = if (amd) CpuVerifiers(amd = AmdCpuVerifier.default(LiveCases.amdKdsUrl, environment)) else CpuVerifiers(), environment = environment,
        )
    }

    /** One test for each case, by its ID. */
    fun <T> each(cases: List<T>, name: (T) -> String, body: suspend CoroutineScope.(T) -> Unit): List<DynamicTest> =
        cases.map { case -> DynamicTest.dynamicTest(name(case)) { runBlocking { withTimeout(6.minutes) { body(case) } } } }

    /** A receipt can appear shortly after its reply. */
    suspend fun receipt(client: InferenceClient, id: String): VerifiedCompletionResult {
        for (wait in listOf(500.milliseconds, 1.seconds, 2.seconds, 4.seconds)) {
            try {
                return client.verifyResponse(id)
            } catch (e: NearAIException) {
                if (!e.code.value.startsWith("api.") || !(e.isRetryable || e.code == ErrorCode.API_COMPLETION_SIGNATURE_UNAVAILABLE)) throw e
                delay(wait)
            }
        }
        return client.verifyResponse(id)
    }
}

/** Needs no key: the shared cases are ones this SDK can run. */
class LiveCasesTest {
    @Test fun theSharedCasesAreRead() {
        assertEquals(LiveCases.chat.size, LiveCases.chat.map { it.id }.toSet().size)
        assertTrue(LiveCases.chat.any { it.isPostQuantum && it.e2ee } && LiveCases.chat.any { it.amd } && LiveCases.receipts.any { it.amd })
        assertEquals(setOf("gateway", "provider_tee"), LiveCases.embeddings.map { it.signatureKind }.toSet())
        assertTrue(LiveCases.pqMessages.all { it.isPostQuantum } && LiveCases.systemOne.isNotEmpty())
    }
}
