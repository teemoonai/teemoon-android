package ai.teemoon.sigstore

import ai.teemoon.sigstore.shared.Hex

/** Names exactly one signer and one token issuer. There are no patterns. */
public class VerificationPolicy private constructor(
    @get:JvmSynthetic internal val rule: Rule,
    @get:JvmSynthetic internal val issuer: String,
) {
    public constructor(identity: String, issuer: String) : this(Rule.Identity(identity), issuer)

    override fun toString(): String = "VerificationPolicy($rule, $issuer)"

    internal sealed interface Rule {
        class Identity(val identity: String) : Rule {
            override fun toString() = identity
        }

        class GitHubWorkflow(val repository: String, val workflow: String, val ref: String?, val commit: String?, val signerIdentity: String?) : Rule {
            override fun toString() = "$repository/$workflow"

            fun signer(names: List<String>): String =
                names.firstOrNull { if (signerIdentity != null) it == signerIdentity else it.startsWith("https://github.com/$repository/$workflow@refs/") }
                    ?: throw BundleRefusedException(BundleRefusal.IDENTITY_MISMATCH)

            fun isRun(source: VerifiedBundle.Source?, identity: String): Boolean =
                source != null && source.repository == "https://github.com/$repository" && (ref == null || ref == source.ref) &&
                    (commit == null || Hex.foldAscii(commit) == source.commit) &&
                    (signerIdentity != null || identity == "https://github.com/$repository/$workflow@${source.ref}")
        }
    }

    public companion object {
        public const val GITHUB_ACTIONS_ISSUER: String = "https://token.actions.githubusercontent.com"

        /** Pass `signerIdentity` for a reusable workflow, and prefer `ref` or `commit` to exclude old builds. */
        @JvmStatic
        @JvmOverloads
        public fun gitHubWorkflow(
            repository: String,
            workflow: String,
            ref: String? = null,
            commit: String? = null,
            signerIdentity: String? = null,
            issuer: String = GITHUB_ACTIONS_ISSUER,
        ): VerificationPolicy = VerificationPolicy(Rule.GitHubWorkflow(repository, workflow, ref, commit, signerIdentity), issuer)
    }
}
