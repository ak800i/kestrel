package dev.kestrel.commands

/**
 * Decides, before anything acts or speaks, what an utterance without Kestrel's name is for the instant commands (design
 * spec, section 9.5). Every phrase is read by [CommandParser]; an "open X" or "launch X" stays an instant command only
 * when X names an app among [InstalledApps] by the open command's own rule ([OpenApps]). Otherwise the phrase is no
 * command but bare speech, as any phrase that no rule reads: dictation types it, and otherwise it acts only as a strict
 * bare label (sections 9.6 and 9.7). The spoken punctuation of dictation ("open quote") and every other command stay as
 * the parser reads them. While dictation is on, only an app's exact name makes "open X" a command, so that dictated text
 * is typed; otherwise a near miss of the recogniser still names the app. With Kestrel's name, the words go to the
 * conversation whole and never reach this.
 */
object InstantRouting {
    /**
     * The command of [text], or null when it has no words. [installed] is null while the apps are unknown, before their
     * first read or while Android does not give them; an "open X" then stays an instant command, which reads them itself.
     * [dictating]: a text field has the focus and dictation types into it, as the executor's text part reads it.
     */
    fun route(text: String, installed: InstalledApps<InstalledApp>?, dictating: Boolean): Command? {
        val command = CommandParser.parse(text) ?: return null
        if (command !is PhoneCommand.OpenApp || installed == null) return command
        // While dictating, words that name no known app are typed, also while the work profile's apps are unknown.
        return when (OpenApps.find(command, installed, exact = dictating)) {
            AppFind.None -> Command.Bare.of(text.trim())
            AppFind.Unknown -> if (dictating) Command.Bare.of(text.trim()) else command
            else -> command
        }
    }
}
