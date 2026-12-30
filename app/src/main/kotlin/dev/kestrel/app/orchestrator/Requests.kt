package dev.kestrel.app.orchestrator

import dev.kestrel.commands.Command
import dev.kestrel.commands.CommandParser
import dev.kestrel.commands.text.Normalizer
import dev.kestrel.conversation.model.InputIntent
import dev.kestrel.safety.TaskAllowance

/** What a transcript asks of Kestrel itself (design spec, sections 8.3, 8.5 and 11.10, and Appendix A). */
sealed interface Request {
    /**
     * "Kestrel, [task]". [text] is the task as the owner said it, without the name. [nearWakeUp]: the words are two words
     * away from "wake up", as in "Kestrel, sign up", so that Kestrel starts no task with them while it is paused (plan
     * 4E). Whether "stop" or "cancel" came before the name, as in "Stop. Kestrel, open Viber.", is
     * [Requests.stopsFirst], for every request.
     */
    data class Task(val text: String, val nearWakeUp: Boolean = false) : Request {
        override fun toString() = "Task(${text.length} characters)"
    }

    /** "Kestrel" on its own: Kestrel answers "Yes?" and takes the next utterance as the task. */
    data object Name : Request

    /** "Kestrel, wake up": back from the paused mode to listening. */
    data object WakeUp : Request

    /** "Stop" or "cancel"; [named] when the owner also said "Kestrel", as in "Kestrel, stop" or "Stop it, Kestrel". */
    data class Stop(val named: Boolean) : Request

    /** "Stop listening": the paused mode. */
    data object PauseListening : Request

    /** "Stop Kestrel", or "Kestrel, turn off": off. */
    data object TurnOff : Request

    /** "Kestrel, open settings" or "Kestrel settings": Kestrel's settings app (section 15). */
    data object OpenSettings : Request

    /**
     * "Kestrel, continue", only as the whole request after the name, with "please" allowed: it ends a hand-over (design D2
     * and D15 of sub-project 5).
     */
    data object Continue : Request

    /**
     * "Kestrel, delete history" (or "delete the history", "delete my history", "clear history"): after a spoken yes,
     * both logs are deleted (design D2 of sub-project 5; spec 13.5).
     */
    data object DeleteHistory : Request

    /** "Kestrel, check for updates": whether GitHub has a newer Kestrel (D57). */
    data object CheckForUpdates : Request

    /** "Kestrel, update yourself": the download of the newest release, which the owner then installs (D57). */
    data object UpdateKestrel : Request

    /**
     * A request about Kestrel's memory, which is read on the phone so that the owner's words go to no provider (design D2,
     * D22 and D23 of sub-project 5). Kestrel asks the owner before it changes anything.
     */
    sealed interface Memory : Request

    /** "Kestrel, remember that [key] is [value]". */
    data class Remember(val key: String, val value: String) : Memory {
        override fun toString() = "Remember(${key.length} and ${value.length} characters)"
    }

    /** "Kestrel, forget [key]". */
    data class Forget(val key: String) : Memory {
        override fun toString() = "Forget(${key.length} characters)"
    }

    /** "Kestrel, save that as [name]": the last finished task becomes a routine (design D23 of sub-project 5). */
    data class SaveRoutine(val name: String) : Memory {
        override fun toString() = "SaveRoutine(${name.length} characters)"
    }

    /**
     * "Kestrel, new conversation" or "start a new conversation": the open conversation closes, and the next command opens
     * a new one (design 6.8 of sub-project 7).
     */
    data object NewConversation : Request

    /**
     * "Kestrel, continue the conversation about [topic]", also "continue our conversation" or "go back to the
     * conversation", with the owner's own words and letter case; without "about", [topic] is null and the newest closed
     * conversation continues (design 9.6 and D23 of sub-project 7).
     */
    data class ContinuePast(val topic: String?) : Request {
        override fun toString() = "ContinuePast(${topic?.let { "${it.length} characters" } ?: "no topic"})"
    }

    /** A call command (section 8.7), which [Requests.readCall] reads while a call rings or lasts. */
    sealed interface Call : Request

    /** "Answer", or "answer on speaker" ([speaker]), while a call rings. */
    data class Answer(val speaker: Boolean) : Call

    /** "Decline", while a call rings. */
    data object Decline : Call

    /** "Kestrel, hang up", during a call. */
    data object HangUp : Call

    /** "Kestrel, mute", during a call: the in-call screen's mute control, which stays on when it is on already. */
    data object Mute : Call

