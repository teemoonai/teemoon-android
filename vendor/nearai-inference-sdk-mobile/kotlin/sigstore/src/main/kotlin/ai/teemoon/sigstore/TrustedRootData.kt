package ai.teemoon.sigstore

import ai.teemoon.sigstore.shared.Hex
import ai.teemoon.sigstore.shared.JsonValue
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

internal class TrustedRootData private constructor(
    val authorities: List<Authority>,
    val logs: Map<String, Log>,
    val ctLogs: Map<String, Log>,
    val timestampAuthorities: List<TimestampAuthority>,
    val skipped: List<TrustedRoot.SkippedEntry>,
) {
    val isUsable: Boolean get() = authorities.isNotEmpty() && listOf(logs, ctLogs).all { list -> list.values.any { it.key != null } }

    class Authority(val root: Certificate, val intermediates: List<Certificate>, val start: Long?, val end: Long?)

    class TimestampAuthority(val chain: List<Certificate>, val start: Long?, val end: Long?) {
        val leaf: Certificate get() = chain.first()
    }

    sealed interface LogKey {
        fun verifies(signature: ByteArray, message: ByteArray): Boolean

        class EcdsaKey(val key: Ecdsa.PublicKey) : LogKey {
            override fun verifies(signature: ByteArray, message: ByteArray): Boolean = Ecdsa.verify(key, message, signature)
        }

        class Ed25519Key(val raw: ByteArray) : LogKey {
            override fun verifies(signature: ByteArray, message: ByteArray): Boolean {
                val key = try {
                    Ed25519PublicKeyParameters(raw)
                } catch (e: IllegalArgumentException) {
                    return false
                }
                val signer = Ed25519Signer()
                signer.init(false, key)
                signer.update(message, 0, message.size)
                return signer.verifySignature(signature)
            }
        }
    }

    class Log(val key: LogKey?, val spki: ByteArray, val baseUrl: String, val start: Long, val end: Long?)

    companion object {
        const val MEDIA_TYPE = "application/vnd.dev.sigstore.trustedroot+json;version=0.1"
        const val MAX_BYTES = 1 shl 20

        private const val ED25519_HEAD = "302a300506032b6570032100"

        private fun period(value: JsonValue?): Pair<Long?, Long?>? {
            if (value == null) return null to null
            val fields = StrictJson.members(value, "start", "end") ?: return null
            val start = fields["start"]?.let { Rfc3339.nanoseconds(StrictJson.string(it) ?: return null) ?: return null }
            val end = fields["end"]?.let { Rfc3339.nanoseconds(StrictJson.string(it) ?: return null) ?: return null }
            return start to end
        }

        private fun logs(value: JsonValue?, kind: TrustedRoot.SkippedEntry.Kind, skipped: MutableList<TrustedRoot.SkippedEntry>): Map<String, Log>? {
            val out = LinkedHashMap<String, Log>()
            for (item in (value as? JsonValue.Arr)?.items ?: return if (value == null) out else null) {
                val fields = StrictJson.members(item, "baseUrl", "hashAlgorithm", "publicKey", "logId", "checkpointKeyId", "operator") ?: return null
                if (StrictJson.string(fields["hashAlgorithm"]) != "SHA2_256") return null
                val id = StrictJson.bytes(StrictJson.members(fields["logId"], "keyId")?.get("keyId")) ?: return null
                val key = StrictJson.members(fields["publicKey"], "rawBytes", "keyDetails", "validFor") ?: return null
                val raw = StrictJson.bytes(key["rawBytes"]) ?: return null
                val details = StrictJson.string(key["keyDetails"]) ?: return null
                val (start, end) = period(key["validFor"] ?: return null) ?: return null
                if (start == null) return null
                val usable = when (details) {
                    "PKIX_ECDSA_P256_SHA_256" -> LogKey.EcdsaKey(Ecdsa.publicKey(raw)?.takeIf { it.curve == Ecdsa.Curve.P256 } ?: return null)
                    "PKIX_ED25519" -> LogKey.Ed25519Key(raw.takeIf { it.size == 44 && Hex.encode(it).startsWith(ED25519_HEAD) }?.copyOfRange(12, 44) ?: return null)
                    else -> null
                }
                val url = StrictJson.string(fields["baseUrl"]) ?: ""
                if (usable == null) skipped.add(TrustedRoot.SkippedEntry.of(kind, url))
                out[Hex.encode(id)] = Log(usable, raw, url, start, end)
            }
            return out
        }

        fun parse(json: ByteArray): TrustedRootData? {
            if (json.size > MAX_BYTES) return null
            val top = StrictJson.members(
                StrictJson.parse(json), "mediaType", "tlogs", "certificateAuthorities", "ctlogs", "timestampAuthorities",
            ) ?: return null
            if (StrictJson.string(top["mediaType"]) != MEDIA_TYPE) return null
            val skipped = ArrayList<TrustedRoot.SkippedEntry>()
            val authorities = authorities(top["certificateAuthorities"], TrustedRoot.SkippedEntry.Kind.CERTIFICATE_AUTHORITY, 1, skipped) { chain, start, end ->
                Authority(chain.last(), chain.dropLast(1), start, end)
            } ?: return null
            val logs = logs(top["tlogs"], TrustedRoot.SkippedEntry.Kind.LOG, skipped) ?: return null
            val ctLogs = logs(top["ctlogs"], TrustedRoot.SkippedEntry.Kind.CERTIFICATE_TRANSPARENCY_LOG, skipped) ?: return null
            val timestampAuthorities = authorities(top["timestampAuthorities"], TrustedRoot.SkippedEntry.Kind.TIMESTAMP_AUTHORITY, 2, skipped, ::TimestampAuthority) ?: return null
            return TrustedRootData(authorities, logs, ctLogs, timestampAuthorities, skipped)
        }

        private fun <T> authorities(
            value: JsonValue?, kind: TrustedRoot.SkippedEntry.Kind, atLeast: Int, skipped: MutableList<TrustedRoot.SkippedEntry>, make: (chain: List<Certificate>, start: Long?, end: Long?) -> T,
        ): List<T>? {
            val out = ArrayList<T>()
            for (item in (value as? JsonValue.Arr)?.items ?: return if (value == null) out else null) {
                val fields = StrictJson.members(item, "subject", "uri", "certChain", "validFor", "operator") ?: return null
                val chain = (StrictJson.members(fields["certChain"], "certificates")?.get("certificates") as? JsonValue.Arr)?.items ?: return null
                if (chain.isEmpty()) return null
                val ders = chain.map { StrictJson.bytes(StrictJson.members(it, "rawBytes")?.get("rawBytes")) ?: return null }
                val (start, end) = period(fields["validFor"]) ?: return null
                val certificates = ders.mapNotNull { Certificate.parse(it) }
                if (certificates.size == ders.size && certificates.size >= atLeast) {
                    out.add(make(certificates, start, end))
                } else {
                    skipped.add(TrustedRoot.SkippedEntry.of(kind, StrictJson.string(fields["uri"]) ?: ""))
                }
            }
            return out
        }
    }
}
