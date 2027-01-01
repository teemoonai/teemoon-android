package ai.near.inference.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class PrimitivesTest {
    private val vectors = Json.parseToJsonElement(PrimitivesTest::class.java.getResource("/primitives.json")!!.readText()).jsonObject
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.hex(name: String) = if (text(name).isEmpty()) ByteArray(0) else Hex.decode(text(name))!!

    @Test fun hexFollowsUpstreamsUnhex() {
        assertContentEquals(byteArrayOf(0, 0xab.toByte(), 0xcd.toByte()), Hex.decode("0X00aBCd"))
        assertContentEquals(byteArrayOf(1), Hex.decode("0x01"))
        for (bad in listOf("", "0x", "0", "0g", "g0", "0x0", " 00", "00 ", "0x0x00", "+1", "００")) {
            assertNull(Hex.decode(bad), bad)
        }
        assertEquals("00abcdff", Hex.encode(byteArrayOf(0, 0xab.toByte(), 0xcd.toByte(), 0xff.toByte())))
        assertTrue(Hex.same("0xAB", "ab"))
        assertFalse(Hex.same("ab", "abab"))
        assertFalse(Hex.same("", ""))
    }

    @Test fun hkdfMatchesRfc5869() {
        val v = vectors.getValue("hkdf_sha256").jsonObject
        assertEquals(v.text("okm"), Hex.encode(Hkdf.derive(v.hex("ikm"), v.hex("salt"), v.hex("info"), v.getValue("length").jsonPrimitive.int)))
        assertContentEquals(Hkdf.extract(null, byteArrayOf(1)), Hkdf.extract(ByteArray(32), byteArrayOf(1)))
    }

    @Test fun xChaCha20Poly1305MatchesTheDraftAndRefusesEveryChangedByte() {
        val v = vectors.getValue("xchacha20_poly1305").jsonObject
        val aead = XChaCha20Poly1305(v.hex("key"))
        val plaintext = v.text("plaintext").toByteArray()
        val sealed = aead.seal(v.hex("nonce"), plaintext, v.hex("aad"))
        assertEquals(v.text("sealed"), Hex.encode(sealed))
        assertContentEquals(plaintext, aead.open(v.hex("nonce"), sealed, v.hex("aad")))
        for (i in sealed.indices) {
            val changed = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull(aead.open(v.hex("nonce"), changed, v.hex("aad")), "byte $i")
        }
        assertNull(aead.open(v.hex("nonce"), sealed, null))
        assertNull(aead.open(v.hex("nonce").also { it[20] = 0 }, sealed, v.hex("aad")))
        assertNull(aead.open(v.hex("nonce").also { it[3] = 0 }, sealed, v.hex("aad")))
        assertNull(aead.open(v.hex("nonce"), sealed.copyOf(15), v.hex("aad")))
        assertNull(XChaCha20Poly1305(v.hex("key").also { it[0] = 0 }).open(v.hex("nonce"), sealed, v.hex("aad")))
    }

    @Test fun aesGcmRefusesChangedBytesAndShortInput() {
        val aead = AesGcm(ByteArray(32) { it.toByte() })
        val nonce = ByteArray(12) { 7 }
        val sealed = aead.seal(nonce, "secret".toByteArray(), "aad".toByteArray())
        assertEquals(6 + 16, sealed.size)
        assertContentEquals("secret".toByteArray(), aead.open(nonce, sealed, "aad".toByteArray()))
        for (i in sealed.indices) {
            assertNull(aead.open(nonce, sealed.copyOf().also { it[i] = (it[i].toInt() xor 0x80).toByte() }, "aad".toByteArray()))
        }
        assertNull(aead.open(nonce, sealed, null))
        assertNull(aead.open(nonce, ByteArray(15), null))
    }

    @Test fun hpkeMatchesRfc9180() {
        val v = vectors.getValue("hpke_base_x25519_sha256_aes128gcm").jsonObject
        val sender = assertNotNull(Hpke.setupBaseSender(v.hex("pk_r"), v.hex("info")) { n -> v.hex("ikm_e").also { assertEquals(32, n) } })
        assertEquals(v.text("enc"), Hex.encode(sender.enc))
        for (seal in v.getValue("seals").jsonArray) {
            val s = seal.jsonObject
            assertEquals(s.text("sealed"), Hex.encode(sender.seal(v.hex("plaintext"), s.hex("aad"))))
        }
        for (export in v.getValue("exports").jsonArray) {
            val e = export.jsonObject
            assertEquals(e.text("value"), Hex.encode(sender.export(e.hex("context"), e.getValue("length").jsonPrimitive.int)))
        }
    }

    @Test fun hpkeRefusesALowOrderRecipientKey() {
        assertNull(Hpke.setupBaseSender(ByteArray(32), ByteArray(0)) { ByteArray(it) { 1 } })
        assertNull(Hpke.setupBaseSender(ByteArray(32).also { it[0] = 1 }, ByteArray(0)) { ByteArray(it) { 1 } })
        assertNull(Hpke.setupBaseSender(ByteArray(31), ByteArray(0)) { ByteArray(it) { 1 } })
    }

    @Test fun keccak256IsTheOriginalKeccak() {
        for (case in vectors.getValue("keccak256").jsonArray) {
            val c = case.jsonObject
            val input = c.text("ascii").repeat(c.getValue("repeat").jsonPrimitive.int).toByteArray()
            assertEquals(c.text("hash"), Hex.encode(Keccak256.hash(input)))
        }
    }

    @Test fun ed25519KeysMapToX25519AsUpstreamsLibraryMapsThem() {
        val cases = vectors.getValue("ed25519_to_x25519").jsonObject.getValue("cases").jsonArray
        assertTrue(cases.any { it.jsonObject.getValue("x25519") is JsonNull })
        for (case in cases) {
            val c = case.jsonObject
            val expected = c.getValue("x25519").takeUnless { it is JsonNull }?.jsonPrimitive?.content
            assertEquals(expected, Ed25519.toMontgomery(c.hex("ed25519"))?.let(Hex::encode), c.text("ed25519"))
        }
        assertNull(Ed25519.toMontgomery(ByteArray(31)))
        assertNull(Ed25519.toMontgomery(ByteArray(33)))
    }

    @Test fun x25519RefusesAnAllZeroSharedSecret() {
        val secret = ByteArray(32) { 9 }
        assertNull(X25519.agree(secret, ByteArray(32)))
        assertNull(X25519.agree(secret, ByteArray(32).also { it[0] = 1 }))
        assertNull(X25519.agree(secret, ByteArray(31)))
        val alice = Hex.decode("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")!!
        val bobPublic = Hex.decode("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f")!!
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", Hex.encode(X25519.publicKey(alice)))
        assertEquals("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742", Hex.encode(X25519.agree(alice, bobPublic)!!))
    }

    @Test fun ed25519VerifiesRfc8032AndRefusesChanges() {
        val seed = Hex.decode("4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb")!!
        val public = Hex.decode("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c")!!
        val signature = Hex.decode(
            "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
        )!!
        assertContentEquals(public, Ed25519.publicKey(seed))
        assertTrue(Ed25519.verify(public, byteArrayOf(0x72), signature))
        assertFalse(Ed25519.verify(public, byteArrayOf(0x73), signature))
        assertFalse(Ed25519.verify(public, byteArrayOf(0x72), signature.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }))
        assertFalse(Ed25519.verify(public, byteArrayOf(0x72), signature.copyOf(63)))
        assertFalse(Ed25519.verify(public.copyOf(31), byteArrayOf(0x72), signature))
    }

    @Test fun secp256k1ParsesOnlyPointsOnTheCurve() {
        val g = Hex.decode(
            "0479be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798483ada7726a3c4655da4fbfc0e1108a8fd17b448a68554199c47d08ffb10d4b8",
        )!!
        val one = ByteArray(32).also { it[31] = 1 }
        assertContentEquals(g, Secp256k1.publicKey(one).uncompressed())
        assertContentEquals(g, assertNotNull(Secp256k1.parsePublicKey(g)).uncompressed())
        assertContentEquals(g, assertNotNull(Secp256k1.parsePublicKey(g.copyOf().also { it[0] = 6 })).uncompressed())
        assertNull(Secp256k1.parsePublicKey(g.copyOf().also { it[0] = 7 }))
        assertNull(Secp256k1.parsePublicKey(g.copyOf().also { it[0] = 5 }))
        assertNull(Secp256k1.parsePublicKey(g.copyOf().also { it[64] = (it[64].toInt() xor 1).toByte() }))
        assertNull(Secp256k1.parsePublicKey(g.copyOf(64)))
        assertNull(Secp256k1.parsePublicKey(byteArrayOf(2) + g.copyOfRange(1, 33)))
        assertNull(Secp256k1.parsePublicKey(ByteArray(65).also { it[0] = 4 }))
        val p = Hex.decode("fffffffffffffffffffffffffffffffffffffffffffffffffffffffefffffc2f")!!
        assertNull(Secp256k1.parsePublicKey(byteArrayOf(4) + p + g.copyOfRange(33, 65)))
    }

    @Test fun secp256k1SecretsAreDrawnUntilOneIsInRange() {
        val n = Hex.decode("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141")!!
        val draws = ArrayDeque(listOf(ByteArray(32), n, ByteArray(32) { 0xff.toByte() }, ByteArray(32).also { it[31] = 2 }))
        val secret = Secp256k1.generateSecret { count -> draws.removeFirst().also { assertEquals(32, count) } }
        assertEquals(2, secret[31].toInt())
        assertTrue(draws.isEmpty())
    }
}
