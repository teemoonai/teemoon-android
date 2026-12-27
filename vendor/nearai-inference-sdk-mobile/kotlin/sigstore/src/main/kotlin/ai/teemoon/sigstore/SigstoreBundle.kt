package ai.teemoon.sigstore

/** A parsed bundle, unverified. */
public class SigstoreBundle private constructor(@get:JvmSynthetic internal val parsed: BundleVerifier.Parsed) {
    override fun toString(): String = "SigstoreBundle(not verified)"

    public companion object {
        @JvmStatic
        @Throws(BundleRefusedException::class)
        public fun fromJson(json: ByteArray): SigstoreBundle = SigstoreBundle(BundleVerifier.parse(json))
    }
}