    /** "Kestrel, speaker", during a call: the in-call screen's speaker control, which stays on when it is on already. */
    data object Speaker : Call

    /** Anything else, which the instant commands of sub-project 3 will read. */
    data class Other(val text: String) : Request {
        override fun toString() = "Other(${text.length} characters)"
    }
}

/**
 * Reads what a transcript asks of Kestrel (design spec, section 8.3). The recogniser may misspell the name, for example
 * as "Castrol", "Castrel" or "Kes trel", so a word, or two words together, count as the name when they sound like it
 * ([NameSound]). When the keyword spotter heard the name at the start of the utterance, one sound more may differ.
 *
 * The checks run in this order:
 * 1. "Stop Kestrel", maybe followed by "please" or "now", turns Kestrel off. When the spotter heard "stop" at the start
 *    of the utterance, the first word may be one letter away from "stop", and the name as far away as after the spotter's
 *    "Kestrel" (plan 4E).
 * 2. "Stop" or "cancel" with only filler words, such as "No, stop!" or "Cancel the task", is a stop. The name may come
 *    anywhere among them, as in "Stop it, Kestrel"; then the stop is named.
 * 3. The name starts the utterance or comes after one greeting such as "hey" or "okay", or, when the spotter heard it,
 *    after one short word such as "well" or "stop". Further names right after it are dropped. Then the rest is nothing
 *    (the name on its own), a stop, "wake up", "stop listening", "turn off" or "switch off", "open settings", "open your
 *    settings" or "settings", "continue" or "go on now", "delete history", "check for updates", "update yourself", "new conversation",
 *    "continue the conversation [about <topic>]", "remember that <key> is <value>", "forget <key>", "save that as
 *    <name>", or a task.
 *    In an answer to "Yes?", "never mind", "forget it" and "nothing" are a named stop, which ends the wait. Any request
 *    after "stop" or "cancel" asks to cancel a task first ([stopsFirst]).
 * 4. Otherwise "stop listening" pauses, and "wake up", "stop listening", "turn off" or "switch off" followed by the
 *    name count too. In an answer to "Yes?", "never mind", "forget it" and "nothing" followed by the name are a named
 *    stop.
 *    Everything else is for the instant commands, or, in an answer to "Yes?", read as the words after the name. A bare
 *    "turn off" or "switch off" in an answer is a task, though: the answer is held for 1.5 s of silence (section 8.3),
 *    but a longer pause still splits it, so the owner may still be saying what to turn off, and "Turn off ... the
 *    wifi" would otherwise turn Kestrel off. "Kestrel, turn off", "Turn off, Kestrel" and "Stop Kestrel" still turn
 *    Kestrel off.
 *
 * Kestrel's own phrases are compared without "please", "now", "ok" and "okay", and "wakeup" reads as "wake up". The
 * answers that end the wait may also come with "no", "oh", "ah", "thanks" or "thank you", as in "No, never mind" or
 * "Nothing, thanks". After the name, "wake up" also counts with one word misheard, missing or extra, as in "Kestrel, make
 * up" or "Kestrel, wake", where a word counts as misheard when at most half of its letters differ; words two such words
 * away, as in "Kestrel, sign up", are a task that Kestrel does not start while it is paused ([Request.Task.nearWakeUp],
 * plan 4E).
 */
object Requests {
    private const val NAME = "kestrel"
    private val WORD = Regex("""[\p{L}\p{N}]+(?:'[\p{L}\p{N}]+)*""")
    private val STOP_WORDS = setOf("stop", "cancel")

    // Words that may come with "stop" or "cancel", as in "Okay, stop it" or "No, cancel the task".
    private val FILLERS = setOf(
        "it", "that", "this", "please", "now", "ok", "okay", "no", "wait", "hey", "oh", "just", "right", "all",
        "everything", "the", "task",
    )

    // The words that may come before the name also when only the recogniser heard it, which writes "Hey" as "Hay" too.
    private val GREETINGS = setOf("hey", "hay", "hi", "hello", "ok", "okay")

    // The words that may come before the name when the spotter heard it, as in "Um, Kestrel" or "Stop. Kestrel, ...".
    private val BEFORE_NAME = GREETINGS + setOf("oh", "so", "um", "uh", "well", "yo") + STOP_WORDS

    // Words that Kestrel's own phrases may come with, as in "Kestrel, wake up, please".
    private val POLITE = setOf("please", "now", "ok", "okay")

