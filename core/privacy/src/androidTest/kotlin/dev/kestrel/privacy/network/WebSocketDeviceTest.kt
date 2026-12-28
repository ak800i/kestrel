package dev.kestrel.privacy.network

import android.net.ConnectivityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * What the web requests' sockets need from Android itself: its TLS over a [PublicSocket], and the networks' addresses. The
 * test's server is on the device, so no request leaves it.
 */
@RunWith(AndroidJUnit4::class)
class WebSocketDeviceTest {
    private val web = FakeWeb()
    private val gateway = web.gateway()

    @After
    fun close() = web.close()

    private fun fetch(host: String): String =
        gateway.callFactory.newCall(web.request(web.url(host)).build()).execute().use { it.body.string() }

    @Test
    fun aSiteWithItsOwnCertificateIsRead() {
        web.site("news.example.com", FakeWeb.PUBLIC)
        web.answer("hello")

        web.policy.openWeb().use { assertEquals("hello", fetch("news.example.com")) }

        assertEquals(listOf(FakeWeb.PUBLIC), web.reached)
    }

    @Test
    fun aSiteWithAnotherHostsCertificateIsRefused() {
        web.site("news.example.org", FakeWeb.PUBLIC)
        web.answer("hello")

        web.policy.openWeb().use { assertThrows(SSLPeerUnverifiedException::class.java) { fetch("news.example.org") } }

        assertEquals(listOf(FakeWeb.PUBLIC), web.reached)
        assertEquals(0, web.server.requestCount)
    }

    // Asserts without the addresses, which are the device's own.
    @Test
    fun androidGivesTheNetworksThatThePhoneIsOnAndTheirNat64() {
        val connectivity = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(ConnectivityManager::class.java)
        val properties = connectivity.getLinkProperties(connectivity.activeNetwork)!!
        val networks = connectedNetworks()

        assertTrue(properties.linkAddresses.isNotEmpty())
        assertTrue(properties.linkAddresses.all { own -> networks.any { own.address.address in it } })
        assertEquals(properties.nat64Prefix != null, Nat64Prefixes.reportedBy(connectivity).ofDefaultNetwork)
    }
}
