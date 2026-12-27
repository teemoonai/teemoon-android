// ports: teemoonTests/ImageProvenanceTests.swift (iOS v1.3.0) — the "ImageProvenance" suite. Its fixture
//        (nearai_cloudapi_attestation.json) crosses only as the kit's sigstore class, so realAttestation_verifies,
//        wrongDigest, untrustedRepo, tamperedSignature and emptyBundle are the kit's positive + four negatives;
//        orgPolicy and sanExtraction are portable.
package ai.teemoon.confidential

import ai.teemoon.sigstore.TrustedRoot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/** The kit's sigstore class: one real GitHub build attestation and the negatives production answered. */
object SigstoreKit {
    class Positive(val note: String, val attestationJson: ByteArray, val expectedDigest: String, val organizationURL: String, val leafSubjectAltNameURI: String, val expected: JsonObject)
    class Negative(val note: String, val attestationJson: ByteArray, val expectedDigest: String, val organizationURL: String, val reason: String)
    private val doc by lazy { Json.parseToJsonElement(SigstoreKit::class.java.getResourceAsStream("/sigstore.json")!!.readBytes().decodeToString()).jsonObject }
    private fun s(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.content
    val positives: List<Positive> by lazy { (doc["vectors"]!!.jsonObject["positives"] as JsonArray).map { it.jsonObject }.map {
        Positive(s(it, "note"), Base64.getDecoder().decode(s(it, "attestationJSONB64")), s(it, "expectedDigest"), s(it, "organizationURL"), s(it, "leafSubjectAltNameURI"), it["expected"]!!.jsonObject) } }
    val negatives: List<Negative> by lazy { (doc["vectors"]!!.jsonObject["negatives"] as JsonArray).map { it.jsonObject }.map {
        Negative(s(it, "note"), Base64.getDecoder().decode(s(it, "attestationJSONB64")), s(it, "expectedDigest"), s(it, "organizationURL"), s(it, "reason")) } }
    fun verifier(org: String) = ProvenanceVerifier(listOf(BuildIdentityPolicy(org)))
}

/** One root, and nothing asked. */
internal class KeysOf(private val root: TrustedRoot, private val usedOlder: Boolean = false) : SigstoreKeys {
    override suspend fun <T> withKeys(check: (TrustedRoot, Boolean) -> T): T = check(root, usedOlder)
}

class ProvenanceVerifierTest {
    private fun ProvenanceVerifier.now(json: ByteArray, digest: String) = kotlinx.coroutines.runBlocking { verify(json, digest) }


    /** realAttestation_verifies: DSSE signature, Sigstore chain as of the Rekor time, SAN identity, subject digest, and the Rekor SET all pass on genuine production data. */
    @Test fun kitPositives_verifyWithTheRecordedClaims() {
        assertTrue(SigstoreKit.positives.isNotEmpty())
        for (p in SigstoreKit.positives) {
            val r = SigstoreKit.verifier(p.organizationURL).now(p.attestationJson, p.expectedDigest)
            val v = r as? ImageProvenance.Verified ?: throw AssertionError("${p.note}: expected Verified, got $r")
            fun e(k: String) = p.expected[k]?.jsonPrimitive?.takeIf { it.content != "null" }?.content
            assertEquals(p.note, e("repositoryURL"), v.repositoryURL)
            assertEquals(p.note, e("workflowIdentity"), v.workflowIdentity)
            assertEquals(p.note, p.leafSubjectAltNameURI, v.workflowIdentity)
            assertEquals(p.note, e("sourceRef"), v.sourceRef)
            assertEquals(p.note, e("sourceCommit"), v.sourceCommit)
            assertEquals("${p.note}: what verifies is in the log", "true", e("transparencyLogChecked"))
        }
    }

    /** wrongDigest, tamperedSignature, untrustedRepo, emptyBundle: each negative answers the reason production answered. */
    @Test fun kitNegatives_answerTheRecordedReason() {
        assertTrue(SigstoreKit.negatives.size >= 4)
        for (n in SigstoreKit.negatives) {
            val r = SigstoreKit.verifier(n.organizationURL).now(n.attestationJson, n.expectedDigest)
            val reason = (r as? ImageProvenance.Unverified)?.reason ?: throw AssertionError("${n.note}: expected Unverified, got $r")
            val name = when (reason) {
                is ImageProvenance.Reason.MalformedBundle -> "malformedBundle"
                is ImageProvenance.Reason.SignatureInvalid -> "signatureInvalid"
                is ImageProvenance.Reason.CertificateChainInvalid -> "certificateChainInvalid"
                is ImageProvenance.Reason.IdentityNotTrusted -> "identityNotTrusted"
                is ImageProvenance.Reason.IdentityNotThisBuild -> "identityNotThisBuild"
                is ImageProvenance.Reason.DigestMismatch -> "digestMismatch"
                is ImageProvenance.Reason.FetchFailed -> "fetchFailed"
                is ImageProvenance.Reason.ComposeFileUnread -> "composeFileUnread"
                is ImageProvenance.Reason.FetchTransient -> "fetchTransient"
            }
            assertEquals(n.note, n.reason, name)
            if (reason is ImageProvenance.Reason.IdentityNotTrusted) assertTrue(reason.got.startsWith("https://github.com/nearai/cloud-api"))
        }
    }