    private val AFTER_STOP_KESTREL = setOf("please", "now")

    // Kestrel's own phrases after the name, as phrase() gives them (Appendix A).
    private val TURN_OFF = setOf("turn off", "switch off")
    private val BEFORE_TRAILING_NAME = TURN_OFF + setOf("stop listening", "wake up")
    private val OPEN_SETTINGS = setOf("open settings", "open your settings", "settings")

    // "Go on" alone may ask for more of an answer; phrase() leaves "now" out, so these words are compared whole.
    private const val CONTINUE = "continue"
    private val GO_ON_NOW = listOf("go", "on", "now")
    private val DELETE_HISTORY = setOf("delete history", "delete the history", "delete my history", "clear history")
    private val CHECK_FOR_UPDATES = setOf("check for updates", "check for update", "check for an update", "check for kestrel updates")
    private val UPDATE_KESTREL = setOf("update yourself", "update kestrel", "update your app")
    private val NEW_CONVERSATION = setOf("new conversation", "a new conversation", "start a new conversation", "start new conversation")

    // Kestrel's own requests of the conversation that have fixed words, which a typed text may also give without the name.
    private val CONVERSATION_PHRASES: Map<Request, Set<String>> = mapOf(
        Request.Continue to setOf(CONTINUE),
        Request.DeleteHistory to DELETE_HISTORY,
        Request.CheckForUpdates to CHECK_FOR_UPDATES,
        Request.UpdateKestrel to UPDATE_KESTREL,
        Request.NewConversation to NEW_CONVERSATION,
    )

    /** Every request of Kestrel's own that has fixed words, as phrase() gives them: the one table of them (Appendix A). */
    internal val OWN_PHRASES: Map<Request, Set<String>> = mapOf(
        Request.PauseListening to setOf("stop listening"),
        Request.WakeUp to setOf("wake up"),
        Request.TurnOff to TURN_OFF,
        Request.OpenSettings to OPEN_SETTINGS,
    ) + CONVERSATION_PHRASES

    // How "continue the conversation about X" may start (design 9.6 of sub-project 7), word by word.
    private val CONTINUE_PAST = listOf(
        listOf("continue", "the", "conversation"),
        listOf("continue", "our", "conversation"),
        listOf("go", "back", "to", "the", "conversation"),
        listOf("go", "back", "to", "our", "conversation"),
    )

    // "Wake up" word by word, for the misheard words of wakeUpDistance().
    private val WAKE_UP = listOf("wake", "up")

    // Answers to "Yes?" that end the wait (section 8.3).
    private val NEVER_MIND = setOf("never mind", "nevermind", "forget it", "nothing")

    // Words that may come before or after those answers, as in "No, never mind" or "Nothing, thank you".
    private val AROUND_NEVER_MIND =
        listOf(listOf("no"), listOf("oh"), listOf("ah"), listOf("thanks"), listOf("thank", "you"))

    // The call commands, as phrase() gives them (section 8.7): while a call rings, and during the call.
    internal val RINGING_COMMANDS: Map<String, Request.Call> = mapOf(
        "answer" to Request.Answer(speaker = false),
        "answer on speaker" to Request.Answer(speaker = true),
        "answer on the speaker" to Request.Answer(speaker = true),
        "decline" to Request.Decline,
    )
    internal val CALL_COMMANDS: Map<String, Request.Call> = mapOf(
        "hang up" to Request.HangUp,
        "mute" to Request.Mute,
        "speaker" to Request.Speaker,
    )

