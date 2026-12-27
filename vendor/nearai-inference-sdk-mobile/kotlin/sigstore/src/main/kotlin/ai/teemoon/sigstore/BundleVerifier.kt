package ai.teemoon.sigstore

import ai.teemoon.sigstore.shared.Bytes
import ai.teemoon.sigstore.shared.Hex
import ai.teemoon.sigstore.shared.JsonValue
import ai.teemoon.sigstore.shared.Utf8

internal object BundleVerifier {
    const val MAX_BUNDLE_BYTES = 1 shl 20
    private const val MAX_SUBJECTS = 1024
    private const val MAX_SUBJECT_DIGESTS = 32
    private const val MAX_PROOF_HASHES = 64
    private val MEDIA_TYPES = setOf("application/vnd.dev.sigstore.bundle.v0.3+json", "application/vnd.dev.sigstore.bundle+json;version=0.3")
    const val IN_TOTO = "application/vnd.in-toto+json"

    class Parsed(
        val certificate: Certificate,
        val signed: Signed,
        val signature: ByteArray,
        val entry: Entry,
        val timestamp: ByteArray?,
        val statedTime: Long?,
    )

    sealed interface Signed {
        class Statement(val payload: ByteArray) : Signed

        class Artifact(val sha256: ByteArray) : Signed
    }

    class Entry(
        val logIndex: Long,
        val logId: ByteArray,
        val integratedTime: Long,
        val signedEntryTimestamp: ByteArray?,
        val isV2: Boolean,
        val proofIndex: Long,
        val rootHash: ByteArray,
        val treeSize: Long,
        val hashes: List<ByteArray>,
        val checkpoint: String,
        val body: ByteArray,
    )

    private fun refuse(reason: BundleRefusal): Nothing = throw BundleRefusedException(reason)

    fun parse(json: ByteArray): Parsed {
        if (json.size > MAX_BUNDLE_BYTES) refuse(BundleRefusal.BUNDLE_INVALID)
        val top = (StrictJson.parse(json) as? JsonValue.Obj)?.fields ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val mediaType = StrictJson.string(top["mediaType"]) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        if (mediaType !in MEDIA_TYPES) refuse(BundleRefusal.BUNDLE_UNSUPPORTED)
        val isArtifact = "messageSignature" in top
        if (top.keys.any { it != "mediaType" && it != "verificationMaterial" && it != "dsseEnvelope" && it != "messageSignature" }) refuse(BundleRefusal.BUNDLE_INVALID)
        if (isArtifact && "dsseEnvelope" in top) refuse(BundleRefusal.BUNDLE_INVALID)

        val material = (top["verificationMaterial"] as? JsonValue.Obj)?.fields ?: refuse(BundleRefusal.BUNDLE_INVALID)
        if ("publicKey" in material || "x509CertificateChain" in material) refuse(BundleRefusal.BUNDLE_UNSUPPORTED)
        var stamps: List<JsonValue> = emptyList()
        material["timestampVerificationData"]?.let { data ->
            val fields = StrictJson.members(data, "rfc3161Timestamps") ?: refuse(BundleRefusal.BUNDLE_INVALID)
            fields["rfc3161Timestamps"]?.let { stamps = (it as? JsonValue.Arr)?.items ?: refuse(BundleRefusal.BUNDLE_UNSUPPORTED) }
            if (stamps.size > 1) refuse(BundleRefusal.BUNDLE_UNSUPPORTED)
        }
        if (material.keys.any { it != "certificate" && it != "tlogEntries" && it != "timestampVerificationData" }) refuse(BundleRefusal.BUNDLE_INVALID)
        val der = StrictJson.bytes(StrictJson.members(material["certificate"], "rawBytes")?.get("rawBytes")) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val entries = (material["tlogEntries"] as? JsonValue.Arr)?.items ?: refuse(BundleRefusal.BUNDLE_INVALID)
        if (entries.size != 1) refuse(if (entries.isEmpty()) BundleRefusal.LOG_ENTRY_INVALID else BundleRefusal.BUNDLE_UNSUPPORTED)
        val timestamp = stamps.firstOrNull()?.let {
            StrictJson.bytes(StrictJson.members(it, "signedTimestamp")?.get("signedTimestamp")) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        }

        if (isArtifact) return signedArtifact(top["messageSignature"], timestamp, der, entries[0])

        val envelope = StrictJson.members(top["dsseEnvelope"], "payload", "payloadType", "signatures") ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val payload = StrictJson.bytes(envelope["payload"]) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        if (StrictJson.string(envelope["payloadType"]) != IN_TOTO) refuse(BundleRefusal.STATEMENT_INVALID)
        val signatures = (envelope["signatures"] as? JsonValue.Arr)?.items ?: refuse(BundleRefusal.BUNDLE_INVALID)
        if (signatures.size != 1) refuse(BundleRefusal.SIGNATURE_INVALID)
        val signature = StrictJson.members(signatures[0], "sig", "keyid") ?: refuse(BundleRefusal.BUNDLE_INVALID)
        if (signature["keyid"] != null && signature["keyid"] !is JsonValue.Str) refuse(BundleRefusal.BUNDLE_INVALID)
        val sig = StrictJson.bytes(signature["sig"]) ?: refuse(BundleRefusal.BUNDLE_INVALID)

        val certificate = Certificate.parse(der) ?: refuse(BundleRefusal.CERTIFICATE_INVALID)
        val entry = entry(entries[0], "dsse", timestamp != null)
        if (entry.signedEntryTimestamp != null && timestamp != null) refuse(BundleRefusal.BUNDLE_UNSUPPORTED)
        return Parsed(certificate, Signed.Statement(payload), sig, entry, timestamp, null)
    }

