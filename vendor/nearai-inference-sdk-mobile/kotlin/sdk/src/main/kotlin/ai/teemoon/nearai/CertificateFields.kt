package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Hex
import org.bouncycastle.asn1.ASN1BitString
import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.ASN1GeneralizedTime
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.ASN1PrintableString
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.ASN1TaggedObject
import org.bouncycastle.asn1.ASN1UTCTime
import org.bouncycastle.asn1.ASN1UTF8String
import org.bouncycastle.asn1.DERPrintableString
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.AuthorityKeyIdentifier
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.CRLDistPoint
import org.bouncycastle.asn1.x509.Certificate
import org.bouncycastle.asn1.x509.DistributionPointName
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.crypto.ec.CustomNamedCurves
import java.io.IOException
import java.time.DateTimeException
import java.time.LocalDateTime

internal object CertificateFields {
    const val BEGIN_MARKER = "-----BEGIN CERTIFICATE-----"
    const val END_MARKER = "-----END CERTIFICATE-----"

    fun pemCertificates(pem: String): List<ByteArray> {
        val certificates = ArrayList<ByteArray>()
        var at = 0
        while (true) {
            val begin = pem.indexOf(BEGIN_MARKER, at)
            if (begin < 0) break
            val end = pem.indexOf(END_MARKER, begin + BEGIN_MARKER.length)
            if (end < 0) break
            val der = base64(pem.substring(begin + BEGIN_MARKER.length, end))
            if (der != null && der.isNotEmpty()) certificates.add(der)
            at = end + END_MARKER.length
        }
        return certificates
    }

