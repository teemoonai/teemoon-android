package ai.teemoon.sigstore

import ai.teemoon.sigstore.shared.Bytes
import ai.teemoon.sigstore.shared.Hex
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.math.ec.ECPoint
import java.math.BigInteger

/** Strict DER. */
internal class DerReader(private val bytes: ByteArray, private var at: Int, private val end: Int) {
    constructor(bytes: ByteArray) : this(bytes, 0, bytes.size)

    class Element(private val source: ByteArray, val tag: Int, val start: Int, val contentStart: Int, val end: Int) {
        val encoded: ByteArray get() = source.copyOfRange(start, end)
        val content: ByteArray get() = source.copyOfRange(contentStart, end)
        fun reader(): DerReader = DerReader(source, contentStart, end)

        fun readerFrom(at: Int): DerReader = DerReader(source, at, end)

        fun only(tag: Int): Element? {
            val inside = reader()
            val element = inside.next(tag) ?: return null
            return if (inside.isAtEnd) element else null
        }
    }

    val isAtEnd: Boolean get() = at >= end
    val peekTag: Int? get() = if (at < end) bytes[at].toInt() and 0xff else null

    fun next(): Element? {
        if (end - at < 2) return null
        val start = at
        val tag = bytes[at].toInt() and 0xff
        if (tag and 0x1f == 0x1f || tag and 0xdf == 0) return null
        var cursor = at + 1
        var length = bytes[cursor++].toInt() and 0xff
        if (length and 0x80 != 0) {
            val count = length and 0x7f
            if (count < 1 || count > 3 || end - cursor < count) return null
            length = 0
            repeat(count) { length = (length shl 8) or (bytes[cursor++].toInt() and 0xff) }
            if (length < 0x80 || (count > 1 && length shr (8 * (count - 1)) == 0)) return null
        }
        if (length > end - cursor) return null
        at = cursor + length
        return Element(bytes, tag, start, cursor, at)
    }

    fun next(tag: Int): Element? = if (peekTag == tag) next() else null

    companion object {
        fun single(bytes: ByteArray, tag: Int): Element? {
            val reader = DerReader(bytes)
            val element = reader.next(tag) ?: return null
            return if (reader.isAtEnd) element else null
        }

        private const val MAX_DEPTH = 50

        fun isWhole(bytes: ByteArray): Boolean {
            fun holds(reader: DerReader, depth: Int): Boolean {
                while (!reader.isAtEnd) {
                    if (depth > MAX_DEPTH) return false
                    val element = reader.next() ?: return false
                    if (element.tag and 0x20 != 0 && !holds(element.reader(), depth + 1)) return false
                }
                return true
            }
            val reader = DerReader(bytes)
            val outer = reader.next() ?: return false
            return reader.isAtEnd && (outer.tag and 0x20 == 0 || holds(outer.reader(), 2))
        }

        fun encode(tag: Int, content: ByteArray): ByteArray {
            val n = content.size
            val header = when {
                n < 0x80 -> byteArrayOf(tag.toByte(), n.toByte())
                n < 0x100 -> byteArrayOf(tag.toByte(), 0x81.toByte(), n.toByte())
                n < 0x10000 -> byteArrayOf(tag.toByte(), 0x82.toByte(), (n shr 8).toByte(), n.toByte())
                else -> byteArrayOf(tag.toByte(), 0x83.toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
            }
            return header + content
        }

        fun unsigned(element: Element): BigInteger? {
            val content = element.content
            if (element.tag != 0x02 || content.isEmpty() || content[0] < 0) return null
            if (content.size > 1 && content[0].toInt() == 0 && content[1] >= 0) return null
            return BigInteger(1, content)
        }
    }
}

internal object Ecdsa {
    enum class Curve(val bcName: String, val coordinateBytes: Int, val oid: ByteArray) {
        P256("secp256r1", 32, byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x03, 0x01, 0x07)),
        P384("secp384r1", 48, byteArrayOf(0x2b, 0x81.toByte(), 0x04, 0x00, 0x22)),
        ;

        internal val params by lazy { CustomNamedCurves.getByName(bcName) }
        internal val domain by lazy { ECDomainParameters(params.curve, params.g, params.n, params.h) }
    }

