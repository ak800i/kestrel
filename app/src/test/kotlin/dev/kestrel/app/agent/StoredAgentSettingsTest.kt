package dev.kestrel.app.agent

import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.app.SettingKeys
import dev.kestrel.app.settings.AdvancedSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The agent's settings as a round reads them from the store when it starts. */
class StoredAgentSettingsTest {
    // D55: restricted until the owner changes it, and a change counts from the next round.
    @Test
    fun theNextRoundReadsAChangedNetworkAccess() = runTest {
        val settings = MemorySettings.store()

        assertEquals(NetworkAccess.RESTRICTED, settings.agentSettings { false }.network)
        settings.set(SettingKeys.NETWORK_ACCESS, NetworkAccess.FULL)
        assertTrue(Capabilities.of(settings.agentSettings { false }).web)
        settings.set(SettingKeys.ADVANCED, AdvancedSettings(dataTools = false))
        assertEquals(Capabilities(dataTools = false), Capabilities.of(settings.agentSettings { false }))
        settings.set(SettingKeys.ADVANCED, AdvancedSettings())
        settings.set(SettingKeys.NETWORK_ACCESS, NetworkAccess.RESTRICTED)
        assertEquals(Capabilities(dataTools = true), Capabilities.of(settings.agentSettings { false }))
    }

    // D56: Android alone holds All-files access, so each round takes what Android says when it starts.
    @Test
    fun eachRoundAsksAndroidForAllFilesAccess() = runTest {
        val settings = MemorySettings.store()
        var granted = false
        for (now in listOf(false, true, false, true)) {
            granted = now
            assertEquals(now, Capabilities.of(settings.agentSettings { granted }).files)
        }
        settings.set(SettingKeys.ADVANCED, AdvancedSettings(dataTools = false))
        assertEquals(Capabilities(dataTools = false), Capabilities.of(settings.agentSettings { granted }))
    }

    // A choice that cannot be read opens nothing.
    @Test
    fun aDamagedNetworkAccessIsRestricted() = runTest {
        val table = MemorySettings.table()
        table.store.set(SettingKeys.NETWORK_ACCESS, NetworkAccess.FULL)
        table.damage(SettingKeys.NETWORK_ACCESS.name)

        assertEquals(NetworkAccess.RESTRICTED, table.store.agentSettings { false }.network)
    }
}
