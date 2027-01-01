// ports: teemoon/Confidential/ImageProvenance.swift (iOS v1.3.2; BuildIdentityPolicy, ProvenanceVerifier;
//        the ImageProvenance value type is ImageProvenance.kt)
//
// Verifies that a container image running inside the enclave was built and
// signed by near.ai's published GitHub workflow — the "running code traces
// to published source" guarantee that the manifest↔quote binding does not
// itself provide.
//
// Input is a GitHub Artifact Attestation (a Sigstore bundle) fetched for an
// image digest. The Sigstore module of the SDK (:sigstore) says whether the
// bundle holds: the signature, the certificate and its authority at the time
// of signing, the certificate's own log, the transparency log's entry and its
// proof, and the digest among what was signed. What is teemoon's own is here:
// whose signature counts, for which digest, and what the reader is told.
package ai.teemoon.confidential

import ai.near.sigstore.BundleRefusal
import ai.near.sigstore.BundleRefusedException
import ai.near.sigstore.SigstoreBundle
import ai.near.sigstore.TrustedRootUpdateException
import ai.near.sigstore.VerificationPolicy
import ai.near.sigstore.VerifiedBundle
import ai.near.sigstore.Verifier
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Date

/**
 * A trusted build identity: the signing certificate's SAN workflow URI must
 * name a workflow of a repository directly under [organizationURL].
 *
 * The org is pinned (not per-repo, and not per-digest) because it is the
 * stable trust anchor: near.ai adds build repositories and rotates images
 * freely (a pinned repo list fail-closed the day `dstack-vpc-client`
 * appeared in the live compose), while forging an accepted identity still
 * requires a Fulcio-issued certificate for a workflow inside near.ai's
 * GitHub organization.
 */
data class BuildIdentityPolicy(val organizationURL: String) {
    /** The repository URL this identity belongs to, when it is a workflow of a repo directly under the pinned org; null otherwise. */
    fun repository(identity: String): String? {
        val orgPrefix = "$organizationURL/"
        if (!identity.startsWith(orgPrefix)) return null
        val rest = identity.removePrefix(orgPrefix)
        val workflows = rest.indexOf("/.github/workflows/").takeIf { it >= 0 } ?: return null
        val repo = rest.substring(0, workflows)
        if (repo.isEmpty() || repo.contains('/')) return null
        return orgPrefix + repo
    }

    companion object {
        val nearAI: List<BuildIdentityPolicy> = listOf(BuildIdentityPolicy("https://github.com/nearai"))
    }
}

/** [keys]: whose keys count, and the one part of a check that may ask somebody ([CurrentSigstoreKeys]). Nothing is asked unless AppState's are given. */
class ProvenanceVerifier(val policies: List<BuildIdentityPolicy> = BuildIdentityPolicy.nearAI, private val keys: SigstoreKeys = SigstoreKeys.BuiltIn) {
    /** Verifies a GitHub Artifact Attestation bundle against [expectedDigest] (hex sha256, no prefix). The caller fetches the bundle. */
    suspend fun verify(attestationJson: ByteArray, expectedDigest: String): ImageProvenance = try {
        checked(attestationJson, expectedDigest)
    } catch (e: Refused) { ImageProvenance.Unverified(e.reason, e.usedOlderKeys) }
    catch (e: TrustedRootUpdateException) { ImageProvenance.Unverified(ImageProvenance.Reason.FetchTransient(e.reason.code, ImageProvenance.TransientSource.SIGSTORE)) }

    private class Refused(val reason: ImageProvenance.Reason, val usedOlderKeys: Boolean = false) : Exception(null, null, false, false)
    private fun malformed(detail: String): Nothing = throw Refused(ImageProvenance.Reason.MalformedBundle(detail))

    private suspend fun checked(attestationJson: ByteArray, expectedDigest: String): ImageProvenance.Verified {
        // GitHub's answer: a list, of which the first is read
        val answer = StrictJson.parse(attestationJson.decodeToString())
        val bundle = answer["attestations"].first["bundle"] as? JsonObject ?: malformed("no attestation bundle")
        val certificate = certificate(bundle) ?: malformed("leaf certificate unreadable")
        val identity = subjectAltNameURI(certificate) ?: malformed("no SAN URI in leaf certificate")

        // Whoever the certificate names: that it is near.ai is asked below, of what then holds.
        var usedOlderKeys = false
        val held = try {
            val proof = SigstoreBundle.fromJson(bundle.toString().toByteArray())
            keys.withKeys { root, usedOlder ->
                usedOlderKeys = usedOlder
                // The time is the log's or a timestamp authority's: a Rekor v2 log signs none.
                Verifier(root, requiresLogTime = false).verifyDigest(proof, expectedDigest.hexToBytesOrNull() ?: ByteArray(0),
                    VerificationPolicy(identity, VerificationPolicy.GITHUB_ACTIONS_ISSUER))
            }
        } catch (e: BundleRefusedException) { throw Refused(reason(e.refusal, bundle, certificate, identity, expectedDigest), usedOlderKeys) }

        val repositoryURL = policies.firstNotNullOfOrNull { it.repository(held.certificateIdentity) }
            ?: throw Refused(ImageProvenance.Reason.IdentityNotTrusted(held.certificateIdentity))
        // A workflow another repository calls signs under its own name, whoever called it: the run must be the named repository's own.
        // Near.ai's name on the signature says nothing of a caller outside near.ai. No repository named counts as another's of its own.
        val caller = held.source?.repository
        if (caller != repositoryURL) {
            val ours = caller == null || policies.any { it.repository("$caller/.github/workflows/") != null }
            throw Refused((caller ?: held.certificateIdentity).let { if (ours) ImageProvenance.Reason.IdentityNotThisBuild(it) else ImageProvenance.Reason.IdentityNotTrusted(it) })
        }
        val statement = (held.content as? VerifiedBundle.Content.Statement)?.let { Statement(StrictJson.parse(it.json)) } ?: malformed("not a statement about an image")
        // GitHub's build attestations are about one image each. The module looks for the digest among all a statement names; teemoon asks for the first.
        if (!statement.subjectSha256.equals(expectedDigest, ignoreCase = true)) throw Refused(digest(statement, expectedDigest))
        return ImageProvenance.Verified(repositoryURL, held.certificateIdentity, statement.workflowRef, statement.sourceCommit, usedOlderKeys)
    }

