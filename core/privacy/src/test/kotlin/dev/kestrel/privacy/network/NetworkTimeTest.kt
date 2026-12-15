package dev.kestrel.privacy.network

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.X509TrustManager

/** Plan 9B, Task 4: the gateway checks certificates at the network time, keeping the chain, its anchors and the host name. */
class NetworkTimeTest {
    private val day = TimeUnit.DAYS.toMillis(1)
    private val now = System.currentTimeMillis()
    private val root = HeldCertificate.Builder().certificateAuthority(1).commonName("Kestrel test root").validityInterval(now - day, now + 30 * day).build()
    private val servers = mutableListOf<MockWebServer>()

    @After
    fun stop() = servers.forEach { it.close() }

    /** A server whose certificate for [host], signed by [issuer] (sent with its chain), is valid from [from] to [until]. */
    private fun serve(from: Long, until: Long, host: String = "127.0.0.1", issuer: HeldCertificate = root): MockWebServer {
        val leaf = HeldCertificate.Builder().addSubjectAlternativeName(host).validityInterval(from, until).signedBy(issuer).build()
        val server = MockWebServer().also(servers::add)
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(leaf, issuer.certificate).build().sslSocketFactory())
        server.enqueue(MockResponse(body = "ok"))
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        return server
    }

    // The platform's trust in these tests: the test root as its one anchor, checked at the device's clock.
    private val platform = HandshakeCertificates.Builder().addTrustedCertificate(root.certificate).build().trustManager

    private fun gateway(time: NetworkTime, trust: X509TrustManager = platform) =
        NetworkGateway(NetworkPolicy().apply { setLocalServers(listOf("127.0.0.1")) }, time, trust) { NetworkLogEntry { } }

    private fun get(gateway: NetworkGateway, server: MockWebServer): String =
        gateway.callFactory.newCall(Request.Builder().url("https://127.0.0.1:${server.port}/").build()).execute().use { it.body.string() }

    private fun at(millis: Long) = object : NetworkTime {
        override fun nowMillis(): Long = millis
        override val isDeviceClock: Boolean get() = false
    }

    @Test
    fun aCertificateValidOnlyFromTomorrowIsRefusedAtTheDevicesClockAndAcceptedAtTheNetworkTime() {
        val server = serve(from = now + day, until = now + 10 * day)

        assertThrows(SSLException::class.java) { get(gateway(DeviceNetworkTime), server) }
        assertEquals("ok", get(gateway(at(now + 2 * day)), server))
    }

    @Test
    fun atTheNetworkTimeAnotherHostNameAChainOutsideTheAnchorsAndAnExpiredCertificateAreStillRefused() {
        val other = HeldCertificate.Builder().certificateAuthority(1).commonName("Another root").validityInterval(now - day, now + 30 * day).build()
        val time = gateway(at(now + 2 * day))

        assertThrows(SSLException::class.java) { get(time, serve(from = now + day, until = now + 10 * day, host = "example.org")) }
        assertThrows(SSLException::class.java) { get(time, serve(from = now + day, until = now + 10 * day, issuer = other)) }
        assertThrows(SSLException::class.java) { get(gateway(at(now + 20 * day)), serve(from = now + day, until = now + 10 * day)) }
    }

    @Test
    fun atTheDevicesClockTheHandshakeUsesThePlatformsTrustManager() {
        val server = serve(from = now - day, until = now + 10 * day)
        val asked = mutableListOf<String>()
        val recording = object : X509TrustManager by platform {
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                asked.add(chain[0].subjectX500Principal.name)
                platform.checkServerTrusted(chain, authType)
            }
        }

        assertEquals("ok", get(gateway(DeviceNetworkTime, recording), server))

        assertEquals(1, asked.size)
    }
}