    /**
     * Returns null when [transcript] has no words. [spotted]: the keyword spotter heard "Kestrel" at its start.
     * [afterName]: the transcript answers "Yes?", so words without the name are read as the words after it: "Wake up."
     * is [Request.WakeUp], "Stop." is a named stop, and "Open the settings." is a task. "Turn off." is a task too,
     * because a pause of more than 1.5 s still splits the answer and the owner may not have finished, while "Stop
     * Kestrel" and "Turn off, Kestrel" still turn Kestrel off. [stopSpotted]: the keyword spotter heard "stop" at its
     * start, so that "Stop Kestrel" allows a first word one letter away from "stop" and a name as after the spotter's "Kestrel".
     * [followUp]: the transcript came in the follow-up window (design 6.6 of sub-project 7), which is read as after the
     * name, except that "turn off" alone turns Kestrel off there, as "stop", "cancel" and "stop listening" keep their
     * meaning (design 3.6 of sub-project 7).
     */
    fun read(transcript: String, spotted: Boolean, afterName: Boolean = false, stopSpotted: Boolean = false, followUp: Boolean = false): Request? {
        val words = words(transcript)
        if (words.isEmpty()) return null
        if (isStopKestrel(words, spotted, stopSpotted)) return Request.TurnOff
        readStop(words) { at, start -> nameAt(at, start, spotted) }?.let { return if (afterName) Request.Stop(named = true) else it }
        val start = nameStart(words, spotted)
        if (start >= 0) {
            var rest = words.drop(start + nameAt(words, start, spotted))
            var again = nameAt(rest, 0, spotted)
            while (again > 0) {
                rest = rest.drop(again)
                again = nameAt(rest, 0, spotted)
            }
            return named(transcript, rest, spotted, afterName = afterName, turnOffAlone = true)
        }
        val phrase = phrase(words)
        val trailingName = nameBefore(words, words.size, spotted)
        val beforeName = if (trailingName > 0) phrase(words.dropLast(trailingName)) else null
        return when {
            phrase == "stop listening" || beforeName == "stop listening" -> Request.PauseListening
            beforeName == "wake up" -> Request.WakeUp
            beforeName != null && beforeName in TURN_OFF -> Request.TurnOff
            afterName && trailingName > 0 && isNeverMind(words.dropLast(trailingName)) -> Request.Stop(named = true)
            afterName -> named(transcript, words, spotted, afterName = true, turnOffAlone = followUp)
            else -> Request.Other(transcript.trim())
        }
    }

    /**
     * [transcript] with "Kestrel" in place of every other way in which this owner names it, so that everything after this
     * reads one name, and his own name for Kestrel goes no further (section 8.3): [own], the name that he gave it, folded by
     * [Normalizer], and [learned], the words that the recogniser writes when he says a name, as [nameWords] gives them.
     *
     * It does so only where the name can stand: at the start, after one short word such as "hey", also when he says it twice,
     * and everywhere in an utterance that then reads as one of Kestrel's own requests ([isOwnRequest]) or as an answer to it,
     * as in "Wake up, Kestrel", "Kestrel, update Kestrel" or "Yes, Kestrel". Anywhere else the word stays what he said. A
     * learned word also stays without the keyword spotter's hit ([spotted]), because the recogniser may write it for ordinary
     * speech, as "guest room", and must not start a task by that alone; so do two words that only together make [own], as
     * "just in" for "Justin". [own] as one word needs no hit, as "Kestrel" itself needs none: he chose a name that is no
     * ordinary word. [stopSpotted] is as in [read]. Whether the name addresses Kestrel where his words may be content is for
     * [addresses] to say.
     */
    fun withName(transcript: String, learned: Set<String>, spotted: Boolean, own: String? = null, stopSpotted: Boolean = false): String {
        val words = words(transcript)
        if (words.isEmpty() || (own == null && (!spotted || learned.isEmpty()))) return transcript
        fun lengthAt(start: Int): Int = (1..minOf(2, words.size - start)).firstOrNull {
            val said = joined(words.subList(start, start + it))
            (spotted && said in learned) || (own != null && (it == 1 || spotted) && Normalizer.normalize(said) == own)
        } ?: 0

        val names = buildList {
            var at = 0
            while (at < words.size) {
                val length = lengthAt(at)
                if (length > 0) add(at until at + length)
                at += maxOf(1, length)
            }
        }
        // The names at the start: one word may come before them, and "Kestrel" itself may be among them.
        val leading = buildList {
            var at = if (names.none { it.first == 0 } && words[0].text in beforeName(spotted)) 1 else 0
            while (true) {
                val name = names.find { it.first == at }
                if (name != null) add(name)
                at += name?.count() ?: nameAt(words, at, spotted).takeIf { it > 0 } ?: break
            }
        }
        fun written(names: List<IntRange>): String = names.foldRight(transcript) { name, text ->
            text.replaceRange(words[name.first].range.first, words[name.last].range.last + 1, "Kestrel")
        }
        val everywhere = written(names)
        val rest = words.filterIndexed { index, _ -> names.none { index in it } }.map { it.text }
        return if (isOwnRequest(everywhere, spotted, stopSpotted) || AnswerWords.isAnswer(rest)) everywhere else written(leading)
    }