    @Test fun orgPolicy_extractsRepoOnlyForDirectWorkflowIdentities() {
        val policy = BuildIdentityPolicy("https://github.com/nearai")
        // Any repo directly under the org, any workflow file, any ref.
        assertEquals("https://github.com/nearai/dstack-vpc-client", policy.repository("https://github.com/nearai/dstack-vpc-client/.github/workflows/build.yml@refs/heads/main"))
        // Other orgs — including prefix-crafted names — are rejected.
        assertNull(policy.repository("https://github.com/nearai-evil/x/.github/workflows/build.yml@main"))
        assertNull(policy.repository("https://github.com/someone/else/.github/workflows/build.yml@main"))
        // Non-workflow identities under the org are rejected.
        assertNull(policy.repository("https://github.com/nearai/x"))
        assertNull(policy.repository("https://github.com/nearai//.github/workflows/build.yml@main"))
    }

    @Test fun emptyBundle_isMalformed() {
        val r = ProvenanceVerifier().now("""{"attestations":[]}""".toByteArray(), SigstoreKit.positives.first().expectedDigest)
        assertTrue(r.toString(), (r as? ImageProvenance.Unverified)?.reason is ImageProvenance.Reason.MalformedBundle)
    }

    /** protects: the built-in root is the one near.ai's SDK carries, so both trust the same keys. */
    @Test fun theBuiltInRootIsTheSdks() =
        assertEquals(File("../vendor/nearai-inference-sdk-mobile/test-fixtures/provenance/trusted-root.json").readText(), TrustedRoot.builtInJson.decodeToString())

    private val made = "https://github.com/example"; private val digest = "5f6d0f3b4c1e2a9d8b7c6e5f4a3b2c1d0e9f8a7b6c5d4e3f2a1b0c9d8e7f6a5b"
    private fun answered(bundle: String, root: File): String {
        val r = ProvenanceVerifier(listOf(BuildIdentityPolicy(made)), KeysOf(TrustedRoot.fromJson(root.readBytes()))).now("""{"attestations":[{"bundle":$bundle}]}""".toByteArray(), digest)
        return (r as? ImageProvenance.Unverified)?.reason?.let { it::class.simpleName } ?: "VERIFIED"
    }

    /** protects: what the reader is told of each of the SDK's made bundles, under its test root. Asked for near.ai's rule: any workflow of any repository of the organization. */
    @Test fun everyMadeBundleGivesItsReason() {
        val folder = File("../vendor/nearai-inference-sdk-mobile/verifier-fixtures/derived/provenance")
        val expected = mapOf(
        "VERIFIED" to """
            good good-slsa-v02 good-legacy-extensions good-no-eku wrong-workflow statement-type predicate-unknown
            predicate-another-workflow predicate-another-repository predicate-another-commit predicate-another-source
            identity-at-another-ref""",
        "MalformedBundle" to """
            no-subjects no-inclusion-proof duplicate-entry unknown-field media-type-v0.4 unsupported-rfc3161-timestamp
            unsupported-second-entry-unknown-log unsupported-media-type-v0.3.1 unsupported-intoto-entry unsupported-p384-leaf
            unsupported-no-promise checkpoint-without-a-tree-id critical-extension-nobody-knows an-extension-twice media-type-twice
            subject-twice entry-body-is-not-what-the-bundle-says unsupported-entry-kind-is-not-the-bodys
            identity-go-rewrites-asked-as-written unsupported-identity-go-rewrites""",
        "SignatureInvalid" to """
            changed-subject envelope-signed-by-another-key two-signatures promise-for-another-entry promise-for-another-time
            proof-for-another-entry checkpoint-by-another-key checkpoint-with-another-root checkpoint-with-a-second-signature unknown-log
            entry-names-another-signature entry-names-another-certificate entry-names-another-payload unsupported-checkpoint-other-size
            before-the-logs-time checkpoint-by-another-key-with-the-logs-hint checkpoint-by-the-log-with-another-hint
            proof-with-a-hash-too-many promise-with-a-byte-after-it""",
        "CertificateChainInvalid" to """
            expired-certificate certificate-not-yet-valid another-authority server-auth-certificate no-certificate-timestamp
            certificate-timestamp-bad-signature certificate-timestamp-unknown-log certificate-timestamp-for-another-certificate
            after-the-intermediate-expired authority-past-its-time authority-before-its-time issuer-name-with-another-key
            issuer-key-under-another-name certificate-timestamp-before-the-logs-time odd-intermediate-is-not-a-ca
            odd-intermediate-may-not-sign-certificates odd-intermediate-excludes-the-name odd-root-allows-no-intermediate
            unsupported-odd-intermediate-permits-the-name""",
        "IdentityNotThisBuild" to """
            good-signer-identity""",
        "IdentityNotTrusted" to """
            wrong-repository wrong-issuer identity-not-first-uri""",
        "DigestMismatch" to """
            good-two-subjects another-subject two-subjects-neither""").flatMap { (reason, names) -> names.trim().split(Regex("\\s+")).map { it to reason } }.toMap()
        val bundles = (Json.parseToJsonElement(folder.resolve("index.json").readText()).jsonObject["bundles"] as JsonArray).map { it.jsonObject }
        assertEquals(expected.keys, bundles.map { it["name"]!!.jsonPrimitive.content }.toSet())
        for (b in bundles) { val name = b["name"]!!.jsonPrimitive.content
            assertEquals(name, expected[name], answered(folder.resolve("$name.bundle.json").readText(), folder.resolve(b["trusted_root"]!!.jsonPrimitive.content))) }
    }

