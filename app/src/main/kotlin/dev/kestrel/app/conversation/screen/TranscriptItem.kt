package dev.kestrel.app.conversation.screen

import dev.kestrel.agent.goal.ItemState
import dev.kestrel.agent.guidance.GuidanceReference
import dev.kestrel.app.conversation.OwnerCard
import dev.kestrel.app.conversation.markdown.Block
import dev.kestrel.app.conversation.markdown.MarkdownBlocks
import dev.kestrel.conversation.model.InputChannel

/** The owner's kinds of line in a transcript. */
internal enum class OwnerLine { COMMAND, ANSWER, STEERING, TOO_LATE, CONTINUE }

/** One item of a goal's checklist on the screen. toString prints no words. */
internal data class ChecklistRow(val text: String, val state: ItemState) {
    override fun toString(): String = "ChecklistRow(text=${text.length} chars, state=$state)"
}

/**
 * Words drawn as Markdown (spec 22.2.5; plan 8B): the [text], at most [Chunks.CHARS] characters, so that no Markdown item
 * is larger than a chunk, and its [blocks], which [of] parses where the items are built, off the main thread, once per text
 * of a transcript ([MarkdownTexts]). Two are equal when their texts are. toString prints no words.
 */
internal class MarkdownText private constructor(val text: String, val blocks: List<Block>) {
    override fun equals(other: Any?): Boolean = other is MarkdownText && other.text == text

    override fun hashCode(): Int = text.hashCode()

    override fun toString(): String = "MarkdownText(text=${text.length} chars, blocks=${blocks.size})"

    companion object {
        fun of(text: String): MarkdownText {
            require(text.length <= Chunks.CHARS) { "A Markdown item is no larger than a chunk" }
            return MarkdownText(text, MarkdownBlocks.parse(text))
        }
    }
}

/** How a step row stands (spec 22.2.1): how its call ended, or that it still waits for its model or acts. */
internal enum class RowStatus { DONE, FAILED, REFUSED, NOT_RUN, INVALID, CANCELLED, RUNNING, WAITING }

/**
 * One item of the transcript's lazy list (spec 22.2.4; plan 8B), with its stable [key], which is unique in its list.
 * toString prints only kinds, keys and counts, never a word of the owner's, the screen's or the model's.
 */
internal sealed interface TranscriptItem {
    val key: String

    /** Where the window of pages ends and the store holds more ([TranscriptPager]): before the first or after the last. [beside] is the seq of the window's event there. */
    data class Edge(override val key: String, val beside: Long? = null) : TranscriptItem

    /** The conversation was continued here (design 9.6 of sub-project 7). */
    data class Continued(override val key: String, val atWall: Long) : TranscriptItem

    /** The conversation ended here (design 6.2 of sub-project 7). */
    data class Ended(override val key: String, val atWall: Long) : TranscriptItem

    /** The owner's words: a command with its time, an answer, steering or "continue", typed or spoken ([channel]). */
    data class OwnerWords(override val key: String, val kind: OwnerLine, val text: String, val channel: InputChannel?, val atWall: Long? = null) : TranscriptItem {
        override fun toString(): String = "OwnerWords(key=$key, kind=$kind, text=${text.length} chars)"
    }

    /** Kestrel's words, drawn as Markdown (spec 22.2.5). */
    data class KestrelWords(override val key: String, val words: MarkdownText) : TranscriptItem {
        override fun toString(): String = "KestrelWords(key=$key, words=$words)"
    }

    /** Kestrel's question, drawn as plain text without the model's Markdown marks, as its card and its speech give it. */
    data class KestrelQuestion(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "KestrelQuestion(key=$key, text=${text.length} chars)"
    }

    /**
     * One stretch of a task's work, where it happened (spec 22.2.1): in brief ([text], such as "14 steps, 2 min 4 s"), and it
     * opens into its steps right under it. The task's last stretch before its answer also says how the task stands
     * ([state]); without a [text] it says only that, and opens nothing. [description] is TalkBack's and Voice Access's.
     * [loadAfter] names the preceding line when the beginning of the work is outside the window.
     */
    data class Work(override val key: String, val state: TaskState?, val text: String?, val expanded: Boolean, val description: String, val loadAfter: Long? = null) : TranscriptItem

    /** The end of the open steps of [work], whose tap closes them. */
    data class WorkEnd(override val key: String, val work: String) : TranscriptItem

    /** A task's final answer, drawn as Markdown (spec 22.2.5). [newest] for the conversation's last answer, which TalkBack reads out. */
    data class Answer(override val key: String, val words: MarkdownText, val newest: Boolean = false) : TranscriptItem {
        override fun toString(): String = "Answer(key=$key, words=$words)"
    }