    private fun base64(text: String): ByteArray? {
        val values = ArrayList<Int>(text.length)
        var padding = 0
        for (c in text) {
            val value = when (c) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '+' -> 62
                '/' -> 63
                '=' -> {
                    padding++
                    continue
                }
                ' ', '\t', '\r', '\n' -> continue
                else -> return null
            }
            if (padding > 0) return null
            values.add(value)
        }
        if (padding > 2 || (values.size + padding) % 4 != 0 || values.size % 4 == 1) return null
        val out = java.io.ByteArrayOutputStream(values.size * 3 / 4)
        var buffer = 0
        var bits = 0
        for (value in values) {
            buffer = (buffer shl 6) or value
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xff)
            }
        }
        return out.toByteArray()
    }

    fun issuerNamesThePlatformCa(certificate: ByteArray): Boolean? =
        intelCertificate(certificate)?.issuer?.any { "Platform" in it }

    fun firstCrlDistributionPoint(certificate: ByteArray): String? = intelCertificate(certificate)?.distributionPoints?.firstOrNull()

    private class Fields(val issuer: List<String>, val distributionPoints: List<String>)

    private const val MAX_BYTES = 1 shl 16

    private fun intelCertificate(der: ByteArray): Fields? {
        if (der.size > MAX_BYTES) return null
        return try {
            val read: ASN1Primitive = ASN1Primitive.fromByteArray(der) ?: return null
            if (read.getEncoded(ASN1Encoding.DER).contentEquals(der)) fields(Certificate.getInstance(read)) else null
        } catch (e: IOException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: IllegalStateException) {
            null
        }
    }

    private fun fields(certificate: Certificate): Fields? {
        val tbs = certificate.tbsCertificate
        val algorithm = AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256)
        val parts = ASN1Sequence.getInstance(tbs.toASN1Primitive())
        val version = parts.getObjectAt(0) as? ASN1TaggedObject
        if (version == null || !version.hasContextTag(0)) return null
        if (tbs.versionNumber != 3 || tbs.serialNumber.value.signum() < 0 || tbs.issuerUniqueId != null || tbs.subjectUniqueId != null) return null
        if (tbs.signature != algorithm || certificate.signatureAlgorithm != algorithm || certificate.signature.padBits != 0) return null
        if (!isTime(tbs.startDate) || !isTime(tbs.endDate)) return null
        val issuer = values(tbs.issuer) ?: return null
        values(tbs.subject) ?: return null
        if (!isP256(tbs.subjectPublicKeyInfo.getEncoded(ASN1Encoding.DER))) return null
        val points = ArrayList<String>()
        val extensions = tbs.extensions ?: return Fields(issuer, points)
        val written = ASN1TaggedObject.getInstance(parts.getObjectAt(parts.size() - 1)).explicitBaseObject
        if (!written.toASN1Primitive().getEncoded(ASN1Encoding.DER).contentEquals(extensions.getEncoded(ASN1Encoding.DER))) return null
        for (id in extensions.extensionOIDs) if (!isRead(extensions.getExtension(id), points)) return null
        return Fields(issuer, points)
    }

    private val P256_KEY = Hex.decode("3059301306072a8648ce3d020106082a8648ce3d030107034200")!!

    private fun isP256(spki: ByteArray): Boolean {
        val point = spki.copyOfRange(minOf(P256_KEY.size, spki.size), spki.size)
        if (point.size != 65 || point[0].toInt() != 4 || !spki.copyOf(P256_KEY.size).contentEquals(P256_KEY)) return false
        return try {
            !CustomNamedCurves.getByName("secp256r1").curve.decodePoint(point).isInfinity
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    private fun isTime(time: Time): Boolean {
        val encoded = time.getEncoded(ASN1Encoding.DER)
        val written = String(encoded, 2, encoded.size - 2, Charsets.ISO_8859_1)
        val text = when (time.toASN1Primitive()) {
            is ASN1UTCTime -> (if (written >= "5") "19" else "20") + written
            is ASN1GeneralizedTime -> written
            else -> return false
        }
        if (text.length != 15 || text[14] != 'Z' || !text.substring(0, 14).all { it in '0'..'9' }) return false
        fun n(from: Int, to: Int) = text.substring(from, to).toInt()
        return try {
            LocalDateTime.of(n(0, 4), n(4, 6), n(6, 8), n(8, 10), n(10, 12), n(12, 14)) != null
        } catch (e: DateTimeException) {
            false
        }
    }

    private val USUAL_ATTRIBUTES = setOf(BCStyle.CN, BCStyle.C, BCStyle.L, BCStyle.ST, BCStyle.O, BCStyle.OU)

    private fun values(name: X500Name): List<String>? {
        val types = HashSet<ASN1ObjectIdentifier>()
        return name.rdNs.map { set ->
            val attribute = set.first
            // Refuse names that Go would print differently.
            if (set.isMultiValued || attribute.type !in USUAL_ATTRIBUTES || !types.add(attribute.type)) return null
            when (val value = attribute.value.toASN1Primitive()) {
                is ASN1UTF8String -> value.string
                is ASN1PrintableString -> value.string.takeIf { DERPrintableString.isPrintableString(it) } ?: return null
                else -> return null
            }
        }
    }

    private val INTEL_SGX = ASN1ObjectIdentifier("1.2.840.113741.1.13.1")

    private fun isRead(extension: Extension, points: MutableList<String>): Boolean {
        if (extension.extnId == INTEL_SGX) return true
        val value = extension.extnValue.octets.let { bytes -> ASN1Primitive.fromByteArray(bytes)?.takeIf { it.getEncoded(ASN1Encoding.DER).contentEquals(bytes) } } ?: return false
        when (extension.extnId) {
            Extension.keyUsage -> return value is ASN1BitString
            Extension.basicConstraints -> {
                val read = BasicConstraints.getInstance(value)
                if (!read.getEncoded(ASN1Encoding.DER).contentEquals(extension.extnValue.octets)) return false
                val length = read.pathLenConstraintInteger ?: return true
                return length.value.signum() >= 0 && length.value.bitLength() <= 8
            }
            Extension.subjectKeyIdentifier -> return !extension.isCritical && value is ASN1OctetString
            Extension.authorityKeyIdentifier ->
                return !extension.isCritical && (value as? ASN1Sequence)?.size() == 1 && AuthorityKeyIdentifier.getInstance(value).keyIdentifierObject != null
            Extension.cRLDistributionPoints -> {
                for (point in CRLDistPoint.getInstance(value).distributionPoints) {
                    val name = point.distributionPoint
                    if (name == null || name.type != DistributionPointName.FULL_NAME || point.reasons != null || point.crlIssuer != null) return false
                    for (general in GeneralNames.getInstance(name.name).names) {
                        val uri = general.name.takeIf { general.tagNo == GeneralName.uniformResourceIdentifier }?.toString() ?: return false
                        if (uri.any { it >= '\u0080' }) return false
                        points.add(uri)
                    }
                }
                return points.isNotEmpty()
            }
            else -> return false
        }
    }
}
