// The structure follows the `rfc3161` and `timestamp` folders of @freedomofpress/sigstore-browser 0.3.1, which are based on sigstore-js.
// Both are under the Apache License 2.0; kotlin/THIRD_PARTY_NOTICES names their holders. Written anew in another language, with the rules of sigstore-go 1.4.2
// (timestamp-authority's `VerifyTimestampResponse`), or stricter ones.

package ai.near.sigstore

import ai.near.sigstore.shared.Bytes
import ai.near.sigstore.shared.Hex

internal class TimestampResponse private constructor(
    private val status: DerReader.Element,
    private val version: DerReader.Element,
    private val digestAlgorithms: DerReader.Element,
    private val afterContent: () -> DerReader,
    private val content: ByteArray,
    private val contentVersion: DerReader.Element,
    private val policy: DerReader.Element,
    private val imprint: DerReader.Element,
    private val serial: DerReader.Element,
    private val afterTime: () -> DerReader,
    val statedTime: Long,
) {
    private enum class Hash(val oid: String, val ecdsa: String, val digest: (ByteArray) -> ByteArray) {
        SHA256("608648016503040201", "2a8648ce3d040302", { Bytes.sha256(it) }),
        SHA384("608648016503040202", "2a8648ce3d040303", { Bytes.sha384(it) }),
        SHA512("608648016503040203", "2a8648ce3d040304", { Bytes.sha512(it) }),
        ;

        companion object {
            fun of(element: DerReader.Element?): Hash? {
                val fields = element?.reader() ?: return null
                val oid = fields.next(0x06)?.content ?: return null
                fields.next(0x05)?.let { if (it.content.isNotEmpty()) return null }
                return if (fields.isAtEnd) entries.firstOrNull { it.oid == Hex.encode(oid) } else null
            }
        }
    }

    fun timeOf(signature: ByteArray, authority: TrustedRootData.TimestampAuthority): Long? =
        if (isContentAbout(signature) && isSignedBy(authority) && authority.vouchesAt(statedTime)) statedTime else null

    private fun isContentAbout(signature: ByteArray): Boolean {
        // A rejection carries no time.
        if (status.only(0x02)?.content?.contentEquals(byteArrayOf(0)) != true || !contentVersion.content.contentEquals(byteArrayOf(1))) return false
        if (DerReader.unsigned(serial) == null || !isOid(policy) || isOid(policy, POST_QUANTUM_POLICY)) return false
        val hashed = imprint.reader()
        val hash = Hash.of(hashed.next(0x30)) ?: return false
        val digest = hashed.next(0x04)?.content ?: return false
        if (!hashed.isAtEnd || !digest.contentEquals(hash.digest(signature))) return false
        val rest = afterTime()
        rest.next(0x30)?.let { if (!isAccuracy(it)) return false }
        rest.next(0x01)?.let { if (!it.content.contentEquals(byteArrayOf(0xff.toByte()))) return false }
        rest.next(0x02)?.let { DerReader.unsigned(it) ?: return false }
        rest.next(0xa0)
        return rest.isAtEnd
    }

    private fun isSignedBy(authority: TrustedRootData.TimestampAuthority): Boolean {
        val leaf = authority.leaf
        val rest = afterContent()
        // The root supplies the authority's certificates. A foreign one is refused.
        rest.next(0xa0)?.let { brought ->
            val list = brought.reader()
            var hasLeaf = false
            while (!list.isAtEnd) {
                val certificate = list.next()?.encoded ?: return false
                if (authority.chain.none { it.der.contentEquals(certificate) }) return false
                if (certificate.contentEquals(leaf.der)) hasLeaf = true
            }
            if (!hasLeaf) return false
        }
        if (!version.content.contentEquals(byteArrayOf(3))) return false
        val signer = rest.next(0x31)?.only(0x30)?.reader() ?: return false
        if (!rest.isAtEnd || signer.next(0x02)?.content?.contentEquals(byteArrayOf(1)) != true) return false
        val name = signer.next(0x30)?.reader() ?: return false
        if (name.next(0x30)?.encoded?.contentEquals(leaf.issuer) != true || name.next(0x02)?.content?.contentEquals(leaf.serial) != true || !name.isAtEnd) return false
        val hash = Hash.of(signer.next(0x30)) ?: return false
        val attributes = signer.next(0xa0) ?: return false
        val algorithm = signer.next(0x30)?.reader() ?: return false
        if (!isOid(algorithm.next(0x06), hash.ecdsa) || !algorithm.isAtEnd) return false
        val signature = signer.next(0x04)?.content ?: return false
        if (!signer.isAtEnd) return false
        val algorithms = digestAlgorithms.reader()
        if (Hash.of(algorithms.next(0x30)) != hash || !algorithms.isAtEnd) return false
        if (!isAttributes(attributes, hash, leaf)) return false
        // RFC 5652, section 5.4: the attributes are signed as a SET, not under their tag in the token.
        val signed = attributes.encoded.also { it[0] = 0x31 }
        return Ecdsa.verifyDigest(leaf.key, hash.digest(signed), signature)
    }

    private fun isAttributes(attributes: DerReader.Element, hash: Hash, leaf: Certificate): Boolean {
        val list = attributes.reader()
        val values = HashMap<String, DerReader.Element>()
        var before = ByteArray(0)
        while (!list.isAtEnd) {
            val attribute = list.next(0x30) ?: return false
            val parts = attribute.reader()
            val type = parts.next(0x06) ?: return false
            val value = parts.next(0x31) ?: return false
            if (!isOid(type) || !parts.isAtEnd || !precedes(before, attribute.encoded)) return false
            if (values.put(Hex.encode(type.content), value) != null) return false
            before = attribute.encoded
        }
        if (!isOid(values[CONTENT_TYPE]?.only(0x06), TST_INFO) || values[MESSAGE_DIGEST]?.only(0x04)?.content?.contentEquals(hash.digest(content)) != true) return false
        val times = (values[SIGNING_TIME] ?: return true).reader()
        val time = times.next()?.let(Certificate::time) ?: return false
        return times.isAtEnd && leaf.isValidAt(time)
    }

    companion object {
        private const val SIGNED_DATA = "2a864886f70d010702"
        private const val TST_INFO = "2a864886f70d0109100104"
        private const val CONTENT_TYPE = "2a864886f70d010903"
        private const val MESSAGE_DIGEST = "2a864886f70d010904"
        private const val SIGNING_TIME = "2a864886f70d010905"

        private const val POST_QUANTUM_POLICY = "2b0601040183bf300201"

        fun parse(der: ByteArray): TimestampResponse? {
            if (!DerReader.isWhole(der)) return null
            val fields = DerReader.single(der, 0x30)?.reader() ?: return null
            val status = fields.next(0x30) ?: return null
            val token = fields.next(0x30)?.reader() ?: return null
            if (!fields.isAtEnd || !isOid(token.next(0x06), SIGNED_DATA)) return null
            val signedData = token.next(0xa0)?.only(0x30) ?: return null
            if (!token.isAtEnd) return null
            val data = signedData.reader()
            val version = data.next(0x02) ?: return null
            val algorithms = data.next(0x31) ?: return null
            val encapsulated = data.next(0x30) ?: return null
            val inside = encapsulated.reader()
            if (!isOid(inside.next(0x06), TST_INFO)) return null
            val content = inside.next(0xa0)?.only(0x04)?.content ?: return null
            if (!inside.isAtEnd || !DerReader.isWhole(content)) return null
            val info = DerReader.single(content, 0x30) ?: return null
            val parts = info.reader()
            val contentVersion = parts.next(0x02) ?: return null
            val policy = parts.next(0x06) ?: return null
            val imprint = parts.next(0x30) ?: return null
            val serial = parts.next(0x02) ?: return null
            val time = parts.next(0x18) ?: return null
            return TimestampResponse(
                status, version, algorithms, { signedData.readerFrom(encapsulated.end) }, content, contentVersion, policy, imprint, serial, { info.readerFrom(time.end) },
                Certificate.time(time) ?: return null,
            )
        }

        private fun isOid(element: DerReader.Element?, oid: String): Boolean = element != null && Hex.encode(element.content) == oid

        private fun isOid(element: DerReader.Element): Boolean {
            var length = 0
            for (byte in element.content) {
                if (length == 0 && byte == 0x80.toByte()) return false
                length = if (byte >= 0) 0 else length + 1
                if (length == 4) return false
            }
            return length == 0 && element.content.isNotEmpty()
        }

        private fun isAccuracy(element: DerReader.Element): Boolean {
            val parts = element.reader()
            parts.next(0x02)?.let { if ((DerReader.unsigned(it) ?: return false).bitLength() > 32) return false }
            for (tag in intArrayOf(0x80, 0x81)) {
                val bytes = (parts.next(tag) ?: continue).content
                if (bytes.size !in 1..2 || bytes[0] < 0 || (bytes.size == 2 && bytes[0].toInt() == 0 && bytes[1] >= 0)) return false
                if (bytes.fold(0) { n, byte -> (n shl 8) or (byte.toInt() and 0xff) } !in 1..999) return false
            }
            return parts.isAtEnd
        }

        private fun precedes(a: ByteArray, b: ByteArray): Boolean {
            for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return (a[i].toInt() and 0xff) < (b[i].toInt() and 0xff)
            return a.size < b.size
        }
    }
}

internal fun TrustedRootData.TimestampAuthority.vouchesAt(seconds: Long): Boolean {
    if (seconds > Long.MAX_VALUE / 1_000_000_000L || seconds < Long.MIN_VALUE / 1_000_000_000L) return false
    val nanos = seconds * 1_000_000_000L
    if ((start != null && nanos < start) || (end != null && nanos > end)) return false
    val signs = leaf.keyUsage?.let { it and (Certificate.DIGITAL_SIGNATURE or Certificate.CONTENT_COMMITMENT) != 0 } ?: true
    if (leaf.isCa || !signs || !leaf.isExtendedKeyUsageCritical || leaf.extendedKeyUsage != listOf(Certificate.TIME_STAMPING)) return false
    return Certificate.path(leaf, chain.drop(1).dropLast(1), chain.last(), seconds, Certificate.TIME_STAMPING) != null
}
