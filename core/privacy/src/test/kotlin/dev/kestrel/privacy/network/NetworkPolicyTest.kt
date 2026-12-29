package dev.kestrel.privacy.network

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class NetworkPolicyTest {
    private val policy = NetworkPolicy()

    @Test
    fun allowsProfileHostsOverHttps() {
        policy.setProfileHosts(listOf("API.Example.com"))

        assertEquals(PolicyDecision.Allowed, policy.check("https://api.example.com/v1/chat".toHttpUrl()))
    }

    @Test
    fun blocksPlainHttpToProfileHosts() {
        policy.setProfileHosts(listOf("api.example.com"))

        assertEquals(
            PolicyDecision.Blocked("HTTPS is required for api.example.com"),
            policy.check("http://api.example.com/".toHttpUrl()),
        )
    }

    @Test
    fun blocksHostsOutsideTheAllowlist() {
        policy.setProfileHosts(listOf("api.example.com"))

        assertEquals(
            PolicyDecision.Blocked("tracker.example.net is not on the allowlist"),
            policy.check("https://tracker.example.net/".toHttpUrl()),
        )
    }

    @Test
    fun allowsLocalServersOverPlainHttp() {
        policy.setLocalServers(listOf("192.168.1.20"))

        assertEquals(PolicyDecision.Allowed, policy.check("http://192.168.1.20:1234/v1/models".toHttpUrl()))
    }

    @Test
    fun refusesPublicHostsAsLocalServers() {
        val error = assertThrows(IllegalArgumentException::class.java) { policy.setLocalServers(listOf("example.com")) }

        assertEquals("example.com is not a local-network or localhost address", error.message)
    }

    @Test
    fun temporaryHostsAreAllowedUntilEveryLeaseCloses() {
        val url = "https://login.example.com/device".toHttpUrl()
        val first = policy.openTemporaryHosts(listOf("login.example.com"))
        val second = policy.openTemporaryHosts(listOf("login.example.com"))

        first.close()
        first.close()
        assertEquals(PolicyDecision.Allowed, policy.check(url))

        second.close()
        assertEquals(PolicyDecision.Blocked("login.example.com is not on the allowlist"), policy.check(url))
    }

    @Test
    fun temporaryLocalServersAllowPlainHttpUntilEveryLeaseCloses() {
        val url = "http://192.168.1.30:8000/v1/models".toHttpUrl()
        val first = policy.openTemporaryLocalServers(listOf("192.168.1.30"))
        val second = policy.openTemporaryLocalServers(listOf("192.168.1.30"))

        assertEquals(PolicyDecision.Allowed, policy.check(url))
        first.close()
        first.close()
        assertEquals(PolicyDecision.Allowed, policy.check(url))

        second.close()
        assertEquals(PolicyDecision.Blocked("192.168.1.30 is not on the allowlist"), policy.check(url))
    }

    @Test
    fun temporaryLocalServersRefusePublicHosts() {
        val error = assertThrows(IllegalArgumentException::class.java) { policy.openTemporaryLocalServers(listOf("example.com")) }

        assertEquals("example.com is not a local-network or localhost address", error.message)
        assertEquals(PolicyDecision.Blocked("example.com is not on the allowlist"), policy.check("https://example.com/".toHttpUrl()))
    }

    @Test
    fun plainHttpToAHostThatIsNotAllowedIsRefusedAsNotAllowed() {
        policy.setProfileHosts(listOf("api.example.com"))

        assertEquals(
            PolicyDecision.Blocked("tracker.example.net is not on the allowlist"),
            policy.check("http://tracker.example.net/".toHttpUrl()),
        )
    }

    @Test
    fun configuredHostsTakeTheFormOfAUrlsHost() {
        policy.setProfileHosts(listOf("Bücher.example", "API.example.com."))
        policy.setLocalServers(listOf("[FD00:0:0:0:0:0:0:1]", "studio.local."))

        assertEquals(PolicyDecision.Allowed, policy.check("https://xn--bcher-kva.example/".toHttpUrl()))
        assertEquals(PolicyDecision.Allowed, policy.check("https://api.example.com/".toHttpUrl()))
        assertEquals(PolicyDecision.Allowed, policy.check("http://[fd00::1]:8000/v1/models".toHttpUrl()))
        assertEquals(PolicyDecision.Allowed, policy.check("http://studio.local:1234/".toHttpUrl()))
    }

    @Test
    fun aConfiguredHostThatIsNotAHostNameIsRefusedWithoutItsText() {
        policy.setProfileHosts(listOf("api.example.com"))

        for (junk in listOf("api.example.com/v1?key=secret", "exa mple.com", "")) {
            val error = assertThrows(IllegalArgumentException::class.java) { policy.setProfileHosts(listOf("other.example.com", junk)) }
            assertEquals("A configured host is not a valid host name", error.message)
        }
        assertThrows(IllegalArgumentException::class.java) { policy.openTemporaryHosts(listOf("exa mple.com")) }
        assertEquals(PolicyDecision.Allowed, policy.check("https://api.example.com/".toHttpUrl()))
        assertEquals(
            PolicyDecision.Blocked("other.example.com is not on the allowlist"),
            policy.check("https://other.example.com/".toHttpUrl()),
        )
    }

    @Test
    fun theModelHostsAreAllowedOnlyToTheModelDownloadAndOnlyOverHttps() {
        policy.setModelHosts(listOf("huggingface.co", "*.hf.co"))

        assertEquals(PolicyDecision.Allowed, policy.check("https://huggingface.co/x/resolve/1/model.onnx".toHttpUrl(), modelDownload = true))
        assertEquals(PolicyDecision.Allowed, policy.check("https://us.aws.cdn.hf.co/xet-bridge-us/abc".toHttpUrl(), modelDownload = true))
        assertEquals(PolicyDecision.Blocked("huggingface.co is not on the allowlist"), policy.check("https://huggingface.co/".toHttpUrl()))
        assertEquals(PolicyDecision.Blocked("hf.co is not on the allowlist"), policy.check("https://hf.co/".toHttpUrl(), modelDownload = true))
        assertEquals(
            PolicyDecision.Blocked("hf.co.example.net is not on the allowlist"),
            policy.check("https://hf.co.example.net/".toHttpUrl(), modelDownload = true),
        )
        assertEquals(
            PolicyDecision.Blocked("HTTPS is required for huggingface.co"),
            policy.check("http://huggingface.co/".toHttpUrl(), modelDownload = true),
        )
    }

    @Test
    fun aModelHostMustBeAHostNameOrADomainPattern() {
        policy.setModelHosts(listOf("github.com"))

        assertThrows(IllegalArgumentException::class.java) { policy.setModelHosts(listOf("*")) }
        assertThrows(IllegalArgumentException::class.java) { policy.setModelHosts(listOf("github.com", "*.co.*")) }
        // A refused list keeps the hosts that the policy had.
        assertEquals(PolicyDecision.Allowed, policy.check("https://github.com/a".toHttpUrl(), modelDownload = true))
    }

    // D57: the update has GitHub's API and its asset servers for itself, and nothing of the allowlist.
    @Test
    fun anUpdateReachesOnlyGitHubsHostsAndOverHttps() {
        policy.setProfileHosts(listOf("api.example.com"))
        policy.setModelHosts(listOf("github.com"))
        fun decide(url: String, tag: UpdateTag) = policy.checkUpdate(url.toHttpUrl(), tag)

        assertEquals(PolicyDecision.Allowed, decide("https://api.github.com/repos/a/b/releases/latest", UpdateTag.CHECK))
        assertEquals(PolicyDecision.Allowed, decide("https://api.github.com/repos/a/b/releases/assets/1", UpdateTag.DOWNLOAD))
        assertEquals(PolicyDecision.Allowed, decide("https://release-assets.githubusercontent.com/x?sig=1", UpdateTag.DOWNLOAD))
        for (host in listOf("release-assets.githubusercontent.com", "github.com")) {
            assertEquals(PolicyDecision.Blocked("$host is not a host of Kestrel's updates"), decide("https://$host/x", UpdateTag.CHECK))
        }
        for (host in listOf("api.example.com", "github.com", "raw.githubusercontent.com", "release-assets.githubusercontent.com.example.net")) {
            assertEquals(PolicyDecision.Blocked("$host is not a host of Kestrel's updates"), decide("https://$host/x", UpdateTag.DOWNLOAD))
        }
        assertEquals(PolicyDecision.Blocked("HTTPS is required for api.github.com"), decide("http://api.github.com/", UpdateTag.CHECK))
    }

    @Test
    fun noOtherRequestReachesTheUpdatesHosts() {
        for (host in UpdateHosts.of(UpdateTag.DOWNLOAD)) {
            assertEquals(PolicyDecision.Blocked("$host is not on the allowlist"), policy.check("https://$host/".toHttpUrl()))
            assertEquals(PolicyDecision.Blocked("$host is not on the allowlist"), policy.check("https://$host/".toHttpUrl(), modelDownload = true))
        }
    }

    // Each host of the update has its reason in the audit's rules, and the rules name no other.
    @Test
    fun theAuditsRulesNameTheUpdatesHosts() {
        val rules = File("../../audit/rules.txt").readLines().filter { it.startsWith("allow-update-host ") }.map { it.split(' ')[1] }

        assertEquals(UpdateHosts.of(UpdateTag.DOWNLOAD), rules.toSet())
    }
}
