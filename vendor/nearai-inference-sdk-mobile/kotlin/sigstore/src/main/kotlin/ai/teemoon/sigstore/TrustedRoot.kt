package ai.teemoon.sigstore

/** The certificate authorities and logs a verification trusts. */
public class TrustedRoot private constructor(@get:JvmSynthetic internal val data: TrustedRootData) {
    /** Entries this package cannot read. A bundle that needs one is refused. */
    public val skippedEntries: List<SkippedEntry> get() = java.util.Collections.unmodifiableList(data.skipped)

    public class SkippedEntry private constructor(
        public val kind: Kind,
        public val url: String,
    ) {
        public enum class Kind(
            public val code: String,
        ) {
            CERTIFICATE_AUTHORITY("certificate_authority"),
            LOG("log"),
            CERTIFICATE_TRANSPARENCY_LOG("certificate_transparency_log"),
            TIMESTAMP_AUTHORITY("timestamp_authority"),
        }

        override fun equals(other: Any?): Boolean = other is SkippedEntry && other.kind == kind && other.url == url
        override fun hashCode(): Int = 31 * kind.hashCode() + url.hashCode()
        override fun toString(): String = "${kind.code} $url"

        internal companion object {
            @JvmSynthetic
            internal fun of(kind: Kind, url: String) = SkippedEntry(kind, url)
        }
    }

    override fun toString(): String = "TrustedRoot(${data.authorities.size} authorities, ${data.logs.size} logs)"

    public companion object {
        /** Goes stale. TrustedRootKeeper uses it until it has a newer one. */
        @JvmStatic
        public val builtInJson: ByteArray get() = BuiltInRoot.json

        @JvmStatic
        @Throws(BundleRefusedException::class)
        public fun fromJson(json: ByteArray): TrustedRoot =
            TrustedRoot(TrustedRootData.parse(json) ?: throw BundleRefusedException(BundleRefusal.TRUSTED_ROOT_INVALID))
    }
}
