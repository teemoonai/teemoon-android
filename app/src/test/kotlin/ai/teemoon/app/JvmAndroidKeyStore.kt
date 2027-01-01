package ai.teemoon.app

import android.security.keystore.KeyGenParameterSpec
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

object JvmAndroidKeyStore : Provider("AndroidKeyStore", 1.0, "keys in this JVM's memory") {
    private val held: MutableMap<String, SecretKey> = ConcurrentHashMap()
    private fun readResolve(): Any = JvmAndroidKeyStore

    init {
        put("KeyStore.AndroidKeyStore", Store::class.java.name)
        put("KeyGenerator.AES", Aes::class.java.name)
        put("KeyGenerator.HmacSHA256", Hmac::class.java.name)
    }

    fun install() {
        if (Security.getProvider(name) == null) Security.addProvider(this)
        held.clear()
    }

    class Aes : Generator("AES")
    class Hmac : Generator("HmacSHA256")

    abstract class Generator(private val algorithm: String) : KeyGeneratorSpi() {
        private lateinit var alias: String
        override fun engineInit(random: SecureRandom?) = error("a key here needs an alias")
        override fun engineInit(size: Int, random: SecureRandom?) = error("a key here needs an alias")
        override fun engineInit(spec: AlgorithmParameterSpec, random: SecureRandom?) { alias = (spec as KeyGenParameterSpec).keystoreAlias }
        override fun engineGenerateKey(): SecretKey =
            SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), algorithm).also { held[alias] = it }
    }

    class Store : KeyStoreSpi() {
        override fun engineGetKey(alias: String, password: CharArray?): Key? = held[alias]
        override fun engineContainsAlias(alias: String) = alias in held
        override fun engineIsKeyEntry(alias: String) = alias in held
        override fun engineDeleteEntry(alias: String) { held.remove(alias) }
        override fun engineAliases() = Collections.enumeration(held.keys)
        override fun engineSize() = held.size
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String): Certificate? = null
        override fun engineGetCreationDate(alias: String): Date? = null
        override fun engineIsCertificateEntry(alias: String) = false
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<out Certificate>?) { held[alias] = key as SecretKey }
        override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<out Certificate>?) = throw UnsupportedOperationException()
        override fun engineSetCertificateEntry(alias: String, cert: Certificate) = throw UnsupportedOperationException()
    }
}
