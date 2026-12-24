package dev.kestrel.app.debug

import dev.kestrel.app.customization.RoundCustomizations
import dev.kestrel.app.debug.TestHooks.HookError
import dev.kestrel.app.listen.ProblemNotifications
import dev.kestrel.app.listen.StopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of plan 4D's hooks that need no device. */
class HookRulesTest {
    @Test
    fun yesCallIsRefusedOnAPhoneAndSentOnAnEmulator() {
        for (text in listOf("Yes, call.", "yes call", "Yes, call, Kestrel.")) {
            assertTrue(text, VoiceHooks.refused(text, "qcom"))
            assertFalse(text, VoiceHooks.refused(text, "ranchu"))
            assertFalse(text, VoiceHooks.refused(text, "goldfish"))
        }
        assertFalse(VoiceHooks.refused("Yes.", "qcom"))
        assertFalse(VoiceHooks.refused("Call 1234.", "qcom"))
    }

    @Test
    fun theClipboardIsEmptiedOnlyOnAnEmulator() {
        assertTrue(SessionHooks.clearRefused("qcom"))
        assertTrue(SessionHooks.clearRefused(""))
        assertFalse(SessionHooks.clearRefused("ranchu"))
        assertFalse(SessionHooks.clearRefused("goldfish"))
    }

    @Test
    fun theNoticesKindsComeFromTheirIdsAndTheStopNoticesReason() {
        assertEquals("none", SessionHooks.noticeKinds(emptyList()))
        assertEquals(
            "accessibility,battery",
            SessionHooks.noticeKinds(
                listOf(ProblemNotifications.STOPPED_ID to StopReason.BATTERY_RESTRICTED.text, ProblemNotifications.ACCESSIBILITY_ID to "x"),
            ),
        )
        assertEquals(
            "settings,stopped",
            SessionHooks.noticeKinds(listOf(ProblemNotifications.SETTINGS_ID to null, ProblemNotifications.STOPPED_ID to "Other")),
        )
    }

    @Test
    fun aTasksOptionsAreTheGivenExtras() {
        assertEquals(emptyMap<String, String>(), VoiceHooks.taskOptions(model = null, live = null))
        assertEquals(mapOf("model" to "test-model", "live" to "false"), VoiceHooks.taskOptions(model = "test-model", live = false))
        assertEquals(mapOf(DebugTaskWitness.MARKER to "maple heron"), VoiceHooks.taskOptions(model = null, live = null, marker = "maple heron"))
    }

    @Test
    fun aHooksTaskGetsAModelOnlyInAnEvaluationSession() {
        for (raw in listOf(null, "", "Not-A-Session")) {
            assertEquals(VoiceHooks.MODEL_NEEDS_SESSION, assertThrows(HookError::class.java) { VoiceHooks.modelSession(raw) }.message)
        }
        assertEquals(SESSION, VoiceHooks.modelSession(SESSION))
        assertEquals(VoiceHooks.MODEL_NEEDS_SESSION, assertThrows(HookError::class.java) { VoiceHooks.taskOptions(model = null, live = true) }.message)
        assertEquals(
            mapOf("live" to "true", RoundCustomizations.OPTION to SESSION),
            VoiceHooks.taskOptions(model = null, live = true, session = SESSION),
        )
    }

    private companion object {
        const val SESSION = "abcdefgh12345678"
    }
}
