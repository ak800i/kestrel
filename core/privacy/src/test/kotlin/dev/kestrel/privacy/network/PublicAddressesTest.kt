package dev.kestrel.privacy.network

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

class PublicAddressesTest {
    private val noDns64 = Nat64Prefixes(dns = Answers("192.0.0.170", "192.0.0.171"))
    private val addresses = PublicAddresses(noDns64) { listOf("2a02:1234:5678:9a00::5/64", "198.17.5.77/24").map(AddressRange::of) }

    /** Gives [answers] for every name and counts the lookups. */
    private class Answers(vararg answers: String) : Dns {
        private val answers = answers.map(InetAddress::getByName)
        var lookups = 0

        override fun lookup(hostname: String): List<InetAddress> = answers.also { lookups++ }
    }

    private fun publicOnes(vararg texts: String, among: PublicAddresses = addresses): List<String> =
        texts.filter { among.contains(InetAddress.getByName(it)) }

    /** The IPv4-mapped address of [ipv4]. Only this call keeps such an address an Inet6Address. */
    private fun mapped(vararg ipv4: Int): InetAddress {
        val bytes = ByteArray(16)
        bytes.fill(-1, 10, 12)
        ipv4.forEachIndexed { index, byte -> bytes[12 + index] = byte.toByte() }
        return Inet6Address.getByAddress(null, bytes, -1)
    }

    @Test
    fun theEndsOfEverySpecialIpv4RangeAreRefusedAndTheirNeighboursAreNot() {
        assertEquals(
            emptyList<String>(),
            publicOnes(
                "0.0.0.0", "0.255.255.255", "10.0.0.0", "10.255.255.255", "100.64.0.0", "100.127.255.255", "127.0.0.0", "127.255.255.255",
                "169.254.0.0", "169.254.255.255", "172.16.0.0", "172.31.255.255", "192.0.0.0", "192.0.0.255", "192.0.2.1", "192.88.99.1",
                "192.168.0.0", "192.168.255.255", "198.18.0.0", "198.19.255.255", "198.51.100.1", "203.0.113.1", "224.0.0.1",
                "239.255.255.255", "240.0.0.1", "255.255.255.255",
            ),
        )
        val neighbours = arrayOf(
            "1.0.0.0", "9.255.255.255", "11.0.0.0", "100.63.255.255", "100.128.0.0", "126.255.255.255", "128.0.0.0", "169.253.255.255",
            "169.255.0.0", "172.15.255.255", "172.32.0.0", "192.0.1.0", "192.167.255.255", "192.169.0.0", "198.17.255.255", "198.20.0.0",
            "223.255.255.255",
        )
        assertEquals(neighbours.toList(), publicOnes(*neighbours))
    }

    @Test
    fun ofIpv6OnlyGlobalUnicastWithoutItsSpecialRangesIsPublic() {
        assertEquals(
            emptyList<String>(),
            publicOnes(
                "::", "::1", "::192.168.1.1", "64:ff9b:1::1", "100::1", "2001::1", "2001:2::1", "2001:1ff::1", "2001:db8::1", "2002:5db8:d822::1",
                "3fff::1", "4000::1", "5f00::1", "fc00::1", "fdff::1", "fe80::1", "fec0::1", "ff02::1",
            ),
        )
        assertEquals(
            listOf("2001:200::1", "2606:4700:4700::1111", "2a00:1450:4001::1"),
            publicOnes("2001:200::1", "2606:4700:4700::1111", "2a00:1450:4001::1"),
        )
    }

    @Test
    fun anIpv6AddressThatStandsForAnIpv4OneCountsAsThatOne() {
        assertFalse(addresses.contains(mapped(192, 168, 1, 1)))
        assertFalse(addresses.contains(mapped(127, 0, 0, 1)))
        assertTrue(addresses.contains(mapped(93, 184, 216, 34)))
        assertEquals(listOf("64:ff9b::5db8:d822"), publicOnes("64:ff9b::c0a8:101", "64:ff9b::7f00:1", "64:ff9b::5db8:d822"))
    }