    /** Where the owner says or types words that may be content, so that his own name for Kestrel may be a word of them. */
    enum class Words(internal val aloneCalls: Boolean, internal val answers: Boolean, internal val setOffCalls: Boolean) {
        /** The answer to a question that takes any words, such as "Which state?". */
        FREE_ANSWER(aloneCalls = false, answers = false, setOffCalls = false),

        /** The answer to an instant command's question, such as "Drag it where?". */
        COMMAND_ANSWER(aloneCalls = false, answers = true, setOffCalls = true),

        /** After "Yes?" and in the follow-up window, where a request needs no name and the name alone calls again. */
        REQUEST(aloneCalls = true, answers = true, setOffCalls = true),

        DICTATION(aloneCalls = false, answers = false, setOffCalls = true),

        TYPED(aloneCalls = false, answers = true, setOffCalls = true),
    }

    /**
     * Whether the owner's own name for Kestrel addresses it in [said], which [withName] wrote as [read], where the words may be
     * content ([words]), as in "Montana is beautiful" while he dictates (section 8.3). It does so with one of Kestrel's own
     * requests or an instant command, and, but for a free question's answer, when he sets it off from what follows: with a
     * greeting, or with a comma before a word that starts no name, as in "Montana, what's the time" and not in "Montana, Idaho
     * and Utah". Otherwise [said] counts, as he said it.
     */
    fun addresses(said: String, read: String, spotted: Boolean, stopSpotted: Boolean, words: Words): Boolean {
        if (isOwnRequest(read, spotted, stopSpotted)) return true
        return when (val request = read(read, spotted, stopSpotted = stopSpotted)) {
            Request.Name -> words.aloneCalls
            is Request.Task -> CommandParser.parse(request.text) !is Command.Bare || (words.setOffCalls && setsOff(said, request.text))
            is Request.Other -> words.answers && AnswerWords.isAnswer(words(read).map { it.text }.filter { it != NAME })
            // The requests with content of his own, such as "remember that ...".
            else -> request != null
        }
    }

    private fun setsOff(said: String, rest: String): Boolean {
        val before = said.trim().removeSuffix(rest).trimEnd()
        val first = rest.takeWhile { !it.isWhitespace() }
        return words(said)[0].text in GREETINGS || (before.endsWith(',') && (first[0].isLowerCase() || first == "I" || first.startsWith("I'")))
    }

    /**
     * Whether [transcript] is one of Kestrel's own requests with fixed words, as [read] or [readCall] reads it anywhere: after
     * the name, in answer to "Yes?" or during a call.
     */
    private fun isOwnRequest(transcript: String, spotted: Boolean, stopSpotted: Boolean): Boolean =
        listOf(false, true).any { given ->
            isFixed(read(transcript, spotted, afterName = given, stopSpotted = stopSpotted)) || readCall(transcript, spotted, ringing = given) != null
        }

    private fun isFixed(request: Request?): Boolean = when (request) {
        null, Request.Name, is Request.Task, is Request.Other, is Request.Memory, is Request.ContinuePast -> false
        is Request.Stop, is Request.Call, Request.WakeUp, Request.PauseListening, Request.TurnOff, Request.OpenSettings, Request.Continue,
        Request.DeleteHistory, Request.CheckForUpdates, Request.UpdateKestrel, Request.NewConversation,
        -> true
    }

    /** Whether [transcript] starts with the name, as [read] finds it, so that the rest is for Kestrel. */
    fun startsWithName(transcript: String, spotted: Boolean): Boolean = words(transcript).let { it.isNotEmpty() && nameStart(it, spotted) >= 0 }

    /** The words of [text] as the name's rules compare them: in small letters and without punctuation or apostrophes. */
    fun nameWords(text: String): List<String> = words(text).map { it.text }

    /** Whether [word] may come before the name, as "hey" does. */
    fun comesBeforeName(word: String): Boolean = word in BEFORE_NAME

    /** The first words of Kestrel's own phrases, which a name for it must not sound like (section 8.3). */
    val COMMAND_WORDS: Set<String> by lazy {
        val phrases = OWN_PHRASES.values.flatten() + NEVER_MIND + RINGING_COMMANDS.keys + CALL_COMMANDS.keys
        STOP_WORDS + phrases.map { it.substringBefore(' ') } + setOf("remember", "forget", "save")
    }

    private fun joined(words: List<Word>): String = words.joinToString("") { it.text }