    private fun signedArtifact(value: JsonValue?, timestamp: ByteArray?, der: ByteArray, logged: JsonValue): Parsed {
        val message = StrictJson.members(value, "messageDigest", "signature") ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val sig = StrictJson.bytes(message["signature"]) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val named = StrictJson.members(message["messageDigest"], "algorithm", "digest") ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val digest = StrictJson.bytes(named["digest"]) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        if (StrictJson.string(named["algorithm"]) != "SHA2_256") refuse(BundleRefusal.BUNDLE_UNSUPPORTED)
        val certificate = Certificate.parse(der) ?: refuse(BundleRefusal.CERTIFICATE_INVALID)
        val entry = entry(logged, "hashedrekord", timestamp != null)
        val statedTime = timestamp?.takeIf { entry.signedEntryTimestamp != null }?.let { TimestampResponse.parse(it)?.statedTime ?: refuse(BundleRefusal.BUNDLE_UNSUPPORTED) }
        return Parsed(certificate, Signed.Artifact(digest), sig, entry, timestamp, statedTime)
    }

    private fun entry(value: JsonValue, wanted: String, hasTimestamp: Boolean): Entry {
        val fields = StrictJson.members(
            value, "logIndex", "logId", "kindVersion", "integratedTime", "inclusionPromise", "inclusionProof", "canonicalizedBody",
        ) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val kind = StrictJson.members(fields["kindVersion"], "kind", "version") ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val kindName = StrictJson.string(kind["kind"]) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val kindVersion = StrictJson.string(kind["version"]) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val isV2 = kindName == "hashedrekord" && kindVersion == "0.0.2"
        if (!isV2 && (kindName != wanted || kindVersion != "0.0.1")) refuse(BundleRefusal.BUNDLE_UNSUPPORTED)
        val logId = StrictJson.bytes(StrictJson.members(fields["logId"], "keyId")?.get("keyId")) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val body = StrictJson.bytes(fields["canonicalizedBody"]) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val logIndex = StrictJson.int64(fields["logIndex"]) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val set = fields["inclusionPromise"]?.let {
            StrictJson.bytes(StrictJson.members(it, "signedEntryTimestamp")?.get("signedEntryTimestamp")) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        }
        val integratedTime = fields["integratedTime"]?.let { StrictJson.int64(it) ?: refuse(BundleRefusal.BUNDLE_INVALID) } ?: 0L
        if (!(if (set != null) set.isNotEmpty() && integratedTime != 0L && !isV2 else hasTimestamp)) refuse(BundleRefusal.BUNDLE_UNSUPPORTED)
        val proof = StrictJson.members(
            fields["inclusionProof"] ?: refuse(BundleRefusal.BUNDLE_INVALID), "logIndex", "rootHash", "treeSize", "hashes", "checkpoint",
        ) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        val hashes = ((proof["hashes"] ?: JsonValue.Arr(ArrayList())) as? JsonValue.Arr)?.items?.map { StrictJson.bytes(it) ?: refuse(BundleRefusal.BUNDLE_INVALID) }
            ?: refuse(BundleRefusal.BUNDLE_INVALID)
        if (hashes.size > MAX_PROOF_HASHES) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
        val checkpoint = StrictJson.string(StrictJson.members(proof["checkpoint"], "envelope")?.get("envelope")) ?: refuse(BundleRefusal.BUNDLE_INVALID)
        return Entry(
            logIndex, logId, integratedTime, set, isV2,
            StrictJson.int64(proof["logIndex"]) ?: refuse(BundleRefusal.BUNDLE_INVALID),
            StrictJson.bytes(proof["rootHash"]) ?: refuse(BundleRefusal.BUNDLE_INVALID),
            StrictJson.int64(proof["treeSize"]) ?: refuse(BundleRefusal.BUNDLE_INVALID),
            hashes, checkpoint, body,
        )
    }

