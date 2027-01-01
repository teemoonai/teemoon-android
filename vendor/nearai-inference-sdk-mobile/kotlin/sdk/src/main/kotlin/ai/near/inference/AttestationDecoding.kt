// Ported from nearai/inference-sdk go/api.go, decodeAttestation (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Hex
import ai.near.inference.json.GoJson
import ai.near.inference.json.GoStruct
import ai.near.inference.json.RawJson
import ai.near.inference.json.Utf8

internal object AttestationDecoding {
    fun invalid(cause: Throwable? = null): NearAIException = NearAIException(ErrorCode.API_INVALID_RESPONSE, cause = cause)

    fun mismatch(): NearAIException = invalid(GoStruct.Mismatch())

    fun hexSize(text: String, size: Int): ByteArray? = Hex.decode(text)?.takeIf { it.size == size }

    class Signing(val algorithm: SigningAlgorithm, val address: ByteArray)

    fun signingBytes(algo: String, address: String): Signing? {
        val algorithm = SigningAlgorithm.fromWireName(algo) ?: return null
        val bytes = hexSize(address, addressSize(algorithm)) ?: return null
        return Signing(algorithm, bytes)
    }

    private fun addressSize(algorithm: SigningAlgorithm): Int = when (algorithm) {
        SigningAlgorithm.ED25519 -> 32
        SigningAlgorithm.ECDSA -> 20
        SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87 -> 64
    }

    private class Manager {
        var actions: List<ComposeManagerAction>? = null
        var actionsHash = ""
        var nonce = ""
        var quote = ""
        var eventLog: RawJson? = null
        var reportData = ""

        fun decode(raw: RawJson): Boolean = GoStruct.decode(raw, FIELDS) { field, value ->
            when (field) {
                "actions" -> actions(value)
                "actions_hash" -> GoStruct.string(value) { actionsHash = it }
                "nonce" -> GoStruct.string(value) { nonce = it }
                "quote" -> GoStruct.string(value) { quote = it }
                "event_log" -> true.also { eventLog = value }
                else -> GoStruct.string(value) { reportData = it }
            }
        }

        private fun actions(value: RawJson): Boolean {
            if (value.isNull) {
                actions = null
                return true
            }
            val elements = value.elements() ?: return false
            actions = elements.map { ComposeManagerAction.decode(it) ?: return false }
            return true
        }

        companion object {
            val FIELDS = listOf("actions", "actions_hash", "nonce", "quote", "event_log", "report_data")
        }
    }

    private val REPORT_FIELDS = listOf(
        "request_nonce", "signing_algo", "signing_address", "dstack_attestation", "intel_quote", "event_log", "info",
        "compose_manager_attestation", "report_data", "signing_public_key", "nvidia_payload", "tls_cert_fingerprint", "model_name", "key_mode",
        "encryption_public_key",
    )
    private val INFO_FIELDS = listOf("vm_config", "tcb_info", "instance_id")
    private val TCB_FIELDS = listOf("app_compose")

    private val NO_EVENTS = checkNotNull(GoJson.read("[]".toByteArray(Charsets.US_ASCII)))