    /** What the reader is told of [refusal]. The verdict stands by then: nothing read here, unverified, can turn it. */
    private fun reason(refusal: BundleRefusal, bundle: JsonObject, certificate: X509Certificate, identity: String, expectedDigest: String): ImageProvenance.Reason = when (refusal) {
        BundleRefusal.SIGNATURE_INVALID -> ImageProvenance.Reason.SignatureInvalid
        BundleRefusal.CERTIFICATE_UNTRUSTED, BundleRefusal.SCT_INVALID, BundleRefusal.TRUSTED_ROOT_INVALID -> ImageProvenance.Reason.CertificateChainInvalid(refusal.code)
        // the log did not sign this, or signed something else; a time the certificate was not valid at is said as that
        BundleRefusal.LOG_UNKNOWN, BundleRefusal.LOG_ENTRY_INVALID, BundleRefusal.INCLUSION_PROOF_INVALID, BundleRefusal.TIMESTAMP_INVALID ->
            if (isOutOfTime(bundle, certificate)) ImageProvenance.Reason.CertificateChainInvalid(refusal.code) else ImageProvenance.Reason.SignatureInvalid
        BundleRefusal.IDENTITY_MISMATCH, BundleRefusal.SOURCE_MISMATCH -> ImageProvenance.Reason.IdentityNotTrusted(identity)
        BundleRefusal.SUBJECT_MISMATCH -> digest(Statement(b64(bundle["dsseEnvelope"]["payload"].text)?.let { StrictJson.parse(it.decodeToString()) }), expectedDigest)
        BundleRefusal.BUNDLE_UNSUPPORTED ->
            if (isOutOfTime(bundle, certificate)) ImageProvenance.Reason.CertificateChainInvalid(refusal.code) else ImageProvenance.Reason.MalformedBundle(refusal.code)
        BundleRefusal.BUNDLE_INVALID, BundleRefusal.CERTIFICATE_INVALID, BundleRefusal.STATEMENT_INVALID -> ImageProvenance.Reason.MalformedBundle(refusal.code)
    }

    private fun digest(statement: Statement, expected: String): ImageProvenance.Reason =
        statement.subjectSha256?.let { ImageProvenance.Reason.DigestMismatch(expected, it) } ?: ImageProvenance.Reason.MalformedBundle("no subject digest in statement")

    /** Whether the log entry states a time [certificate] was not valid at. */
    private fun isOutOfTime(bundle: JsonObject, certificate: X509Certificate): Boolean {
        val stated = bundle["verificationMaterial"]["tlogEntries"].first["integratedTime"].text?.toLongOrNull() ?: return false
        return runCatching { certificate.checkValidity(Date(stated * 1000)) }.isFailure
    }

    /**
     * SLSA v1 provenance predicate (GitHub Artifact Attestations). Optional at
     * every level: a payload without it still verifies — the digest match is
     * the requirement; ref/commit are extra attested claims.
     */
    private class Statement(root: JsonElement?) {
        private val build = root["predicate"]["buildDefinition"]
        val subjectSha256: String? = root["subject"].first["digest"]["sha256"].text
        val workflowRef: String? = build["externalParameters"]["workflow"]["ref"].text
        val sourceCommit: String? = (build["resolvedDependencies"] as? JsonArray)?.firstNotNullOfOrNull { it["digest"]["gitCommit"].text }
    }

    companion object {
        private fun certificate(bundle: JsonObject): X509Certificate? = b64(bundle["verificationMaterial"]["certificate"]["rawBytes"].text)?.let { der ->
            runCatching { CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate }.getOrNull() }

        /** The first URI (GeneralName type 6) in the certificate's SubjectAltName extension — the workflow identity Fulcio signs. */
        internal fun subjectAltNameURI(certificate: X509Certificate): String? =
            runCatching { certificate.subjectAlternativeNames }.getOrNull()?.firstOrNull { (it[0] as? Int) == 6 }?.get(1) as? String

        private fun b64(s: String?): ByteArray? = s?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        private operator fun JsonElement?.get(name: String): JsonElement? = (this as? JsonObject)?.get(name)
        private val JsonElement?.first: JsonElement? get() = (this as? JsonArray)?.firstOrNull()
        private val JsonElement?.text: String? get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