    fun verify(parsed: Parsed, root: TrustedRootData, digest: ByteArray, identity: String, issuer: String) {
        val certificate = parsed.certificate
        val entry = parsed.entry
        if (certificate.key.curve != Ecdsa.Curve.P256) refuse(BundleRefusal.BUNDLE_UNSUPPORTED)

        val log = root.logs[Hex.encode(entry.logId)] ?: refuse(BundleRefusal.LOG_UNKNOWN)
        val logKey = log.key ?: refuse(BundleRefusal.BUNDLE_UNSUPPORTED)
        val time = if (entry.signedEntryTimestamp != null) {
            entry.integratedTime
        } else {
            val response = parsed.timestamp?.let(TimestampResponse::parse)
            root.timestampAuthorities.firstNotNullOfOrNull { response?.timeOf(parsed.signature, it) } ?: refuse(BundleRefusal.TIMESTAMP_INVALID)
        }
        if (time > Long.MAX_VALUE / 1_000_000_000L) refuse(BundleRefusal.LOG_ENTRY_INVALID)
        val timeNanos = time * 1_000_000_000L
        if (log.start > timeNanos || (log.end != null && log.end < timeNanos)) refuse(BundleRefusal.LOG_ENTRY_INVALID)
        if (entry.signedEntryTimestamp != null && !logKey.verifies(entry.signedEntryTimestamp, Rekor.signedEntryTimestampPayload(entry))) refuse(BundleRefusal.LOG_ENTRY_INVALID)
        Rekor.verifyInclusion(entry, log, logKey)
        if (entry.isV2) {
            if (!entry.body.contentEquals(Rekor.bodyV2(parsed.signed, parsed.signature, certificate.der))) refuse(BundleRefusal.LOG_ENTRY_INVALID)
        } else {
            Rekor.verifyBody(entry.body, parsed.signed, parsed.signature, certificate.der)
        }
        if (!certificate.isValidAt(time)) refuse(BundleRefusal.CERTIFICATE_UNTRUSTED)
        // A time the log did not sign decides nothing.
        if (entry.signedEntryTimestamp == null && entry.integratedTime != 0L && !certificate.isValidAt(entry.integratedTime)) refuse(BundleRefusal.CERTIFICATE_UNTRUSTED)

        // This time can only refuse: the certificate must be valid then too.
        val stated = parsed.statedTime
        if (stated != null && (stated > Long.MAX_VALUE / 1_000_000_000L || stated < Long.MIN_VALUE / 1_000_000_000L)) refuse(BundleRefusal.CERTIFICATE_UNTRUSTED)

        var chain: List<Certificate>? = null
        for (authority in root.authorities) {
            if (authority.start != null && timeNanos < authority.start) continue
            if (authority.end != null && timeNanos > authority.end) continue
            if (stated != null) {
                val statedNanos = stated * 1_000_000_000L
                if (authority.start != null && statedNanos < authority.start) continue
                if (authority.end != null && statedNanos > authority.end) continue
                Certificate.path(certificate, authority.intermediates, authority.root, stated) ?: continue
            }
            chain = Certificate.path(certificate, authority.intermediates, authority.root, time) ?: continue
            break
        }
        if (chain == null) refuse(BundleRefusal.CERTIFICATE_UNTRUSTED)

        Sct.verify(certificate, chain[1], root.ctLogs)

        when (val signed = parsed.signed) {
            is Signed.Statement -> {
                if (!Ecdsa.verify(certificate.key, pae(IN_TOTO, signed.payload), parsed.signature)) refuse(BundleRefusal.SIGNATURE_INVALID)

                val subjects = (statement(signed.payload).fields["subject"] as? JsonValue.Arr)?.items ?: emptyList()
                var matched = false
                for (subject in subjects) {
                    for ((algorithm, value) in ((subject as JsonValue.Obj).fields["digest"] as? JsonValue.Obj)?.fields ?: continue) {
                        val bytes = Hex.decodePlain((value as JsonValue.Str).value) ?: refuse(BundleRefusal.STATEMENT_INVALID)
                        if (algorithm == "sha256" && bytes.contentEquals(digest)) matched = true
                    }
                }
                if (!matched) refuse(BundleRefusal.SUBJECT_MISMATCH)
            }
            is Signed.Artifact -> {
                // The digest in the bundle is unverified until it is compared with the artifact's.
                if (!signed.sha256.contentEquals(digest)) refuse(BundleRefusal.SUBJECT_MISMATCH)
                if (!Ecdsa.verifyDigest(certificate.key, digest, parsed.signature)) refuse(BundleRefusal.SIGNATURE_INVALID)
            }
        }

        if (certificate.uris?.firstOrNull() != identity || !isPlainUri(identity)) refuse(BundleRefusal.IDENTITY_MISMATCH)
        if (Fulcio.issuer(certificate) != issuer || issuer.isEmpty()) refuse(BundleRefusal.IDENTITY_MISMATCH)
    }