    /**
     * Whether the owner said "stop" or "cancel" right before the name, as in "Stop. Kestrel, open Viber." or "Stop.
     * Kestrel, forget the gate code.", so that whatever [read] finds after the name cancels a task first (design D2 of
     * sub-project 5). The word before the name counts only when the keyword spotter heard the name ([spotted]), as in
     * [read].
     */
    fun stopsFirst(transcript: String, spotted: Boolean): Boolean {
        val words = words(transcript)
        return words.isNotEmpty() && nameStart(words, spotted) == 1 && words[0].text in STOP_WORDS
    }

    /**
     * What [request] asks of the conversation (design 5.5 of sub-project 7): a command, "stop", "continue" or one of
     * Kestrel's own requests, which the conversation runs; null for the requests that only the voice handles, such as the
     * name, the modes, the settings and the instant commands.
     */
    fun intent(request: Request): InputIntent? = when (request) {
        is Request.Task -> InputIntent.Command(request.text)
        is Request.Stop -> InputIntent.Stop
        Request.Continue -> InputIntent.Continue
        Request.DeleteHistory -> InputIntent.DeleteHistory
        Request.CheckForUpdates -> InputIntent.CheckForUpdates
        Request.UpdateKestrel -> InputIntent.UpdateKestrel
        is Request.Remember -> InputIntent.Remember(request.key, request.value)
        is Request.Forget -> InputIntent.Forget(request.key)
        is Request.SaveRoutine -> InputIntent.SaveRoutine(request.name)
        Request.NewConversation -> InputIntent.NewConversation
        is Request.ContinuePast -> InputIntent.ContinuePast(request.topic)
        Request.Name, Request.WakeUp, Request.PauseListening, Request.TurnOff, Request.OpenSettings, is Request.Call, is Request.Other -> null
    }

    /**
     * What a typed [text] asks of the conversation (design 12.2 of sub-project 7). A typed text has no recogniser, so only
     * the exact name, in any letter case and with any punctuation, counts as the name, and only at the start or among the
     * words of a stop. Kestrel's own requests of the conversation need no name: "stop" and "cancel" (with the words of a
     * spoken stop, such as "Stop it, Kestrel"), "continue", "new conversation", "continue the conversation about …",
     * "delete history", "check for updates", "update yourself", "remember that …", "forget …" and "save that as …".
     * Anything else is a command with the owner's words after the name, also the requests that only the voice reads, such as "wake up", "turn off" and "never mind",
     * which may answer a question; null for a text without words.
     */
    fun typed(text: String): InputIntent? {
        val words = words(text)
        if (words.isEmpty()) return null
        val rest = words.drop(exactNameAt(words, 0))
        if (rest.isEmpty()) return InputIntent.Command(text.trim())
        val request = if (readStop(rest, ::exactNameAt) != null) Request.Stop(named = true) else conversational(text, rest)
        return request?.let(::intent) ?: InputIntent.Command(text.substring(rest.first().range.first).trim())
    }

    private fun words(transcript: String): List<Word> =
        WORD.findAll(transcript).map { Word(it.value.lowercase().replace("'", ""), it.range) }.toList()

    // Where the name starts: 0, 1 after one greeting or, when the spotter heard it, one short word, or -1 when the name does
    // not start the utterance.
    private fun nameStart(words: List<Word>, spotted: Boolean): Int = when {
        nameAt(words, 0, spotted) > 0 -> 0
        words[0].text in beforeName(spotted) && nameAt(words, 1, spotted) > 0 -> 1
        else -> -1
    }

    private fun beforeName(spotted: Boolean): Set<String> = if (spotted) BEFORE_NAME else GREETINGS

    /**
     * Reads a call command (section 8.7): while a call rings ([ringing]) "answer", "answer on speaker" or "decline", and
     * during a call "hang up", "mute" or "speaker". While a call rings, the name may come before or after the command,
     * or not at all; during a call, the command must start with the name, as in "Kestrel, hang up", because the caller's
     * voice can come through the speaker. Kestrel's polite words may come with it, as in "Kestrel, answer, please".
     * Returns null for anything else, which Kestrel ignores during a call. [spotted]: the keyword spotter heard "Kestrel"
     * at the start.
     */
    fun readCall(transcript: String, spotted: Boolean, ringing: Boolean): Request.Call? {
        // The polite words go first, so that they may also follow a trailing name, as in "Decline, Kestrel, please".
        val words = WORD.findAll(transcript).map { Word(it.value.lowercase().replace("'", ""), it.range) }
            .filter { it.text !in POLITE }
            .toList()
        // As in read(): when the spotter heard the name, one short word such as "hey" may come before it.
        val start = if (spotted && words.isNotEmpty() && words[0].text in BEFORE_NAME && nameAt(words, 1, spotted) > 0) 1 else 0
        val name = nameAt(words, start, spotted)
        if (!ringing && name == 0) return null
        val afterName = words.drop(start + name)
        val command = afterName.dropLast(nameBefore(afterName, afterName.size, spotted))
        return (if (ringing) RINGING_COMMANDS else CALL_COMMANDS)[phrase(command)]
    }

