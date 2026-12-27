package ai.teemoon.sigstore

import ai.teemoon.sigstore.shared.Bytes
import ai.teemoon.sigstore.shared.Utf8

/** Verifies bundles offline against one trusted root. */
public class Verifier @JvmOverloads constructor(
    public val trustedRoot: TrustedRoot,
    /** Refuses bundles that only a timestamp authority dates. */
    public val requiresLogTime: Boolean = false,
) {
    @Throws(BundleRefusedException::class)
    public fun verifyArtifact(bundle: SigstoreBundle, artifact: ByteArray, policy: VerificationPolicy): VerifiedBundle = verifyDigest(bundle, Bytes.sha256(artifact), policy)

    @Throws(BundleRefusedException::class)
    public fun verifyDigest(bundle: SigstoreBundle, sha256Digest: ByteArray, policy: VerificationPolicy): VerifiedBundle {
        val digest = sha256Digest.copyOf()
        if (digest.size != 32) throw BundleRefusedException(BundleRefusal.SUBJECT_MISMATCH)
        val parsed = bundle.parsed
        if (requiresLogTime && parsed.entry.signedEntryTimestamp == null) throw BundleRefusedException(BundleRefusal.BUNDLE_UNSUPPORTED)
        val certificate = parsed.certificate
        val rule = policy.rule
        val identity = when (rule) {
            is VerificationPolicy.Rule.Identity -> rule.identity
            is VerificationPolicy.Rule.GitHubWorkflow -> rule.signer(certificate.uris.orEmpty())
        }
        BundleVerifier.verify(parsed, trustedRoot.data, digest, identity, policy.issuer)
        val source = VerifiedBundle.Source.of(
            Fulcio.claim(certificate, 12, 5, "https://github.com/"), Fulcio.claim(certificate, 14, 6, ""), Fulcio.claim(certificate, 13, 3, ""),
        )
        if (rule is VerificationPolicy.Rule.GitHubWorkflow && !rule.isRun(source, identity)) throw BundleRefusedException(BundleRefusal.SOURCE_MISMATCH)
        val content = when (val signed = parsed.signed) {
            is BundleVerifier.Signed.Statement -> VerifiedBundle.Content.Statement.of(Utf8.decode(signed.payload) ?: throw BundleRefusedException(BundleRefusal.STATEMENT_INVALID))
            is BundleVerifier.Signed.Artifact -> VerifiedBundle.Content.ArtifactSignature
        }
        return VerifiedBundle.of(identity, policy.issuer, source, content)
    }
}