    /** A note in the record. */
    data class Note(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "Note(key=$key, text=${text.length} chars)"
    }

    /** How many lines and data notes a record of a command from before plan 8A left out (design 8.1 of sub-project 7). */
    data class LeftOut(override val key: String, val lines: Int, val data: Int) : TranscriptItem

    /** A task's plan, one list that updates, and how many of its items are done; a [finished] one is part of the work. */
    data class Checklist(override val key: String, val rows: List<ChecklistRow>, val done: Int, val finished: Boolean = false) : TranscriptItem {
        override fun toString(): String = "Checklist(key=$key, rows=${rows.size}, done=$done)"
    }

    /** The thin heading of a run that is not its command's own agent run (spec 22.2.1). */
    data class RunHeading(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "RunHeading(key=$key)"
    }

    /**
     * A line of its own: a pinned model that fell back, or a part of the transcript that cannot be read.
     */
    data class Notice(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "Notice(key=$key)"
    }

    /**
     * A row that expands (spec 22.2.1): a step, with its number, its icon, what it did, its status and, quietly, that it
     * [failed]; the run's input; Kestrel's message to the model; a fold of reading steps; a step's thinking. [nested] inside
     * an expanded fold or row. [description] names it for TalkBack and Voice Access, with "expand" or "collapse".
     * [waitingSince] is when a request that still waits for its model was sent, from which the screen counts its seconds.
     */
    data class Row(
        override val key: String,
        val text: String,
        val expanded: Boolean,
        val description: String,
        val step: Int? = null,
        val status: RowStatus? = null,
        val icon: StepIcon = StepIcon.NOTE,
        val failed: String? = null,
        val nested: Boolean = false,
        val waitingSince: Long? = null,
    ) : TranscriptItem {
        override fun toString(): String = "Row(key=$key, step=$step, status=$status, expanded=$expanded, nested=$nested)"
    }

    /**
     * Something that happened between a task's steps: the safety check's decision on a call ("Confirmed by you"), where the
     * task was interrupted, what Kestrel had done until then, and that the owner continued it.
     */
    data class Moment(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "Moment(key=$key)"
    }

    /** The title of an expanded block, with the whole block's text for Copy ([copy]), marked sensitive when copied. */
    data class Block(override val key: String, val title: String, val copy: String?) : TranscriptItem {
        override fun toString(): String = "Block(key=$key, copy=${copy?.length})"
    }

    /**
     * One chunk of a block, at most [Chunks.LINES] lines and [Chunks.CHARS] characters, in the monospace style when [mono];
     * or of Kestrel's [words] that are too long for Markdown.
     */
    data class Chunk(override val key: String, val text: String, val mono: Boolean = true, val words: Boolean = false) : TranscriptItem {
        override fun toString(): String = "Chunk(key=$key, text=${text.length} chars)"
    }

    /** The model's text beside a call, drawn as Markdown (spec 22.2.5). */
    data class ModelText(override val key: String, val words: MarkdownText) : TranscriptItem {
        override fun toString(): String = "ModelText(key=$key, words=$words)"
    }

    /**
     * A sentence inside an expanded row: "Call 1 of 2", "Screenshot sent", "Loading…", a bound's sentence, or that its
     * details could not be read.
     */
    data class Detail(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "Detail(key=$key)"
    }

    /** The screenshot that call [call] of run [run] sent, which shows while the run lives (spec 22.2.1). */
    data class Screenshot(override val key: String, val run: String, val call: String) : TranscriptItem

    /** A turn's footer: its models, steps, working time and cost (spec 22.2.1, item 8). */
    data class Footer(override val key: String, val text: String) : TranscriptItem {
        override fun toString(): String = "Footer(key=$key)"
    }

    /** The open question's card, inline at the transcript's end (spec 22.2.4). */
    data class Card(override val key: String, val card: OwnerCard) : TranscriptItem

    /**
     * A turn's suggestions (spec 22.8.1; plan 8E), one card after its final answer, by their ids only: the card reads which
     * of them still wait, with their words, from the owner's suggestions.
     */
    data class Suggestions(override val key: String, val ids: List<String>) : TranscriptItem {
        override fun toString(): String = "Suggestions(key=$key, ids=${ids.size})"
    }

    /** A file of the owner's that a run used or that arrived during it (spec 22.2.1; plan 8C), which a tap opens. */
    data class Reference(override val key: String, val reference: GuidanceReference) : TranscriptItem {
        override fun toString(): String = "Reference(key=$key)"
    }
}
