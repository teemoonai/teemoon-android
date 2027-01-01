package ai.teemoon.confidential

import java.time.Instant

/** Shared builders for the attestation suites — the Swift test helpers, once. */
internal object AttestationFixtures {
    /** A verification result with a chosen report_data (all else zeroed). */
    fun verification(reportData: ByteArray, mrConfigId: ByteArray = ByteArray(48), signatureValid: Boolean = true, certChainValid: Boolean = true, certChainError: String? = null) =
        TdxVerificationResult(TdxMeasurements.stub(reportData, mrConfigId), signatureValid, certChainValid, certChainError)

    /**
     * Clones a record with selected overrides, keeping only the sixteen fields
     * the Swift helper passes — the optional vars reset to their defaults, as
     * on iOS. [fetchedAt] defaults to now so timestampText hits "just now".
     */
    fun clone(base: AttestationRecord, modelQuoteVerification: TdxVerificationResult? = base.modelQuoteVerification, fetchedAt: Instant = Instant.now()) =
        AttestationRecord(
            composeHash = base.composeHash, mrtd = base.mrtd, osImageHash = base.osImageHash,
            intelQuote = base.intelQuote, composeManifest = base.composeManifest, gpuArch = base.gpuArch,
            gpuNodeComposeHash = base.gpuNodeComposeHash, modelFileHash = base.modelFileHash,
            signingAddress = base.signingAddress, gpuSigningAddress = base.gpuSigningAddress,
            sealedKey = base.modelEd25519PubKey?.let(NearSealedKey::today), quoteVerification = base.quoteVerification,
            gpuQuoteVerification = base.gpuQuoteVerification, modelQuoteVerification = modelQuoteVerification,
            fetchedAt = fetchedAt, providerID = base.providerID,
            // iOS: the gateway's TLS evidence decides which report_data layout binds the signer; a clone that dropped it
            // would read the preview's bound gateway as a signer bound to nothing
            gatewayTLS = base.gatewayTLS,
        )

    /** The preview record's model with its near.ai tier known (own fleet), as a session that loaded the tier list has it. */
    fun knownTier() = ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(
        (AttestationRecord.preview.model ?: ai.teemoon.providers.Provider.nearAI.model) to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN))

    fun ref(image: String, digestByte: Char = 'a') = ImageRef(image = image, digest = digestByte.toString().repeat(64))
    fun fetchFailed(detail: String = "HTTP 404") = ImageProvenance.Unverified(ImageProvenance.Reason.FetchFailed(detail))
}
