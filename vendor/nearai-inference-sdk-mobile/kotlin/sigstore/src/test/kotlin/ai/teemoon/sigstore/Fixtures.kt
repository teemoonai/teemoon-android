package ai.teemoon.sigstore

import ai.teemoon.sigstore.shared.Hex
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.assertFailsWith

object Fixtures {
    const val MADE = "verifier-fixtures/derived/provenance/"
    const val FILES = "verifier-fixtures/derived/sigstore/"
    const val DATED = "verifier-fixtures/derived/sigstore-timestamps/"
    const val RECORDED = "test-fixtures/provenance/"
    const val SIGNERS = "swift/Packages/SigstoreBundleVerification/Fixtures/signers/"
    private val root = File(System.getProperty("fixtures.root") ?: error("fixtures.root is not set"))

    fun file(path: String): File = File(root, path)
    fun bytes(path: String): ByteArray = file(path).readBytes()
    fun text(path: String): String = file(path).readText()
    fun json(path: String): JsonObject = Json.parseToJsonElement(text(path)).jsonObject
    fun cases(name: String): List<JsonObject> = json("verifier-fixtures/high-level/cases/$name.json").getValue("cases").jsonArray.map { it.jsonObject }
    fun verifier(root: String = MADE + "trusted-root.json"): Verifier = Verifier(TrustedRoot.fromJson(bytes(root)))
    fun hex(text: String): ByteArray = Hex.decodePlain(text)!!

    val good = bytes(MADE + "good.bundle.json")
    val digest = hex("5f6d0f3b4c1e2a9d8b7c6e5f4a3b2c1d0e9f8a7b6c5d4e3f2a1b0c9d8e7f6a5b")
    const val IDENTITY = "https://github.com/example/app/.github/workflows/release.yml@refs/tags/v1.2.3"
    val policy = VerificationPolicy.gitHubWorkflow("example/app", ".github/workflows/release.yml")
}

fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

val VerifiedBundle.statement: String? get() = (content as? VerifiedBundle.Content.Statement)?.json

fun Verifier.verify(json: ByteArray, digest: ByteArray, policy: VerificationPolicy): VerifiedBundle = verifyDigest(SigstoreBundle.fromJson(json), digest, policy)

fun refusal(check: () -> Unit): BundleRefusal? = try {
    check()
    null
} catch (e: BundleRefusedException) {
    e.refusal
}

fun assertRefused(reason: BundleRefusal, message: String? = null, check: () -> Unit) =
    kotlin.test.assertEquals(reason, assertFailsWith<BundleRefusedException>(message, check).refusal, message)