    fun host(url: String): String? {
        if (!isPlainUri(url) || '@' in url) return null
        return url.substringAfter("://").takeWhile { it != '/' && it != ':' }.takeIf { it.isNotEmpty() && '+' !in it }
    }

    fun isPlainUri(uri: String): Boolean {
        val at = uri.indexOf("://")
        if (at < 1 || !uri.substring(0, at).all { it in 'a'..'z' } || at + 3 >= uri.length || uri[at + 3] == '/') return false
        return uri.substring(at + 3).all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "-._~/:@+" }
    }

    fun pae(type: String, payload: ByteArray): ByteArray {
        val typeBytes = Utf8.encode(type)
        return Bytes.concat(Utf8.encode("DSSEv1 ${typeBytes.size} "), typeBytes, Utf8.encode(" ${payload.size} "), payload)
    }

    fun statement(payload: ByteArray): JsonValue.Obj {
        val value = StrictJson.parse(payload) as? JsonValue.Obj ?: refuse(BundleRefusal.STATEMENT_INVALID)
        val top = StrictJson.members(value, "_type", "subject", "predicateType", "predicate") ?: refuse(BundleRefusal.STATEMENT_INVALID)
        for (name in listOf("_type", "predicateType")) if (top[name] != null && top[name] !is JsonValue.Str) refuse(BundleRefusal.STATEMENT_INVALID)
        if (top["predicate"] != null && top["predicate"] !is JsonValue.Obj) refuse(BundleRefusal.STATEMENT_INVALID)
        val subjects = when (val s = top["subject"]) {
            null -> emptyList()
            is JsonValue.Arr -> s.items
            else -> refuse(BundleRefusal.STATEMENT_INVALID)
        }
        if (subjects.size > MAX_SUBJECTS) refuse(BundleRefusal.STATEMENT_INVALID)
        for (subject in subjects) {
            val fields = StrictJson.members(subject, "name", "uri", "digest", "content", "downloadLocation", "mediaType", "annotations")
                ?: refuse(BundleRefusal.STATEMENT_INVALID)
            for (name in listOf("name", "uri", "content", "downloadLocation", "mediaType")) {
                if (fields[name] != null && fields[name] !is JsonValue.Str) refuse(BundleRefusal.STATEMENT_INVALID)
            }
            if (fields["annotations"] != null && fields["annotations"] !is JsonValue.Obj) refuse(BundleRefusal.STATEMENT_INVALID)
            val digests = when (val d = fields["digest"]) {
                null -> emptyMap()
                is JsonValue.Obj -> d.fields
                else -> refuse(BundleRefusal.STATEMENT_INVALID)
            }
            if (digests.size > MAX_SUBJECT_DIGESTS || digests.values.any { it !is JsonValue.Str }) refuse(BundleRefusal.STATEMENT_INVALID)
        }
        return value
    }
}