    private class Word(val text: String, val range: IntRange)

    // "Stop Kestrel" is checked before the name, because the spotter also fires at its start. After the spotter's "stop"
    // at the start, the first word may be one letter away from "stop", and the name as far away as after its "Kestrel".
    private fun isStopKestrel(words: List<Word>, spotted: Boolean, stopSpotted: Boolean): Boolean {
        if (words.size < 2) return false
        if (!isStop(words[0].text, stopSpotted)) return false
        val end = nameAt(words, 1, spotted || stopSpotted)
        return end > 0 && words.drop(1 + end).all { it.text in AFTER_STOP_KESTREL }
    }

    private fun isStop(word: String, stopSpotted: Boolean): Boolean = word == "stop" || (stopSpotted && editDistance(word, "stop") <= 1)

    /**
     * A stop when [words] are "stop" or "cancel" with only fillers and names; it is named when a name is among them.
     * [names] gives how many words make the name at an index, or 0: heard for the voice, exact for a typed text.
     */
    private fun readStop(words: List<Word>, names: (List<Word>, Int) -> Int): Request.Stop? {
        if (words.none { it.text in STOP_WORDS }) return null
        var named = false
        var i = 0
        while (i < words.size) {
            if (words[i].text in STOP_WORDS || words[i].text in FILLERS) {
                i++
                continue
            }
            val name = names(words, i)
            if (name == 0) return null
            named = true
            i += name
        }
        return Request.Stop(named)
    }

    /**
     * What [rest], the words after the name, ask for. [afterName]: they answer "Yes?". [turnOffAlone]: a bare "turn off"
     * turns Kestrel off, after the name and in the follow-up window; in an answer to "Yes?" without the name it is a task,
     * because the answer is held for only 1.5 s of silence, and after a longer pause the owner may not have finished.
     */
    private fun named(
        transcript: String,
        rest: List<Word>,
        spotted: Boolean,
        afterName: Boolean,
        turnOffAlone: Boolean,
    ): Request {
        if (rest.isEmpty()) return Request.Name
        if (readStop(rest) { at, start -> nameAt(at, start, spotted) } != null) return Request.Stop(named = true)
        val said = phrase(rest)
        val fromWakeUp = wakeUpDistance(said)
        return when {
            said == "stop listening" -> Request.PauseListening
            turnOffAlone && said in TURN_OFF -> Request.TurnOff
            said in OPEN_SETTINGS -> Request.OpenSettings
            fromWakeUp <= 1 -> Request.WakeUp
            // "Forget [something]" stays a task, because "Kestrel, forget [fact]" is a command (Appendix A).
            afterName && isNeverMind(rest) -> Request.Stop(named = true)
            else -> conversational(transcript, rest)
                ?: Request.Task(transcript.substring(rest.first().range.first).trim(), nearWakeUp = fromWakeUp == 2)
        }
    }

    /**
     * Kestrel's own requests of the conversation in [rest] (design 5.5 and 12.2 of sub-project 7), which the voice reads
     * after the name and a typed text reads without it: "continue", "delete history", "check for updates", "update
     * yourself", "new conversation", a memory request
     * or continuing a past conversation; null for anything else.
     */
    private fun conversational(transcript: String, rest: List<Word>): Request? {
        val said = phrase(rest)
        return when {
            rest.map { it.text }.filter { it != "please" } == GO_ON_NOW -> Request.Continue
            else -> CONVERSATION_PHRASES.entries.firstOrNull { said in it.value }?.key ?: memory(transcript, rest) ?: past(transcript, rest)
        }
    }