    class PublicKey internal constructor(val curve: Curve, internal val point: ECPoint)

    private val EC_PUBLIC_KEY = byteArrayOf(0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x02, 0x01)

    fun publicKey(spki: ByteArray): PublicKey? {
        val fields = DerReader.single(spki, 0x30)?.reader() ?: return null
        val algorithm = fields.next(0x30)?.reader() ?: return null
        val bits = fields.next(0x03)?.content ?: return null
        if (!fields.isAtEnd) return null
        if (algorithm.next(0x06)?.content?.contentEquals(EC_PUBLIC_KEY) != true) return null
        val named = algorithm.next(0x06)?.content ?: return null
        if (!algorithm.isAtEnd) return null
        val curve = Curve.entries.firstOrNull { it.oid.contentEquals(named) } ?: return null
        if (bits.size != 2 + 2 * curve.coordinateBytes || bits[0].toInt() != 0 || bits[1].toInt() != 4) return null
        return try {
            val point = curve.params.curve.decodePoint(bits.copyOfRange(1, bits.size))
            if (point.isInfinity) null else PublicKey(curve, point)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    fun verify(key: PublicKey, message: ByteArray, signature: ByteArray): Boolean =
        verifyDigest(key, if (key.curve == Curve.P256) Bytes.sha256(message) else Bytes.sha384(message), signature)

    fun verifyDigest(key: PublicKey, digest: ByteArray, signature: ByteArray): Boolean {
        val parts = DerReader.single(signature, 0x30)?.reader() ?: return false
        val r = parts.next(0x02)?.let { DerReader.unsigned(it) } ?: return false
        val s = parts.next(0x02)?.let { DerReader.unsigned(it) } ?: return false
        if (!parts.isAtEnd) return false
        val signer = ECDSASigner()
        signer.init(false, ECPublicKeyParameters(key.point, key.curve.domain))
        return signer.verifySignature(digest, r, s)
    }
}

internal class Certificate private constructor(
    val der: ByteArray,
    val tbs: ByteArray,
    private val tbsHead: ByteArray,
    private val extensionList: List<Pair<ByteArray, ByteArray>>,
    val signatureCurveHash: Ecdsa.Curve,
    val signature: ByteArray,
    val serial: ByteArray,
    val issuer: ByteArray,
    val subject: ByteArray,
    val notBefore: Long,
    val notAfter: Long,
    val spki: ByteArray,
    val key: Ecdsa.PublicKey,
    private val extensions: Map<String, ByteArray>,
    val isCa: Boolean,
    val maxPathLength: Int?,
    val keyUsage: Int?,
    val extendedKeyUsage: List<String>?,
    val isExtendedKeyUsageCritical: Boolean,
    val uris: List<String>?,
) {
    val hasNameConstraints: Boolean get() = NAME_CONSTRAINTS in extensions

    fun extension(oidHex: String): ByteArray? = extensions[oidHex]

    fun isValidAt(seconds: Long): Boolean = seconds in notBefore..notAfter

    fun isSignedBy(issuer: Certificate): Boolean =
        issuer.key.curve == signatureCurveHash && Ecdsa.verify(issuer.key, tbs, signature)

    fun tbsWithout(oidHex: String): ByteArray {
        val kept = extensionList.filter { hex(it.first) != oidHex }.map { it.second }
        val list = DerReader.encode(0x30, kept.fold(ByteArray(0)) { all, e -> all + e })
        return DerReader.encode(0x30, tbsHead + DerReader.encode(0xa3, list))
    }

    companion object {
        const val KEY_USAGE = "551d0f"
        const val BASIC_CONSTRAINTS = "551d13"
        const val SUBJECT_ALT_NAME = "551d11"
        const val EXTENDED_KEY_USAGE = "551d25"
        const val NAME_CONSTRAINTS = "551d1e"
        const val CODE_SIGNING = "2b06010505070303"
        const val TIME_STAMPING = "2b06010505070308"
        const val ANY_EXTENDED_KEY_USAGE = "551d2500"
        const val SCT_LIST = "2b06010401d679020402"
        const val CT_PRECERTIFICATE_SIGNING = "2b06010401d679020404"

        fun fulcio(n: Int): String = "2b0601040183bf3001" + hex(byteArrayOf(n.toByte()))

        private val CRITICAL_KNOWN = setOf(KEY_USAGE, BASIC_CONSTRAINTS, SUBJECT_ALT_NAME, EXTENDED_KEY_USAGE)
        private val ECDSA_SHA256 = "2a8648ce3d040302"
        private val ECDSA_SHA384 = "2a8648ce3d040303"

        fun hex(bytes: ByteArray): String = Hex.encode(bytes)

        private fun signatureAlgorithm(element: DerReader.Element): Ecdsa.Curve? {
            val fields = element.reader()
            val oid = fields.next(0x06)?.content ?: return null
            if (!fields.isAtEnd) return null
            return when (hex(oid)) {
                ECDSA_SHA256 -> Ecdsa.Curve.P256
                ECDSA_SHA384 -> Ecdsa.Curve.P384
                else -> null
            }
        }

        fun time(element: DerReader.Element): Long? {
            val text = element.content
            if (text.isEmpty() || text.last() != 'Z'.code.toByte() || text.dropLast(1).any { it !in 0x30..0x39 }) return null
            val s = String(text, Charsets.US_ASCII)
            val digits = when (element.tag) {
                0x17 -> if (s.length == 13) (if (s.substring(0, 2).toInt() >= 50) "19" else "20") + s else return null
                0x18 -> if (s.length == 15) s else return null
                else -> return null
            }
            if (!digits.endsWith("Z") || digits.dropLast(1).any { it == 'Z' }) return null
            return CivilTime.seconds(
                digits.substring(0, 4).toInt(), digits.substring(4, 6).toInt(), digits.substring(6, 8).toInt(),
                digits.substring(8, 10).toInt(), digits.substring(10, 12).toInt(), digits.substring(12, 14).toInt(),
            )
        }

        fun parse(der: ByteArray): Certificate? {
            if (!DerReader.isWhole(der)) return null
            val outer = DerReader.single(der, 0x30)?.reader() ?: return null
            val tbsElement = outer.next(0x30) ?: return null
            val outerAlgorithm = outer.next(0x30) ?: return null
            val signatureBits = outer.next(0x03)?.content ?: return null
            if (!outer.isAtEnd || signatureBits.isEmpty() || signatureBits[0].toInt() != 0) return null
            val curveHash = signatureAlgorithm(outerAlgorithm) ?: return null

            val fields = tbsElement.reader()
            val version = fields.next(0xa0)?.reader() ?: return null
            if (version.next(0x02)?.content?.contentEquals(byteArrayOf(2)) != true || !version.isAtEnd) return null
            val serial = fields.next(0x02) ?: return null
            if (DerReader.unsigned(serial) == null || serial.content.size > 21) return null
            val innerAlgorithm = fields.next(0x30) ?: return null
            if (!innerAlgorithm.encoded.contentEquals(outerAlgorithm.encoded)) return null
            val issuer = fields.next(0x30) ?: return null
            val validity = fields.next(0x30)?.reader() ?: return null
            val notBefore = validity.next()?.let(::time) ?: return null
            val notAfter = validity.next()?.let(::time) ?: return null
            if (!validity.isAtEnd) return null
            val subject = fields.next(0x30) ?: return null
            val spki = fields.next(0x30) ?: return null
            val key = Ecdsa.publicKey(spki.encoded) ?: return null
            val wrapper = fields.next(0xa3) ?: return null
            if (!fields.isAtEnd) return null
            val head = der.copyOfRange(tbsElement.contentStart, wrapper.start)
            val listElement = DerReader.single(wrapper.content, 0x30) ?: return null
            val list = listElement.reader()

            val order = ArrayList<Pair<ByteArray, ByteArray>>()
            val values = LinkedHashMap<String, ByteArray>()
            var isExtendedKeyUsageCritical = false
            while (!list.isAtEnd) {
                val extension = list.next(0x30) ?: return null
                val parts = extension.reader()
                val oid = parts.next(0x06)?.content ?: return null
                var critical = false
                parts.next(0x01)?.let {
                    if (!it.content.contentEquals(byteArrayOf(0xff.toByte()))) return null
                    critical = true
                }
                val value = parts.next(0x04)?.content ?: return null
                if (!parts.isAtEnd) return null
                val name = hex(oid)
                if (name in values || (critical && name !in CRITICAL_KNOWN)) return null
                values[name] = value
                if (critical && name == EXTENDED_KEY_USAGE) isExtendedKeyUsageCritical = true
                order.add(oid to extension.encoded)
            }
            if (values.isEmpty()) return null

            var isCa = false
            var maxPath: Int? = null
            values[BASIC_CONSTRAINTS]?.let { raw ->
                val parts = DerReader.single(raw, 0x30)?.reader() ?: return null
                parts.next(0x01)?.let {
                    if (!it.content.contentEquals(byteArrayOf(0xff.toByte()))) return null
                    isCa = true
                }
                parts.next(0x02)?.let {
                    val n = DerReader.unsigned(it) ?: return null
                    if (!isCa || n.bitLength() > 16) return null
                    maxPath = n.toInt()
                }
                if (!parts.isAtEnd) return null
            }
            var keyUsage: Int? = null
            values[KEY_USAGE]?.let { raw ->
                val bits = DerReader.single(raw, 0x03)?.content ?: return null
                if (bits.size < 2 || bits.size > 3 || bits[0] !in 0..7) return null
                keyUsage = ((bits[1].toInt() and 0xff) shl 8) or (if (bits.size > 2) bits[2].toInt() and 0xff else 0)
            }
            var purposes: List<String>? = null
            values[EXTENDED_KEY_USAGE]?.let { raw ->
                val parts = DerReader.single(raw, 0x30)?.reader() ?: return null
                val all = ArrayList<String>()
                while (!parts.isAtEnd) all.add(hex(parts.next(0x06)?.content ?: return null))
                if (all.isEmpty()) return null
                purposes = all
            }
            var uris: List<String>? = null
            values[SUBJECT_ALT_NAME]?.let { raw ->
                val parts = DerReader.single(raw, 0x30)?.reader() ?: return null
                val all = ArrayList<String>()
                while (!parts.isAtEnd) {
                    val uri = parts.next(0x86)?.content ?: return null
                    if (uri.isEmpty() || uri.any { it < 0x21 || it > 0x7e }) return null
                    all.add(String(uri, Charsets.US_ASCII))
                }
                if (all.isEmpty()) return null
                uris = all
            }
            return Certificate(
                der.copyOf(), tbsElement.encoded, head, order, curveHash, signatureBits.copyOfRange(1, signatureBits.size),
                serial.content, issuer.encoded, subject.encoded, notBefore, notAfter, spki.encoded, key, values, isCa, maxPath, keyUsage, purposes, isExtendedKeyUsageCritical, uris,
            )
        }

        const val DIGITAL_SIGNATURE = 0x8000
        const val CONTENT_COMMITMENT = 0x4000
        private const val KEY_CERT_SIGN = 0x0400

        fun path(leaf: Certificate, intermediates: List<Certificate>, root: Certificate, seconds: Long, purpose: String = CODE_SIGNING): List<Certificate>? {
            fun mayIssue(issuer: Certificate, below: List<Certificate>): Boolean {
                val child = below.last()
                if (!issuer.subject.contentEquals(child.issuer) || !issuer.isValidAt(seconds) || !issuer.isCa) return false
                if (issuer.keyUsage != null && issuer.keyUsage and KEY_CERT_SIGN == 0) return false
                if (issuer.maxPathLength != null && below.size - 1 > issuer.maxPathLength) return false
                return child.isSignedBy(issuer)
            }
            fun allowsPurpose(c: Certificate) = c.extendedKeyUsage?.let { purpose in it || ANY_EXTENDED_KEY_USAGE in it } ?: true
            fun extend(chain: List<Certificate>): List<Certificate>? {
                if (mayIssue(root, chain)) return chain + root
                if (chain.size > intermediates.size) return null
                for (candidate in intermediates) {
                    if (chain.any { it === candidate } || !mayIssue(candidate, chain)) continue
                    extend(chain + candidate)?.let { return it }
                }
                return null
            }
            if (!leaf.isValidAt(seconds)) return null
            val found = extend(listOf(leaf)) ?: return null
            if (found.any { !allowsPurpose(it) || it.hasNameConstraints }) return null
            return found
        }
    }
}
