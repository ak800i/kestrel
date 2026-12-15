package dev.kestrel.app.agent.eyes

import dev.kestrel.agent.port.ScreenshotConsent
import dev.kestrel.app.customization.ScreenshotScope

/**
 * An evaluation session's screenshot consent (plan 9B, decision 2): with [ScreenshotScope.ALL_APPS], which only a
 * benchmark session on a verified kestrel-aw carries, every app's screenshots may go to the session's provider without the
 * question; with [ScreenshotScope.ASKED] it is the session's own [approvals], as before. Every rule that refuses a
 * screenshot before consent is asked stays where it is (the agent's launch and front checks, a model without images, and
 * the eyes' refusal of the home screen, the recent apps and a secure window), so this consent never reaches those screens.
 * [scope] is read at each question, from the session's own stored overrides.
 */
internal class SessionScreenshotConsent(private val approvals: ScreenshotConsent, private val scope: suspend () -> ScreenshotScope) : ScreenshotConsent {
    override suspend fun approved(packageName: String, providerId: String): Boolean =
        scope() == ScreenshotScope.ALL_APPS || approvals.approved(packageName, providerId)

    override suspend fun approve(packageName: String, providerId: String) = approvals.approve(packageName, providerId)

    override fun toString(): String = "SessionScreenshotConsent($approvals)"
}