internal object Fulcio {
    private fun utf8String(value: ByteArray): String? = DerReader.single(value, 0x0c)?.content?.let(Utf8::decode)

    fun claim(certificate: Certificate, modern: Int, legacy: Int, legacyPrefix: String): String? {
        certificate.extension(Certificate.fulcio(modern))?.let { return utf8String(it) }
        certificate.extension(Certificate.fulcio(legacy))?.let { return Utf8.decode(it)?.let { text -> legacyPrefix + text } }
        return null
    }

    private val DER_STRING_EXTENSIONS = 8..22

    fun issuer(certificate: Certificate): String? {
        for (n in DER_STRING_EXTENSIONS) certificate.extension(Certificate.fulcio(n))?.let { if (utf8String(it) == null) return null }
        val legacy = certificate.extension(Certificate.fulcio(1))?.let { Utf8.decode(it) ?: return null }
        val modern = certificate.extension(Certificate.fulcio(8))?.let { utf8String(it) }
        if (legacy != null && modern != null && legacy != modern) return null
        return modern ?: legacy
    }
}

internal object Rekor {
    private fun refuse(reason: BundleRefusal): Nothing = throw BundleRefusedException(reason)

    fun signedEntryTimestampPayload(entry: BundleVerifier.Entry): ByteArray = Utf8.encode(
        "{\"body\":\"${Base64Std.encode(entry.body)}\",\"integratedTime\":${entry.integratedTime}," +
            "\"logID\":\"${Hex.encode(entry.logId)}\",\"logIndex\":${entry.logIndex}}",
    )

    fun verifyInclusion(entry: BundleVerifier.Entry, log: TrustedRootData.Log, key: TrustedRootData.LogKey) {
        if (entry.isV2 && entry.proofIndex != entry.logIndex) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
        val index = entry.proofIndex
        val size = entry.treeSize
        if (index >= size || entry.rootHash.size != 32 || entry.hashes.any { it.size != 32 }) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
        val inner = 64 - java.lang.Long.numberOfLeadingZeros(index xor (size - 1))
        val border = java.lang.Long.bitCount(index ushr inner)
        if (entry.hashes.size != inner + border) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
        var hash = Bytes.sha256(byteArrayOf(0), entry.body)
        for ((i, sibling) in entry.hashes.withIndex()) {
            hash = if (i < inner && (index ushr i) and 1L == 0L) Bytes.sha256(byteArrayOf(1), hash, sibling) else Bytes.sha256(byteArrayOf(1), sibling, hash)
        }
        if (!hash.contentEquals(entry.rootHash)) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)

