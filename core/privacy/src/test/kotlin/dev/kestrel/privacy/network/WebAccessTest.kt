package dev.kestrel.privacy.network

import dev.kestrel.privacy.logs.NetworkEvent
import dev.kestrel.privacy.logs.NetworkOutcome
import dev.kestrel.privacy.network.FakeWeb.Companion.PUBLIC
import dev.kestrel.privacy.network.FakeWeb.Companion.PUBLIC_IPV6
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gateway's web side (design spec, section 13.1): the lease, the tag and public addresses only. */
class WebAccessTest {
    private val web = FakeWeb()
    private val gateway = web.gateway()

    @After
    fun close() = web.close()

    private fun execute(request: Request, gateway: NetworkGateway = this.gateway): String =
        gateway.callFactory.newCall(request).execute().use { it.body.string() }

    private fun fetch(url: String): String = execute(web.request(url).build())

    private fun blocked(request: Request, gateway: NetworkGateway = this.gateway): String? =
        assertThrows(BlockedRequestException::class.java) { execute(request, gateway) }.message

    private fun blocked(url: String): String? = blocked(web.request(url).build())

    @Test
    fun withoutALeaseAWebRequestIsBlockedAndLogged() {
        web.site("news.example.com", PUBLIC)

        assertEquals("Web access is not open for news.example.com", blocked(web.url("news.example.com", "/today?q=secret")))

        assertEquals(emptyList<String>(), web.lookups)
        assertEquals(NetworkEvent("GET", "news.example.com", "/today", null, null, outcome = NetworkOutcome.RUNNING, web = true), web.starts.single())
        assertEquals(NetworkOutcome.BLOCKED, web.events.single().outcome)
        assertEquals("Web access is not open for news.example.com", web.events.single().detail)
    }

    @Test
    fun underALeaseAWebRequestReachesAPublicSiteAndIsLoggedAsWebWithoutItsQuery() {
        web.site("news.example.com", PUBLIC)
        web.site("six.example.com", PUBLIC_IPV6)
        web.answer("hello")
        web.answer("hello six")

        web.policy.openWeb().use {
            val request = web.request(web.url("news.example.com", "/today?q=secret")).tag(TaskTag::class.java, TaskTag("task-1")).build()
            assertEquals("hello", execute(request))
            assertEquals("hello six", fetch(web.url("six.example.com")))
        }

        assertEquals(listOf(PUBLIC, PUBLIC_IPV6), web.reached)
        val end = web.events.first().copy(durationMillis = null)
        assertEquals(NetworkEvent("GET", "news.example.com", "/today", 0, 5, 200, NetworkOutcome.COMPLETED, "task-1", web = true), end)
    }

    @Test
    fun aLeaseOpensTheWebOnlyToATaggedRequest() {
        web.site("news.example.com", PUBLIC)

        web.policy.openWeb().use {
            val untagged = Request.Builder().url(web.url("news.example.com")).build()
            assertEquals("news.example.com is not on the allowlist", blocked(untagged))
        }

        assertFalse(web.events.single().web)
    }

    @Test
    fun theAllowlistOpensNoHostToAWebRequest() {
        web.policy.setProfileHosts(listOf("api.example.com"))
        web.policy.setLocalServers(listOf("127.0.0.1"))

        assertEquals("Web access is not open for api.example.com", blocked(web.url("api.example.com")))
        assertEquals("Web access is not open for 127.0.0.1", blocked(web.url("127.0.0.1")))
    }

    @Test
    fun theWebClosesWithTheLastLease() {
        web.site("news.example.com", PUBLIC)
        web.answer("one")
        web.answer("two")
        val url = web.url("news.example.com")
        val first = web.policy.openWeb()
        val second = web.policy.openWeb()

        assertEquals("one", fetch(url))
        first.close()
        first.close()
        assertEquals("two", fetch(url))
        second.close()

        assertEquals("Web access is not open for news.example.com", blocked(url))
    }

    @Test
    fun plainHttpIsRefused() {
        web.site("news.example.com", PUBLIC)

        web.policy.openWeb().use {
            assertEquals("HTTPS is required for news.example.com", blocked(web.url("news.example.com", scheme = "http")))
        }

        assertEquals(emptyList<String>(), web.lookups)
    }

    @Test
    fun localNamesAreRefusedBeforeTheirLookup() {
        web.policy.openWeb().use {
            for (host in listOf("localhost", "router", "router.", "nas.local", "nas.lan", "printer.home.arpa", "vault.internal", "app.localhost")) {
                assertEquals("${host.removeSuffix(".")} is not a public host", blocked(web.url(host)))
            }
        }

        assertEquals(emptyList<String>(), web.lookups)
    }

