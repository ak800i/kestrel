package dev.kestrel.app.customization

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.tools.Capabilities
import dev.kestrel.safety.SafetySettings
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, decisions 2, 6 and 20: a benchmark session's overrides, which no other session may carry. */
class RoundOverridesTest {
    @Test
    fun screenshotsTestModeAndDataToolsAreRefusedOutsideABenchmarkSession() {
        assertThrows(IllegalArgumentException::class.java) { RoundOverrides(screenshots = ScreenshotScope.ALL_APPS) }
        assertThrows(IllegalArgumentException::class.java) { RoundOverrides(testMode = TestModeOverride.OFF) }
        assertThrows(IllegalArgumentException::class.java) { RoundOverrides(dataTools = false) }
        RoundOverrides(mode = "full-auto", benchmark = true, screenshots = ScreenshotScope.ALL_APPS, testMode = TestModeOverride.OFF, dataTools = false)
    }

    @Test
    fun aSessionsDataToolsOverrideTurnsThemOffForItsRoundsAndLeavesTestModeAsTheSettingsSay() {
        val owners = AgentSettings(safety = SafetySettings(testMode = true), datamarking = true)
        val screenOnly = RoundOverrides(mode = "full-auto", benchmark = true, testMode = TestModeOverride.OFF, dataTools = false).applied(owners)

        assertFalse(Capabilities.of(screenOnly).dataTools)
        assertTrue(screenOnly.safety.testMode)
        assertTrue(Capabilities.of(RoundOverrides.NONE.applied(owners)).dataTools)
        assertTrue(Capabilities.of(RoundOverrides(benchmark = true).applied(owners)).dataTools)
    }

    // D55: any session may set its rounds' network access, so that a live test leaves the owner's choice as it is.
    @Test
    fun aSessionsNetworkAccessTakesThePlaceOfTheOwnersForItsRounds() {
        val owners = AgentSettings(datamarking = true, network = NetworkAccess.RESTRICTED)

        assertTrue(Capabilities.of(RoundOverrides(network = NetworkAccess.FULL).applied(owners)).web)
        assertFalse(Capabilities.of(RoundOverrides(network = NetworkAccess.RESTRICTED).applied(owners.copy(network = NetworkAccess.FULL))).web)
        for (access in NetworkAccess.entries) assertEquals(access, RoundOverrides.NONE.applied(owners.copy(network = access)).network)
        val stored = Json.encodeToString(RoundOverrides.serializer(), RoundOverrides(network = NetworkAccess.FULL))
        assertTrue(stored, stored.contains("\"network\":\"full\""))
    }

    @Test
    fun aStoredSessionFromBeforeReadsAsOneThatChangesNothingOfThem() {
        val stored = Json.decodeFromString(RoundOverrides.serializer(), """{"mode":"full-auto","agentFreeAdded":[]}""")

        assertEquals(RoundOverrides(mode = "full-auto"), stored)
        val written = Json.encodeToString(RoundOverrides.serializer(), RoundOverrides(benchmark = true, screenshots = ScreenshotScope.ALL_APPS, testMode = TestModeOverride.OFF, dataTools = false))
        assertTrue(written, written.contains("\"screenshots\":\"all\"") && written.contains("\"testMode\":\"off\""))
    }
}
