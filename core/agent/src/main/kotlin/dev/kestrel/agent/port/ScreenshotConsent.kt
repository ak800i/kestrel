package dev.kestrel.agent.port

/**
 * The owner's "always for this app" answers to the screenshot question, per app and provider (design D20 of sub-project
 * 5; plan 8F, "Changes to the design" 11): no customization, so a port of its own, which each context binds to its own
 * settings.
 */
interface ScreenshotConsent {
    /** Whether [packageName]'s screenshots may go to the provider [providerId] without the question. */
    suspend fun approved(packageName: String, providerId: String): Boolean

    /** Records the owner's "always" for [packageName] and the provider [providerId]. */
    suspend fun approve(packageName: String, providerId: String)
}

/** The screenshot approvals of a round that runs no task, such as "save that as": none, and an approval is a fault of its caller. */
object NoScreenshotConsent : ScreenshotConsent {
    override suspend fun approved(packageName: String, providerId: String): Boolean = false

    override suspend fun approve(packageName: String, providerId: String) = throw IllegalStateException("A round without a task approves no screenshot")
}
