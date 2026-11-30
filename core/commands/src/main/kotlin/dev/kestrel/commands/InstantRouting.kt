package dev.kestrel.commands

/**
 * What [InstantRouting] makes of an utterance without Kestrel's name (design spec, sections 9.5 and 22.7.2). [command]
 * is what the executor runs: the instant command, or [Command.Bare] for bare speech, a [TaskPhrase] included, which
 * dictation types and which otherwise acts only as a strict bare label.
 */
sealed interface Route {
    val command: Command

    /** An instant command, or bare speech that no rule reads. */
    data class Instant(override val command: Command) : Route
}

/**
 * Bare speech that is clearly a task for the phone (design spec, section 22.7.2): an unnamed "open" or "launch" phrase
 * that is no instant command, and that is an app and a task ([Kind.APP_AND_TASK], "Open Gmail and find emails from
 * Turkish Airlines") or names no app in three words or more ([Kind.NO_APP], "Open the email from Turkish Airlines"). It
 * runs as the bare speech [command] is; the Orchestrator may then offer to ask the agent. Its text form shows no words.
 */
data class TaskPhrase(override val command: Command.Bare, val kind: Kind) : Route {
    enum class Kind { APP_AND_TASK, NO_APP }

    /** The words as the recogniser wrote them, which the offer shows and the agent would get. */
    val text: String get() = command.text

    override fun toString() = "TaskPhrase($kind, ${command.text.length} characters)"
}

/**
 * Decides, before anything acts or speaks, what an utterance without Kestrel's name is for the instant commands (design
 * spec, section 9.5). Every phrase is read by [CommandParser]; an "open X" or "launch X" stays an instant command only
 * when X names an app among [InstalledApps] by the open command's own rule ([OpenApps]). Otherwise the phrase is no
 * command but bare speech, as any phrase that no rule reads: dictation types it, and otherwise it acts only as a strict
 * bare label (sections 9.6 and 9.7); such a phrase is a [TaskPhrase] when it is clearly a task (section 22.7.2). The
 * spoken punctuation of dictation ("open quote") and every other command stay as the parser reads them. While dictation
 * is on, only an app's exact name makes "open X" a command, so that dictated text is typed; otherwise a near miss of the
 * recogniser still names the app. With Kestrel's name, the words go to the conversation whole and never reach this.
 */
object InstantRouting {
    // Section 22.7.2: a phrase that names no app is a task from three words of X on, so that a short misheard name stays
    // the near miss that the matcher answers with "Which one?" or nothing.
    private const val NO_APP_WORDS = 3

    /**
     * The route of [text], or null when it has no words. [installed] is null while the apps are unknown, before their
     * first read or while Android does not give them; an "open X" then stays an instant command, which reads them itself.
     * [dictating]: dictation would type [text] into the focused field, as the executor's text part reads it.
     */
    fun route(text: String, installed: InstalledApps<InstalledApp>?, dictating: Boolean): Route? {
        val command = CommandParser.parse(text) ?: return null
        if (command !is PhoneCommand.OpenApp || installed == null) return Route.Instant(command)
        val bare = Command.Bare.of(text.trim())
        // While dictating, words that name no known app are typed, also while the work profile's apps are unknown.
        return when (val found = OpenApps.find(command, installed, exact = dictating)) {
            AppFind.None -> {
                // While dictating, find() read only exact names; the kind reads the open command's normal rule.
                val named = if (dictating) OpenApps.find(command, installed) else found
                taskKind(command, installed, named)?.let { TaskPhrase(bare, it) } ?: Route.Instant(bare)
            }
            AppFind.Unknown -> Route.Instant(if (dictating) bare else command)
            else -> Route.Instant(command)
        }
    }

    // The kind of a phrase that names no app by the open command's own rule, whose result is [found]; a near miss of an
    // app's name, which [found] names, is none.
    private fun taskKind(command: PhoneCommand.OpenApp, installed: InstalledApps<InstalledApp>, found: AppFind<InstalledApp>): TaskPhrase.Kind? = when {
        OpenApps.namesAnAppAndATask(command, installed) -> TaskPhrase.Kind.APP_AND_TASK
        found == AppFind.None && OpenApps.nameWords(command) >= NO_APP_WORDS -> TaskPhrase.Kind.NO_APP
        else -> null
    }
}
