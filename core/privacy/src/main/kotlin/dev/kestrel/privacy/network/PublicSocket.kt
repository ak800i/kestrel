package dev.kestrel.privacy.network

import android.net.ConnectivityManager
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/** A web request's host has an address that is not public, so that [PublicSocket] did not connect. */
internal class NotPublicAddressException : IOException("The address is not public")

/**
 * A socket that connects only to a public address (design spec, section 13.1), so that no page can make Kestrel reach the
 * phone itself or the owner's network. It checks the very address that it connects to: OkHttp hands it each address, from
 * a name's lookup or from a numeric host in any spelling, so a name that resolves to another address between a check and
 * the connection (DNS rebinding) gains nothing.
 */
internal open class PublicSocket(private val addresses: PublicAddresses) : Socket() {
    final override fun connect(endpoint: SocketAddress?, timeout: Int) {
        val address = (endpoint as? InetSocketAddress)?.address
        if (address == null || !addresses.contains(address)) throw NotPublicAddressException()
        connectChecked(endpoint, timeout)
    }

    /** Connects to [endpoint], whose address is public. The tests lead it to their own server from here. */
    protected open fun connectChecked(endpoint: InetSocketAddress, timeout: Int) = super.connect(endpoint, timeout)
}

/** Makes the web client's sockets: unconnected ones only, because a [PublicSocket] checks its address when it connects. */
internal class PublicSockets(private val create: () -> PublicSocket) : SocketFactory() {
    override fun createSocket(): Socket = create()

    override fun createSocket(host: String?, port: Int): Socket = refuse()

    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = refuse()

    override fun createSocket(host: InetAddress?, port: Int): Socket = refuse()

    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = refuse()

    private fun refuse(): Nothing = throw UnsupportedOperationException("Connect the socket after it is made")
}

/**
 * The addresses that belong to the public internet, by IANA's registries of special-purpose addresses: for IPv4 all but
 * the special ranges, and for IPv6 only global unicast without its special ranges. An IPv6 address that leads to an IPv4
 * one counts as that one: an IPv4-mapped address, and one behind a NAT64, under the well-known prefix or one of [nat64],
 * those that Android reports. The networks that the phone is on ([ownNetworks]) are not public in either family, because
 * some give their devices public addresses.
 */
internal class PublicAddresses(
    private val nat64: () -> List<AddressRange>,
    private val ownNetworks: () -> List<AddressRange> = ::connectedNetworks,
) {
    fun contains(address: InetAddress): Boolean {
        val bytes = address.address
        if (bytes.size == IPV4_BYTES) return isPublicIpv4(bytes)
        if (bytes in IPV4_MAPPED) return isPublicIpv4(IPV4_MAPPED.embeddedIpv4(bytes))
        val translations = (nat64() + WELL_KNOWN_NAT64).filter { bytes in it }
        return if (translations.isEmpty()) {
            bytes in GLOBAL_UNICAST && isOutside(SPECIAL_IPV6, bytes)
        } else {
            translations.all { isPublicIpv4(it.embeddedIpv4(bytes)) }
        }
    }
    private fun isPublicIpv4(bytes: ByteArray): Boolean = isOutside(SPECIAL_IPV4, bytes)

    private fun isOutside(special: List<AddressRange>, bytes: ByteArray): Boolean = (special + ownNetworks()).none { bytes in it }
    private companion object {
        const val IPV4_BYTES = 4

        val SPECIAL_IPV4 = listOf(
            "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12", "192.0.0.0/24",
            "192.0.2.0/24", "192.88.99.0/24", "192.168.0.0/16", "198.18.0.0/15", "198.51.100.0/24", "203.0.113.0/24",
            // Multicast, and the reserved range with the broadcast address.
            "224.0.0.0/4", "240.0.0.0/4",
        ).map(AddressRange::of)

        // ::ffff:0:0/96. Java reads its text form as an IPv4 address, so it is written as bytes.
        val IPV4_MAPPED = AddressRange(ByteArray(16).also { it.fill(-1, 10, 12) }, 96)

        val WELL_KNOWN_NAT64 = AddressRange.of("64:ff9b::/96")

        val GLOBAL_UNICAST = AddressRange.of("2000::/3")

        // Protocol assignments with Teredo, documentation, and 6to4, whose addresses hold an IPv4 address of any kind.
        val SPECIAL_IPV6 = listOf("2001::/23", "2001:db8::/32", "2002::/16", "3fff::/20").map(AddressRange::of)
    }
}

/** The addresses whose first [bits] bits are those of [prefix]. */
internal class AddressRange(private val prefix: ByteArray, private val bits: Int) {
    operator fun contains(address: ByteArray): Boolean =
        address.size == prefix.size && (0 until bits).all { bit(address, it) == bit(prefix, it) }

    /** The IPv4 address that [address] holds behind this prefix (RFC 6052, section 2.2, which leaves out the ninth byte). */
    fun embeddedIpv4(address: ByteArray): ByteArray = (bits / 8 until address.size).filter { it != 8 }.take(4).map { address[it] }.toByteArray()

    private fun bit(bytes: ByteArray, index: Int): Int = bytes[index / 8].toInt() shr (7 - index % 8) and 1

    companion object {
        /** [text]: a numeric address and the number of its bits that count, such as "10.0.0.0/8". */
        fun of(text: String) = AddressRange(InetAddress.getByName(text.substringBefore('/')).address, text.substringAfter('/').toInt())
    }
}

/** The networks of the phone's interfaces, also of a hotspot that it opens itself. */
internal fun connectedNetworks(): List<AddressRange> =
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .flatMap { it.interfaceAddresses }
        .map { AddressRange(it.address.address, it.networkPrefixLength.toInt()) }

/**
 * The NAT64 prefixes of the phone's networks, as far as Android knows them (design spec, section 13.1). The list of all
 * networks is deprecated for being a snapshot, which is what a check at the moment of a connection needs.
 */
@Suppress("DEPRECATION")
internal fun reportedNat64(connectivity: ConnectivityManager): List<AddressRange> =
    connectivity.allNetworks.mapNotNull { connectivity.getLinkProperties(it)?.nat64Prefix }.map { AddressRange(it.address.address, it.prefixLength) }