        val text = entry.checkpoint
        val split = text.lastIndexOf("\n\n")
        if (split < 0 || !text.endsWith("\n")) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
        val note = text.substring(0, split + 1)
        val lines = note.split("\n")
        if (lines.size < 4) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
        val origin = lines[0]
        var host: String? = null
        if (entry.isV2) {
            host = BundleVerifier.host(log.baseUrl)
            if (host == null || origin != host || text.any { it < ' ' && it != '\n' }) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
        } else {
            val dash = origin.lastIndexOf(" - ")
            if (dash < 0 || dash + 3 >= origin.length || !origin.substring(dash + 3).all { it in '0'..'9' }) refuse(BundleRefusal.BUNDLE_UNSUPPORTED)
        }
        val noteSize = lines[1].takeIf { it.isNotEmpty() && it.length <= 18 && it.all { c -> c in '0'..'9' } }?.toLong() ?: refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
        val noteRoot = Base64Std.decode(lines[2]) ?: refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
        // The proof's tree size must match, not only its root.
        if (!noteRoot.contentEquals(entry.rootHash) || noteSize != size) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
        val signatureLines = text.substring(split + 2).dropLast(1).split("\n")
        if (signatureLines.size > MAX_CHECKPOINT_SIGNATURES) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
        val keyHint = Bytes.sha256(noteKey(key, log, host)).copyOfRange(0, 4)
        var isSigned = false
        for (line in signatureLines) {
            val parts = line.split(" ")
            if (parts.size != 3 || parts[0] != "\u2014" || parts[1].isEmpty()) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
            val blob = Base64Std.decode(parts[2]) ?: refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
            if (blob.size < 5) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
            val isHinted = blob.copyOfRange(0, 4).contentEquals(keyHint)
            if (host != null) {
                // Witnesses may sign too. Only the log's own signature counts.
                if (parts[1].any { it !in '!'..'~' || it == '+' }) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
                if (parts[1] != host || !isHinted) continue
            }
            if (!isHinted || !key.verifies(blob.copyOfRange(4, blob.size), Utf8.encode(note))) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
            isSigned = true
        }
        if (!isSigned) refuse(BundleRefusal.INCLUSION_PROOF_INVALID)
    }

    private const val MAX_CHECKPOINT_SIGNATURES = 100

    private fun noteKey(key: TrustedRootData.LogKey, log: TrustedRootData.Log, host: String?): ByteArray = when (key) {
        is TrustedRootData.LogKey.EcdsaKey -> log.spki
        is TrustedRootData.LogKey.Ed25519Key -> Bytes.concat(Utf8.encode(host.orEmpty()), byteArrayOf(0x0a, 0x01), key.raw)
    }

    fun bodyV2(signed: BundleVerifier.Signed, signature: ByteArray, certificateDer: ByteArray): ByteArray {
        val digest = when (signed) {
            is BundleVerifier.Signed.Statement -> Bytes.sha256(BundleVerifier.pae(BundleVerifier.IN_TOTO, signed.payload))
            is BundleVerifier.Signed.Artifact -> signed.sha256
        }
        return Utf8.encode(
            "{\"apiVersion\":\"0.0.2\",\"kind\":\"hashedrekord\",\"spec\":{\"hashedRekordV002\":{\"data\":{\"algorithm\":\"SHA2_256\",\"digest\":\"${Base64Std.encode(digest)}\"}," +
                "\"signature\":{\"content\":\"${Base64Std.encode(signature)}\",\"verifier\":{\"keyDetails\":\"PKIX_ECDSA_P256_SHA_256\"," +
                "\"x509Certificate\":{\"rawBytes\":\"${Base64Std.encode(certificateDer)}\"}}}}}}",
        )
    }

    fun verifyBody(body: ByteArray, signed: BundleVerifier.Signed, signature: ByteArray, certificateDer: ByteArray) {
        val top = StrictJson.members(StrictJson.parse(body), "apiVersion", "kind", "spec") ?: refuse(BundleRefusal.LOG_ENTRY_INVALID)
        val kind = when (signed) {
            is BundleVerifier.Signed.Statement -> "dsse"
            is BundleVerifier.Signed.Artifact -> "hashedrekord"
        }
        if (StrictJson.string(top["kind"]) != kind || StrictJson.string(top["apiVersion"]) != "0.0.1") refuse(BundleRefusal.BUNDLE_UNSUPPORTED)
        fun members(value: JsonValue?, vararg allowed: String) = StrictJson.members(value, *allowed) ?: refuse(BundleRefusal.LOG_ENTRY_INVALID)
        fun hash(value: JsonValue?): ByteArray {
            val fields = members(value, "algorithm", "value")
            if (StrictJson.string(fields["algorithm"]) != "sha256") refuse(BundleRefusal.LOG_ENTRY_INVALID)
            return StrictJson.string(fields["value"])?.let(Hex::decodePlain) ?: refuse(BundleRefusal.LOG_ENTRY_INVALID)
        }
        val digest: ByteArray
        val namedDigest: ByteArray
        val namedSignature: JsonValue?
        val namedCertificate: JsonValue?
        when (signed) {
            is BundleVerifier.Signed.Statement -> {
                val spec = members(top["spec"], "envelopeHash", "payloadHash", "signatures")
                hash(spec["envelopeHash"])
                namedDigest = hash(spec["payloadHash"])
                digest = Bytes.sha256(signed.payload)
                val signatures = (spec["signatures"] as? JsonValue.Arr)?.items ?: refuse(BundleRefusal.LOG_ENTRY_INVALID)
                if (signatures.size != 1) refuse(BundleRefusal.LOG_ENTRY_INVALID)
                val named = members(signatures[0], "signature", "verifier")
                namedSignature = named["signature"]
                namedCertificate = named["verifier"]
            }
            is BundleVerifier.Signed.Artifact -> {
                val spec = members(top["spec"], "data", "signature")
                namedDigest = hash(members(spec["data"], "hash")["hash"])
                digest = signed.sha256
                val named = members(spec["signature"], "content", "publicKey")
                namedSignature = named["content"]
                namedCertificate = members(named["publicKey"], "content")["content"]
            }
        }
        if (!namedDigest.contentEquals(digest)) refuse(BundleRefusal.LOG_ENTRY_INVALID)
        if (StrictJson.bytes(namedSignature)?.contentEquals(signature) != true) refuse(BundleRefusal.LOG_ENTRY_INVALID)
        val certificate = StrictJson.bytes(namedCertificate)?.let(Pem::certificate) ?: refuse(BundleRefusal.LOG_ENTRY_INVALID)
        if (!certificate.contentEquals(certificateDer)) refuse(BundleRefusal.LOG_ENTRY_INVALID)
    }
}

