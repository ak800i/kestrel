package dev.kestrel.commands

/** Where an utterance that reaches the instant commands goes (design spec, section 9.5). */
sealed interface Route {
    /** An instant command, or a bare text, which the executor runs. */
    data class Instant(val command: Command) : Route

    /**
     * The owner's words, whole and unchanged, are a command for the agent, as after Kestrel's name: an "open" or "launch"
     * phrase whose words after the verb name no installed app, such as "Open Gmail and find emails from Turkish
     * Airlines".
     */
    data object Agent : Route
}

/**
 * Decides, before anything acts or speaks, whether an utterance is an instant command (design spec, section 9.5). Every
 * phrase is read by [CommandParser]; an "open X" or "launch X" stays an instant command only when X, all of it, names an
 * app among [InstalledApps] by the open command's own rule ([OpenApps]), and goes to the agent otherwise. The spoken
 * punctuation of dictation ("open quote") and every other command stay as the parser reads them.
 */
object InstantRouting {
    /**
     * The route of [text], or null when it has no words. [installed] is null until the apps have been read once; an
     * "open X" then stays an instant command, which reads them itself.
     */
    fun route(text: String, installed: InstalledApps<InstalledApp>?): Route? {
        val command = CommandParser.parse(text) ?: return null
        if (command is PhoneCommand.OpenApp && installed != null && OpenApps.find(command, installed) == AppFind.None) return Route.Agent
        return Route.Instant(command)
    }
}
