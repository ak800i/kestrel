package dev.kestrel.privacy.network

import android.net.ConnectivityManager
import android.net.Network
import okhttp3.Dns
import java.net.InetAddress

/**
 * The NAT64 prefixes of the phone's networks: an address under one of them leads to the IPv4 address that it holds, which
 * can be one of the owner's network.
 *
 * Android reports a prefix that the network announces, but it looks for one by DNS only on a network without IPv4
 * (`Nat464Xlat.requiresClat`). A network with both can have a DNS64 too (RFC 6147, section 6.3; RFC 8683, section 4.1.5).
 * So while Android has none for the default network, this looks up [PROBE], as Android itself does (RFC 7050): a DNS64
 * answers with an IPv6 address that holds one of the name's two known IPv4 addresses. When that lookup fails, it throws,
 * so that no IPv6 address passes unjudged.
 */
internal class Nat64Prefixes(
    private val reported: () -> Reported = { Reported(emptyList(), ofDefaultNetwork = false) },
    private val dns: Dns = Dns.SYSTEM,
) {
    /** What Android reports: [prefixes] of all networks, and whether one is the default network's. */
    class Reported(val prefixes: List<AddressRange>, val ofDefaultNetwork: Boolean)

    fun current(): List<AddressRange> {
        val known = reported()
        return if (known.ofDefaultNetwork) known.prefixes else known.prefixes + discovered()
    }

    private fun discovered(): List<AddressRange> = dns.lookup(PROBE).map { it.address }.filter { it.size == IPV6_BYTES }.flatMap { answer ->
        LENGTHS.map { AddressRange(answer, it) }.filter { range -> PROBE_ADDRESSES.any { it.contentEquals(range.embeddedIpv4(answer)) } }
    }

    companion object {
        const val PROBE = "ipv4only.arpa"

        private const val IPV6_BYTES = 16
        private val PROBE_ADDRESSES = listOf("192.0.0.170", "192.0.0.171").map { InetAddress.getByName(it).address }

        /** The lengths that RFC 6052 allows. */
        private val LENGTHS = listOf(32, 40, 48, 56, 64, 96)

        // The list of all networks is deprecated for its snapshot, which is what a check at the moment of a connection needs.
        @Suppress("DEPRECATION")
        fun reportedBy(connectivity: ConnectivityManager): Reported {
            fun prefix(network: Network): AddressRange? =
                connectivity.getLinkProperties(network)?.nat64Prefix?.let { AddressRange(it.address.address, it.prefixLength) }
            return Reported(connectivity.allNetworks.mapNotNull(::prefix), connectivity.activeNetwork?.let(::prefix) != null)
        }
    }
}
