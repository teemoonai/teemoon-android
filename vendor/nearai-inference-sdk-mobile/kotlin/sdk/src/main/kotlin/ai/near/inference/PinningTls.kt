package ai.near.inference

import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager

internal class SpkiPinMismatchException : CertificateException("the server's key does not match the SPKI pin")

internal class TrustFailureException(cause: Exception) : CertificateException("the server's certificate failed verification", cause)

internal class PinCheckingTrustManager(
    private val delegate: X509ExtendedTrustManager,
    pin: ByteArray?,
) : X509ExtendedTrustManager() {
    private val pin = pin?.copyOf()

    private fun checkPin(chain: Array<out X509Certificate>?) {
        val pin = pin ?: return
        val leaf = chain?.firstOrNull() ?: throw SpkiPinMismatchException()
        val spki = try { Spki.sha256(leaf.encoded) } catch (e: IllegalArgumentException) { throw SpkiPinMismatchException() }
        if (!MessageDigest.isEqual(spki, pin)) throw SpkiPinMismatchException()
    }

    private inline fun verify(block: () -> Unit) = try { block() } catch (e: CertificateException) { throw TrustFailureException(e) }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
        verify { delegate.checkServerTrusted(chain, authType, socket) }
        checkPin(chain)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
        verify { delegate.checkServerTrusted(chain, authType, engine) }
        checkPin(chain)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        verify { delegate.checkServerTrusted(chain, authType) }
        checkPin(chain)
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = refuseClient()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = refuseClient()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = refuseClient()
    private fun refuseClient(): Nothing = throw CertificateException("not a server")

    override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers
}

internal class PinningSocketFactory private constructor(
    private val trustManager: PinCheckingTrustManager,
) : SSLSocketFactory() {

    private fun freshFactory(): SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }.socketFactory

    private val defaults: SSLSocketFactory by lazy { freshFactory() }

    private fun configure(socket: Socket): SSLSocket {
        val ssl = socket as SSLSocket
        val parameters = ssl.sslParameters
        parameters.endpointIdentificationAlgorithm = "HTTPS"
        ssl.sslParameters = parameters
        return ssl
    }

    override fun createSocket(): Socket = throw SocketException("unconnected sockets are not used").apply { initCause(UnsupportedOperationException()) }

    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        configure(freshFactory().createSocket(s, host, port, autoClose)).also { ConnectWatch.current?.handshaking(s, it) }

    override fun createSocket(host: String, port: Int): Socket = layered(host, port)
    override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        Socket(host, port, localHost, localPort).let { createSocket(it, host, port, true) }
    override fun createSocket(host: InetAddress, port: Int): Socket = layered(host.hostAddress, port)
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        Socket(address, port, localAddress, localPort).let { createSocket(it, address.hostAddress, port, true) }

    private fun layered(host: String, port: Int): Socket = Socket(host, port).let { createSocket(it, host, port, true) }

    override fun getDefaultCipherSuites(): Array<String> = defaults.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = defaults.supportedCipherSuites

    companion object {
        fun create(trustRoots: KeyStore?, pin: ByteArray?): PinningSocketFactory {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(trustRoots)
            val platform = tmf.trustManagers.filterIsInstance<X509ExtendedTrustManager>().firstOrNull()
                ?: error("the platform has no X509ExtendedTrustManager")
            return PinningSocketFactory(PinCheckingTrustManager(platform, pin))
        }
    }
}