    // A home router has a global IPv6 address too, and some networks give their devices public IPv4 addresses.
    @Test
    fun anAddressOnThePhonesOwnNetworkIsNotPublicInAnyForm() {
        assertEquals(
            listOf("2a02:1234:5678:9a01::1", "198.17.6.1", "64:ff9b::c611:601"),
            publicOnes(
                "2a02:1234:5678:9a00::1", "2a02:1234:5678:9a01::1", "198.17.5.77", "198.17.5.1", "198.17.6.1", "64:ff9b::c611:501",
                "64:ff9b::c611:601",
            ),
        )
        assertFalse(addresses.contains(mapped(198, 17, 5, 1)))
    }

    @Test
    fun theConnectedNetworksAreThoseOfBothFamilies() {
        val networks = connectedNetworks()

        for (loopback in listOf("127.0.0.1", "::1")) {
            assertTrue(loopback, networks.any { InetAddress.getByName(loopback).address in it })
        }
    }

    // The examples of RFC 6052, section 2.4.
    @Test
    fun theIpv4AddressIsReadWhereThePrefixsLengthPutsIt() {
        for ((address, length) in listOf(
            "2001:db8:c000:221::" to 32, "2001:db8:1c0:2:21::" to 40, "2001:db8:122:c000:2:2100::" to 48, "2001:db8:122:3c0:0:221::" to 56,
            "2001:db8:122:344:c0:2:2100::" to 64, "2001:db8:122:344::c000:221" to 96,
        )) {
            val embedded = AddressRange.of("$address/$length").embeddedIpv4(InetAddress.getByName(address).address)
            assertEquals("/$length", "192.0.2.33", InetAddress.getByAddress(embedded).hostAddress)
        }
    }

    @Test
    fun aNat64ThatAndroidReportsIsJudgedByTheIpv4AddressBehindIt() {
        val dns = Answers("192.0.0.170")
        val reported = Nat64Prefixes.Reported(listOf(AddressRange.of("2001:67c:2960:6464::/96")), ofDefaultNetwork = true)
        val judged = PublicAddresses(Nat64Prefixes({ reported }, dns)) { emptyList() }

        assertEquals(
            listOf("2001:67c:2960:6464::5db8:d822", "2606:4700:4700::1111"),
            publicOnes("2001:67c:2960:6464::c0a8:101", "2001:67c:2960:6464::7f00:1", "2001:67c:2960:6464::5db8:d822", "2606:4700:4700::1111", among = judged),
        )
        assertEquals(0, dns.lookups)
    }

    // Android looks for no NAT64 on a network that has IPv4 too, and may report one of another network alone.
    @Test
    fun withoutOneOfTheDefaultNetworkTheDns64sOwnAnswerGivesThePrefix() {
        val other = AddressRange.of("2001:db8:1::/96")
        val reported = Nat64Prefixes.Reported(listOf(other), ofDefaultNetwork = false)
        for ((answer, inside, outside) in listOf(
            Triple("2001:67c:2960:6464::c000:aa", "2001:67c:2960:6464::1", "2001:67c:2960:6465::1"),
            Triple("2001:67c:2960:6464:c0:0:ab00::", "2001:67c:2960:6464:ffff::1", "2001:67c:2960:6465::1"),
        )) {
            val current = Nat64Prefixes({ reported }, Answers(answer, "192.0.0.170")).current()

            assertEquals(answer, 2, current.size)
            assertTrue(answer, other in current && InetAddress.getByName(inside).address in current.last())
            assertFalse(answer, InetAddress.getByName(outside).address in current.last())
        }
    }

    @Test
    fun whenTheLookupOfTheDns64FailsNoIpv6AddressPasses() {
        val failing = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = throw UnknownHostException(hostname)
        }
        val judged = PublicAddresses(Nat64Prefixes(dns = failing)) { emptyList() }

        assertThrows(UnknownHostException::class.java) { judged.contains(InetAddress.getByName("2606:4700:4700::1111")) }
        assertTrue(judged.contains(InetAddress.getByName("93.184.216.34")))
    }
}