    fun decode(data: RawJson?, model: Boolean): AttestationReport {
        var nonce = ""
        var algo = ""
        var address = ""
        var quote = ""
        var report = ""
        var publicKey = ""
        var fingerprint = ""
        var modelName = ""
        var keyMode = ""
        var encryptionKey = ""
        var dstackRaw: RawJson? = null
        var eventLog: RawJson? = null
        var tcbRaw: RawJson? = null
        var vmConfigRaw: RawJson? = null
        var instanceId = ""
        var gpu: String? = null
        var manager: Manager? = null
        val read = GoStruct.decode(data, REPORT_FIELDS) { field, value ->
            when (field) {
                "request_nonce" -> GoStruct.string(value) { nonce = it }
                "signing_algo" -> GoStruct.string(value) { algo = it }
                "signing_address" -> GoStruct.string(value) { address = it }
                "dstack_attestation" -> true.also { dstackRaw = value }
                "intel_quote" -> GoStruct.string(value) { quote = it }
                "event_log" -> true.also { eventLog = value }
                "info" -> GoStruct.decode(value, INFO_FIELDS) { inner, innerValue ->
                    when (inner) {
                        "vm_config" -> !innerValue.holdsNumberOutsideFloat64 && true.also { vmConfigRaw = innerValue }
                        "tcb_info" -> true.also { tcbRaw = innerValue }
                        else -> GoStruct.string(innerValue) { instanceId = it }
                    }
                }
                "compose_manager_attestation" ->
                    if (value.isNull) {
                        manager = null
                        true
                    } else {
                        val current = manager ?: Manager()
                        manager = current
                        current.decode(value)
                    }
                "report_data" -> GoStruct.string(value) { report = it }
                "signing_public_key" -> GoStruct.string(value) { publicKey = it }
                "nvidia_payload" -> GoStruct.optionalString(value) { gpu = it }
                "tls_cert_fingerprint" -> GoStruct.string(value) { fingerprint = it }
                "model_name" -> GoStruct.string(value) { modelName = it }
                "encryption_public_key" -> GoStruct.string(value) { encryptionKey = it }
                else -> GoStruct.string(value) { keyMode = it }
            }
        }
        if (!read) throw mismatch()
        val evidence = manager
        if (evidence != null &&
            (evidence.actions == null || evidence.nonce.isEmpty() || evidence.quote.isEmpty() || evidence.eventLog == null || evidence.actionsHash.isEmpty())
        ) {
            throw invalid()
        }
        val given = tcbRaw?.takeUnless { it.isNull }
        val text = given?.string
        val tcb = if (text != null) GoJson.read(Utf8.encode(text)) else given
        var compose: String? = null
        if (!GoStruct.decode(tcb, TCB_FIELDS) { _, value -> GoStruct.optionalString(value) { compose = it } }) throw mismatch()
        val appCompose = compose ?: throw invalid()
        val vmConfig = vmConfigRaw?.string ?: ""
        var dstack = ""
        val envelope = dstackRaw
        if (model && envelope != null) {
            dstack = envelope.string?.takeIf { it.isNotEmpty() } ?: throw invalid()
            if (eventLog == null) eventLog = NO_EVENTS
        } else if (quote.isEmpty() || eventLog == null) {
            throw invalid()
        }
        if (hexSize(nonce, 32) == null) throw invalid()
        val signing = signingBytes(algo, address) ?: throw invalid()
        return AttestationReport(
            vmConfig = vmConfig,
            composeManagerAttestation = evidence?.let {
                ComposeManagerAttestation(it.actions, it.actionsHash, it.nonce, it.quote, it.eventLog?.let(EventLog::of), it.reportData)
            },
            nonce = nonce, signer = SigningIdentity(signing.algorithm, address), dstackAttestation = dstack, intelQuote = quote,
            eventLog = eventLog?.let(EventLog::of), appCompose = appCompose, reportedQuoteData = report, signingPublicKey = publicKey,
            nvidiaPayload = gpu, spkiFingerprint = fingerprint, modelName = modelName, keyMode = keyMode, instanceId = instanceId,
            encryptionPublicKey = encryptionKey,
        )
    }

    class OhttpFields {
        var algo = ""
        var key = ""
        var config = ""
        var signature = ""

        val attestation: OhttpAttestation get() = OhttpAttestation(SigningAlgorithm.fromWireName(algo), key, config, signature)
    }

    private val OHTTP_FIELDS = listOf("signing_algo", "signing_key", "key_config", "signature")

    fun ohttp(raw: RawJson, current: OhttpFields?): OhttpFields? {
        if (raw.isNull) return null
        val fields = current ?: OhttpFields()
        val read = GoStruct.decode(raw, OHTTP_FIELDS) { field, value ->
            when (field) {
                "signing_algo" -> GoStruct.string(value) { fields.algo = it }
                "signing_key" -> GoStruct.string(value) { fields.key = it }
                "key_config" -> GoStruct.string(value) { fields.config = it }
                else -> GoStruct.string(value) { fields.signature = it }
            }
        }
        if (!read) throw mismatch()
        return fields
    }
}
