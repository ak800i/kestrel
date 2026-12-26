package dev.kestrel.privacy.network

import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertPathBuilder
import java.security.cert.CertStore
import java.security.cert.CertificateException
import java.security.cert.CollectionCertStoreParameters
import java.security.cert.PKIXBuilderParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509CertSelector
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.SSLEngine
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * Validates a server's certificate chain to one of [anchors] with PKIX at [time]'s now instead of the device's clock
 * (plan 9B, decision 8): the chain, its anchors and each certificate's validity are checked as the platform checks them,
 * only at another time; revocation is not checked, as the platform does not. [acceptedIssuers] are the anchors.
 */
class TimedTrustManager(private val anchors: Set<TrustAnchor>, private val time: NetworkTime) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
        if (chain.isEmpty()) throw CertificateException("The server sent no certificate.")
        val target = X509CertSelector().apply { certificate = chain[0] }
        val parameters = PKIXBuilderParameters(anchors, target).apply {
            isRevocationEnabled = false
            date = Date(time.nowMillis())
            addCertStore(CertStore.getInstance("Collection", CollectionCertStoreParameters(chain.toList())))
        }
        try {
            CertPathBuilder.getInstance("PKIX").build(parameters)
        } catch (e: Exception) {
            throw CertificateException("The server's chain does not lead to a trusted anchor at the network time: ${e.javaClass.simpleName}", e)
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String): Unit =
        throw CertificateException("Kestrel trusts no client certificate.")

    override fun getAcceptedIssuers(): Array<X509Certificate> = anchors.map { it.trustedCert }.toTypedArray()
}

/**
 * The gateway's one trust manager (plan 9B, decision 8), which chooses per handshake: while [time] is the device's
 * clock, the [platform]'s trust manager decides, the socket- and engine-aware checks included, exactly as without this
 * class; otherwise [TimedTrustManager] over the platform's own anchors decides, at the network time. OkHttp's host-name
 * check runs after it in either case.
 */
class NetworkTrustManager(private val platform: X509TrustManager, private val time: NetworkTime) : X509ExtendedTrustManager() {
    private val timed by lazy { TimedTrustManager(platform.acceptedIssuers.map { TrustAnchor(it, null) }.toSet(), time) }

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) =
        if (time.isDeviceClock) platform.checkServerTrusted(chain, authType) else timed.checkServerTrusted(chain, authType)

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket?) = when {
        !time.isDeviceClock -> timed.checkServerTrusted(chain, authType)
        platform is X509ExtendedTrustManager -> platform.checkServerTrusted(chain, authType, socket)
        else -> platform.checkServerTrusted(chain, authType)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine?) = when {
        !time.isDeviceClock -> timed.checkServerTrusted(chain, authType)
        platform is X509ExtendedTrustManager -> platform.checkServerTrusted(chain, authType, engine)
        else -> platform.checkServerTrusted(chain, authType)
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = platform.checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket?) = platform.checkClientTrusted(chain, authType)

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine?) = platform.checkClientTrusted(chain, authType)

    override fun getAcceptedIssuers(): Array<X509Certificate> = platform.acceptedIssuers

    companion object {
        /** The platform's default trust manager: on Android, the one that the network security configuration gives. */
        fun platformDefault(): X509TrustManager {
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(null as KeyStore?)
            return factory.trustManagers.filterIsInstance<X509TrustManager>().single()
        }
    }
}