    // OkHttp hands a host of digits and dots to the platform, which reads "127.1" as an address too.
    @Test
    fun numericPrivateAddressesAreRefusedInAnySpelling() {
        web.policy.openWeb().use {
            for (host in listOf(
                "127.0.0.1", "127.1", "10.0.0.1", "192.168.1.1", "192.168.257", "169.254.169.254", "100.64.0.1", "0.0.0.0",
                "[::1]", "[::]", "[fe80::1]", "[fd00::1]", "[::ffff:192.168.1.1]", "[64:ff9b::c0a8:101]", "[2002:c0a8:101::1]",
            )) {
                val reason = blocked(web.url(host))
                assertTrue("$host: $reason", reason!!.endsWith(" is not at a public address"))
            }
        }

        assertEquals(emptyList<String>(), web.reached)
        assertTrue(web.events.all { it.outcome == NetworkOutcome.BLOCKED && it.web })
    }

    @Test
    fun aPublicNameWithAPrivateAddressIsRefused() {
        web.site("home.example.com", "192.168.1.1")
        web.site("six.example.com", "fd00::1", "::1")

        web.policy.openWeb().use {
            assertEquals("home.example.com is not at a public address", blocked(web.url("home.example.com")))
            assertEquals("six.example.com is not at a public address", blocked(web.url("six.example.com")))
        }

        assertEquals(emptyList<String>(), web.reached)
        assertEquals("home.example.com is not at a public address", web.events.first().detail)
    }

    @Test
    fun ofAPublicAndAPrivateAddressOnlyThePublicOneIsReached() {
        web.site("mixed.example.com", "192.168.1.1", PUBLIC)
        web.answer("hello")

        web.policy.openWeb().use { assertEquals("hello", fetch(web.url("mixed.example.com"))) }

        assertEquals(listOf(PUBLIC), web.reached)
    }

    // A network's NAT64 leads to the IPv4 address that an IPv6 one holds, here 192.168.1.1 and then a public one.
    @Test
    fun anAddressBehindTheNetworksNat64IsJudgedAsItsIpv4Address() {
        web.nat64 = listOf(AddressRange.of("2001:67c:2960:6464::/96"))
        web.site("home.example.com", "192.168.1.1", "2001:67c:2960:6464::c0a8:101")
        web.site("news.example.com", "2001:67c:2960:6464::5db8:d822")
        web.answer("hello")

        web.policy.openWeb().use {
            assertEquals("home.example.com is not at a public address", blocked(web.url("home.example.com")))
            assertEquals("hello", fetch(web.url("news.example.com")))
        }

        assertEquals(listOf("2001:67c:2960:6464:0:0:5db8:d822"), web.reached)
    }

    @Test
    fun aNeighbourOnANetworkWithPublicIpv4AddressesIsRefused() {
        web.ownNetworks = listOf(AddressRange.of("198.17.5.77/24"))
        web.site("neighbour.example.com", "198.17.5.1")

        web.policy.openWeb().use {
            assertEquals("neighbour.example.com is not at a public address", blocked(web.url("neighbour.example.com")))
        }

        assertEquals(emptyList<String>(), web.reached)
    }

    // DNS rebinding: the name's second answer is a private address. One lookup serves the check and the connection, and a
    // new connection checks its own.
    @Test
    fun theAddressThatWasCheckedIsTheOneThatIsConnectedTo() {
        web.site("rebind.example.com", PUBLIC)
        web.site("rebind.example.com", "192.168.1.1")
        web.answer("hello", "Connection" to "close")

        web.policy.openWeb().use {
            assertEquals("hello", fetch(web.url("rebind.example.com")))
            assertEquals(listOf("rebind.example.com") to listOf(PUBLIC), web.lookups.toList() to web.reached.toList())

            assertEquals("rebind.example.com is not at a public address", blocked(web.url("rebind.example.com")))
        }

        assertEquals(listOf(PUBLIC), web.reached)
    }

    // The owner's local server is at an address that no web request may reach, not even over a connection that is open.
    @Test
    fun aWebRequestNeverUsesTheConnectionOfAnotherRequest() {
        val own = web.gateway(ownSockets = true)
        web.policy.setLocalServers(listOf("127.0.0.1"))
        web.answer("models")
        web.answer("secret")
        assertEquals("models", execute(Request.Builder().url(web.url("127.0.0.1")).build(), own))

        web.policy.openWeb().use {
            assertEquals("127.0.0.1 is not at a public address", blocked(web.request(web.url("127.0.0.1")).build(), own))
        }

        assertEquals(1, web.server.requestCount)
    }
}
