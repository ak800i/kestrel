package dev.kestrel.app.agent.eyes

import dev.kestrel.agent.testing.FakeScreenshotConsent
import dev.kestrel.app.customization.ScreenshotScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plan 9B, decision 2: a benchmark session's screenshots of every app, and every other session's as asked. */
class SessionScreenshotConsentTest {
    @Test
    fun everyAppIsApprovedForTheSessionsProviderOnlyWithAllApps() = runTest {
        val approvals = FakeScreenshotConsent()
        val all = SessionScreenshotConsent(approvals) { ScreenshotScope.ALL_APPS }

        assertTrue(all.approved("com.example.any", "copilot"))
        assertTrue(all.approved("org.other.app", "anthropic"))
        assertTrue(approvals.approvals.isEmpty())
    }

    @Test
    fun askedReadsTheSessionsOwnApprovalsAsBeforeAndAnAlwaysStaysInThem() = runTest {
        val approvals = FakeScreenshotConsent()
        val asked = SessionScreenshotConsent(approvals) { ScreenshotScope.ASKED }

        assertFalse(asked.approved("com.example.any", "copilot"))
        asked.approve("com.example.any", "copilot")
        assertTrue(asked.approved("com.example.any", "copilot"))
        assertFalse(asked.approved("com.example.any", "anthropic"))
        assertEquals(setOf("com.example.any" to "copilot"), approvals.approvals)
    }
}
