package dev.vis.booru.data

import android.net.http.X509TrustManagerExtensions
import org.conscrypt.Conscrypt
import org.conscrypt.DomainEncryptionMode
import org.conscrypt.NetworkSecurityPolicy
import org.conscrypt.metrics.CertificateTransparencyVerificationReason
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * TLS for private connections, with Encrypted Client Hello (ECH, RFC 9849): the site's name inside
 * the handshake is encrypted with keys the site publishes in DNS, so the network sees a connection
 * to an address but not which site it is for.
 *
 * Android's own TLS only does this from Android 17. The app carries Conscrypt (the same TLS library
 * Android is built on) so it works on every version. Which certificates to trust is still Android's
 * call: system and user certificates and the app's network security config apply as before.
 */
object PrivateTls {
    val trustManager = PrivateTrustManager()

    private val conscrypt: SSLSocketFactory by lazy {
        SSLContext.getInstance("TLS", Conscrypt.newProvider())
            .apply { init(null, arrayOf<TrustManager>(trustManager), null) }
            .socketFactory
    }

    /** Sockets that offer ECH with the keys [ech] has for the host, and a decoy ECH extension otherwise. */
    fun socketFactory(ech: (host: String) -> ByteArray?): SSLSocketFactory = object : SSLSocketFactory() {
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            conscrypt.createSocket(s, host, port, autoClose).also { socket ->
                val keys = ech(host)
                if (keys != null && socket is SSLSocket) Conscrypt.setEchConfigList(socket, keys)
            }

        override fun getDefaultCipherSuites(): Array<String> = conscrypt.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = conscrypt.supportedCipherSuites
        override fun createSocket(): Socket = conscrypt.createSocket()
        override fun createSocket(host: String, port: Int): Socket = conscrypt.createSocket(host, port)
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            conscrypt.createSocket(host, port, localHost, localPort)
        override fun createSocket(host: InetAddress, port: Int): Socket = conscrypt.createSocket(host, port)
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            conscrypt.createSocket(address, port, localAddress, localPort)
    }

    /** True for the failure a site answers with when it can't read the ECH keys it was sent. */
    fun isEchRejected(t: Throwable?): Boolean {
        var e = t
        var depth = 0
        while (e != null && depth++ < 6) {
            if (e is org.conscrypt.EchRejectedException) return true
            if (e.suppressed.any { it is org.conscrypt.EchRejectedException }) return true
            e = e.cause
        }
        return false
    }
}

/**
 * Hands every trust decision to Android's own trust manager, and tells Conscrypt to use ECH.
 * Conscrypt and Android find the two extra methods below by name, so they must stay public and
 * keep their names.
 */
class PrivateTrustManager : X509ExtendedTrustManager() {
    private val platform: X509TrustManager by lazy {
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()
    }
    private val extensions by lazy { X509TrustManagerExtensions(platform) }

    /** Read by Conscrypt: without a policy that enables it, ECH keys set on a socket are ignored. */
    fun getNetworkSecurityPolicy(): NetworkSecurityPolicy = EchPolicy

    /** The hostname-aware check that Android's X509TrustManagerExtensions and OkHttp look for. */
    fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, host: String): List<X509Certificate> =
        extensions.checkServerTrusted(chain, authType, host)

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) =
        platform.checkServerTrusted(chain, authType)

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) {
        val p = platform
        if (p is X509ExtendedTrustManager) p.checkServerTrusted(chain, authType, socket) else p.checkServerTrusted(chain, authType)
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) {
        val p = platform
        if (p is X509ExtendedTrustManager) p.checkServerTrusted(chain, authType, engine) else p.checkServerTrusted(chain, authType)
    }

    // The app is never a TLS server.
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("Not a server")
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket?) = throw CertificateException("Not a server")
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine?) = throw CertificateException("Not a server")

    override fun getAcceptedIssuers(): Array<X509Certificate> = platform.acceptedIssuers
}

/** ECH wherever keys are known, a decoy extension everywhere else, so both look alike on the wire. */
private object EchPolicy : NetworkSecurityPolicy {
    override fun getDomainEncryptionMode(hostname: String?): DomainEncryptionMode = DomainEncryptionMode.ENABLED
    override fun isCertificateTransparencyVerificationRequired(hostname: String?): Boolean = false
    override fun getCertificateTransparencyVerificationReason(hostname: String?): CertificateTransparencyVerificationReason =
        CertificateTransparencyVerificationReason.UNKNOWN
}
