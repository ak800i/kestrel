package dev.kestrel.agent.port

import dev.kestrel.safety.Confirmation
import dev.kestrel.safety.HandOver
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.awaitCancellation

/**
 * The owner, as the agent talks to him (design D1, D2 of sub-project 5). `:core:conversation`'s `ConversationOwner`
 * implements it over the owner's channels (design 5.3 and 11 of sub-project 7), and `:app`'s `GoalOwner` decorates it for a
 * goal's round; the tests use the fixtures' `FakeOwner`. Questions are asked one at a time.
 */
interface OwnerPort {
    suspend fun say(text: String)

    /**
     * Asks [question], whose answer is of [kind]. [choices] are a pick's choices, at most [MAX_CHOICES], which the owner's
     * card shows as buttons (design 10.3 of sub-project 7): a tap on choice number i, from 1, answers [Answer.Number] i,
     * as the owner's spoken or typed number i does, so a caller offers choices only when choice i is the answer i. A pick's
     * numbers run from 1 to [highest], which the card's keypad keeps to; 0 when the caller knows no range.
     */
    suspend fun ask(question: String, kind: AnswerKind, choices: List<String> = emptyList(), highest: Int = 0): Answer

    suspend fun confirm(confirmation: Confirmation): ConfirmEnd

    suspend fun handOver(handOver: HandOver): HandOverEnd

    /**
     * Runs [block] while the task waits for a time that the owner named or for a notification (spec 11.7): he has his phone
     * then, and his touches interrupt nothing until [block] returns, and after a wait that leaves him his phone
     * ([TimedWait.leavesPhone]) until [takePhone]. [block] gets how the wait ended once it has: never while the phone is
     * locked or in a call, because the task could not go on.
     */
    suspend fun <T> whileWaiting(wait: TimedWait, block: suspend (ended: Deferred<WaitEnd>) -> T): T

    /** The task needs the screen that a wait's end left with the owner: from now on his touch interrupts it again. */
    suspend fun takePhone()

    /** Says [why], shows Android's dialog for [permissions] and waits for its answer (design D12). */
    suspend fun askPermission(permissions: List<String>, why: String): PermissionEnd

    /**
     * Returns [Gate.GO] at once while the task runs; while it is paused (design D2) it suspends and returns
     * [Gate.RESUMED] when the task runs again. A touch or "stop" cancels the agent's job instead.
     */
    suspend fun gate(): Gate

    /**
     * Kestrel's own screen is in front of the app that the task would observe (design 10.2 of sub-project 7): waits, as
     * the pause gate does, until no window of Kestrel's but its overlays is in front, at most [KESTREL_LEAVE_MILLIS].
     * True when it has left; false when it stayed, and the task then ends as interrupted.
     */
    suspend fun leaveKestrel(): Boolean

    companion object {
        /** How long [leaveKestrel] waits for Kestrel's own screen to leave (design 10.2 of sub-project 7). */
        const val KESTREL_LEAVE_MILLIS = 3_000L

        /** A pick shows at most this many choices on its card (design 10.3 of sub-project 7). */
        const val MAX_CHOICES = 4
    }
}

/**
 * What kind of answer a question wants. [SCREENSHOT] is the screenshot question of design D20, a free answer that `:app`
 * treats apart, because while another app's audio plays only the card's button may answer it (design D32 item 17;
 * review 4 m7). [LIMIT] is a round's "Continue?" at a limit (design 7.4 of sub-project 7): yes gives another round, and
 * silence, unlike no, leaves a goal open. [MEMORY] is a memory question (spec 22.5.5; plan 8E): yes or no, and on the text
 * channel the owner's typed entry, which the card's "Edit…" asks for; [MEMORY_FINAL] is its last round, after the owner's
 * last edit, which takes yes or no only and has no "Edit…", and a route suggestion's spoken question, which names the
 * line that its yes writes (plan 8E's final fix round). Both are shown and said literally.
 */
enum class AnswerKind {
    YES_NO,
    FREE,
    PICK_NUMBER,
    SCREENSHOT,
    LIMIT,
    MEMORY,
    MEMORY_FINAL,
    ;

    companion object {
        /** A memory question's kind: [MEMORY] while the owner may still edit the entry, else [MEMORY_FINAL]. */
        fun memory(editable: Boolean): AnswerKind = if (editable) MEMORY else MEMORY_FINAL
    }
}

sealed interface Answer {
    data object Yes : Answer

    data object No : Answer

    data class Text(val text: String) : Answer {
        override fun toString(): String = "Text(${text.length} chars)"
    }

    data class Number(val n: Int) : Answer

    /** Yes, and always for this app: only the button of the screenshot question's card gives it (spec 12.4). */
    data object Always : Answer

    data object Silence : Answer

    data object Interrupted : Answer
}

enum class ConfirmEnd { YES, NO, TIMEOUT, INTERRUPTED }

enum class HandOverEnd { CONTINUED, CANCELLED, EXPIRED, DONE_BY_ITSELF }

/** What a task waits for (spec 11.7): a time that the owner named, or a notification, for at most a time. */
enum class WaitFor { TIME, NOTIFICATION }

/**
 * A wait as the owner sees it: [words], "Waiting until 14:33", how many milliseconds are [left] of it now, and what it is
 * [for][waitsFor]. [comes] returns once what the task waits for has come, or can't come any more, which ends the wait before
 * its time; a wait for a time has nothing else to wait for.
 */
class TimedWait(val words: String, val left: () -> Long, val waitsFor: WaitFor = WaitFor.TIME, val comes: suspend () -> Unit = { awaitCancellation() }) {
    /**
     * Whether the owner keeps his phone after a wait that ended with [end], until a step needs the screen: he spoke, and his
     * words come first, or a notification came or did not, which he may only want to hear about. At a time that he named he
     * expects the task's next step.
     */
    fun leavesPhone(end: WaitEnd): Boolean = when (end) {
        WaitEnd.SPOKE, WaitEnd.CAME -> true
        WaitEnd.TIME -> waitsFor == WaitFor.NOTIFICATION
        WaitEnd.GO_ON -> false
    }

    override fun toString(): String = "TimedWait(waitsFor=$waitsFor, left=${left()})"
}

/** How a wait ended: its [TIME] came, what it waited for [CAME], the owner said or tapped to [GO_ON] now, or he [SPOKE] to the task. */
enum class WaitEnd { TIME, CAME, GO_ON, SPOKE }

enum class PermissionEnd { GRANTED, PARTLY, REFUSED }

enum class Gate { GO, RESUMED }
