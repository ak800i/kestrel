package dev.kestrel.privacy.network

import dev.kestrel.privacy.logs.NetworkEvent
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A made-up web for the tests on the PC and on a device: one HTTPS server on its loopback address that answers for every host below example.com. The gateway's
 * own checks run unchanged; only a socket that passed them is led to the server, and its address is noted in [reached].
 */
internal class FakeWeb : AutoCloseable {
    val server = MockWebServer()

    /** The names that the gateway looked up. */
    val lookups = CopyOnWriteArrayList<String>()

    /** The addresses that the gateway connected to. */
    val reached = CopyOnWriteArrayList<String>()
    val starts = CopyOnWriteArrayList<NetworkEvent>()
    val events = CopyOnWriteArrayList<NetworkEvent>()
    val policy = NetworkPolicy()

    /** The networks that the phone is on. */
    var ownNetworks = emptyList<AddressRange>()

    /** What the network answers for the name that gives a DNS64 away; an IPv6 address when it has one. */
    var probeAnswer = "192.0.0.170"

    private val sites = ConcurrentHashMap<String, MutableList<List<String>>>()
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val root = HeldCertificate.Builder().certificateAuthority(0).commonName("Kestrel test root").build()

    private val dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (hostname == Nat64Prefixes.PROBE) return listOf(InetAddress.getByName(probeAnswer))
            lookups += hostname
            val answers = sites[hostname] ?: throw UnknownHostException(hostname)
            val answer = if (answers.size > 1) answers.removeAt(0) else answers.single()
            return answer.map(InetAddress::getByName)
        }
    }

    private inner class ServerSocket : PublicSocket(PublicAddresses(Nat64Prefixes(dns = dns)) { ownNetworks }) {
        override fun connectChecked(endpoint: InetSocketAddress, timeout: Int) {
            reached += endpoint.address.hostAddress!!
            super.connectChecked(InetSocketAddress(loopback, endpoint.port), timeout)
        }
    }

    init {
        val leaf = HeldCertificate.Builder().addSubjectAlternativeName("*.example.com").addSubjectAlternativeName("127.0.0.1").signedBy(root).build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(leaf).build().sslSocketFactory())
        server.protocols = listOf(Protocol.HTTP_1_1)
        server.start(loopback, 0)
    }

    /** With [ownSockets] the gateway keeps its own name lookup and sockets. */
    fun gateway(ownSockets: Boolean = false): NetworkGateway {
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(root.certificate).build().trustManager
        val log = NetworkLogSink { start ->
            starts += start
            NetworkLogEntry { events += it }
        }
        return if (ownSockets) {
            NetworkGateway(policy, DeviceNetworkTime, trust, log = log)
        } else {
            NetworkGateway(policy, DeviceNetworkTime, trust, dns, { ServerSocket() }, log)
        }
    }

    /** [host] resolves to [addresses]. Called again, the host's next lookup gives the next answer. */
    fun site(host: String, vararg addresses: String) {
        sites.getOrPut(host) { CopyOnWriteArrayList() } += addresses.toList()
    }

    fun url(host: String, path: String = "/", scheme: String = "https"): String = "$scheme://$host:${server.port}$path"

    fun answer(text: String, vararg headers: Pair<String, String>, code: Int = 200) {
        server.enqueue(MockResponse.Builder().code(code).body(text).apply { headers.forEach { (name, value) -> addHeader(name, value) } }.build())
    }

    fun redirect(target: String) = answer("", "Location" to target, code = 302)

    fun request(url: String): Request.Builder = Request.Builder().url(url).tag(WebTag::class.java, WebTag)

    override fun close() = server.close()

    companion object {
        const val PUBLIC = "93.184.216.34"
        const val PUBLIC_IPV6 = "2606:2800:220:1:248:1893:25c8:1946"
    }
}