internal object Sct {
    private fun refuse(): Nothing = throw BundleRefusedException(BundleRefusal.SCT_INVALID)

    private class Reader(val b: ByteArray, var at: Int = 0) {
        fun take(n: Int): ByteArray {
            if (n < 0 || b.size - at < n) refuse()
            at += n
            return b.copyOfRange(at - n, at)
        }
        fun uint(n: Int): Long = take(n).fold(0L) { acc, x -> (acc shl 8) or (x.toLong() and 0xff) }
        val isAtEnd get() = at == b.size
    }

    fun verify(leaf: Certificate, issuer: Certificate, logs: Map<String, TrustedRootData.Log>) {
        // A pre-certificate signer would change what was signed.
        if (issuer.extendedKeyUsage?.contains(Certificate.CT_PRECERTIFICATE_SIGNING) == true) throw BundleRefusedException(BundleRefusal.BUNDLE_UNSUPPORTED)
        val extension = leaf.extension(Certificate.SCT_LIST) ?: refuse()
        val list = Reader(DerReader.single(extension, 0x04)?.content ?: refuse())
        val all = Reader(list.take(list.uint(2).toInt()))
        if (!list.isAtEnd) refuse()
        val precertificate = leaf.tbsWithout(Certificate.SCT_LIST)
        val issuerKeyHash = Bytes.sha256(issuer.spki)
        var verified = false
        while (!all.isAtEnd) {
            val sct = Reader(all.take(all.uint(2).toInt()))
            val version = sct.uint(1)
            val logId = sct.take(32)
            val timestamp = sct.take(8)
            val extensions = sct.take(sct.uint(2).toInt())
            val hashAlgorithm = sct.uint(1)
            val signatureAlgorithm = sct.uint(1)
            val signature = sct.take(sct.uint(2).toInt())
            if (!sct.isAtEnd || version != 0L) refuse()
            if (verified) continue
            val log = logs[Hex.encode(logId)] ?: continue
            val millis = timestamp.fold(0L) { acc, x -> (acc shl 8) or (x.toLong() and 0xff) }
            if (millis < 0 || millis > Long.MAX_VALUE / 1_000_000) continue
            val nanos = millis * 1_000_000
            if (nanos < log.start || (log.end != null && nanos > log.end)) continue
            val key = (log.key as? TrustedRootData.LogKey.EcdsaKey)?.key ?: continue
            if (hashAlgorithm != 4L || signatureAlgorithm != 3L) continue
            val signed = Bytes.concat(
                byteArrayOf(0, 0), timestamp, byteArrayOf(0, 1), issuerKeyHash,
                byteArrayOf((precertificate.size shr 16).toByte(), (precertificate.size shr 8).toByte(), precertificate.size.toByte()), precertificate,
                byteArrayOf((extensions.size shr 8).toByte(), extensions.size.toByte()), extensions,
            )
            if (Ecdsa.verify(key, signed, signature)) verified = true
        }
        if (!verified) refuse()
    }
}
