package dev.kestrel.app.customization

import dev.kestrel.agent.AgentSettings
import dev.kestrel.agent.NetworkAccess
import dev.kestrel.agent.guidance.CustomizationContext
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
        val screenOnly = RoundOverrides(mode = "full-auto", benchmark = true, testMode = TestModeOverride.OFF, dataTools = false).applied(owners, SESSION)

        assertFalse(Capabilities.of(screenOnly).dataTools)
        assertTrue(screenOnly.safety.testMode)
        assertTrue(Capabilities.of(RoundOverrides.NONE.applied(owners, SESSION)).dataTools)
        assertTrue(Capabilities.of(RoundOverrides(benchmark = true).applied(owners, SESSION)).dataTools)
    }

    // D55: any session may set its rounds' network access, so that a live test leaves the owner's choice as it is.
    @Test
    fun aSessionsNetworkAccessTakesThePlaceOfTheOwnersForItsRounds() {
        val owners = AgentSettings(datamarking = true, network = NetworkAccess.RESTRICTED)

        assertTrue(Capabilities.of(RoundOverrides(network = NetworkAccess.FULL).applied(owners, SESSION)).web)
        assertFalse(Capabilities.of(RoundOverrides(network = NetworkAccess.RESTRICTED).applied(owners.copy(network = NetworkAccess.FULL), SESSION)).web)
        for (access in NetworkAccess.entries) assertEquals(access, RoundOverrides.NONE.applied(owners.copy(network = access), SESSION).network)
        val stored = Json.encodeToString(RoundOverrides.serializer(), RoundOverrides(network = NetworkAccess.FULL))
        assertTrue(stored, stored.contains("\"network\":\"full\""))
    }

    // D56: whatever Android allows Kestrel, an evaluation's round never reaches the owner's files.
    @Test
    fun aSessionsFileToolsWorkOnlyInTheEvaluationsFolderAndOnlyWhenItAskedForThem() {
        val allowed = AgentSettings(datamarking = true, allFiles = true)
        val none = RoundOverrides.NONE
        val files = RoundOverrides(files = true)

        assertEquals("" to true, none.filesFolder(CustomizationContext.Owner) to none.applied(allowed, CustomizationContext.Owner).allFiles)
        assertEquals(null to false, none.filesFolder(SESSION) to none.applied(allowed, SESSION).allFiles)
        assertEquals("Download/KestrelEvaluation" to true, files.filesFolder(SESSION) to files.applied(allowed, SESSION).allFiles)
        assertFalse(files.applied(allowed.copy(allFiles = false), SESSION).allFiles)
        // AndroidWorld's tasks need the files of their own AVD, kestrel-aw, which holds nothing of the owner's.
        assertEquals("", RoundOverrides(benchmark = true).filesFolder(SESSION))
    }

    @Test
    fun aStoredSessionFromBeforeReadsAsOneThatChangesNothingOfThem() {
        val stored = Json.decodeFromString(RoundOverrides.serializer(), """{"mode":"full-auto","agentFreeAdded":[]}""")

        assertEquals(RoundOverrides(mode = "full-auto"), stored)
        val written = Json.encodeToString(RoundOverrides.serializer(), RoundOverrides(benchmark = true, screenshots = ScreenshotScope.ALL_APPS, testMode = TestModeOverride.OFF, dataTools = false))
        assertTrue(written, written.contains("\"screenshots\":\"all\"") && written.contains("\"testMode\":\"off\""))
    }

    private companion object {
        val SESSION = CustomizationContext.Evaluation("0123456789abcdef0123456789abcdef")
    }
}
