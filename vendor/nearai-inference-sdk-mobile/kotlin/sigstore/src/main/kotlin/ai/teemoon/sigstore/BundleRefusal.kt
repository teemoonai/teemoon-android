package ai.teemoon.sigstore

/** Why a bundle or a trusted root was refused. */
public enum class BundleRefusal(
    public val code: String,
) {
    BUNDLE_INVALID("bundle_invalid"),

    /** Another Sigstore verifier may accept this shape. */
    BUNDLE_UNSUPPORTED("bundle_unsupported"),

    CERTIFICATE_INVALID("certificate_invalid"),

    CERTIFICATE_UNTRUSTED("certificate_untrusted"),

    IDENTITY_MISMATCH("identity_mismatch"),

    LOG_UNKNOWN("log_unknown"),

    LOG_ENTRY_INVALID("log_entry_invalid"),

    INCLUSION_PROOF_INVALID("inclusion_proof_invalid"),

    TIMESTAMP_INVALID("timestamp_invalid"),

    SCT_INVALID("sct_invalid"),

    SIGNATURE_INVALID("signature_invalid"),

    STATEMENT_INVALID("statement_invalid"),

    SUBJECT_MISMATCH("subject_mismatch"),

    SOURCE_MISMATCH("source_mismatch"),

    TRUSTED_ROOT_INVALID("trusted_root_invalid"),
}

public class BundleRefusedException(public val refusal: BundleRefusal) : Exception(refusal.code)