    /**
     * "continue the conversation", "continue our conversation" or "go back to the conversation", alone or with "about
     * <topic>" in the owner's own words (design 9.6 of sub-project 7); any other form is no such request.
     */
    private fun past(transcript: String, rest: List<Word>): Request.ContinuePast? {
        val words = rest.filter { it.text !in POLITE }
        val start = CONTINUE_PAST.firstOrNull { form -> words.size >= form.size && words.take(form.size).map { it.text } == form } ?: return null
        val after = words.drop(start.size)
        if (after.isEmpty()) return Request.ContinuePast(null)
        if (after.first().text != "about" || after.size < 2) return null
        val topic = transcript.substring(after[1].range.first, after.last().range.last + 1).trim()
        return Request.ContinuePast(topic)
    }

    /**
     * "remember that <key> is <value>", "forget <key>" or "save that as <name>" (design D2 of sub-project 5), with the
     * owner's own words and letter case; any other form, such as "remember to buy milk", is no memory request and runs as
     * a task.
     */
    private fun memory(transcript: String, rest: List<Word>): Request.Memory? {
        val words = rest.map { it.text }
        fun from(index: Int, until: Int = rest.size): String =
            transcript.substring(rest[index].range.first, rest[until - 1].range.last + 1).trim().trimEnd('.', '!', '?', ',').trim()
        return when {
            words.size >= 5 && words[0] == "remember" && words[1] == "that" -> {
                val split = (3 until words.size - 1).firstOrNull { words[it] == "is" } ?: return null
                Request.Remember(from(2, split), from(split + 1))
            }
            words.size >= 2 && words[0] == "forget" && phrase(rest.drop(1)) !in TaskAllowance.NO_KEYS -> Request.Forget(from(1))
            words.size >= 4 && words[0] == "save" && words[1] in setOf("that", "this") && words[2] == "as" -> Request.SaveRoutine(from(3))
            else -> null
        }
    }

    /**
     * How many words [said] is away from "wake up": a missing, an extra or a misheard word counts 1, and a word counts as
     * misheard when it is at most half its letters away from the word that it replaces, as "make" for "wake" or "op" for
     * "up"; any other word counts as one missing and one extra.
     */
    private fun wakeUpDistance(said: String): Int {
        val words = said.split(" ").filter { it.isNotEmpty() }
        var previous = IntArray(WAKE_UP.size + 1) { it }
        for (word in words) {
            val current = IntArray(WAKE_UP.size + 1)
            current[0] = previous[0] + 1
            for (j in WAKE_UP.indices) {
                val target = WAKE_UP[j]
                val swap = when {
                    word == target -> 0
                    editDistance(word, target) <= target.length / 2 -> 1
                    else -> 2
                }
                current[j + 1] = minOf(previous[j + 1] + 1, current[j] + 1, previous[j] + swap)
            }
            previous = current
        }
        return previous[WAKE_UP.size]
    }

    /** [words] without the polite words, with "wakeup" read as "wake up". */
    private fun phrase(words: List<Word>): String =
        words.filter { it.text !in POLITE }.joinToString(" ") { if (it.text == "wakeup") "wake up" else it.text }

    /** Whether [words] are one of [NEVER_MIND], maybe with the words of [AROUND_NEVER_MIND] before or after it. */
    private fun isNeverMind(words: List<Word>): Boolean {
        var said = phrase(words).split(" ")
        while (true) {
            said = AROUND_NEVER_MIND.firstNotNullOfOrNull { extra ->
                when {
                    said.size <= extra.size -> null
                    said.take(extra.size) == extra -> said.drop(extra.size)
                    said.takeLast(extra.size) == extra -> said.dropLast(extra.size)
                    else -> null
                }
            } ?: break
        }
        return said.joinToString(" ") in NEVER_MIND
    }

    /** How many words, one or two, make the name from [start], or 0. */
    private fun nameAt(words: List<Word>, start: Int, spotted: Boolean): Int = when {
        start >= words.size -> 0
        NameSound.isName(words[start].text, spotted) -> 1
        start + 1 < words.size && NameSound.isName(words[start].text + words[start + 1].text, spotted) -> 2
        else -> 0
    }

    /** 1 when the word at [start] is the name exactly, as a typed text must write it, or 0. */
    private fun exactNameAt(words: List<Word>, start: Int): Int = if (start < words.size && words[start].text == NAME) 1 else 0

    /** How many words, one or two, make the name that ends just before [end], or 0. */
    private fun nameBefore(words: List<Word>, end: Int, spotted: Boolean): Int = when {
        end >= 1 && NameSound.isName(words[end - 1].text, spotted) -> 1
        end >= 2 && NameSound.isName(words[end - 2].text + words[end - 1].text, spotted) -> 2
        else -> 0
    }
}
