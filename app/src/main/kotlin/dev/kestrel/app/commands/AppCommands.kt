package dev.kestrel.app.commands

import android.os.UserManager
import dev.kestrel.commands.AppFind
import dev.kestrel.commands.CommandResult
import dev.kestrel.commands.OpenApps
import dev.kestrel.commands.Outcome
import dev.kestrel.commands.PhoneCommand
import dev.kestrel.commands.SpokenNumbers
import dev.kestrel.commands.WorkProfile
import dev.kestrel.commands.text.LabelMatcher
import dev.kestrel.commands.text.MatchCandidate
import dev.kestrel.commands.text.MatchDecision
import dev.kestrel.commands.text.Strictness
import dev.kestrel.screen.ScreenSession
import dev.kestrel.screen.act.ActionResult

/**
 * "Open X" and "open work X" (design spec, section 9.5, and Appendix A; research r21). Kestrel matches X against the
 * launcher's apps that [LauncherCatalog] read, by the rule that routed the phrase here ([OpenApps]), and starts the match
 * through the launcher API.
 */
internal class AppCommands(environment: CommandEnvironment) {
    private val catalog = environment.apps
    private val users: UserManager? = environment.context.getSystemService(UserManager::class.java)

    suspend fun open(screen: ScreenSession, command: PhoneCommand.OpenApp, conversation: CommandConversation): CommandResult {
        val installed = catalog.current() ?: return CommandResult(Outcome.FAILED, say = PhoneCommandTexts.APPS_UNKNOWN)
        val app = when (val found = OpenApps.find(command, installed)) {
            is AppFind.One -> found.app
            is AppFind.Several -> {
                val names = found.apps.map { it.label }
                when (val answer = askAmong(conversation, PhoneCommandTexts.whichOne(names), names)) {
                    is Answer.Chosen -> found.apps[answer.index]
                    is Answer.Ends -> return answer.result
                }
            }
            is AppFind.NoWorkProfile -> return CommandResult(Outcome.FAILED, say = noWorkProfile(found.workProfile))
            // The work profile's apps are unknown, and X may name one of them.
            AppFind.Unknown -> return CommandResult(Outcome.FAILED, say = PhoneCommandTexts.APPS_UNKNOWN)
            // The routing reads a name of no app as bare speech; the apps changed since, or "again" repeats an older command.
            AppFind.None -> return CommandResult(Outcome.FAILED, say = PhoneCommandTexts.cantFindApp(command.name))
        }
        // Android shows its own dialog to turn paused work apps on.
        val paused = app.work && users?.isQuietModeEnabled(app.user) == true
        return when (val result = screen.system.openActivity(app.component, app.user)) {
            is ActionResult.Done -> CommandResult(Outcome.DONE, say = PhoneCommandTexts.WORK_APPS_PAUSED.takeIf { paused }, repeatable = true)
            is ActionResult.Failed -> CommandResult(Outcome.FAILED, show = result.reason)
        }
    }

    private fun noWorkProfile(workProfile: WorkProfile): String =
        if (workProfile == WorkProfile.UNSUPPORTED) PhoneCommandTexts.WORK_APPS_TOO_OLD else PhoneCommandTexts.NO_WORK_PROFILE
}

/** How the answer to a spoken "Which one?" ended: with the index of the chosen name, or with the command's result. */
internal sealed interface Answer {
    data class Chosen(val index: Int) : Answer

    data class Ends(val result: CommandResult) : Answer
}

/**
 * Asks [question], whose [names] are numbered from 1, and reads the answer: a number or one of the names, after [fold],
 * such as "cell" for "mobile". An answer that is neither ends the command and is read as a new utterance; an answer that
 * names two of them ends it with "Say the number."; no answer cancels it.
 */
internal suspend fun askAmong(
    conversation: CommandConversation,
    question: String,
    names: List<String>,
    fold: (String) -> String = { it },
): Answer {
    val answer = conversation.ask(question) ?: return Answer.Ends(CommandResult(Outcome.CANCELLED))
    SpokenNumbers.answer(answer)?.let { number ->
        return if (number in 1..names.size) {
            Answer.Chosen(number - 1)
        } else {
            Answer.Ends(CommandResult(Outcome.FAILED, show = PhoneCommandTexts.noChoice(number)))
        }
    }
    val candidates = names.mapIndexed { index, name -> MatchCandidate(index.toString(), listOf(name)) }
    return when (val found = LabelMatcher.decide(fold(answer), candidates, Strictness.NORMAL)) {
        is MatchDecision.Found -> Answer.Chosen(found.id.toInt())
        // Two offered items with the same name, such as two mobile numbers: only their numbers tell them apart.
        is MatchDecision.Ambiguous -> Answer.Ends(CommandResult(Outcome.FAILED, show = PhoneCommandTexts.SAY_THE_NUMBER))
        MatchDecision.NotFound -> Answer.Ends(CommandResult(Outcome.CANCELLED, passOn = answer))
    }
}
