package dev.kestrel.app.debug

import dev.kestrel.app.orchestrator.OfferAnswer
import dev.kestrel.app.orchestrator.OfferAnswers
import dev.kestrel.app.orchestrator.Requests
import dev.kestrel.commands.Command
import dev.kestrel.commands.CommandParser
import dev.kestrel.commands.Commands
import dev.kestrel.commands.InstalledApp
import dev.kestrel.commands.InstalledApps
import dev.kestrel.commands.InstantRouting
import dev.kestrel.commands.TaskPhrase
import dev.kestrel.commands.WorkProfile

/**
 * Whether what Kestrel heard leads to the action that a corpus line's text leads to (design spec, section 16.4), for the
 * hooks voice-eval and voice-expect, so that the A71's lines through the air count as the emulator's do (plan 4E): 1 or
 * 0, and - for a group without instant commands. A conversation line must stay bare speech, which acts on nothing; a
 * dictation line must stay bare and type the same words and punctuation as the text; an appendix line must be the same
 * command, with the same of the scene's [labels] and the same of the [contacts]. The lines of the "Ask Kestrel?" offer
 * (section 22.7.2) are no instant commands, and [offer] judges them apart: an offer line must stay a task phrase of the
 * text's kind, with the scene's labels as the launcher's apps, and an offer-answer line must be the same answer to the
 * offer.
 */
internal object CorpusVerdict {
    /** The groups of corpus\commands.txt whose lines are instant commands, speech that must stay bare, and dictation. */
    const val APPENDIX = "appendix"
    const val CONVERSATION = "conversation"
    const val DICTATION = "dictation"

    /** The groups of the offer's phrases and of the answers in an offer (section 22.7.2). */
    const val OFFER = "offer"
    const val OFFER_ANSWER = "offer-answer"

    fun command(group: String, expected: String, heard: String, labels: List<String>, contacts: List<String>): String {
        val said = CommandParser.parse(heard)
        val right = when (group) {
            CONVERSATION -> said == null || said is Command.Bare
            DICTATION -> said is Command.Bare && Commands.sameDictation(expected, heard)
            APPENDIX -> {
                val wanted = CommandParser.parse(expected)
                wanted != null && said != null && Commands.sameAction(wanted, said, labels, contacts)
            }
            else -> return "-"
        }
        return if (right) "1" else "0"
    }

    /** 1 or 0 for a line of the groups [OFFER] and [OFFER_ANSWER], or null for a line of any other group. */
    fun offer(group: String, expected: String, heard: String, labels: List<String>): String? {
        val right = when (group) {
            OFFER -> {
                val apps = InstalledApps(labels.map(::LauncherApp), WorkProfile.ABSENT)
                val wanted = InstantRouting.route(expected, apps, dictating = false) as? TaskPhrase
                wanted != null && (InstantRouting.route(heard, apps, dictating = false) as? TaskPhrase)?.kind == wanted.kind
            }
            OFFER_ANSWER -> answer(expected).let { it != null && answer(heard) == it }
            else -> return null
        }
        return if (right) "1" else "0"
    }

    // The answer to the offer in [text], with the name only where it starts the utterance (section 8.3).
    private fun answer(text: String): OfferAnswer? =
        Requests.read(text, spotted = false)?.let { OfferAnswers.read(text, named = false, it) }

    // An app of a scene, as the launcher shows it.
    private data class LauncherApp(override val label: String) : InstalledApp {
        override val work: Boolean get() = false
    }
}
