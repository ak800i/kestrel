package dev.kestrel.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kestrel.app.customization.LegacyKeys
import dev.kestrel.app.settings.StoredSettingsData
import dev.kestrel.conversation.engine.HistoryDeletion
import dev.kestrel.conversation.model.ConversationId
import dev.kestrel.privacy.db.KestrelDatabase
import dev.kestrel.privacy.logs.NetworkOutcome
import dev.kestrel.privacy.network.BlockedRequestException
import dev.kestrel.privacy.network.PolicyDecision
import dev.kestrel.privacy.settings.SettingKey
import dev.kestrel.privacy.settings.StoredSetting
import dev.kestrel.providers.catalog.AuthMethod
import dev.kestrel.providers.catalog.LocalServerKind
import dev.kestrel.providers.profiles.Profile
import dev.kestrel.providers.profiles.ProfileModel
import dev.kestrel.providers.profiles.ProvidersSetting
import dev.kestrel.safety.SafetySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections

@RunWith(AndroidJUnit4::class)
class AppGraphTest {
    private val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KestrelApplication).graph

    @Test
    fun blockedRequestIsWrittenToTheEncryptedNetworkLog() = runBlocking {
        graph.logs.deleteHistory()
        val request = Request.Builder().url("https://tracker.example.net/collect").build()

        assertThrows(BlockedRequestException::class.java) { graph.network.callFactory.newCall(request).execute() }

        // The entry is written when the request starts and completed when it ends (design D14 of sub-project 6).
        val entry = withTimeout(5_000) {
            var entries = graph.logs.network()
            while (entries.isEmpty() || entries.single().event.outcome == NetworkOutcome.RUNNING) {
                delay(50)
                entries = graph.logs.network()
            }
            entries.single()
        }
        assertEquals(NetworkOutcome.BLOCKED, entry.event.outcome)
        assertEquals("tracker.example.net", entry.event.host)
    }

    @Test
    fun plainHttpRequestReachesALoopbackServerAndIsLogged() = runBlocking {
        requestLocalServerOverPlainHttp("127.0.0.1")
    }

    @Test
    fun cleartextPolicyAllowsPlainHttpToALocalNetworkAddress() = runBlocking {
        // Android 17 allows plain HTTP to loopback by default, but not to local-network addresses, so this
        // test needs the network security config. The server listens on the device's own address, so the
        // request never leaves the device. Servers on other machines also need the runtime permission
        // ACCESS_LOCAL_NETWORK (design spec, section 13.6), which Kestrel does not request yet.
        val address = NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.asSequence() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
        assumeTrue("The device has no local-network IPv4 address", address != null)
        requestLocalServerOverPlainHttp(address!!)
    }

    private suspend fun requestLocalServerOverPlainHttp(host: String) {
        graph.logs.deleteHistory()
        val server = MockWebServer()
        server.start(InetAddress.getByName(host), 0)
        try {
            // A lease, because AppGraph's allowlist job replaces the local servers with those of the provider profiles at
            // start and after each change of the profiles (design D11 and D16 of sub-project 4).
            graph.networkPolicy.openTemporaryLocalServers(listOf(host)).use {
                server.enqueue(MockResponse.Builder().body("hello").build())
                val request = Request.Builder().url("http://$host:${server.port}/v1/models?key=secret").build()

                val response = graph.network.callFactory.newCall(request).execute()

                assertEquals(200 to "hello", response.use { it.code to it.body.string() })
            }
            val entry = withTimeout(5_000) {
                var local = graph.logs.network().firstOrNull { it.event.host == host }
                while (local == null || local.event.outcome == NetworkOutcome.RUNNING) {
                    delay(50)
                    local = graph.logs.network().firstOrNull { it.event.host == host }
                }
                local
            }
            assertEquals(NetworkOutcome.COMPLETED, entry.event.outcome)
            assertEquals(200, entry.event.status)
            assertEquals("/v1/models", entry.event.path)
        } finally {
            server.close()
        }
    }

    /** A profile with its own public address on a test host; no request is sent to it. */
    private fun proxy(id: String, host: String) = Profile(
        id = id, name = "Test", providerId = "litellm", choiceId = "litellm-server", method = AuthMethod.SERVER_ADDRESS,
        credentialId = null, baseUrl = "https://$host/v1", lightweight = ProfileModel("a"), versatile = ProfileModel("b"),
    )

    private val lan = proxy("test-allowlist-lan", "unused.test").copy(
        providerId = "ollama",
        choiceId = "ollama-server",
        baseUrl = "http://192.168.77.5:11434",
        localServer = LocalServerKind.OLLAMA,
    )

    private val first = "https://allowlist-one.kestrel.test/v1/chat/completions".toHttpUrl()
    private val second = "https://allowlist-two.kestrel.test/v1/chat/completions".toHttpUrl()
    private val local = "http://192.168.77.5:11434/api/chat".toHttpUrl()

    private fun decisions() = listOf(first, second, local).map { graph.networkPolicy.check(it) }

    private suspend fun awaitApplied(setting: ProvidersSetting) {
        withTimeout(5_000) { graph.appliedProviders.first { it == setting } }
    }

    /**
     * Changes the stored provider setting for [block] with test profiles only, and puts the owner's setting back afterwards
     * (design D15 of sub-project 4).
     */
    private fun withProviderSetting(block: suspend CoroutineScope.(ProvidersSetting) -> Unit) = runBlocking {
        val original = graph.settings.get(SettingKeys.PROVIDERS)
        try {
            block(original)
        } finally {
            graph.settings.set(SettingKeys.PROVIDERS, original)
            awaitApplied(original)
        }
    }

    @Test
    fun aChangedProviderSettingIsOnTheAllowlistBeforeItIsPublished() = withProviderSetting { original ->
        val added = original.copy(profiles = original.profiles + proxy("test-allowlist-1", "allowlist-one.kestrel.test"))
        val changed = original.copy(profiles = original.profiles + proxy("test-allowlist-1", "allowlist-two.kestrel.test") + lan)
        // Unconfined, so that the check runs inside the publishing call, before the job's next line.
        val seen = Collections.synchronizedMap(mutableMapOf<ProvidersSetting, List<PolicyDecision>>())
        val watcher = launch(Dispatchers.Unconfined) {
            graph.appliedProviders.collect { if (it == added || it == changed) seen.putIfAbsent(it, decisions()) }
        }
        try {
            graph.settings.set(SettingKeys.PROVIDERS, added)
            awaitApplied(added)
            graph.settings.set(SettingKeys.PROVIDERS, changed)
            awaitApplied(changed)
        } finally {
            watcher.cancel()
        }

        val allowed = PolicyDecision.Allowed
        assertEquals(
            listOf(
                allowed,
                PolicyDecision.Blocked("allowlist-two.kestrel.test is not on the allowlist"),
                PolicyDecision.Blocked("192.168.77.5 is not on the allowlist"),
            ),
            seen[added],
        )
        assertEquals(listOf(PolicyDecision.Blocked("allowlist-one.kestrel.test is not on the allowlist"), allowed, allowed), seen[changed])
    }

    @Test
    fun aRemovedProfileTakesItsHostsOffTheAllowlist() = withProviderSetting { original ->
        val added = original.copy(profiles = original.profiles + proxy("test-allowlist-1", "allowlist-one.kestrel.test") + lan)
        graph.settings.set(SettingKeys.PROVIDERS, added)
        awaitApplied(added)
        assertEquals(
            listOf(PolicyDecision.Allowed, PolicyDecision.Blocked("allowlist-two.kestrel.test is not on the allowlist"), PolicyDecision.Allowed),
            decisions(),
        )

        graph.settings.set(SettingKeys.PROVIDERS, original)
        awaitApplied(original)

        assertEquals(
            listOf(
                PolicyDecision.Blocked("allowlist-one.kestrel.test is not on the allowlist"),
                PolicyDecision.Blocked("allowlist-two.kestrel.test is not on the allowlist"),
                PolicyDecision.Blocked("192.168.77.5 is not on the allowlist"),
            ),
            decisions(),
        )
    }

    @Test
    fun settingsSurviveTheEncryptedStore() = runBlocking {
        // A test-only key, so that the real safety settings keep test mode on during all testing (D25).
        val key = SettingKey("test.safety", SafetySettings.serializer(), SafetySettings())

        graph.settings.set(key, SafetySettings(testMode = false))

        assertEquals(SafetySettings(testMode = false), graph.settings.get(key))
    }

    // Plan 8A: the install of this build migrated Kestrel's own database to version 5, whose transcript's table the graph's
    // store reads through the encrypted store; nothing of an event is printed, and no conversation of the owner's is read.
    @Test
    fun theGraphsTranscriptReadsKestrelsTableOfTurnEvents() = runBlocking {
        assertTrue(graph.conversationTranscript.page(ConversationId.random(), limit = 1).isEmpty())
    }

    // Plan 8C: the install of this build migrated Kestrel's own database to version 6; the graph's store of customizations
    // reads its four tables with the owner's key, and every row that it holds passes its check. Nothing of a file is printed.
    @Test
    fun theGraphsStoreOfCustomizationsReadsItsTablesInKestrelsDatabase() = runBlocking {
        assertEquals(0, graph.customizations.view().unreadable)
    }

    // Plan 8E, and plan 8F's routines: the start converted the owner's memory before the restore: the three domains are
    // marked, and no old key is left.
    @Test
    fun theStartConvertedTheOwnersMemory() = runBlocking {
        // KestrelApplication's start runs the conversion and then the restore in one coroutine, so once the restore has
        // run the conversion has ended; without this wait the test would race the start (review I2 of Task 10).
        graph.conversations.awaitRestored()
        // Strict reads, which never repair: a marker or a key that fails its check is reported, never deleted by this check.
        val markers = graph.settings.read(SettingKeys.CUSTOMIZATION_CONVERTED)
        assertTrue(markers is StoredSetting.Value)
        assertEquals(setOf("facts", "route-notes", "routines"), (markers as StoredSetting.Value).value.map { it.domain }.toSet())
        assertEquals(StoredSetting.Absent, graph.settings.read(LegacyKeys.FACTS))
        assertEquals(StoredSetting.Absent, graph.settings.read(LegacyKeys.ROUTE_NOTES))
        assertEquals(StoredSetting.Absent, graph.settings.read(LegacyKeys.ROUTINES))
        assertEquals(StoredSetting.Absent, graph.settings.read(LegacyKeys.SIGNATURES))
    }

    // Spec 13.5 and D17 (plan 8F, Task 6, behaviour 11): "Delete history", as the settings run it on the real graph, deletes
    // the names of the contacts that recent tasks found with the history. The names that were there before are put back.
    @Test
    fun deleteHistoryDeletesTheFoundContacts() = runBlocking {
        // Read strictly first: a row that fails its check stays as it is, and the test changes nothing.
        val stored = graph.settings.read(SettingKeys.FOUND_CONTACTS)
        assertTrue("the found contacts cannot be read", stored !is StoredSetting.Unreadable)
        val kept = (stored as? StoredSetting.Value)?.value ?: SettingKeys.FOUND_CONTACTS.default
        try {
            graph.recentContacts.add(listOf("Kestrel Test Contact"))
            assertTrue(graph.recentContacts.names().isNotEmpty())

            val deletion = StoredSettingsData(graph, InstrumentationRegistry.getInstrumentation().targetContext).deleteHistory()

            // Counts only: the names are never printed.
            assertEquals(HistoryDeletion.DELETED, deletion)
            assertEquals(0, graph.recentContacts.names().size)
        } finally {
            graph.settings.set(SettingKeys.FOUND_CONTACTS, kept)
        }
    }

    // Plan 7C: the install of this build migrates Kestrel's own database to the build's version (version 3 from plan 7C,
    // version 4 from plan 6D); the graph's store reads its table through the archive, and a read that failed would throw
    // here. Nothing of a conversation is printed.
    @Test
    fun theGraphsConversationStoreReadsKestrelsDatabaseAtItsCurrentVersion() = runBlocking {
        graph.conversationStore.list()

        assertEquals(
            KestrelDatabase.VERSION,
            KestrelDatabase.get(InstrumentationRegistry.getInstrumentation().targetContext).openHelper.readableDatabase.version,
        )
    }
}