    /**
     * protects: a DELIBERATE CHANGE OF VERDICT (2026-12-24, the maintainer): a proof dated by a timestamp authority of the trusted root alone verifies, as near.ai's SDKs have it.
     * Until then teemoon wanted the log's own time and refused all three. An authority the root doesn't name, or a timestamp over another signature, dates nothing.
     */
    @Test fun aTimestampOfATrustedAuthorityDatesAProof() {
        val folder = File("src/test/resources/fixtures/sigstore-timestamps")
        for ((name, expected) in listOf("good" to "VERIFIED", "good-v1" to "VERIFIED", "good-v1-without-any-time-of-the-entry" to "VERIFIED",
            "timestamp-of-a-stranger" to "SignatureInvalid", "timestamp-over-another-signature" to "SignatureInvalid"))
            assertEquals(name, expected, answered(folder.resolve("$name.bundle.json").readText(), folder.resolve("trusted-root.json")))
    }

    /**
     * protects: a DELIBERATE CHANGE OF VERDICT (2026-12-24, the maintainer): the log entry's two numbers may be written without quotes, which the format allows. Until then teemoon
     * read them as text only. The number is still the one the log signed: a fraction, or one no double holds exactly, is refused.
     */
    @Test fun theLogEntrysNumbersMayBeWrittenAsNumbers() {
        val p = SigstoreKit.positives.first(); val text = p.attestationJson.decodeToString()
        fun verdict(json: String) = SigstoreKit.verifier(p.organizationURL).now(json.toByteArray(), p.expectedDigest)
        for (name in listOf("logIndex", "integratedTime")) {
            val written = Regex("\"$name\"\\s*:\\s*\"([0-9]+)\"").find(text)!!
            fun with(value: String) = verdict(text.replaceRange(written.range, "\"$name\":$value"))
            val number = written.groupValues[1]
            assertTrue(name, with(number) is ImageProvenance.Verified)
            for (other in listOf("$number.5", "9007199254740993", "-$number", "${number.toLong() + 1}")) assertTrue("$name $other", with(other) is ImageProvenance.Unverified)
        }
    }

    /**
     * protects: "built by near.ai's workflow" means a run of that repository. A workflow others may call signs under one name for every caller; this is a real proof
     * of one, run for another repository than its own. The recorded near.ai proofs all name one repository twice (kitPositives); a caller inside the
     * organization is `good-signer-identity` above.
     */
    @Test fun aSharedWorkflowRunForAnotherRepositoryIsNoBuildOfIts() {
        val bundle = File("../vendor/nearai-inference-sdk-mobile/test-fixtures/provenance/reusable-workflow.bundle.json").readText()
        val r = SigstoreKit.verifier("https://github.com/github").now("""{"attestations":[{"bundle":$bundle}]}""".toByteArray(), "49a3aa6075e0f49f82843e74b5baa614ad2a588e6675612bf108a0a008c5ac25")
        assertEquals("a caller outside the organization", ImageProvenance.Unverified(ImageProvenance.Reason.IdentityNotTrusted("https://github.com/malancas/attest-demo")), r)
    }

    /** protects: a statement that names a second image proves the first alone; the module takes any of them. */
    @Test fun onlyTheFirstImageOfAStatementIsProved() {
        val folder = File("../vendor/nearai-inference-sdk-mobile/verifier-fixtures/derived/provenance")
        assertEquals("DigestMismatch", answered(folder.resolve("good-two-subjects.bundle.json").readText(), folder.resolve("trusted-root.json")))
    }
}
