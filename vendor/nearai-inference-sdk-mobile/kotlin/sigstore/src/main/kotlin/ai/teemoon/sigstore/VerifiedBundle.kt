package ai.teemoon.sigstore

import ai.teemoon.sigstore.shared.Hex

/** What a verified bundle says. Only `Verifier` makes one. */
public class VerifiedBundle private constructor(
    public val certificateIdentity: String,
    public val issuer: String,
    /** The run the certificate was issued to. Not checked unless the policy is a GitHub workflow. */
    public val source: Source?,
    public val content: Content,
) {
    override fun toString(): String = "VerifiedBundle($certificateIdentity, $source, $content)"

    public sealed interface Content {
        /** The signed statement. Its claims are the caller's to judge. */
        public class Statement private constructor(
            public val json: String,
        ) : Content {
            override fun toString(): String = "Statement(${json.length} characters)"

            internal companion object {
                @JvmSynthetic
                internal fun of(json: String) = Statement(json)
            }
        }

        public object ArtifactSignature : Content {
            override fun toString(): String = "ArtifactSignature"
        }
    }

    public class Source private constructor(
        public val repository: String,
        public val ref: String,
        public val commit: String,
    ) {
        override fun toString(): String = "Source($repository, $ref, $commit)"

        internal companion object {
            @JvmSynthetic
            internal fun of(repository: String?, ref: String?, commit: String?): Source? {
                if (repository == null || ref == null || !ref.startsWith("refs/") || commit == null) return null
                if (commit.length != 40 || Hex.decodePlain(commit) == null) return null
                return Source(repository, ref, Hex.foldAscii(commit))
            }
        }
    }

    internal companion object {
        @JvmSynthetic
        internal fun of(certificateIdentity: String, issuer: String, source: Source?, content: Content) = VerifiedBundle(certificateIdentity, issuer, source, content)
    }
}
